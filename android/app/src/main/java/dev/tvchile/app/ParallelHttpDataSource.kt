package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

// Descarga cada trozo de un HLS (segmentos de ~10 s y hasta 7 MB en videoapi.la) en partes de CHUNK bytes por
// varias conexiones a la vez (como los gestores de descargas). Con una sola conexión y mucha latencia (Chile ↔
// su CDN) no se alcanza la velocidad del video y se traba; en paralelo, sí. Además, mientras se ve un trozo se
// bajan los PREFETCH siguientes (HlsPrefetcher), así la conexión nunca queda quieta entre trozo y trozo.
// Las listas (.m3u8) van por la conexión normal (upstream) y se leen para saber qué trozo sigue. Si el servidor
// no acepta pedidos por partes (200 en vez de 206), se usa la respuesta entera.
@UnstableApi
class ParallelHttpDataSource(
    private val ua: String,
    private val headers: Map<String, String>,
    private val pool: ExecutorService,
    private val prefetcher: HlsPrefetcher,
    private val upstream: DataSource,
    private val prio: Int = 0, // 0 = lo que el reproductor necesita ya; 1 = lo que viene (solo en modo ancho)
) : BaseDataSource(true) {
    companion object {
        const val CHUNK = 1L shl 20 // 1 MB por parte
        const val FIRST_CHUNK = 256L shl 10 // 1.9.289: la 1.ª parte de cada trozo, 256 KB (la imagen llega antes)
        private const val CONNECT_MS = 15_000
        private const val READ_MS = 20_000
        private val RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")
        /** ¿La respuesta trae el archivo entero? 200 sin `Content-Range` (ok.ru responde 200 CON él: es solo una parte). */
        internal fun isWhole(code: Int, contentRange: String?): Boolean = code == 200 && !RANGE.containsMatchIn(contentRange.orEmpty())

        private val RANGE416 = Regex("""bytes \*/(\d+)""")

        private class Part(val bytes: ByteArray, val whole: Boolean, val finalUrl: String? = null)

        /** 05-12: bytes de video que llegan por la red (todas las conexiones del reproductor, del adelanto y del comienzo
         *  guardado). Lo mira el vigilante de arranque (PlayerActivity.startWatch) para distinguir una fuente LENTA (sigue
         *  llegando algo: se espera) de una MUDA (no llega nada: se pasa a otra). 0 peticiones */
        @JvmField val received = java.util.concurrent.atomic.AtomicLong()

        /** Lee todo contando lo que llega (como readBytes, pero se ve el avance aunque el trozo tarde en completarse). */
        // 30-12 (el usuario: «ve los reportes de TV Entel, la app anda pegada»; reporte: la TV box se congeló con 238 de 238 MB): el
        // búfer crecía copiándose y al final se copiaba entero otra vez, 3–4 veces el peso de cada parte en memoria para botar.
        // Con el adelanto a toda velocidad la limpieza de memoria no daba abasto (131 s limpiando en esa sesión). Ahora, si se
        // sabe cuánto pesa [size], se lee directo en su lugar: ni una copia
        internal fun readCounted(ins: java.io.InputStream, size: Long = -1): ByteArray {
            if (size in 1..(32L shl 20)) {
                val b = ByteArray(size.toInt()); var at = 0
                while (at < b.size) {
                    val r = ins.read(b, at, b.size - at)
                    if (r < 0) return b.copyOf(at)
                    at += r; received.addAndGet(r.toLong())
                }
                val more = ins.read()
                if (more < 0) return b
                return b + byteArrayOf(more.toByte()) + readCounted(ins) // mandó más de lo que dijo
            }
            val out = java.io.ByteArrayOutputStream(256 * 1024)
            val buf = ByteArray(16 * 1024)
            while (true) {
                val r = ins.read(buf)
                if (r < 0) break
                out.write(buf, 0, r)
                received.addAndGet(r.toLong())
            }
            return out.toByteArray()
        }

        private fun fetchRetry(s: DataSpec, ua: String, headers: Map<String, String>, from: Long, to: Long, prio: Int = 0): ByteArray = try {
            hedged(s, ua, headers, from, to, prio = prio).first.bytes // un corte o una parte colgada: se pide otra vez (hedged)
        } catch (e: RangeIgnored) {
            markWholeOnly(s, e)
            sliceOf(wholeShared(s, ua, headers, prio), from, to)
        }

        // ---------- Servidores que no respetan las partes (1.9.252, «se pegan y se repiten los frames») ----------
        // Comprobado el 21-11 con el servidor de Vidara (s1-s501740.97bf1.com): su caché (nginx) guarda la PRIMERA
        // respuesta de cada trozo sin mirar el rango pedido. Si la primera fue una parte (la app bajaba de a 1 MB), desde
        // ahí entrega esa misma parte para todo; si fue el trozo entero, las partes salen bien. La caché sí separa por
        // «Accept-Encoding». Así que con estos servidores: siempre el trozo ENTERO (sin rango, una conexión, así su caché
        // queda con el trozo completo) y, si su caché ya quedó con una parte, se pide con otro «Accept-Encoding» (otra
        // entrada de su caché). Se aprende por servidor la primera vez que llega otra parte que la pedida; los de Vidara
        // (Referer de vidara) ya parten así
        class RangeIgnored(msg: String) : IOException(msg)
        private val wholeOnly: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private fun domainOf(s: DataSpec) = s.uri.host.orEmpty().split('.').takeLast(2).joinToString(".")
        internal fun isWholeOnly(s: DataSpec, headers: Map<String, String>) =
            domainOf(s) in wholeOnly || headers.entries.any { (k, v) -> k.equals("Referer", true) && v.contains("vidara", true) }
        private fun markWholeOnly(s: DataSpec, e: Exception) {
            if (wholeOnly.add(domainOf(s))) android.util.Log.w("ParallelHttp", "${s.uri.host}: no respeta las partes (${e.message}); trozos enteros")
        }
        internal fun forgetWholeOnly() = wholeOnly.clear() // pruebas

        private fun sliceOf(b: ByteArray, from: Long, to: Long): ByteArray {
            val a = from.coerceIn(0, b.size.toLong()).toInt()
            val z = (to + 1).coerceIn(a.toLong(), b.size.toLong()).toInt()
            return if (a == 0 && z == b.size) b else b.copyOfRange(a, z)
        }

        // ---------- Servidores que castigan muchas conexiones a la vez (07-12, el usuario: «El lobo de Wall Street de
        // GnulaHD se pega y se demora en avanzar y retroceder») ----------
        // Medido desde la sesión con Vidara (m1-s1001604.97bf1.com, 1080p de 3 Mb/s): de a UN trozo baja a 4–11 Mb/s;
        // 2 a la vez ~8 Mb/s en total; 3 a la vez ~6 Mb/s con trozos de 11 s; 8 a la vez ~1 Mb/s con trozos de 25 y 74 s.
        // La app medía cada conexión lenta y abría MÁS (adelanto hasta 8 + los 2 del reproductor + pedidos de respaldo):
        // círculo vicioso, y al adelantar el trozo pedido quedaba en la fila detrás de todos. Con estos servidores: como
        // mucho 2 conexiones a la vez en toda la app (en orden de llegada) y sin pedidos de respaldo (serían otra conexión)
        // 26-12: el «castigo» era la conexión HTTP/2 compartida (todos los trozos por una sola): con conexiones separadas no existe.
        // 31-12: medido otra vez desde la sesión con «La isla olvidada» (s10-s501740.97bf1.com): 1 conexión 12 Mb/s, 6 → 26, 12 → 87,
        // sin un rechazo. Ya no hay tope propio de 6: cada trozo va por WholeStream (se lee a medida que llega y con respaldo si se
        // cuelga) y, si el servidor se queja, HostGate le baja las conexiones solo
        internal const val SHY_NEXT = 3 // trozos que el reproductor pide a la vez que el actual
        internal fun isCrowdShy(headers: Map<String, String>) =
            headers.entries.any { (k, v) -> k.equals("Referer", true) && v.contains("vidara", true) }

        // ---------- Modo ancho: servidores lejanos que entregan poco POR CONEXIÓN (26-12) ----------
        // El usuario: «siguen fuentes pegándose, yo quiero que ninguna se pegue» (videoapi.la, Gravity Falls: 27 s parado con
        // la casa a 20 Mb/s). El servidor de Vimeos está a ~280 ms de Chile y cada conexión da 1–2 Mb/s: con 3 conexiones, y la
        // 1.ª parte pedida sola antes que las demás, un trozo de 10 s tardaba 8,7–12 s. Medido con ese servidor: 10 conexiones
        // lentas a la vez (150 KB/s cada una, como desde Chile) entregan todas lo suyo, sin rechazos. Ahora, en un servidor así:
        //  - cada trozo se pide en partes de 384 KB TODAS A LA VEZ (el tamaño se calcula por el trozo anterior de la misma
        //    lista; lo que sobra se corta y una parte más allá del final responde 416, que no cuesta nada);
        //  - 10 conexiones compartidas por todo lo del video: primero lo que el reproductor necesita ya y después lo que viene,
        //    en orden (WideTask), así ninguna queda quieta y nada le quita el lugar a lo urgente.
        // Vimeos va así desde el principio; cualquier otro servidor, apenas se mide que cada conexión rinde < 4 Mb/s. Si uno se
        // queja (403/429/503) vuelve al modo normal por 3 min. Nunca Nuve+ (no usa esta clase: REGLA 4)
        // 27-12 (el usuario: «Toy Story se pegó», 1.9.511): medido con ese mismo video, su servidor tarda 2–6 s en EMPEZAR a
        // mandar CADA pedido (también por una conexión ya abierta) y con más conexiones rinde más: 10 → 4,1 Mb/s, 20 → 7,9,
        // sin rechazos. Lo que mata ahí es esperar dos veces: al partir se pedía 1 MB, se esperaba, se veía que faltaba más y
        // se esperaba de nuevo (11,4 s un trozo de 10), y el 2.º trozo recién se pedía tras la 1.ª espera. Ahora: 16
        // conexiones, todo el trozo de una vez (algo de más: pedir más allá del final no cuesta nada) y, si la 1.ª parte no
        // llegó en 0,8 s, los trozos siguientes parten sin esperarla (open)
        private const val WIDE_CONNS = 16
        // 31-12: 150 ms (antes 800): con trozos de 10–12 s el segundo no alcanzaba a llegar. Si se sabe que a esa casa le llega poco de
        // ese servidor, 800 como antes (que el primero no comparta el internet)
        internal const val EARLY_NEXT_MS = 150L
        private const val EARLY_NEXT_SLOW_MS = 800L
        private fun earlyMs(url: String) = if ((HostSpeed.known(url) ?: Long.MAX_VALUE) < 6_000_000) EARLY_NEXT_SLOW_MS else EARLY_NEXT_MS
        // Las partes de los trozos compartidos (SegShare): de todos, no de quien los pidió primero (que puede irse antes)
        private val sharedPool: ExecutorService by lazy { java.util.concurrent.ThreadPoolExecutor(12, 12, 30, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.LinkedBlockingQueue(), Bg.factory("compartido")).apply { allowCoreThreadTimeOut(true) } }
        /** El trozo entero (desde el comienzo), bajado una vez para todos. */
        internal fun shared(url: String, ua: String, headers: Map<String, String>, prio: Int): SegShare =
            SegShare.join(url) { plan(DataSpec(Uri.parse(url)), ua, headers, sharedPool, prio) }
        private const val WIDE_FIRST_GUESS = FIRST_CHUNK + 5 * (384L shl 10) // primer trozo, tamaño desconocido: ~2,2 MB
        private const val SLOW_START_MS = 1_500.0 // un servidor que tarda esto en empezar a mandar va en modo ancho
        private const val WIDE_PART = 384L shl 10
        private const val WIDE_BELOW = 500.0 // bytes por ms de UNA conexión (4 Mb/s)
        private const val COOL_MS = 3 * 60_000L
        private val wideHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val coolHosts = ConcurrentHashMap<String, Long>() // dominio → hasta cuándo va con pocas conexiones
        private val connRates = ConcurrentHashMap<String, DoubleArray>() // dominio → [bytes/ms de una conexión, cuántas medidas]
        private val sizes = ConcurrentHashMap<String, Long>() // lista de trozos → tamaño del último
        private fun nowMs() = System.nanoTime() / 1_000_000
        private fun domain(host: String?) = host.orEmpty().split('.').takeLast(2).joinToString(".")
        internal fun isVimeosHost(host: String?) = host != null && (host.endsWith("vimeos.net") || host.contains(".vimeos."))
        /** ¿Este servidor pidió calma hace poco (403/429/503)? */
        internal fun isCool(host: String?) = coolHosts[domain(host)]?.let { nowMs() < it } == true
        internal fun isWide(host: String?, headers: Map<String, String>): Boolean =
            !isCrowdShy(headers) && domain(host) !in wholeOnly && !isCool(host) && HostGate.limit(host) >= 8 && (isVimeosHost(host) || domain(host) == "archive.org" || domain(host) in wideHosts)
        /** Servidor del que todavía no se sabe cuánto rinde: el trozo que se necesita ya se pide en 3 pedazos a la vez (31-12). */
        private fun isNew(s: DataSpec): Boolean = s.uri.host.let { h -> (connRates[domain(h)]?.get(1) ?: 0.0) < 3 && domain(h) !in wholeOnly && !isCool(h) && HostGate.limit(h) >= 8 }
        /** De dónde vino el último trozo del video (la lista puede estar en otro servidor: NetMirror). */
        @Volatile internal var lastHost: String? = null; private set
        /** 27-12: este servidor manda a gotas: desde el próximo trozo, muchas conexiones a la vez (no se cambia de fuente). */
        internal fun forceWide(host: String?) { if (host != null && wideHosts.add(domain(host))) Net.split(host) }
        internal fun forgetWide() { wideHosts.clear(); coolHosts.clear(); connRates.clear(); sizes.clear(); waits.clear(); wideParts.clear() } // pruebas
        internal fun cool(host: String?) { coolHosts[domain(host)] = nowMs() + COOL_MS }
        /** Lo que tarda ese servidor en empezar a mandar (ms; 0 = no se sabe). */
        internal fun waitOf(host: String?): Long = waits[domain(host)]?.takeIf { it[1] >= 2 }?.get(0)?.toLong() ?: 0L
        private val waits = ConcurrentHashMap<String, DoubleArray>() // dominio → [ms hasta que empieza a mandar, medidas]
        private fun noteWait(host: String?, ms: Long) {
            if (host == null) return
            val e = waits.compute(domain(host)) { _, o -> if (o == null) doubleArrayOf(ms.toDouble(), 1.0) else doubleArrayOf(o[0] * 0.7 + ms * 0.3, o[1] + 1) }!!
            if ((e[1] >= 3 && e[0] > SLOW_START_MS || ms > 2_500) && wideHosts.add(domain(host))) Net.split(host)
        }
        private fun noteConn(host: String?, bytes: Int, ms: Long) {
            if (bytes < 200 * 1024 || ms <= 0 || host == null) return
            val r = bytes.toDouble() / ms
            val e = connRates.compute(domain(host)) { _, o -> if (o == null) doubleArrayOf(r, 1.0) else doubleArrayOf(o[0] * 0.7 + r * 0.3, o[1] + 1) }!!
            // 31-12: si ya el primer pedazo llegó lentísimo (< 2 Mb/s), no se esperan 3 medidas: el video se pegaba mientras tanto
            if ((e[1] >= 3 && e[0] < WIDE_BELOW || e[1] < 3 && r < WIDE_BELOW / 2) && wideHosts.add(domain(host))) Net.split(host)
        }

        private val wideSeq = java.util.concurrent.atomic.AtomicLong()
        private class WideTask<T>(val prio: Int, job: Callable<T>) : FutureTask<T>(job), Comparable<WideTask<*>> {
            private val seq = wideSeq.getAndIncrement()
            override fun compareTo(other: WideTask<*>): Int = if (prio != other.prio) prio.compareTo(other.prio) else seq.compareTo(other.seq)
        }
        private val widePool: java.util.concurrent.ThreadPoolExecutor by lazy {
            java.util.concurrent.ThreadPoolExecutor(WIDE_CONNS, WIDE_CONNS, 30, java.util.concurrent.TimeUnit.SECONDS,
                java.util.concurrent.PriorityBlockingQueue<Runnable>(), Bg.factory("ancho", android.os.Process.THREAD_PRIORITY_BACKGROUND)).apply { allowCoreThreadTimeOut(true) }
        }
        internal fun <T> wideRun(prio: Int, job: () -> T): Future<T> = WideTask(prio, Callable { job() }).also { widePool.execute(it) }

        // Los trozos de una misma lista comparten dirección salvo el número: «…/seg-12-v1-a1.ts» → «…/seg-#-v1-a1.ts»
        private val FIRST_NUM = Regex("\\d+")
        private fun family(s: DataSpec): String {
            val path = s.uri.path.orEmpty()
            return s.uri.host.orEmpty() + path.substringBeforeLast('/') + "/" + FIRST_NUM.replaceFirst(path.substringAfterLast('/'), "#")
        }

        // 29-12: un rechazo por demasiadas conexiones ya lo resuelve HostGate (baja el tope y pide la parte otra vez)
        private fun wideFetch(s: DataSpec, ua: String, headers: Map<String, String>, from: Long, to: Long, prio: Int): Pair<Part, Long> =
            hedged(s, ua, headers, from, to, true, prio)

        // Un pedazo del resto del trozo. Si el servidor entrega otro que el pedido (su caché ignora el rango): del trozo entero
        private fun wideTail(s: DataSpec, ua: String, headers: Map<String, String>, from: Long, to: Long, prio: Int): ByteArray = try {
            wideFetch(s, ua, headers, from, to, prio).first.bytes
        } catch (e: RangeIgnored) { markWholeOnly(s, e); sliceOf(wholeShared(s, ua, headers, prio), from, to) }

        private fun planWide(s: DataSpec, ua: String, headers: Map<String, String>, prio: Int, few: Boolean = false): Pair<List<Future<ByteArray>>, Long> {
            val start = s.position
            val unset = s.length == C.LENGTH_UNSET.toLong()
            val fam = family(s)
            val limit = if (unset) Long.MAX_VALUE else start + s.length - 1
            // Hasta dónde se pide sin saber todavía el tamaño: lo que pesó el anterior y un poco más (o ~2 MB si es el primero)
            val guess = minOf(limit, if (!unset) limit else (sizes[fam]?.let { it * 115 / 100 } ?: (start + WIDE_FIRST_GUESS)) - 1)
            val firstEnd = minOf(limit, start + FIRST_CHUNK - 1)
            val ahead = if (few) minOf(guess, firstEnd + 2 * WIDE_PART) else guess
            val head = if (prio > 0) wideRun(prio) { wideFetch(s, ua, headers, start, firstEnd, prio) } else null
            val tail = ArrayList<Pair<Long, Future<ByteArray>>>()
            var from = firstEnd + 1
            fun ask(end: Long) {
                while (from <= end) {
                    val a = from; val b = minOf(limit, a + WIDE_PART - 1)
                    tail += a to wideRun(prio) { wideTail(s, ua, headers, a, b, prio) }
                    from = b + 1
                }
            }
            try {
                ask(ahead)
                val (first, total) = if (head != null) try { head.get() } catch (e: ExecutionException) { throw e.cause ?: e } else wideFetch(s, ua, headers, start, firstEnd, prio)
                val end = when {
                    first.bytes.isEmpty() -> start - 1
                    first.whole -> start + first.bytes.size - 1
                    total > 0 -> minOf(limit, total - 1)
                    !unset -> limit
                    else -> start + first.bytes.size - 1
                }
                if (unset && start == 0L && end > 0) { if (sizes.size > 200) sizes.clear(); sizes[fam] = end + 1 }
                if (!first.whole) ask(end)
                val list = mutableListOf<Future<ByteArray>>(FutureTask(Callable { first.bytes }).also { it.run() })
                tail.forEach { (a, f) -> if (!first.whole && a <= end) list += f else f.cancel(true) }
                return list to (end - start + 1)
            } catch (e: Throwable) {
                head?.cancel(true); tail.forEach { it.second.cancel(true) }
                throw if (e is InterruptedException) { Thread.currentThread().interrupt(); InterruptedIOException() } else e
            }
        }

        private fun wholeShared(s: DataSpec, ua: String, headers: Map<String, String>, prio: Int = 0): ByteArray {
            val w = WholeStream.join(s, ua, headers, prio)
            return try { w.all() } finally { w.release() }
        }

        // Un trozo entero sin rango. «identity» es lo que manda el reproductor (misma entrada de su caché); si ahí quedó
        // una parte, otra entrada de su caché con un «Accept-Encoding» propio (llega del servidor de origen, entero)
        // [stream]: lee la respuesta a medida que llega (si viene entera y dice su tamaño); entonces devuelve null. Si no, los bytes
        internal fun fetchWhole(s: DataSpec, ua: String, headers: Map<String, String>, onConn: (HttpURLConnection) -> Unit, stream: (java.io.InputStream, Int) -> Unit): ByteArray? {
            var partial: Pair<ByteArray, Long>? = null
            for (enc in listOf("identity", "identity, x-tv${(1000..999_999).random()}")) {
                val conn = try {
                    Net.openVideo(URL(s.uri.toString()), headers).also(onConn).apply {
                        connectTimeout = CONNECT_MS
                        readTimeout = READ_MS
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", ua)
                        headers.forEach { (k, v) -> setRequestProperty(k, v) }
                        s.httpRequestHeaders.forEach { (k, v) -> if (!k.equals("Range", true)) setRequestProperty(k, v) }
                        Videoapi.credentialFor(s.uri.toString())?.let { setRequestProperty(Videoapi.GUARD_HEADER, it) } // Vimeos (06-12)
                        setRequestProperty("Accept-Encoding", enc)
                    }
                } catch (e: IOException) {
                    throw HttpDataSource.HttpDataSourceException.createForIOException(e, s, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
                }
                try {
                    val code = conn.responseCode
                    if (code != 200 && code != 206) {
                        val body = runCatching { conn.errorStream?.use { it.readBytes() } }.getOrNull() ?: ByteArray(0)
                        throw HttpDataSource.InvalidResponseCodeException(code, conn.responseMessage, null, conn.headerFields, s, body)
                    }
                    val gz = conn.getHeaderField("Content-Encoding")?.contains("gzip", true) == true
                    val size = conn.contentLengthLong
                    if (!gz && size in 1..(64L shl 20) && isWhole(code, conn.getHeaderField("Content-Range"))) { conn.inputStream.use { stream(it, size.toInt()) }; return null }
                    val bytes = (if (gz) java.util.zip.GZIPInputStream(conn.inputStream) else conn.inputStream).use { readCounted(it, if (gz) -1 else conn.contentLengthLong) }
                    if (isWhole(code, conn.getHeaderField("Content-Range"))) return bytes
                    val cr = RANGE.find(conn.getHeaderField("Content-Range").orEmpty())?.groupValues
                    val total = cr?.get(3)?.toLongOrNull()
                    if (cr == null || (cr[1] == "0" && total != null && bytes.size.toLong() == total)) return bytes
                    // Su caché tiene solo una parte en esta entrada: se prueba la otra (y se guarda el comienzo por si no hay más)
                    if (cr[1] == "0" && bytes.isNotEmpty() && (partial == null || bytes.size > partial!!.first.size)) partial = bytes to (total ?: -1L)
                } catch (e: HttpDataSource.HttpDataSourceException) {
                    throw e
                } catch (e: IOException) {
                    throw HttpDataSource.HttpDataSourceException.createForIOException(e, s, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
                } finally {
                    conn.disconnect()
                }
            }
            // 1.9.254 (reporte: «Hamlet» quedó 116 s parado en Vidara con esto): su caché guardó solo el comienzo del trozo
            // y ese servidor no separa por Accept-Encoding, así que el resto no se puede conseguir. Se sigue con lo que hay
            // (un salto corto en la imagen) en vez de quedarse pegado reintentando para siempre
            partial?.let { (b, total) -> android.util.Log.w("ParallelHttp", "${s.uri.host}: trozo incompleto (${b.size} de $total bytes), se sigue igual"); return b }
            throw RangeIgnored("el servidor solo entrega una parte del trozo")
        }

        // ---------- Pedido de respaldo (1.9.201, pedido del usuario 18-11: «videoapi.la se pega demasiado») ----------
        // Medido desde la sesión (18-11, 30 trozos seguidos de un servidor de videoapi.la): la mayoría baja en ~1,7 s,
        // pero 1 de cada 5 se queda goteando 9–25 s (la conexión no se corta: el tiempo de espera de lectura nunca
        // salta) y el video se traba. Pidiendo OTRA VEZ la misma parte cuando se atrasa y quedándose con la que llegue
        // primero: peor caso 25 s → 9 s, promedio 4,5 s → 2,1 s. Se espera lo normal de ESTE equipo (3 veces lo que
        // suele tardar una parte, mínimo 3 s): con internet lento de por sí no se duplica nada. Como mucho 3 pedidos
        // por parte; los que pierden se cortan. Vale para todos los HLS por partes (nunca Nuve+: no usa esta clase)
        private const val HEDGE_MIN_MS = 3_000L
        private const val HEDGE_MAX = 3
        @Volatile private var typicalMs = 1_500.0 // lo que suele tardar una parte en este equipo (promedio móvil)
        private val hedgePool: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "parte").apply { isDaemon = true } }

        // 25-12 (reportes: VerCineCalidad se pegaba 7 s con trozos de 100 KB que tardan 1,5 s): «lo normal» está medido para
        // 1 MB, así que una parte chica colgada se esperaba como si fuera grande (4,5 s o más). Ahora la espera va según el
        // tamaño y, con poco video por delante (`urgent`, lo dice PlayerActivity), el mínimo baja a 1,5 s
        @Volatile var urgent = false
        @Volatile var behind = false // el video espera (al partir o trabado) o tiene menos de 8 s por delante
        private const val HEDGE_URGENT_MS = 1_500L
        // 01-01-2027: equipo débil con el video ya a la vista: lo que baja va con menos prioridad que lo que decodifica y dibuja
        // (18 hilos bajando con casi la misma que el decodificador le ganaban por cantidad: la película partía a tirones)
        @Volatile var polite = false
        internal fun nice(prio: Int) = if (prio > 0) 9 else if (!polite) 2 else if (behind) 5 else 9
        internal fun loaderNice() { if (polite) runCatching { android.os.Process.setThreadPriority(if (behind) 2 else 7) } }
        internal fun hedgeAfterMs(scale: Double = 1.0) = maxOf(if (urgent) HEDGE_URGENT_MS else HEDGE_MIN_MS, (typicalMs * 3 * (if (urgent) scale else 1.0)).toLong())

        // 27-12: en modo ancho lo normal se mide aparte y por servidor (lo que de verdad tarda una parte de 256–384 KB, con su
        // espera incluida): se repite recién al doble de eso (mín. 2,5 s). Antes, 5,6 s fijos aunque lo normal fuera 1 s
        private val wideParts = ConcurrentHashMap<String, Double>()
        internal fun wideHedgeMs(host: String?): Long = maxOf(2_500L, ((wideParts[domain(host)] ?: 2_500.0) * 2).toLong())

        private fun hedged(s: DataSpec, ua: String, headers: Map<String, String>, from: Long, to: Long, wide: Boolean = false, prio: Int = 0): Pair<Part, Long> =
            hedgedJob(s, ((to - from + 1).toDouble() / CHUNK).coerceIn(0.25, 1.0), wide, prio = prio) { onConn -> fetch(s, ua, headers, from, to, onConn) }

        // scale: tamaño de la parte respecto de una normal (1 MB). 1.9.289: la 1.ª parte de cada trozo es más chica; lo que
        // tarda se cuenta como si fuera de 1 MB (así «lo normal» no baja y no se repiten pedidos de más)
        // 29-12: cada pedido ocupa un lugar de su servidor (HostGate). Si lo rechaza por demasiadas conexiones se espera un
        // momento y se pide otra vez, sin avisarle al reproductor; con el tope lleno, en vez de un pedido de respaldo se corta
        // el que se colgó y se pide de nuevo por otra conexión. [prio]: 0 = lo necesita ya, 1 = adelanto
        private val REFUSED = setOf<Int?>(403, 429, 503)
        private class Reply(val slot: HostGate.Slot, val r: Result<Pair<Part, Long>>)
        private fun hedgedJob(s: DataSpec, scale: Double = 1.0, wide: Boolean = false, alt: (((HttpURLConnection) -> Unit) -> Pair<Part, Long>)? = null, both: Boolean = false,
                              prio: Int = 0, altHost: String? = null, job: ((HttpURLConnection) -> Unit) -> Pair<Part, Long>): Pair<Part, Long> {
            val results = java.util.concurrent.LinkedBlockingQueue<Reply>()
            val conns = java.util.concurrent.ConcurrentLinkedQueue<HttpURLConnection>()
            var launched = 0
            var failed = 0
            var denials = 0
            var alone = true // bajó sin ayuda ni esperas: cuenta para «lo normal»
            val over = java.util.concurrent.atomic.AtomicBoolean() // ya no hace falta: lo que recién iba a conectar se corta
            fun nextHost() = if (alt != null && launched % 2 == 1) altHost else s.uri.host // el pedido de respaldo va al servidor gemelo, si hay
            fun launch(slot: HostGate.Slot) {
                launched++
                val run = if (alt != null && launched % 2 == 0) alt else job
                hedgePool.execute {
                    // 30-12: iban con la misma prioridad que la pantalla (hasta 16 a la vez en 4 núcleos). 9 y no 10: desde 10 Android
                    // los manda al grupo de los hilos de fondo
                    runCatching { android.os.Process.setThreadPriority(nice(prio)) }
                    val r = runCatching { run { c -> if (over.get()) throw InterruptedIOException(); conns.add(c); slot.onCut { c.disconnect() } } }
                    if (r.isSuccess) HostGate.ok(slot)
                    if ((r.exceptionOrNull() as? HttpDataSource.InvalidResponseCodeException)?.responseCode.let { it in REFUSED && !HostGate.firm(slot.host, it ?: 0) }) HostGate.refused(slot)
                    HostGate.release(slot)
                    results.offer(Reply(slot, r))
                }
            }
            launch(HostGate.acquire(nextHost(), prio))
            var t0 = android.os.SystemClock.elapsedRealtime()
            if (both && alt != null) launch(HostGate.acquire(nextHost(), prio))
            try {
                while (true) {
                    val wait = if (launched < HEDGE_MAX) (if (wide) wideHedgeMs(s.uri.host) else hedgeAfterMs(scale)) else READ_MS * 2L
                    val got = try { results.poll(wait, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt(); throw InterruptedIOException()
                    }
                    if (got == null) {
                        if (launched < HEDGE_MAX) {
                            alone = false
                            val slot = HostGate.tryAcquire(nextHost(), prio)
                            if (slot != null) launch(slot)
                            else if (launched - failed > 0) conns.poll()?.let { c -> hedgePool.execute { runCatching { c.disconnect() } } } // falla y se pide de nuevo
                            else launch(HostGate.acquire(nextHost(), prio))
                            continue
                        }
                        throw HttpDataSource.HttpDataSourceException.createForIOException(java.net.SocketTimeoutException("parte sin terminar"), s, HttpDataSource.HttpDataSourceException.TYPE_READ)
                    }
                    got.r.getOrNull()?.let { ok ->
                        if (launched == 1 && alone && ok.first.bytes.isNotEmpty()) { // solo lo que bajó sin ayuda cuenta para «lo normal»
                            val dt = (android.os.SystemClock.elapsedRealtime() - t0).toDouble()
                            if (!wide) typicalMs = typicalMs * 0.8 + dt / scale * 0.2
                            else if (ok.first.bytes.size > 200 * 1024) wideParts.compute(domain(s.uri.host)) { _, o -> if (o == null) dt else o * 0.8 + dt * 0.2 }
                        }
                        return ok
                    }
                    val e = got.r.exceptionOrNull()!!
                    // Le cedió su lugar a lo que el reproductor necesita ya: vuelve a la fila
                    if (got.slot.preempted) { launched--; launch(HostGate.acquire(nextHost(), prio)); t0 = android.os.SystemClock.elapsedRealtime(); continue }
                    if (e is HttpDataSource.InvalidResponseCodeException) {
                        val rest = if (e.responseCode in REFUSED && !HostGate.firm(s.uri.host, e.responseCode)) HostGate.denied(got.slot, denials) else -1L
                        if (rest < 0) throw e // 403/404 de verdad: repetirlo no sirve
                        denials++; alone = false; launched--
                        if (launched - failed > 0) continue // otro pedido de esta misma parte sigue en camino
                        try { Thread.sleep(rest * (if (prio > 0) 2 else 1)) } catch (x: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
                        launch(HostGate.acquire(nextHost(), prio))
                        continue
                    }
                    if (e is RangeIgnored) throw e // el servidor no respeta las partes: repetirlo no sirve
                    failed++
                    if (failed >= launched) {
                        if (launched < HEDGE_MAX) launch(HostGate.acquire(nextHost(), prio)) // se cortó: se reintenta al tiro
                        else throw e as? IOException ?: IOException(e)
                    }
                }
            } finally {
                over.set(true)
                // Los que siguen bajando se cortan, de fondo: disconnect() puede esperar a que su lectura termine
                if (conns.isNotEmpty()) hedgePool.execute { conns.forEach { runCatching { it.disconnect() } } }
            }
        }

        // Una parte [from, to]. Devuelve los bytes y el tamaño total del archivo (o -1 si no se sabe)
        // rangeOnly (15-12, archivos por partes): si el servidor responde el archivo ENTERO (200) no se lee: se corta y se
        // avisa (RangeIgnored), así un MP4 de 2 GB nunca entra a la memoria
        private fun fetch(s: DataSpec, ua: String, headers: Map<String, String>, from: Long, to: Long, onConn: (HttpURLConnection) -> Unit = {}, rangeOnly: Boolean = false): Pair<Part, Long> {
            val conn = try {
                Net.openVideo(URL(s.uri.toString()), headers).also(onConn).apply {
                    connectTimeout = CONNECT_MS
                    readTimeout = READ_MS
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", ua)
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    s.httpRequestHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                    Videoapi.credentialFor(s.uri.toString())?.let { setRequestProperty(Videoapi.GUARD_HEADER, it) } // Vimeos (06-12)
                    setRequestProperty("Range", "bytes=$from-$to")
                    setRequestProperty("Accept-Encoding", "identity") // los bytes tal cual (el rango es del archivo sin comprimir)
                }
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(e, s, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
            }
            try {
                val asked = nowMs()
                val code = conn.responseCode
                noteWait(s.uri.host, nowMs() - asked)
                // 1.9.248 (reportes de trabadas: «Response code: 416» en videoapi.la): se pidió desde el final del trozo (lo
                // anterior ya estaba en el disco). No es un error: no queda nada que bajar. Antes fallaba y el adelanto al
                // disco volvía a bajar el trozo entero cada 3 s, comiéndole el internet al reproductor
                if (code == 416) {
                    val total = RANGE416.find(conn.getHeaderField("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull() ?: from
                    return Part(ByteArray(0), false) to total
                }
                if (code != 200 && code != 206) {
                    val body = runCatching { conn.errorStream?.use { it.readBytes() } }.getOrNull() ?: ByteArray(0)
                    throw HttpDataSource.InvalidResponseCodeException(code, conn.responseMessage, null, conn.headerFields, s, body)
                }
                // 25-12 (el usuario: «las de RetroTVE se adelantan solas»): ok.ru entrega BIEN la parte pedida pero responde
                // 200 en vez de 206 (con su Content-Range). Se tomaba la 1.ª parte (256 KB) por el trozo ENTERO y el resto
                // del trozo se perdía: el video saltaba varios segundos en cada trozo. Manda el Content-Range, no el código
                val whole = isWhole(code, conn.getHeaderField("Content-Range"))
                if (whole && rangeOnly) throw RangeIgnored("el servidor no entrega por partes")
                val t0 = nowMs()
                val bytes = conn.inputStream.use { readCounted(it, conn.contentLengthLong) }
                noteConn(s.uri.host, bytes.size, nowMs() - t0)
                if (whole) {
                    // Sin pedidos por partes: vino el archivo entero
                    val skip = from.coerceAtMost(bytes.size.toLong()).toInt()
                    return Part(bytes.copyOfRange(skip, bytes.size), true) to bytes.size.toLong()
                }
                val cr = RANGE.find(conn.getHeaderField("Content-Range").orEmpty())?.groupValues
                val total = cr?.get(3)?.toLongOrNull() ?: -1L
                // 1.9.252: comprobar que llegó la parte PEDIDA. El servidor de Vidara (GnulaHD) guarda en su caché la
                // primera respuesta de cada trozo sin mirar el rango y después la entrega para cualquier parte: pedida la
                // 2.ª parte llegaba otra vez la 1.ª («bytes 0-1048575/1782240») y se pegaba dos veces → trozos de 2048 KB
                // con medio trozo repetido: imágenes repetidas y trabadas
                val got = cr?.get(1)?.toLongOrNull()
                if (got != null && got != from) throw RangeIgnored("pedí desde $from y llegó desde $got")
                val want = to - from + 1
                // 15-12: una parte que llegó corta sin error (la conexión se cerró antes) no se pega: se pide otra vez
                // (si no, en un archivo todo lo que sigue quedaría corrido)
                if (bytes.size < want && total > 0 && from + bytes.size < total) throw IOException("parte incompleta (${bytes.size} de $want)")
                return Part(if (bytes.size > want) bytes.copyOf(want.toInt()) else bytes, false, conn.url?.toString()) to total
            } catch (e: HttpDataSource.HttpDataSourceException) {
                throw e
            } catch (e: RangeIgnored) {
                throw e
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(e, s, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
            } finally {
                conn.disconnect()
            }
        }

        // Las partes de [start, start+length) (length C.LENGTH_UNSET: hasta el final): la 1.ª ya bajada (dice el
        // tamaño) y las demás en camino por el pool. Devuelve las partes y cuántos bytes son en total
        private fun plan(s: DataSpec, ua: String, headers: Map<String, String>, pool: ExecutorService, prio: Int = 0): Pair<List<Future<ByteArray>>, Long> {
            lastHost = s.uri.host
            val start = s.position
            val wanted = s.length
            val unset = wanted == C.LENGTH_UNSET.toLong()
            val wide = isWide(s.uri.host, headers)
            if (!isWholeOnly(s, headers) && (wide || prio == 0 && unset && isNew(s))) try {
                return planWide(s, ua, headers, prio, few = !wide)
            } catch (e: RangeIgnored) {
                markWholeOnly(s, e)
            }
            if (!isWholeOnly(s, headers)) {
                // 1.9.289 (pedido del usuario: «que la pantalla de carga no espere al primer trozo completo para mostrar
                // imagen»): la 1.ª parte de cada trozo es de 256 KB (antes 1 MB). El reproductor no recibe NADA hasta que
                // esa parte llega entera; con 256 KB la primera imagen (que va al comienzo del trozo) le llega en una
                // fracción del tiempo (con un servidor de 1,5 Mb/s por conexión: ~1,4 s en vez de ~5,5 s) y las demás
                // partes salen antes en paralelo. La 2.ª completa hasta 1 MB y desde ahí, partes de 1 MB como siempre
                val firstEnd = if (!unset) minOf(start + wanted - 1, start + FIRST_CHUNK - 1) else start + FIRST_CHUNK - 1
                try {
                    return planParts(s, ua, headers, pool, start, wanted, hedged(s, ua, headers, start, firstEnd, prio = prio), prio)
                } catch (e: RangeIgnored) {
                    markWholeOnly(s, e)
                }
            }
            val whole = wholeShared(s, ua, headers, prio)
            val bytes = sliceOf(whole, start, if (unset) whole.size - 1L else start + wanted - 1)
            return listOf<Future<ByteArray>>(FutureTask(Callable { bytes }).also { it.run() }) to bytes.size.toLong()
        }

        private fun planParts(s: DataSpec, ua: String, headers: Map<String, String>, pool: ExecutorService, start: Long, wanted: Long,
                              firstPart: Pair<Part, Long>, prio: Int): Pair<List<Future<ByteArray>>, Long> {
            val (first, total) = firstPart
            val end = when {
                first.bytes.isEmpty() -> start - 1 // 416: ya no queda nada desde ahí
                first.whole -> start + first.bytes.size - 1
                wanted != C.LENGTH_UNSET.toLong() -> start + wanted - 1
                total > 0 -> total - 1
                else -> start + first.bytes.size - 1
            }
            val list = mutableListOf<Future<ByteArray>>(FutureTask(Callable { first.bytes }).also { it.run() })
            var from = start + first.bytes.size
            // El primer pedazo mostró que el servidor da poco por conexión: el resto de este trozo ya va en partes chicas a la vez
            val wide = isWide(s.uri.host, headers)
            while (from <= end) {
                val a = from
                val b = minOf(end, if (wide) from + WIDE_PART - 1 else if (from - start < CHUNK) start + CHUNK - 1 else from + CHUNK - 1) // 1.9.289: alinea a 1 MB tras la 1.ª
                list += if (wide) wideRun(prio) { wideTail(s, ua, headers, a, b, prio) } else pool.submit(Callable { fetchRetry(s, ua, headers, a, b, prio) })
                from = b + 1
            }
            return list to (end - start + 1)
        }

        // ---------- Archivos por partes (15-12, ParallelFileDataSource) ----------
        /** [from, to] de un archivo, con pedido de respaldo; si el servidor no entrega por partes: RangeIgnored.
         *  Devuelve los bytes, el tamaño total (-1 si no se sabe) y la dirección final (tras saltos). */
        internal fun filePart(s: DataSpec, ua: String, headers: Map<String, String>, from: Long, to: Long): Triple<ByteArray, Long, String?> =
            hedgedJob(s, ((to - from + 1).toDouble() / CHUNK).coerceIn(0.25, 1.0)) { onConn -> fetch(s, ua, headers, from, to, onConn, rangeOnly = true) }
                .let { (p, total) -> Triple(p.bytes, total, p.finalUrl) }

        // 27-12: como filePart, en modo ancho y con el mismo archivo en un servidor gemelo (`twin`): el pedido de respaldo va al
        // gemelo; con `both` parten los dos a la vez y gana el primero. Cada servidor anota lo suyo en `rate` (bytes por ms de
        // una conexión). Si el gemelo falla o su archivo no mide lo mismo (`total`), se avisa con `twinBad` y sigue el otro
        internal fun twinPart(s: DataSpec, twin: DataSpec?, both: Boolean, total: Long, ua: String, headers: Map<String, String>, from: Long, to: Long,
                              rate: (DataSpec, Double) -> Unit, twinBad: () -> Unit): Triple<ByteArray, Long, String?> {
            fun one(x: DataSpec, onConn: (HttpURLConnection) -> Unit): Pair<Part, Long> {
                val t0 = nowMs()
                return fetch(x, ua, headers, from, to, onConn, rangeOnly = true).also { (p, _) -> if (p.bytes.size >= 128 * 1024) rate(x, p.bytes.size.toDouble() / maxOf(1, nowMs() - t0)) }
            }
            val alt: (((HttpURLConnection) -> Unit) -> Pair<Part, Long>)? = twin?.let { t -> { onConn ->
                try {
                    one(t, onConn).also { if (total > 0 && it.second > 0 && it.second != total) throw IOException("el gemelo tiene otro archivo") }
                } catch (e: HttpDataSource.InvalidResponseCodeException) { twinBad(); throw IOException("gemelo: ${e.responseCode}")
                } catch (e: RangeIgnored) { twinBad(); throw IOException("gemelo sin partes")
                } catch (e: IOException) { if (e.message?.startsWith("el gemelo") == true) twinBad(); throw e }
            } }
            return hedgedJob(s, 0.25, true, alt, both, altHost = twin?.uri?.host) { onConn -> one(s, onConn) }.let { (p, t) -> Triple(p.bytes, t, p.finalUrl) }
        }

        // Un trozo entero (para bajarlo por adelantado)
        fun downloadWhole(url: String, ua: String, headers: Map<String, String>, pool: ExecutorService): ByteArray {
            val spec = DataSpec(Uri.parse(url))
            if (isWholeOnly(spec, headers)) return wholeShared(spec, ua, headers, 1)
            val sh = shared(url, ua, headers, 1)
            val out = ByteArray(sh.size.toInt().coerceAtLeast(0)); var at = 0
            try {
                for (p in sh.parts) { val b = p.get(); val n = minOf(b.size, out.size - at); System.arraycopy(b, 0, out, at, n); at += n }
            } catch (e: ExecutionException) {
                throw e.cause as? IOException ?: IOException(e.cause)
            } catch (e: InterruptedException) {
                throw InterruptedIOException() // se canceló (salto a otro punto): no se sigue bajando
            } finally {
                sh.release()
            }
            return if (at == out.size) out else out.copyOf(at)
        }
    }

    private var spec: DataSpec? = null
    private var delegate: DataSource? = null
    private var playlist: ByteArrayOutputStream? = null // la lista que se está leyendo (para el prefetch)
    private var parts: MutableList<Future<ByteArray>?> = ArrayList()
    private var cur: ByteArray? = null
    private var curIdx = 0
    private var curPos = 0
    private var remaining = 0L
    private var started = false
    private var stream: WholeStream? = null // el trozo se lee a medida que llega (servidores que solo entregan trozos enteros)
    private var streamPos = 0L
    private var share: SegShare? = null // el trozo por partes, compartido con los demás que lo piden
    private var toSkip = 0L

    override fun open(dataSpec: DataSpec): Long {
        if (prio == 0) loaderNice()
        val path = dataSpec.uri.path.orEmpty()
        if (path.endsWith(".m3u8") || dataSpec.uri.scheme?.startsWith("http") != true) {
            delegate = upstream
            spec = dataSpec
            if (path.endsWith(".m3u8")) playlist = ByteArrayOutputStream()
            return upstream.open(dataSpec)
        }
        spec = dataSpec
        val url = dataSpec.uri.toString()
        val whole = dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()
        // ¿Ya se bajó por adelantado?
        val ready = if (whole) prefetcher.take(url) else null
        // Salto a otro punto: lo que se bajaba por adelantado ya no sirve; se cancela para dejarle la conexión
        if (whole && ready == null) prefetcher.cancelSameList(url)
        // 1.9.248: la velocidad que mide el reproductor (para elegir la calidad) solo cuenta lo que baja AHORA por internet.
        // Un trozo que ya estaba bajado por adelantado se leía en milisegundos y el reproductor creía tener cientos de
        // Mb/s: elegía 720p con ~5 Mb/s reales y se trababa. Y el reloj parte ANTES de bajar la 1.ª parte (antes la
        // dejaba fuera y la velocidad salía inflada)
        metered = ready == null
        if (isWholeOnly(dataSpec, headers) && ready?.isDone != true) {
            // 31-12: lo que ya viene en camino (los que siguen, el adelanto o la ficha) se lee a medida que llega, y los trozos que
            // siguen se piden YA, a la vez que este (antes, recién cuando este llegaba entero: el video partía y se pegaba)
            if (WholeStream.active(url)) metered = false
            if (metered) { transferInitializing(dataSpec); transferStarted(dataSpec); started = true }
            lastHost = dataSpec.uri.host
            val w = WholeStream.join(dataSpec, ua, headers, prio)
            if (prio == 0) w.forPlayer()
            stream = w; streamPos = dataSpec.position
            if (whole) prefetcher.after(url, SHY_NEXT) { u -> downloadWhole(u, ua, headers, prefetcher.pool) }
            try {
                val left = (w.size() - dataSpec.position).coerceAtLeast(0L)
                remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) left else minOf(left, dataSpec.length)
            } catch (e: Exception) {
                stream = null; w.release()
                if (started) { started = false; transferEnded() }
                throw e as? HttpDataSource.HttpDataSourceException ?: e as? InterruptedIOException
                    ?: HttpDataSource.HttpDataSourceException.createForIOException(e as? IOException ?: IOException(e), dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
            }
            return remaining
        }
        // 31-12: en los demás servidores igual: un trozo que ya viene en camino se lee por partes a medida que llega
        if (ready?.isDone != true && (whole || SegShare.active(url))) {
            if (SegShare.active(url)) metered = false
            if (metered) { transferInitializing(dataSpec); transferStarted(dataSpec); started = true }
            // Los que siguen, casi a la vez que este (no después de esperarlo)
            val early = if (HostGate.limit(dataSpec.uri.host) >= 8 && !isCool(dataSpec.uri.host)) prefetcher.soon(earlyMs(url), url) { u -> downloadWhole(u, ua, headers, prefetcher.pool) } else null
            try {
                val sh = try { shared(url, ua, headers, prio) } finally { early?.cancel(true) }
                share = sh
                parts = ArrayList(sh.parts); toSkip = dataSpec.position
                val left = (sh.size - dataSpec.position).coerceAtLeast(0L)
                remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) left else minOf(left, dataSpec.length)
            } catch (e: Exception) {
                share?.release(); share = null; parts = ArrayList()
                if (started) { started = false; transferEnded() }
                throw e as? HttpDataSource.HttpDataSourceException ?: e as? InterruptedIOException
                    ?: HttpDataSource.HttpDataSourceException.createForIOException(e as? IOException ?: IOException(e), dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
            }
            prefetcher.after(url) { u -> downloadWhole(u, ua, headers, prefetcher.pool) }
            return remaining
        }
        if (ready != null) {
            parts = arrayListOf(ready)
            remaining = Long.MAX_VALUE // se sabe al leerlo
        } else {
            transferInitializing(dataSpec)
            transferStarted(dataSpec)
            started = true
            try {
                val (list, size) = plan(dataSpec, ua, headers, pool, prio)
                parts = ArrayList(list)
                remaining = size
            } catch (e: Exception) {
                started = false; transferEnded(); throw e
            }
        }
        // 31-12: también si parte del trozo ya estaba en el disco (antes, ahí nadie pedía los que siguen)
        prefetcher.after(url) { u -> downloadWhole(u, ua, headers, prefetcher.pool) }
        return if (ready != null) C.LENGTH_UNSET.toLong() else remaining
    }
    private var metered = true

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        delegate?.let {
            val n = it.read(buffer, offset, length)
            if (n > 0) playlist?.write(buffer, offset, n)
            return n
        }
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        stream?.let { w ->
            val n = try { w.read(streamPos, buffer, offset, minOf(length.toLong(), remaining).toInt()) } catch (e: InterruptedIOException) { throw e } catch (e: IOException) {
                throw e as? HttpDataSource.HttpDataSourceException ?: HttpDataSource.HttpDataSourceException.createForIOException(e, spec!!, HttpDataSource.HttpDataSourceException.TYPE_READ)
            }
            if (n < 0) return C.RESULT_END_OF_INPUT
            streamPos += n; remaining -= n
            if (metered) bytesTransferred(n)
            return n
        }
        var c = cur
        while (c == null || curPos >= c.size) {
            if (curIdx >= parts.size) return C.RESULT_END_OF_INPUT
            c = try {
                parts[curIdx]!!.get()
            } catch (e: ExecutionException) {
                val cause = e.cause
                throw if (cause is HttpDataSource.HttpDataSourceException) cause
                else HttpDataSource.HttpDataSourceException.createForIOException(cause as? IOException ?: IOException(cause), spec!!, HttpDataSource.HttpDataSourceException.TYPE_READ)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
            cur = c
            curPos = 0
            if (toSkip > 0) minOf(toSkip, c.size.toLong()).let { curPos = it.toInt(); toSkip -= it } // lo que ya estaba en el disco
            parts[curIdx] = null // ya leída: no se queda en memoria hasta cerrar el trozo
            curIdx++
        }
        val n = minOf(length.toLong(), (c.size - curPos).toLong(), remaining).toInt()
        System.arraycopy(c, curPos, buffer, offset, n)
        curPos += n
        remaining -= n
        if (metered) bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = delegate?.uri ?: spec?.uri

    override fun close() {
        delegate?.let {
            delegate = null
            val pl = playlist
            playlist = null
            spec?.let { s -> pl?.let { b -> prefetcher.onPlaylist(s.uri.toString(), b.toString(Charsets.UTF_8.name())) } }
            spec = null
            it.close()
            return
        }
        stream?.release(); stream = null
        share.let { if (it != null) it.release() else parts.forEach { p -> p?.cancel(true) } }
        share = null; toSkip = 0
        parts = ArrayList()
        cur = null
        curIdx = 0
        curPos = 0
        if (started) {
            started = false
            transferEnded()
        }
        spec = null
    }
}

// Trozos bajados por adelantado: con las listas de trozos (.m3u8) leídas, al pedir un trozo se empiezan a bajar
// los PREFETCH siguientes (con sus propias conexiones). Se guardan como mucho MAX_READY (≈ 7 MB cada uno en
// videoapi.la). Un salto a otro punto cancela lo bajado por adelantado.
class HlsPrefetcher {
    companion object {
        // 1.9.174 (menos RAM): 2 por adelantado (antes 3) y como mucho 4 guardados (antes 8, ≈ 56 MB en videoapi.la)
        private const val PREFETCH = 2
        private const val MAX_READY = 4 // video y audio (en listas aparte) llevan cada uno los suyos
    }

    private val playlists = ConcurrentHashMap<String, List<String>>()
    private val ready = LinkedHashMap<String, Future<ByteArray>>()
    private val coordinator = Executors.newCachedThreadPool()
    val pool: ExecutorService = Executors.newFixedThreadPool(3) // conexiones propias: nunca atrasan el trozo actual

    // 1.9.195: el adelanto al disco (ReadAhead) se entera de las listas de trozos que usa el reproductor
    @Volatile var listener: ((String, String) -> Unit)? = null
    // 1.9.248: un trozo que ya está entero en el disco (lo bajó ReadAhead) no se vuelve a bajar (antes se bajaba 2 veces)
    @Volatile var skip: ((String) -> Boolean)? = null

    /** ¿Este trozo ya se está bajando (o está bajado) aquí? (ReadAhead no lo baja otra vez) */
    fun has(url: String): Boolean = synchronized(ready) { ready.containsKey(url) }

    fun onPlaylist(uri: String, text: String) {
        listener?.invoke(uri, text)
        if (!text.contains("#EXTINF") || text.contains("#EXT-X-BYTERANGE")) return // lista maestra (calidades): no tiene trozos
        val base = runCatching { URL(uri) }.getOrNull() ?: return
        playlists[uri] = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { runCatching { URL(base, it).toString() }.getOrNull() }.toList()
    }

    fun take(url: String): Future<ByteArray>? = synchronized(ready) { ready.remove(url) }?.takeUnless { it.isCancelled }

    /** Lo mismo que after, pasado un momento (se cancela si antes se supo el trozo actual). */
    fun soon(ms: Long, url: String, download: (String) -> ByteArray): Future<*>? = runCatching {
        coordinator.submit { try { Thread.sleep(ms); after(url, download = download) } catch (_: InterruptedException) {} }
    }.getOrNull()

    fun after(url: String, count: Int = PREFETCH, download: (String) -> ByteArray) {
        val list = playlists.values.firstOrNull { it.contains(url) } ?: return
        val i = list.indexOf(url)
        synchronized(ready) {
            for (next in list.drop(i + 1).take(count)) {
                if (ready.containsKey(next) || skip?.invoke(next) == true) continue
                ready[next] = coordinator.submit(Callable { download(next) })
            }
            // Lo más viejo (por ej. tras saltar a otro punto) se descarta
            while (ready.size > MAX_READY) {
                val oldest = ready.keys.first()
                ready.remove(oldest)?.cancel(true)
            }
        }
    }

    // Solo los de la misma lista: el audio en lista aparte (WWE) no cancela lo del video ni al revés
    fun cancelSameList(url: String) {
        val list = playlists.values.firstOrNull { it.contains(url) } ?: return
        synchronized(ready) {
            val stale = ready.keys.filter { it in list }
            stale.forEach { ready.remove(it)?.cancel(true) }
        }
    }

    fun shutdown() {
        coordinator.shutdownNow()
        pool.shutdownNow()
        synchronized(ready) { ready.values.forEach { it.cancel(true) }; ready.clear() }
    }
}


/**
 * Archivos directos (MP4/MKV/TS/AVI) por VARIAS conexiones a la vez (15-12, REGLA 8 de AGENTS.md, pedido del usuario:
 * «que anden lo más rápido posible, sin trabarse, y adelantar o atrasar al instante»).
 *
 * 29-12 (el usuario: «que no se vuelvan a pegar, con ninguna fuente»): TODOS los archivos van por partes compartidas
 * (FileParts). Antes, salvo en los servidores marcados como lentos, cada vez que el reproductor cerraba y abría el archivo
 * (índice del final, huecos del disco, video y sonido lejos uno del otro) se cortaba todo lo que venía en camino y se
 * partía de cero: One Piece en mp4upload hizo más de 130 pedidos, casi todos cortados, y tardó 27 s en partir. Ahora abrir
 * de nuevo no pierde nada.
 *
 * Vuelve a UNA conexión si el servidor no entrega por partes (responde el archivo entero) o no dice el tamaño (recordado
 * mientras la app esté abierta), y en los que aceptan como mucho 2 (HostGate). Nunca para Nuve+ (REGLA 4), Vidara, torrents
 * ni Telegram (no son http).
 */
@UnstableApi
class ParallelFileDataSource(
    private val ua: String,
    private val headers: Map<String, String>,
    @Suppress("UNUSED_PARAMETER") pool: ExecutorService,
    private val upstream: DataSource,
) : BaseDataSource(true) {
    companion object {
        private val serial: MutableSet<String> = ConcurrentHashMap.newKeySet()
        fun isSerial(host: String?) = host != null && host in serial
        /** ¿Este archivo se baja por partes compartidas (FileParts)? Entonces lo que baja la ficha le sirve al reproductor tal cual. */
        fun shares(url: String, headers: Map<String, String>): Boolean = Uri.parse(url).host.let { h ->
            url.startsWith("http") && !isSerial(h) && !ParallelHttpDataSource.isCrowdShy(headers) && HostGate.limit(h) > 2 }
        @androidx.annotation.VisibleForTesting internal fun forget() = serial.clear()
    }

    private var shared: FileParts? = null // las partes viven fuera de esta fuente
    private var sharedPos = 0L
    private var delegate: DataSource? = null
    private var spec: DataSpec? = null
    private var remaining = 0L
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        ParallelHttpDataSource.loaderNice()
        val host = dataSpec.uri.host
        val len = dataSpec.length
        if (!shares(dataSpec.uri.toString(), headers)) return openSerial(dataSpec)
        val fp = FileParts.of(dataSpec.uri.toString(), ua, headers)
        spec = dataSpec
        val total = try { fp.open(dataSpec) } catch (e: ParallelHttpDataSource.Companion.RangeIgnored) { -1L }
        if (total <= 0) { host?.let { serial.add(it) }; FileParts.drop(fp); return openSerial(dataSpec) }
        transferInitializing(dataSpec)
        sharedPos = dataSpec.position
        remaining = (if (len == C.LENGTH_UNSET.toLong()) total - sharedPos else minOf(len, total - sharedPos)).coerceAtLeast(0)
        shared = fp
        fp.users.incrementAndGet()
        transferStarted(dataSpec)
        started = true
        return remaining
    }

    private fun openSerial(dataSpec: DataSpec): Long {
        delegate = upstream
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        delegate?.let { return it.read(buffer, offset, length) }
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val fp = shared ?: return C.RESULT_END_OF_INPUT
        val n = fp.read(sharedPos, buffer, offset, minOf(length.toLong(), remaining).toInt(), spec!!)
        if (n <= 0) return C.RESULT_END_OF_INPUT
        sharedPos += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = delegate?.uri ?: spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        delegate?.let { delegate = null; spec = null; it.close(); return }
        shared?.let { shared = null; it.release() }
        if (started) { started = false; transferEnded() }
        spec = null
    }
}


/**
 * Las partes de UN archivo (MP4/MKV) de un servidor que entrega poco por conexión (27-12, el usuario: «se pega Mr. Bean»;
 * reporte: 1,2 Mb/s por conexión, el video pide 5,7, 44 s en partir y parado a cada rato con la casa a 37 Mb/s). Antes cada vez
 * que el reproductor cerraba y abría el archivo (salta al índice del final, sigue desde lo guardado en el disco, vuelve a un
 * hueco) se botaba todo lo que venía en camino y se partía de cero con UNA parte, esperándola antes de pedir las demás.
 * Ahora las partes (256 KB, en orden, hasta 32 pedidas y 16 conexiones a la vez) viven aquí: abrir de nuevo no pierde nada.
 * Con un servidor gemelo (archive.org: ia6… e ia8…, el mismo archivo) la primera parte se pide a los dos, después cada parte
 * va al que rinde más, y la de respaldo siempre al otro. No cambia de fuente ni de calidad: es el mismo archivo.
 */
@UnstableApi
internal class FileParts private constructor(private val url: String, private val ua: String, private val headers: Map<String, String>) {
    companion object {
        private const val QUICK = 256L shl 10 // lo primero que se necesita tras abrir, si la parte es más grande
        private const val BEHIND = 2 // partes ya leídas que se dejan (el lector de MP4 a veces vuelve un poco atrás)
        private const val IDLE_MS = 10_000L
        private const val KEEP = 3
        private val all = LinkedHashMap<String, FileParts>()
        fun of(url: String, ua: String, headers: Map<String, String>): FileParts = synchronized(all) {
            (all.remove(url) ?: FileParts(url, ua, headers)).also { fp ->
                all[url] = fp
                val old = all.entries.firstOrNull { it.value !== fp && it.value.users.get() == 0 }
                if (all.size > KEEP && old != null) { all.remove(old.key); old.value.clear() }
            }
        }
        /** El tamaño del archivo si el reproductor ya lo sabe (-1 si no). 0 pedidos. */
        fun sizeOf(url: String): Long = synchronized(all) { all[url] }?.size ?: -1L
        fun drop(fp: FileParts) { synchronized(all) { all.entries.removeAll { it.value === fp } }; fp.clear() }
        /** Se salió del reproductor o se cambió de video: lo que venía en camino se corta. [except]: el que se va a ver ahora (lo que
         *  ya bajó la ficha se aprovecha; 31-12: antes se tiraba al tocar Reproducir). */
        fun clearAll(except: String? = null) { synchronized(all) { all.filterKeys { it != except }.also { all.keys.removeAll(it.keys) }.values.toList() }.forEach { it.clear() } }

        /** Dónde está el índice del archivo, que el reproductor lee antes de mostrar nada: [desde, hasta) o null si no se sabe.
         *  MP4: la caja `moov`; MKV: lo que el SeekHead dice que está después del video (`Cues`, pistas). [b] = el comienzo */
        internal fun indexAt(b: ByteArray, total: Long): Pair<Long, Long>? = runCatching {
            if (b.size >= 4 && (b[0].toInt() and 0xFF) == 0x1A && (b[1].toInt() and 0xFF) == 0x45)
                return@runCatching MkvTracksFix.tailStart(b)?.takeIf { it < total }?.let { it to total }
            fun u32(o: Int): Long { var v = 0L; for (i in 0 until 4) v = (v shl 8) or (b[o + i].toLong() and 0xFF); return v }
            var pos = 0L
            while (pos + 16 <= b.size) {
                val o = pos.toInt()
                val type = String(b, o + 4, 4, Charsets.ISO_8859_1)
                var size = u32(o)
                if (size == 1L) size = (u32(o + 8) shl 32) or u32(o + 12)
                if (size == 0L) size = total - pos
                if (size < 8 || type.any { it.code !in 32..126 }) return@runCatching null
                if (type == "moov") return@runCatching pos to minOf(total, pos + size)
                if (type == "mdat") return@runCatching (pos + size).takeIf { it < total }?.let { it to total }
                pos += size
            }
            null
        }.getOrNull()

        private val IA = Regex("""^ia([68])(\d{5}\..+\.archive\.org)$""")
        @androidx.annotation.VisibleForTesting @Volatile internal var testTwin: ((String) -> String?)? = null
        internal fun twinOf(url: String): String? {
            testTwin?.let { return it(url) }
            val u = Uri.parse(url)
            val m = IA.find(u.host.orEmpty()) ?: return null
            return url.replaceFirst(u.host!!, "ia" + (if (m.groupValues[1] == "6") "8" else "6") + m.groupValues[2])
        }
    }

    // Servidor que da poco por conexión: muchas partes chicas. Los demás: menos y más grandes (menos pedidos; Backblaze regala
    // 2.500 al día: 1 MB)
    private val wide = Uri.parse(url).host.let { ParallelHttpDataSource.isWide(it, headers) }
    private val part = if (wide) 256L shl 10 else if (Uri.parse(url).host?.endsWith("backblazeb2.com") == true || HostGate.limited(Uri.parse(url).host)) 1L shl 20 else 512L shl 10
    private val window = if (wide) 32 else if (part > 512L shl 10) 6 else 8
    private class Head(val from: Long, val to: Long, val f: Future<ByteArray>) // [from, to): el comienzo de una parte grande
    @Volatile private var head: Head? = null
    init { if (wide) listOf(url, twinOf(url)).forEach { u -> u?.let { Net.split(Uri.parse(it).host) } } } // cada parte por su propia conexión
    val users = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var total = -1L
    @Volatile private var main: DataSpec = DataSpec(Uri.parse(url))
    @Volatile private var twin: DataSpec? = twinOf(url)?.let { DataSpec(Uri.parse(it)) }
    private val rates = ConcurrentHashMap<String, DoubleArray>()
    private val parts = HashMap<Long, Future<ByteArray>>() // número de parte → sus bytes (con candado de esta clase)
    @Volatile private var usedAt = 0L

    // ---------- Partir antes (31-12, el usuario: «que cargue prácticamente instantáneo») ----------
    // «Ana de las tejas verdes» (mp4upload) tardó 14 s desde el enlace hasta la imagen. Casi todo MP4/MKV trae su índice al FINAL:
    // el reproductor leía el comienzo, iba al final (y ahí se cortaba lo que venía bajando del comienzo), volvía y lo pedía de
    // nuevo: tres esperas al servidor, una detrás de otra. Ahora, apenas llegan los primeros bytes se sabe dónde está el índice y
    // se pide A LA VEZ que el comienzo; y el comienzo, el índice y el punto donde se retoma quedan fijos (`pins`) hasta que el
    // video ya anda. Mismos bytes que antes (menos: nada se pide dos veces)
    private val pins = HashSet<Long>() // con candado de `parts`
    /** Cuántas partes por delante como mucho (la ficha, mientras espera sus imágenes: 2). El reproductor lo quita. */
    @Volatile var cap = Int.MAX_VALUE
    /** Hasta dónde se pide (la ficha: lo que va a guardar y nada más). El reproductor lo quita. */
    @Volatile var until = Long.MAX_VALUE
    /** Se parte a mitad del video («Continuar viendo»): del comienzo solo hace falta la cabecera. */
    @Volatile var resume = false
    /** Tamaño del archivo (-1 si todavía no se sabe). */
    val size get() = total

    /** Se tocó Reproducir: desde ahora a toda marcha. [onDisk]: hasta dónde está el comienzo en el disco (eso no se pide otra vez). */
    fun go(resume: Boolean, onDisk: Long) {
        cap = Int.MAX_VALUE; until = Long.MAX_VALUE; this.resume = resume
        if (total <= 0 || resume) return
        synchronized(parts) {
            for (k in onDisk / part until minOf(window.toLong(), (total - 1) / part + 1)) {
                pins.add(k)
                if (parts[k]?.isCancelled != false) parts[k] = ParallelHttpDataSource.wideRun(0) { load(k).first }
            }
        }
    }
    private val first = java.util.concurrent.locks.ReentrantLock()
    private fun ahead(at: Long) = if (resume && at == 0L) 1 else minOf(window, cap.coerceAtLeast(1))

    /** Deja pedido y fijo este tramo (el punto donde se retoma). */
    fun pin(from: Long, to: Long) {
        if (total <= 0 || from >= total) return
        synchronized(parts) {
            for (k in from / part..minOf(from / part + 15, (minOf(to, total) - 1) / part)) {
                pins.add(k)
                if (parts[k]?.isCancelled != false) parts[k] = ParallelHttpDataSource.wideRun(0) { load(k).first }
            }
        }
    }

    private fun pinStart(bytes: ByteArray) {
        synchronized(parts) { for (k in 0 until ahead(0)) pins.add(k.toLong()) }
        indexAt(bytes, total)?.let { (a, b) -> pin(a, minOf(b, a + (8L shl 20))) }
    }

    private fun nowMs() = System.nanoTime() / 1_000_000
    private fun key(s: DataSpec) = s.uri.host + ":" + s.uri.port
    private fun note(x: DataSpec, r: Double) { rates.compute(key(x)) { _, o -> if (o == null) doubleArrayOf(r, 1.0) else doubleArrayOf(o[0] * 0.7 + r * 0.3, o[1] + 1) } }

    // A quién se le pide la parte [i]: al que rinde más; si van parecidos, una y una (más conexiones en total rinden más).
    // Uno de cada 16 va igual al lento, para notar si se recupera
    private fun order(i: Long): Pair<DataSpec, DataSpec?> {
        val a = main; val b = twin ?: return a to null
        val ra = rates[key(a)]?.get(0); val rb = rates[key(b)]?.get(0)
        val even = i % 2 == 0L
        val first = when {
            ra == null || rb == null -> even
            ra > rb * 1.5 -> i % 16 != 15L
            rb > ra * 1.5 -> i % 16 == 15L
            else -> even
        }
        return if (first) a to b else b to a
    }

    private fun load(i: Long, both: Boolean = false): Triple<ByteArray, Long, String?> {
        val from = i * part
        val to = if (total > 0) minOf(total, from + part) - 1 else from + part - 1
        val (x, y) = order(i)
        // Lo principal siempre es `main` en lo que toca a errores: si el gemelo falla se deja de usar y esta parte va al otro
        fun ask(p: DataSpec, q: DataSpec?): Triple<ByteArray, Long, String?> =
            ParallelHttpDataSource.twinPart(p, q, both, total, ua, headers, from, to,
                ::note, { if (q != null && q === twin) twin = null })
        return try {
            ask(x, y).also { if (x === twin && total > 0 && it.second > 0 && it.second != total) throw IOException("el gemelo tiene otro archivo") }
        } catch (e: InterruptedIOException) { throw e
        } catch (e: IOException) {
            val m = main
            // Un rechazo por demasiadas conexiones ya lo resolvió HostGate: lo que llega aquí es de verdad
            if (x !== m) { twin = null; ask(m, null) } else throw e
        }
    }

    /** Deja pedidas las partes desde donde se abre y devuelve el tamaño del archivo (-1 si no se sabe). */
    fun open(s: DataSpec): Long {
        usedAt = nowMs()
        if (total > 0) return openAt(s)
        // La primera vez, de a uno: si la ficha y el reproductor lo abren a la vez, el segundo espera y usa lo del primero
        try { first.lockInterruptibly() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
        try { return openAt(s) } finally { first.unlock() }
    }

    private fun openAt(s: DataSpec): Long {
        val i = s.position / part
        val s0 = s.position
        if (total <= 0 && twin == null && part > QUICK && s0 == 0L) {
            // El comienzo de un archivo: los primeros 256 KB (dicen el tamaño y dónde está el índice) y, a la vez, lo que sigue
            val hf = FutureTask(Callable { ParallelHttpDataSource.filePart(main, ua, headers, 0, QUICK - 1) })
            val many = !HostGate.limited(main.uri.host)
            synchronized(parts) {
                if (many) for (k in 1L until minOf(4, ahead(0))) if (parts[k] == null) parts[k] = ParallelHttpDataSource.wideRun(0) { load(k).first }
                parts[0] = ParallelHttpDataSource.wideRun(0) {
                    val rest = if (many) ParallelHttpDataSource.filePart(main, ua, headers, QUICK, part - 1).first else null
                    val h = hf.get().first
                    if (h.size < QUICK) h else h + (rest ?: ParallelHttpDataSource.filePart(main, ua, headers, QUICK, part - 1).first)
                }
            }
            val (bytes, size, last) = try { hf.run(); hf.get() } catch (e: Exception) {
                clear()
                if (e is InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
                throw (e as? ExecutionException)?.cause ?: e
            }
            if (size <= 0) { clear(); return -1 }
            if (last != null && last != url) main = DataSpec(Uri.parse(last))
            total = size
            head = Head(0, bytes.size.toLong(), FutureTask(Callable { bytes }).also { it.run() })
            pinStart(bytes)
        } else if (total <= 0 && twin == null && part > QUICK) {
            // La primera vez: solo el comienzo de lo que se necesita (de aquí salen el tamaño y la dirección final)
            val (bytes, size, last) = ParallelHttpDataSource.filePart(main, ua, headers, s0, s0 + QUICK - 1)
            if (size <= 0) return -1
            if (last != null && last != url) main = DataSpec(Uri.parse(last))
            total = size
            head = Head(s0, s0 + bytes.size, FutureTask(Callable { bytes }).also { it.run() })
        } else if (total > 0 && s0 < total && part > QUICK && !HostGate.limited(main.uri.host) && synchronized(parts) { parts[i] } == null) {
            // Un salto: el comienzo aparte (llega antes que la parte entera)
            val to = minOf(total, s0 + QUICK)
            head = Head(s0, to, ParallelHttpDataSource.wideRun(0) { ParallelHttpDataSource.filePart(main, ua, headers, s0, to - 1).first })
        }
        if (total <= 0) {
            // La primera vez: a los dos gemelos a la vez; de aquí salen el tamaño y la dirección final (tras los saltos)
            val t = twin
            // 1 byte al servidor original: el gemelo solo vale si su archivo mide lo mismo
            val check = if (t != null) ParallelHttpDataSource.wideRun(0) { ParallelHttpDataSource.filePart(main, ua, headers, 0, 0).second } else null
            var got = load(i, both = true)
            val real = check?.let { c -> try { c.get(1_500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) { throw InterruptedIOException() } catch (_: Exception) { c.cancel(true); -1L } } ?: -1L
            if (real > 0 && got.second > 0 && real != got.second) { twin = null; got = load(i) }
            val (bytes, size, last) = got
            if (size <= 0) return -1
            // El que no alcanzó a terminar cuenta como la mitad de rápido hasta que se mida de verdad
            if (t != null) rates[key(main)].let { a -> val b = rates[key(t)]
                if (a != null && b == null) rates[key(t)] = doubleArrayOf(a[0] / 2, 1.0) else if (a == null && b != null) rates[key(main)] = doubleArrayOf(b[0] / 2, 1.0) }
            if (last != null && last != url && last != twin?.uri?.toString()) {
                main = DataSpec(Uri.parse(last))
                if (twin == null) twin = twinOf(last)?.let { DataSpec(Uri.parse(it)) }
            }
            total = size
            synchronized(parts) { parts[i] = FutureTask(Callable { bytes }).also { it.run() } }
            if (i == 0L) pinStart(bytes)
        }
        fill(i)
        return total
    }

    private fun fill(at: Long) {
        val last = (total - 1) / part
        synchronized(parts) {
            val it = parts.entries.iterator()
            while (it.hasNext()) {
                val (k, f) = it.next()
                // Lo ya visto se suelta; y tras un salto, lo que quedó lejos (nunca lo de más adelante de la misma ventana)
                if ((k < at - BEHIND || k > at + window) && k !in pins) { f.cancel(true); it.remove() }
            }
            for (k in at..minOf(last, at + ahead(at) - 1, maxOf(at, (until - 1) / part))) if (parts[k] == null) parts[k] = ParallelHttpDataSource.wideRun(0) { load(k).first }
        }
    }

    fun read(pos: Long, buffer: ByteArray, offset: Int, length: Int, spec: DataSpec): Int {
        if (pos >= total) return -1
        usedAt = nowMs()
        val i = pos / part
        var f = synchronized(parts) { parts[i] }
        if (f == null || f.isCancelled) { synchronized(parts) { if (parts[i]?.isCancelled == true) parts.remove(i) }; fill(i); f = synchronized(parts) { parts[i] }!! }
        head?.let { hd ->
            if (!f.isDone && pos >= hd.from && pos < hd.to) {
                val b = try { hd.f.get() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() } catch (_: Exception) { null }
                val off = (pos - hd.from).toInt()
                if (b != null && off < b.size) return minOf(length, b.size - off).also { System.arraycopy(b, off, buffer, offset, it) }
            } else if (f.isDone || pos >= hd.to) head = null
        }
        val b = try { f.get() } catch (e: ExecutionException) {
            synchronized(parts) { if (parts[i] === f) parts.remove(i) } // al reintentar se pide de nuevo
            val c = e.cause
            throw if (c is HttpDataSource.HttpDataSourceException) c
            else HttpDataSource.HttpDataSourceException.createForIOException(c as? IOException ?: IOException(c), spec, HttpDataSource.HttpDataSourceException.TYPE_READ)
        } catch (e: java.util.concurrent.CancellationException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(IOException("parte cortada"), spec, HttpDataSource.HttpDataSourceException.TYPE_READ)
        } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
        val off = (pos - i * part).toInt()
        if (off >= b.size) throw HttpDataSource.HttpDataSourceException.createForIOException(java.io.EOFException("parte corta"), spec, HttpDataSource.HttpDataSourceException.TYPE_READ)
        val n = minOf(length, b.size - off)
        System.arraycopy(b, off, buffer, offset, n)
        if (off + n >= b.size) synchronized(parts) { if (i !in pins) pins.clear() } // el video ya anda: lo fijo del arranque se suelta
        if (off + n >= b.size) fill(i + 1) // se terminó esta parte: se pide una más al final de la ventana
        return n
    }

    /** La fuente se cerró: las partes se guardan 10 s por si el reproductor abre de nuevo (casi siempre enseguida). */
    fun release() {
        users.decrementAndGet()
        usedAt = nowMs()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (users.get() <= 0 && nowMs() - usedAt >= IDLE_MS - 500) drop(this)
        }, IDLE_MS)
    }

    private fun clear() { synchronized(parts) { parts.values.forEach { it.cancel(true) }; parts.clear(); pins.clear(); head?.f?.cancel(true); head = null } }
}
