package dev.tvchile.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReferenceArray
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Descargar y/o subir al bucket, rápido (20-12, el usuario: «se demora pero demasiado en descargar y subir al bucket,
 * quiero que sea extremadamente rápido»). Antes: el video bajaba de a un trozo por UNA conexión, recién al terminar
 * empezaba a subir (de a una parte de 32 MB) y al final se copiaba al teléfono: tiempo de bajar + tiempo de subir + copia.
 * Ahora, como un gestor de descargas:
 *
 * - **Varias conexiones a la vez** (6; HTTP/1.1: cada pedido su conexión, porque muchos servidores entregan poco POR
 *   conexión). Archivo directo (MP4/MKV): partes de 8 MB escritas en su lugar del archivo y, al final, la parte que va más
 *   lenta se parte en dos para que otra conexión la ayude (el final no espera a una sola conexión lenta). HLS: varios trozos
 *   a la vez (cada uno a su archivo chico en el disco, no en memoria) y se juntan en orden; un trozo que se queda pegado
 *   se pide otra vez por otra conexión y gana el primero.
 * - **Sube al bucket MIENTRAS baja**: cada parte de 32 MB sube apenas está bajada, 4 a la vez. Al terminar de bajar
 *   solo falta lo último. Y se copia al teléfono también mientras baja. Tiempo total ≈ lo más lento de las dos cosas.
 * - **Lo que el reproductor ya bajó** (comienzo guardado y adelanto al disco, VideoStart/ReadAhead) se toma del disco.
 * - Si el servidor no da partes (sin rango) o se queja de tantas conexiones (403/429/503), se baja a menos conexiones
 *   hasta una sola, sola.
 *
 * Igual que antes: **Nuve+ por UNA conexión** como un reproductor normal (REGLA 4) y servidores que castigan muchas
 * conexiones (Vidara: ParallelHttpDataSource.isCrowdShy) con 2. La subida va del teléfono directo al bucket con los
 * enlaces firmados de /v1/mifuente (regla 13b). Consumo de la API igual que antes: state + uploadStart + 1 uploadUrls cada
 * 50 partes + uploadDone + assign (y uploadAbort si se cancela o falla, para no dejar partes ocupando espacio).
 */
internal class Downloader(
    private val ctx: Context,
    private val job: DownloadJob,
    private val cancelled: () -> Boolean,
    /** Texto del aviso y avance (0–100; -1 = sin barra). Se llama como mucho 1 vez por segundo. */
    private val status: (String, Int) -> Unit,
) {
    class Cancelled : Exception("cancelada")
    /** El servidor no respeta el rango pedido: se baja de corrido por una conexión. */
    private class RangeIgnored : IOException("el servidor no entrega partes")
    /** 401/403/429/503: muchas conexiones o enlace vencido. */
    private class Refused(val code: Int) : IOException("HTTP $code")
    /** La caché del servidor entregó solo una parte de un trozo pedido entero. */
    private class PartialCached : IOException("trozo incompleto")

    /** Una parte que el bucket no recibió, y el bucket al que no se le insiste más (se sigue en otro). */
    private class PartFailed(msg: String) : IOException(msg)
    private class BucketRejected(val bucket: Int, msg: String) : IOException(msg)

    companion object {
        private const val FULL = "tu bucket está lleno"
        internal const val CONNS = 6
        internal const val WIDE_CONNS = 16 // servidores que entregan poco POR conexión (27-12)
        private const val SLOW_CONN = 500L * 1024 // bytes/s: con menos que esto por conexión se abren más
        @Volatile internal var testGrowMs = 4000L
        internal const val CHUNK = 8L * 1024 * 1024
        private const val MIN_SPLIT = 1L * 1024 * 1024
        internal const val UP_CONNS = 4
        private const val BUF = 1 shl 16
        // Hasta 12 intentos por pedido con espera creciente (2 s → 30 s); sin internet se espera a que vuelva (21-11)
        private const val TRIES = 12
        private const val URL_TTL_MS = 5 * 3600_000L // los enlaces firmados valen 6 h

        // Solo para las pruebas: sin esperas largas entre intentos
        @Volatile internal var testFastRetry = false
        // Solo para las pruebas: «el teléfono» es esta carpeta (en las pruebas no hay MediaStore)
        @Volatile internal var testPhoneDir: File? = null

        /** Cliente de las descargas: HTTP/1.1 con su propio guardado de conexiones (mismo DNS e interceptores). */
        private val client: OkHttpClient by lazy {
            Net.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).eventListener(EventListener.NONE)
                .connectionPool(ConnectionPool(20, 1, TimeUnit.MINUTES))
                .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
                .build()
        }

        /** El error en palabras simples (antes salía «timeout» en inglés). */
        fun why(e: Throwable): String = when (e) {
            is java.net.SocketTimeoutException -> "el servidor del video dejó de responder. Prueba de nuevo en un rato"
            is java.net.UnknownHostException, is java.net.ConnectException -> "no hay conexión con el servidor del video"
            is javax.net.ssl.SSLException -> "falló la conexión segura con el servidor del video"
            else -> if (e.message?.let { it.contains("ENOSPC") || it.contains("No space left", true) } == true)
                "no queda espacio en el equipo para el video. Libera espacio y vuelve a intentarlo"
            else if (e.message?.contains(Regex("broken pipe|connection reset|ECONNRESET", RegexOption.IGNORE_CASE)) == true) "se cortó la conexión. Prueba de nuevo"
            else if (e.message?.contains("ENOENT") == true) "se borró el archivo a medias. Vuelve a tocar Descargar"
            else e.message?.takeIf { it.isNotBlank() } ?: "error desconocido"
        }
    }

    private val calls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap())
    private val chunkCalls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap()) // partes del archivo
    private val segCalls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap()) // trozos HLS
    @Volatile private var stopped = false
    @Volatile private var fatal: Throwable? = null

    /** Cancela todo al instante (corta los pedidos abiertos). */
    fun cancel() {
        stopped = true
        calls.forEach { runCatching { it.cancel() } }
        chunkCalls.forEach { runCatching { it.cancel() } }
        segCalls.forEach { runCatching { it.cancel() } }
        wake()
    }

    private fun check() { if (stopped || cancelled()) { if (!stopped) cancel(); throw Cancelled() } }

    /** Una falla que corta todo: se guarda la primera y se detiene el resto. */
    private fun fail(e: Throwable) { synchronized(this) { if (fatal == null && e !is Cancelled) fatal = e }; cancel() }

    // ---------- Lo bajado: bytes seguidos desde el comienzo, ya en el archivo ----------
    private val lock = Object()
    @Volatile private var have = 0L
    @Volatile private var finalSize = -1L
    @Volatile private var sizeHint = -1L // tamaño conocido o estimado (para abrir la subida)
    private fun advance(to: Long) = synchronized(lock) { if (to > have) { have = to; lock.notifyAll() } }
    private fun hint(n: Long) = synchronized(lock) { if (sizeHint < 0 && n > 0) { sizeHint = n; lock.notifyAll() } }
    private fun wake() = synchronized(lock) { lock.notifyAll() }
    private fun finished() = synchronized(lock) { finalSize = have; if (sizeHint < 0) sizeHint = have; lock.notifyAll() }
    /** Espera hasta tener `need` bytes seguidos (o el final). Devuelve los que hay. */
    private fun awaitBytes(need: Long): Long {
        synchronized(lock) {
            while (have < need && finalSize < 0) { check(); lock.wait(400) }
            return have
        }
    }

    // ---------- Para el aviso ----------
    private val got = AtomicLong() // bajado (internet o disco del reproductor)
    private val sent = AtomicLong() // subido al bucket
    private val copied = AtomicLong() // copiado al teléfono
    @Volatile private var totalGuess = -1L
    @Volatile private var segsDone = 0
    @Volatile private var segsTotal = 0
    @Volatile private var uploading = false

    private lateinit var tmp: File
    private lateinit var dir: File

    // Cuántas conexiones: Nuve+ 1 (REGLA 4), servidores que castigan varias (Vidara) 2, los que entregan poco por
    // conexión (archive.org, Vimeos) 16, el resto 6 (y suben a 16 solas si cada una rinde poco: grow)
    private val conns = when {
        job.isNuve -> 1
        ParallelHttpDataSource.isCrowdShy(job.headers) -> 2
        ParallelHttpDataSource.isWide(Uri.parse(job.url).host, job.headers) -> WIDE_CONNS
        else -> CONNS
    }
    @Volatile private var allowed = conns
    private val inFlight = AtomicInteger() // pedidos de video abiertos ahora

    /**
     * El servidor respondió 401/403/429/503 (muchas conexiones a la vez, o el enlace venció). true = se reintenta (sin
     * contar intento): si todavía quedaban conexiones de antes abiertas se espera a que terminen; si no, se baja a las que
     * el servidor aguantó. false = ya con una sola conexión (403: el enlace venció; 429/503: esperar, contando intentos).
     */
    @Volatile private var reducedAt = 0L
    private fun refused(code: Int, askedAt: Long): Boolean = synchronized(this) {
        // Un pedido que salió antes de la última baja es de la tanda de antes (llegan varias quejas juntas): no baja más
        if (askedAt < reducedAt) return true
        val seen = inFlight.get() + 1 // las que el servidor veía abiertas (esta ya se cerró)
        if (seen > allowed) return true
        if (allowed <= 1) return false
        allowed = maxOf(1, seen - 1)
        reducedAt = System.nanoTime()
        android.util.Log.i("Descargar", "el servidor respondió $code: se baja con $allowed conexiones")
        true
    }

    // ---------- Todo ----------
    /** Cuánto tardó cada cosa (para el registro: ¿frenó la bajada o la subida?). */
    @Volatile var summary = ""; private set

    /** Hace la descarga (y la subida / copia) y devuelve el mensaje final. Lanza Cancelled o el error. */
    fun run(): String {
        // 27-12: en una carpeta de la app que Android no toca. Antes iba en la caché, que el sistema borra solo cuando queda
        // poco espacio: la descarga a medias desaparecía («open failed: ENOENT»)
        dir = File(ctx.noBackupFilesDir, "dl_${job.jobId}")
        // Lo que dejó una descarga anterior que se cortó (la app se cerró): se borra (una descarga a la vez)
        for (d in listOf(ctx.noBackupFilesDir, ctx.cacheDir)) d.listFiles()?.forEach { f -> if (f.name.startsWith("dl_") && f != dir) f.deleteRecursively() }
        dir.deleteRecursively(); dir.mkdirs()
        tmp = File(dir, "video")
        val ticker = Thread({ tick() }, "descarga-aviso").apply { isDaemon = true; start() }
        var up: Thread? = null
        var ph: Thread? = null
        var upErr: Throwable? = null
        var phErr: Throwable? = null
        var where: String? = null
        val startedAt = System.nanoTime()
        fun secs() = (System.nanoTime() - startedAt) / 1_000_000_000L
        val ready: (String) -> Unit = { ext ->
            val name = safeName(job.fileBase) + ext
            val mime = mimeOf(ext)
            if (job.toBucket) up = Thread({
                try { upload(name, mime) } catch (e: Throwable) { upErr = e; if (!job.toPhone || phErr != null) fail(e) }
            }, "descarga-subir").apply { start() }
            if (job.toPhone) ph = Thread({
                try { where = toPhone(name, mime) } catch (e: Throwable) { phErr = e; if (!job.toBucket || upErr != null) fail(e) }
            }, "descarga-telefono").apply { start() }
        }
        try {
            try {
                if (job.hls) hls(ready) else direct(ready)
                finished()
                summary = "${have / 1_000_000} MB, bajado en ${secs()} s de " + (servers.filter { it.rate > 0 }.joinToString { "${Uri.parse(it.url).host} ${(it.rate / 1024).toInt()} KB/s por conexión" }.ifEmpty { "HLS" }) + ", $allowed conexiones"
            } catch (e: Throwable) {
                fail(e)
            }
            up?.join(); ph?.join()
            if (job.toBucket) summary += " · subido a los ${secs()} s"
            if (fatal != null || cancelled()) {
                (fatal ?: Cancelled()).let { throw it }
            }
            val upOk = job.toBucket && upErr == null
            val phOk = job.toPhone && phErr == null
            return when {
                job.toBucket && job.toPhone && upOk && phOk -> "Listo: ${job.label} subido a tu fuente y guardado en el teléfono."
                job.toBucket && job.toPhone && phOk -> "${job.label} quedó guardado en el teléfono, pero no se pudo subir a tu fuente: ${why(upErr!!)}"
                job.toBucket && job.toPhone && upOk -> "${job.label} quedó en tu fuente, pero no se pudo guardar en el teléfono: ${why(phErr!!)}"
                upOk -> "Listo: ${job.label} subido a tu fuente. Ya aparece en la app."
                phOk -> "Listo: ${job.label} guardado en el teléfono${where?.let { " ($it)" } ?: ""}."
                else -> throw (upErr ?: phErr ?: IOException("no se pudo terminar"))
            }
        } finally {
            stopped = true
            ticker.interrupt()
            runCatching { ticker.join(1500) } // que no pise el aviso final
            dir.deleteRecursively()
        }
    }

    // ---------- Archivo directo (MP4/MKV/…) ----------
    private fun direct(ready: (String) -> Unit) {
        var ext = extOfUrl(job.url)
        if (conns == 1) { single(ready, null); return }
        // Primer pedido con rango: dice si el servidor da partes y cuánto pesa el video (y trae la 1.ª parte)
        var tries = 0
        while (true) {
            check()
            val call = client.newCall(req(job.url, "bytes=0-${CHUNK - 1}"))
            calls.add(call)
            val r = try { call.execute() } catch (e: IOException) {
                calls.remove(call); if (stopped) throw Cancelled()
                if (++tries > TRIES) throw e; pause(tries); continue
            }
            val code = r.code()
            if (code == 401 || code == 403) { r.close(); calls.remove(call); throw IOException("el enlace venció, vuelve a tocar Descargar") }
            if (code == 416) { r.close(); calls.remove(call); throw IOException("el video está vacío") }
            if (code != 200 && code != 206) {
                r.close(); calls.remove(call)
                if (++tries > TRIES) throw IOException("HTTP $code")
                pause(tries); continue
            }
            contentExt(r.header("Content-Type"))?.let { ext = it }
            val total = r.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: -1L
            val start = r.header("Content-Range")?.let { rangeStart(it) }
            if (ParallelHttpDataSource.isWhole(code, r.header("Content-Range"))) { // ok.ru: 200 con Content-Range = sí da partes
                // No da partes: de corrido por una conexión, aprovechando esta misma respuesta
                ready(ext.ifEmpty { ".mp4" })
                single(null, Pair(r, call))
                return
            }
            if (total <= 0 || start != 0L) {
                // Da partes pero no dice cuánto pesa: de corrido desde el comienzo
                r.close(); calls.remove(call)
                ready(ext.ifEmpty { ".mp4" })
                single(null, null)
                return
            }
            try { room(total) } catch (e: IOException) { r.close(); calls.remove(call); throw e }
            hint(total); totalGuess = total
            ready(ext.ifEmpty { ".mp4" })
            calls.remove(call); chunkCalls.add(call)
            servers = listOf(Server(job.url))
            findTwin(r.request().url().toString(), total)
            parallel(total, r, call)
            return
        }
    }

    // Una sola conexión de corrido (Nuve+, o servidores que no dan partes). Reanuda con Range si se corta (si el servidor
    // lo acepta; si no, desde cero)
    private fun single(ready: ((String) -> Unit)?, first: Pair<Response, Call>?) {
        var pending = first
        var tries = 0
        var lastHave = -1L
        var told = ready == null
        tmp.delete()
        while (true) {
            check()
            var at = if (tmp.exists()) tmp.length() else 0L
            if (at > lastHave) { if (lastHave >= 0) tries = 0; lastHave = at }
            var r: Response
            var call: Call
            val p = pending
            if (p != null) {
                r = p.first; call = p.second
            } else {
                call = client.newCall(req(job.url, if (at > 0) "bytes=$at-" else null))
                calls.add(call)
                r = try { call.execute() } catch (e: IOException) {
                    calls.remove(call); if (stopped) throw Cancelled()
                    if (++tries > TRIES) throw e; pause(tries); continue
                }
            }
            pending = null
            try {
                val code = r.code()
                if (code == 416 && at > 0) return // ya estaba completo
                if (code == 401 || code == 403) throw IOException("el enlace venció, vuelve a tocar Descargar")
                if (code != 200 && code != 206) throw IOException("HTTP $code")
                if (at > 0 && ParallelHttpDataSource.isWhole(code, r.header("Content-Range"))) { tmp.delete(); at = 0; synchronized(lock) { have = 0 } } // no acepta Range: desde cero
                if (!told) { told = true; ready?.invoke((contentExt(r.header("Content-Type")) ?: extOfUrl(job.url)).ifEmpty { ".mp4" }) }
                r.header("Content-Length")?.toLongOrNull()?.let { val t = it + at; hint(t); totalGuess = t }
                r.body()!!.byteStream().use { input ->
                    FileOutputStream(tmp, at > 0).use { out ->
                        val buf = ByteArray(BUF)
                        var done = at
                        while (true) {
                            check()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            got.addAndGet(n.toLong())
                            advance(done)
                        }
                    }
                }
                val cl = r.header("Content-Length")?.toLongOrNull()
                if (cl != null && tmp.length() < cl + at) throw IOException("se cortó")
                return
            } catch (e: Cancelled) {
                throw e
            } catch (e: IOException) {
                if (stopped) throw Cancelled()
                if (e.message?.contains("venció") == true || ++tries > TRIES) throw e
                pause(tries)
            } finally {
                r.close(); calls.remove(call)
            }
        }
    }

    // ---------- De dónde se baja (27-12, el usuario: «la descarga es superlenta») ----------
    // archive.org guarda cada archivo en dos servidores gemelos y uno puede ir 40 veces más rápido que el otro: se usan
    // los dos y cada parte va al que rinde más. Una parte que ya iba en el lento se suelta y sigue donde quedó en el rápido
    private class Server(val url: String) {
        @Volatile var rate = 0.0 // bytes/s por conexión (0 = sin medir)
        @Volatile var badUntil = 0L // no contesta o rechaza: hasta entonces se usa el otro
        val dead get() = badUntil > System.nanoTime() / 1_000_000
        fun rest(ms: Long) { badUntil = System.nanoTime() / 1_000_000 + ms }
        @Synchronized fun note(v: Double) { rate = if (rate == 0.0) v else rate * 0.7 + v * 0.3 }
    }
    /** Se dejó un servidor lento a mitad de una parte: se sigue en el otro. */
    private class Slow : IOException("servidor lento")
    @Volatile private var servers = listOf<Server>()

    private fun findTwin(real: String, total: Long) {
        val u = FileParts.twinOf(real) ?: return
        Thread({
            val call = client.newCall(req(u, "bytes=0-${MIN_SPLIT - 1}")) // 1 MB: de paso se mide cuánto rinde
            chunkCalls.add(call)
            // Solo si es el mismo archivo (pesa lo mismo). Nadie espera esto: mientras tanto se baja del de siempre
            runCatching { call.execute().use { r ->
                if (r.code() == 206 && r.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() == total) {
                    val t0 = System.nanoTime()
                    val input = r.body()!!.byteStream()
                    val buf = ByteArray(BUF)
                    var n = 0L
                    while (System.nanoTime() - t0 < 2_000_000_000L) { val k = input.read(buf); if (k < 0) break; n += k }
                    servers = servers + Server(u).apply { note(n / maxOf((System.nanoTime() - t0) / 1e9, 0.05)) }
                }
            } }
            chunkCalls.remove(call)
        }, "descarga-gemelo").apply { isDaemon = true; start() }
    }

    private fun other(s: Server) = servers.firstOrNull { it !== s && !it.dead }
    private fun pick(idx: Int): Server {
        val l = servers.filter { !it.dead }.ifEmpty { servers.take(1) }
        if (l.size < 2) return l[0]
        val (a, b) = l
        if (a.rate == 0.0 || b.rate == 0.0) return l[idx % 2]
        // Parecidos: mitad y mitad (más conexiones en total rinden más). Si no, todo al que rinde más
        return if (a.rate > b.rate * 2) a else if (b.rate > a.rate * 2) b else l[idx % 2]
    }

    // ---------- Partes a la vez ----------
    private class Chunk(val start: Long, @Volatile var pos: Long, @Volatile var end: Long) { var busy = false }

    private inner class Plan(val total: Long) {
        val list = ArrayList<Chunk>()
        init { var s = 0L; while (s < total) { val e = minOf(total, s + CHUNK); list.add(Chunk(s, s, e)); s = e } }

        @Synchronized fun take(): Chunk? {
            list.firstOrNull { !it.busy && it.pos < it.end }?.let { it.busy = true; return it }
            // Nada libre: se parte en dos la que más le falta (otra conexión baja su segunda mitad)
            var best: Chunk? = null
            var left = 0L
            for (c in list) if (c.busy) { val l = c.end - c.pos; if (l > left) { left = l; best = c } }
            val b = best ?: return null
            val nc = synchronized(b) {
                val l = b.end - b.pos
                if (l < 2 * MIN_SPLIT) return null
                val mid = b.pos + l / 2
                Chunk(mid, mid, b.end).also { it.busy = true; b.end = mid }
            }
            list.add(list.indexOf(b) + 1, nc)
            return nc
        }

        @Synchronized fun release(c: Chunk) { c.busy = false }
        @Synchronized fun contiguous(): Long { for (c in list) if (c.pos < c.end) return c.pos; return total }
        @Synchronized fun complete(): Boolean = list.all { it.pos >= it.end }
    }

    /** ¿Cabe? El archivo a medias y, si se guarda en el teléfono, su copia. Si falta, primero se suelta el caché de video. */
    private fun room(total: Long) {
        val need = total * (if (job.toPhone) 2 else 1) + 100_000_000L
        fun free() = runCatching { ctx.noBackupFilesDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
        if (free() < need) dev.tvchile.app.tv.LiveRewind.freeSpace(ctx)
        if (free() < need) runCatching { VideoStart.cache(ctx).let { c -> c.keys.toList().forEach { k -> runCatching { c.removeResource(k) } } } }
        val f = free()
        if (f < need) throw IOException("no queda espacio en el equipo: se necesitan ${need / 1_000_000} MB y hay ${f / 1_000_000} MB libres. Libera espacio y vuelve a intentarlo")
    }

    private fun parallel(total: Long, firstResp: Response, firstCall: Call) {
        val plan = Plan(total)
        val first = plan.take()!! // la parte 0: la baja esta misma respuesta
        RandomAccessFile(tmp, "rw").use { raf ->
            raf.setLength(total)
            val ch = raf.channel
            val errs = Collections.synchronizedList(mutableListOf<Throwable>())
            fun worker(k: Int) = Thread({
                try { chunkWorker(k, plan, ch, null) } catch (e: Throwable) { errs.add(e); if (e !is RangeIgnored) fail(e) else cancelWorkers() }
            }, "descarga-$k").apply { start() }
            val threads = Collections.synchronizedList((1 until conns).map { worker(it) }.toMutableList())
            // Cada conexión rinde poco y el servidor no se ha quejado: se abren más
            val grower = if (conns != CONNS) null else Thread({
                val until = System.nanoTime() + testGrowMs * 1_000_000
                while (System.nanoTime() < until) { if (stopped || ignoringRange || plan.complete()) return@Thread; Thread.sleep(100) }
                val best = servers.maxOfOrNull { it.rate } ?: 0.0
                if (best <= 0.0 || best >= SLOW_CONN || reducedAt != 0L) return@Thread
                allowed = WIDE_CONNS
                for (k in CONNS until WIDE_CONNS) threads.add(worker(k))
            }, "descarga-mas").apply { start() }
            try {
                chunkWorker(0, plan, ch, Triple(first, firstResp, firstCall))
            } catch (e: Throwable) {
                errs.add(e); if (e !is RangeIgnored) fail(e) else cancelWorkers()
            }
            grower?.join()
            threads.toList().forEach { it.join() }
            fatal?.let { throw it }
            check()
            if (errs.none { it is RangeIgnored }) {
                // Una parte que soltó una conexión que se cerró (el servidor pidió menos) y nadie alcanzó a tomar
                var rounds = 0
                while (!plan.complete() && rounds++ < 50) {
                    try { chunkWorker(0, plan, ch, null) } catch (e: RangeIgnored) { errs.add(e); break }
                }
            }
            if (errs.any { it is RangeIgnored }) {
                // Una parte llegó con otro pedazo (servidor que guarda la 1.ª respuesta sin mirar el rango): de corrido
                ignoringRange = false
                synchronized(lock) { have = 0 }
                got.set(0)
                single(null, null)
                return
            }
            if (!plan.complete()) throw IOException("faltó una parte del video")
            advance(total)
        }
    }

    // Detiene los demás hilos de partes sin marcar error (para pasar a una conexión)
    @Volatile private var ignoringRange = false
    private fun cancelWorkers() { ignoringRange = true; chunkCalls.forEach { runCatching { it.cancel() } } }

    private fun chunkWorker(idx: Int, plan: Plan, ch: FileChannel, first: Triple<Chunk, Response, Call>?) {
        var pending = first
        while (true) {
            check()
            if (ignoringRange) throw RangeIgnored()
            val c = pending?.first ?: run {
                if (idx >= allowed) return
                plan.take() ?: return
            }
            var tries = 0
            try {
                while (c.pos < c.end) {
                    check()
                    if (ignoringRange) throw RangeIgnored()
                    if (pending == null && fromCache(c, ch)) { advance(plan.contiguous()); break }
                    val before = c.pos
                    val srv = if (pending != null) servers[0] else pick(idx)
                    inFlight.incrementAndGet()
                    val askedAt = System.nanoTime()
                    try {
                        try {
                            val (r, call) = pending?.let { it.second to it.third } ?: run {
                                val cl = client.newCall(req(srv.url, "bytes=${c.pos}-${c.end - 1}"))
                                chunkCalls.add(cl)
                                if (stopped || ignoringRange) cl.cancel()
                                try { cl.execute() to cl } catch (e: IOException) { chunkCalls.remove(cl); throw e }
                            }
                            pending = null
                            try { readChunk(r, c, ch, plan, srv) } finally { r.close(); chunkCalls.remove(call) }
                        } finally { inFlight.decrementAndGet() }
                    } catch (e: Slow) {
                        tries = 0
                    } catch (e: Refused) {
                        if (stopped) throw Cancelled()
                        // Uno de los dos no lo entrega: se sigue solo con el otro
                        if ((e.code == 401 || e.code == 403) && other(srv) != null) { srv.rest(3600_000); continue }
                        if (refused(e.code, askedAt)) {
                            if (idx >= allowed) { plan.release(c); return }
                            pause(1)
                            continue
                        }
                        if (e.code == 401 || e.code == 403) throw IOException("el enlace venció, vuelve a tocar Descargar")
                        if (++tries > TRIES) throw e
                        pause(tries)
                    } catch (e: RangeIgnored) {
                        throw e
                    } catch (e: Cancelled) {
                        throw e
                    } catch (e: IOException) {
                        if (stopped) throw Cancelled()
                        if (ignoringRange) throw RangeIgnored()
                        if (c.pos > before) tries = 0
                        if (++tries > TRIES) throw e
                        if (tries >= 2 && other(srv) != null) { srv.rest(30_000); continue } // no contesta: un rato con el otro
                        pause(tries)
                    }
                }
            } finally {
                if (c.pos < c.end) plan.release(c)
            }
        }
    }

    private fun readChunk(r: Response, c: Chunk, ch: FileChannel, plan: Plan, srv: Server) {
        val code = r.code()
        if (code == 401 || code == 403 || code == 429 || code == 503) throw Refused(code)
        if (ParallelHttpDataSource.isWhole(code, r.header("Content-Range"))) throw RangeIgnored()
        if (code != 206 && code != 200) throw IOException("HTTP $code")
        val start = r.header("Content-Range")?.let { rangeStart(it) }
        if (start != c.pos) throw RangeIgnored()
        val input = r.body()!!.byteStream()
        val buf = ByteArray(BUF)
        var k = 0
        var t0 = System.nanoTime()
        var bytes = 0L
        while (true) {
            check()
            val n = input.read(buf)
            if (n < 0) break
            var done: Boolean
            bytes += n
            val dt = (System.nanoTime() - t0) / 1e9
            if (dt >= 1.0) {
                val now = bytes / dt
                srv.note(now); t0 = System.nanoTime(); bytes = 0
                // El otro servidor rinde mucho más: se deja este y la parte sigue allá
                if ((other(srv)?.rate ?: 0.0) > maxOf(now, srv.rate) * 3) throw Slow()
            }
            synchronized(c) {
                val w = minOf(n.toLong(), c.end - c.pos).toInt()
                if (w > 0) {
                    val bb = ByteBuffer.wrap(buf, 0, w)
                    var p = c.pos
                    while (bb.hasRemaining()) p += ch.write(bb, p)
                    c.pos += w
                    got.addAndGet(w.toLong())
                }
                done = c.pos >= c.end
            }
            if (done) break
            if (++k % 16 == 0) advance(plan.contiguous())
        }
        advance(plan.contiguous())
        // Terminó antes de 1 s: igual se mide (un servidor rápido baja la parte entera en menos)
        val dt = (System.nanoTime() - t0) / 1e9
        if (bytes > 512 * 1024 && dt > 0) srv.note(bytes / maxOf(dt, 0.01))
        if (c.pos < c.end) throw IOException("se cortó")
    }

    // Lo que el reproductor ya bajó al disco (comienzo guardado, adelanto): se toma de ahí en vez de pedirlo
    private fun fromCache(c: Chunk, ch: FileChannel): Boolean {
        val cache = runCatching { VideoStart.cache(ctx) }.getOrNull() ?: return false
        val from = c.pos
        val len = c.end - from
        if (len <= 0 || !runCatching { cache.isCached(job.url, from, len) }.getOrDefault(false)) return false
        val ds = CacheDataSource(cache, PlaceholderDataSource.INSTANCE, FileDataSource(), null, 0, null)
        return try {
            ds.open(DataSpec.Builder().setUri(Uri.parse(job.url)).setPosition(from).setLength(len).build())
            val buf = ByteArray(BUF)
            while (true) {
                check()
                val n = ds.read(buf, 0, buf.size)
                if (n < 0) break
                synchronized(c) {
                    val w = minOf(n.toLong(), c.end - c.pos).toInt()
                    if (w > 0) {
                        val bb = ByteBuffer.wrap(buf, 0, w)
                        var p = c.pos
                        while (bb.hasRemaining()) p += ch.write(bb, p)
                        c.pos += w
                        got.addAndGet(w.toLong())
                    }
                }
                if (c.pos >= c.end) break
            }
            c.pos >= c.end
        } catch (e: Cancelled) {
            throw e
        } catch (e: Exception) {
            false
        } finally {
            runCatching { ds.close() }
        }
    }

    // ---------- HLS (m3u8): varios trozos a la vez, juntados en orden en un .ts o .mp4 ----------
    private class Key(val uri: String, val iv: ByteArray?)
    private class Seg(val uri: String, val off: Long, val len: Long, val key: Key?, val seq: Long)

    private val keys = ConcurrentHashMap<String, ByteArray>()

    private fun hls(ready: (String) -> Unit) {
        var listUrl = job.url
        var text = getText(listUrl)
        // Lista maestra: la mejor calidad (más ancho de banda)
        if (text.contains("#EXT-X-STREAM-INF")) {
            listUrl = pickVariant(text, listUrl) ?: throw IOException("no encontré la lista de video")
            text = getText(listUrl)
        }
        var key: Key? = null
        var seq = 0L
        var init: Seg? = null
        var range: Pair<Long, Long?>? = null // largo y desde dónde (#EXT-X-BYTERANGE)
        var lastUri = ""
        var nextOff = 0L
        val segs = ArrayList<Seg>()
        for (raw in text.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-KEY") -> key = when {
                    l.contains("METHOD=NONE") -> null
                    !l.contains("METHOD=AES-128") || (attr(l, "KEYFORMAT")?.let { it != "identity" } == true) ->
                        throw IOException("el video está protegido de una forma que no puedo descargar")
                    else -> Key(attr(l, "URI")?.let { resolve(listUrl, it) } ?: throw IOException("no pude leer la clave del video"),
                        attr(l, "IV")?.let { hexIv(it) })
                }
                l.startsWith("#EXT-X-MAP") -> {
                    val u = attr(l, "URI")?.let { resolve(listUrl, it) }
                    if (u != null) {
                        val br = attr(l, "BYTERANGE")?.let { parseRange(it) }
                        init = Seg(u, br?.second ?: 0L, br?.first ?: -1L, null, 0)
                    }
                }
                l.startsWith("#EXT-X-BYTERANGE:") -> range = parseRange(l.substringAfter(':'))
                l.isNotEmpty() && !l.startsWith("#") -> {
                    val u = resolve(listUrl, l)
                    val (off, len) = range?.let { (len, off) -> (off ?: (if (u == lastUri) nextOff else 0L)) to len } ?: (0L to -1L)
                    segs.add(Seg(u, off, len, key, seq++))
                    if (len >= 0) nextOff = off + len
                    lastUri = u
                    range = null
                }
            }
        }
        if (segs.isEmpty()) throw IOException("la lista no tiene trozos de video")
        segsTotal = segs.size
        ready(if (init != null) ".mp4" else ".ts")
        // Claves (casi siempre una): antes de partir
        segs.mapNotNull { it.key?.uri }.distinct().forEach { u -> keys[u] = getBytes(u, 0, -1) }

        FileOutputStream(tmp).use { out ->
            init?.let { s ->
                val f = File(dir, "init")
                fetchSeg(s, f) { false }
                FileInputStream(f).use { it.copyTo(out, BUF) }
                f.delete()
                advance(out.channel.position())
            }
            val n = segs.size
            val slot = AtomicReferenceArray<File>(n)
            val startedAt = LongArray(n)
            val tookMs = Collections.synchronizedList(mutableListOf<Long>())
            val nextSeg = AtomicInteger(0)
            val hedged = BooleanArray(n)
            val win = Object()
            val joined = AtomicInteger(0) // el que toca juntar
            val window = conns * 4
            val canHedge = conns > 2

            fun work(i: Int, tag: String) {
                val f = File(dir, "s$i$tag")
                val t0 = System.currentTimeMillis()
                if (tag == "a") startedAt[i] = t0
                fetchSeg(segs[i], f) { slot.get(i) != null } // otro ya lo trajo: se deja
                if (slot.compareAndSet(i, null, f)) {
                    tookMs.add(System.currentTimeMillis() - t0)
                    synchronized(win) { win.notifyAll() }
                } else f.delete()
            }

            val threads = (0 until conns).map { k ->
                Thread({
                    try {
                        while (true) {
                            check()
                            if (k >= allowed) return@Thread
                            synchronized(win) { while (nextSeg.get() >= joined.get() + window) { check(); win.wait(400) } }
                            val i = nextSeg.getAndIncrement()
                            if (i >= n) return@Thread
                            work(i, "a")
                        }
                    } catch (e: Throwable) { fail(e); synchronized(win) { win.notifyAll() } }
                }, "descarga-$k").apply { start() }
            }
            val hedges = ArrayList<Thread>()
            try {
                val buf = ByteArray(BUF)
                while (joined.get() < n) {
                    check()
                    val i = joined.get()
                    var f = slot.get(i)
                    while (f == null) {
                        check()
                        synchronized(win) { if (slot.get(i) == null) win.wait(400) }
                        f = slot.get(i)
                        // Un trozo que se quedó pegado: se pide otra vez por otra conexión y gana el primero
                        val t0 = startedAt[i]
                        if (f == null && canHedge && !hedged[i] && t0 > 0) {
                            val avg = synchronized(tookMs) { if (tookMs.isEmpty()) 0L else tookMs.sum() / tookMs.size }
                            if (System.currentTimeMillis() - t0 > maxOf(6000L, avg * 3)) {
                                hedged[i] = true
                                hedges.add(Thread({ runCatching { work(i, "b") } }, "descarga-respaldo").apply { start() })
                            }
                        }
                    }
                    append(f, segs[i], out, buf)
                    f.delete()
                    val done = i + 1
                    joined.set(done)
                    segsDone = done
                    synchronized(win) { win.notifyAll() }
                    val pos = out.channel.position()
                    advance(pos)
                    // Cuánto va a pesar (para abrir la subida y el avance): lo bajado por trozo × trozos
                    val guess = pos * n / done
                    totalGuess = guess
                    if (done >= minOf(3, n)) hint(guess * 105 / 100)
                }
            } finally {
                synchronized(win) { win.notifyAll() }
                if (joined.get() < n) cancel()
                // Ya está todo: lo que quedó bajando (un trozo pegado que ganó su respaldo) se corta, no se espera
                else segCalls.forEach { runCatching { it.cancel() } }
                threads.forEach { it.join() }
            }
        }
    }

    // Un trozo a su archivo (del disco del reproductor si ya lo tiene). `lost`: otro ya lo trajo
    private fun fetchSeg(s: Seg, f: File, lost: () -> Boolean) {
        if (segFromCache(s, f)) return
        var tries = 0
        var partials = 0
        while (true) {
            check()
            if (lost()) return
            // Los bytes tal cual («identity», como el reproductor). Si la caché del servidor guardó solo una parte del
            // trozo (Vidara, 1.9.252), otra entrada de su caché con un Accept-Encoding propio (llega entero del origen)
            val enc = if (partials == 0) "identity" else "identity, x-tv${(1000..999_999).random()}"
            val call = client.newCall(req(s.uri, if (s.len >= 0) "bytes=${s.off}-${s.off + s.len - 1}" else null)
                .newBuilder().header("Accept-Encoding", enc).build())
            segCalls.add(call)
            inFlight.incrementAndGet()
            val askedAt = System.nanoTime()
            var counted = true
            try {
                call.execute().use { r ->
                    val code = r.code()
                    if (code == 401 || code == 403 || code == 429 || code == 503) throw Refused(code)
                    if (code !in 200..299) throw IOException("HTTP $code")
                    if (s.len < 0 && code == 206 && partials < 2) {
                        val m = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)").find(r.header("Content-Range").orEmpty())?.groupValues
                        if (m != null && (m[1] != "0" || m[2].toLong() + 1 != m[3].toLong())) { partials++; throw PartialCached() }
                    }
                    // Con BYTERANGE: si el servidor no respetó el rango, se toma el pedazo de lo que mandó
                    var skip = 0L
                    var take = Long.MAX_VALUE
                    if (s.len >= 0) {
                        val from = if (!ParallelHttpDataSource.isWhole(code, r.header("Content-Range"))) r.header("Content-Range")?.let { rangeStart(it) } ?: s.off else 0L
                        if (from > s.off) throw IOException("el servidor mandó otro pedazo")
                        skip = s.off - from
                        take = s.len
                    }
                    r.body()!!.byteStream().use { input ->
                        FileOutputStream(f).use { out ->
                            val buf = ByteArray(BUF)
                            while (skip > 0) { val k = input.skip(skip); if (k <= 0) throw IOException("se cortó"); skip -= k }
                            var left = take
                            while (left > 0) {
                                check()
                                if (lost()) return
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) break
                                out.write(buf, 0, n)
                                left -= n
                                got.addAndGet(n.toLong())
                            }
                            if (s.len >= 0 && left > 0) throw IOException("se cortó")
                        }
                    }
                    val cl = r.header("Content-Length")?.toLongOrNull()
                    if (s.len < 0 && cl != null && f.length() < cl) throw IOException("se cortó")
                    return
                }
            } catch (e: PartialCached) {
                continue
            } catch (e: Refused) {
                if (counted) { counted = false; inFlight.decrementAndGet() } // esta ya se cerró
                if (stopped) throw Cancelled()
                if (lost()) return
                if (refused(e.code, askedAt)) { pause(1); continue }
                if (e.code == 401 || e.code == 403) throw IOException("el enlace venció, vuelve a tocar Descargar")
                if (++tries > TRIES) throw e
                pause(tries)
            } catch (e: Cancelled) {
                throw e
            } catch (e: IOException) {
                if (stopped) throw Cancelled()
                if (lost()) return // otro ya lo trajo (o ya terminó todo): no se reintenta
                if (++tries > TRIES) throw e
                pause(tries)
            } finally {
                segCalls.remove(call)
                if (counted) inFlight.decrementAndGet()
            }
        }
    }

    private fun segFromCache(s: Seg, f: File): Boolean {
        val cache = runCatching { VideoStart.cache(ctx) }.getOrNull() ?: return false
        val len = if (s.len >= 0) s.len else runCatching { cache.getContentMetadata(s.uri).get("exo_len", -1L) }.getOrDefault(-1L)
        if (len <= 0 || !runCatching { cache.isCached(s.uri, s.off, len) }.getOrDefault(false)) return false
        val ds = CacheDataSource(cache, PlaceholderDataSource.INSTANCE, FileDataSource(), null, 0, null)
        return try {
            ds.open(DataSpec.Builder().setUri(Uri.parse(s.uri)).setPosition(s.off).setLength(len).build())
            FileOutputStream(f).use { out ->
                val buf = ByteArray(BUF)
                while (true) { val n = ds.read(buf, 0, buf.size); if (n < 0) break; out.write(buf, 0, n); got.addAndGet(n.toLong()) }
            }
            f.length() == len
        } catch (e: Exception) {
            false
        } finally {
            runCatching { ds.close() }
        }
    }

    // Junta un trozo al archivo (descifrándolo si viene con AES-128)
    private fun append(f: File, s: Seg, out: OutputStream, buf: ByteArray) {
        FileInputStream(f).use { input ->
            val k = s.key
            if (k == null) {
                while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                return
            }
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys[k.uri] ?: throw IOException("falta la clave del video"), "AES"),
                IvParameterSpec(k.iv ?: seqIv(s.seq)))
            while (true) {
                val n = input.read(buf); if (n < 0) break
                cipher.update(buf, 0, n)?.let { out.write(it) }
            }
            out.write(cipher.doFinal())
        }
    }

    private fun pickVariant(master: String, base: String): String? {
        val lines = master.lines()
        var best = -1L
        var bestUri: String? = null
        for (i in lines.indices) {
            if (lines[i].startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val uri = lines.getOrNull(i + 1)?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("#") }
                if (uri != null && bw >= best) { best = bw; bestUri = uri }
            }
        }
        return bestUri?.let { resolve(base, it) }
    }

    // ---------- Subir al bucket mientras baja (mismos endpoints que /mifuente) ----------
    private fun upload(name: String, mime: String) {
        // El tamaño (o lo estimado) para abrir la subida: la API elige el bucket con espacio
        val size = synchronized(lock) { while (sizeHint < 0 && finalSize < 0) { check(); lock.wait(400) }; maxOf(sizeHint, have, 1L) }
        val buckets = api(JSONObject().put("action", "state")).optJSONArray("buckets") ?: JSONArray()
        var bucketId = -1
        for (i in 0 until buckets.length()) {
            val b = buckets.optJSONObject(i) ?: continue
            if (b.optBoolean("ok")) { bucketId = b.optInt("id"); break }
        }
        if (bucketId < 0) throw IOException("no tienes ningún bucket en Mi fuente (agrégalo en la web, en /mifuente)")
        // 27-12 (el usuario: «si queda espacio en un bucket debe usar el que tenga»): si el bucket llegó a su tope o no recibe,
        // la subida se abre de nuevo en otro, con lo ya bajado (hasta que la API diga que no queda ninguno)
        val avoid = JSONArray()
        while (true) {
            try { return uploadTo(bucketId, size, name, mime, avoid) } catch (e: BucketRejected) {
                check()
                android.util.Log.i("Descargar", "el bucket ${e.bucket} no recibió: ${e.message}")
                sent.set(0); avoid.put(e.bucket); lastReject = e
            }
        }
    }
    private var lastReject: BucketRejected? = null

    private fun uploadTo(asked: Int, size: Long, name: String, mime: String, avoid: JSONArray) {
        var bucketId = asked
        check()
        val start = api(JSONObject().put("action", "uploadStart").put("bucket", bucketId).put("avoid", avoid)
            .put("name", name).put("size", size).put("type", mime).put("folder", "descargas"))
        // Una API que no conoce «avoid» volvería a dar el mismo
        if ((0 until avoid.length()).any { avoid.optInt(it) == start.optInt("bucket", -1) }) throw IOException(lastReject?.message ?: "el bucket no recibe el video")
        if (start.has("error")) throw IOException(start.optJSONObject("error")?.optString("message") ?: "no se pudo abrir la subida")
        // Si no cabía, la API la abrió en otro bucket: se sigue con ESE (antes se firmaban las partes con el pedido)
        bucketId = start.optInt("bucket", bucketId)
        val key = start.getString("key")
        val uploadId = start.getString("uploadId")
        val ps = start.getLong("partSize")
        uploading = true
        var completed = false
        try {
            val etags = ConcurrentHashMap<Int, String>()
            val nextPart = AtomicInteger(1)
            val urls = HashMap<Int, Pair<String, Long>>()
            fun urlOf(n: Int, fresh: Boolean): String = synchronized(urls) {
                val now = System.currentTimeMillis()
                urls[n]?.takeIf { !fresh && now - it.second < URL_TTL_MS }?.let { return it.first }
                val got = api(JSONObject().put("action", "uploadUrls").put("bucket", bucketId)
                    .put("key", key).put("uploadId", uploadId).put("from", n).put("to", n + 49))
                val arr = got.optJSONArray("urls") ?: throw IOException(got.optJSONObject("error")?.optString("message") ?: "no llegaron los enlaces de subida")
                for (j in 0 until arr.length()) urls[n + j] = arr.getString(j) to now
                urls[n]?.first ?: throw IOException("no llegó el enlace de una parte")
            }
            val errs = Collections.synchronizedList(mutableListOf<Throwable>())
            val threads = (0 until UP_CONNS).map {
                Thread({
                    try {
                        while (errs.isEmpty()) {
                            check()
                            val n = nextPart.getAndIncrement()
                            val off = (n - 1) * ps
                            awaitBytes(off + ps)
                            val fin = finalSize
                            if (fin >= 0 && off >= fin) return@Thread
                            val len = if (fin >= 0) minOf(ps, fin - off) else ps
                            etags[n] = putPart(n, off, len, ::urlOf)
                        }
                    } catch (e: Throwable) { errs.add(e); wake() }
                }, "descarga-sube").apply { start() }
            }
            threads.forEach { it.join() }
            check()
            errs.firstOrNull()?.let { throw if (it is PartFailed) BucketRejected(bucketId, it.message!!) else it }
            val parts = JSONArray()
            etags.keys.sorted().forEach { n -> parts.put(JSONArray().put(n).put(etags[n])) }
            val done = api(JSONObject().put("action", "uploadDone").put("bucket", bucketId)
                .put("key", key).put("uploadId", uploadId).put("parts", parts))
            if (done.has("error")) throw IOException(done.optJSONObject("error")?.optString("message") ?: "no se pudieron juntar las partes")
            completed = true
        } finally {
            uploading = false
            // Cancelada o falló: el bucket borra las partes ya subidas (si no, ocupan espacio sin verse). 1 subpetición
            if (!completed) runCatching {
                api(JSONObject().put("action", "uploadAbort").put("bucket", bucketId).put("key", key).put("uploadId", uploadId))
            }
        }
        // Asignarlo al título (la API comprueba que responda como video). Si falla, el archivo igual queda en el bucket
        val assign = JSONObject().put("action", "assign").put("bucket", bucketId).put("path", key)
            .put("type", job.type).put("id", job.id).put("title", job.title)
        if (job.type == "series") assign.put("season", job.season).put("episode", job.episode)
        val a = api(assign)
        if (a.has("error")) throw IOException("subido, pero no se pudo asignar (${a.optJSONObject("error")?.optString("message")}). Asígnalo a mano en /mifuente")
    }

    // Una parte al bucket con su enlace firmado (PUT), leída del archivo. Devuelve el ETag
    private fun putPart(n: Int, off: Long, len: Long, urlOf: (Int, Boolean) -> String): String {
        var tries = 0
        var fresh = false
        while (true) {
            check()
            val url = urlOf(n, fresh)
            val counted = AtomicLong()
            val body = object : RequestBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = len
                override fun writeTo(sink: BufferedSink) {
                    sent.addAndGet(-counted.getAndSet(0)) // si OkHttp lo vuelve a mandar
                    FileInputStream(tmp).use { input ->
                        val ch = input.channel
                        ch.position(off)
                        val buf = ByteArray(BUF)
                        var left = len
                        while (left > 0) {
                            check()
                            val k = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (k < 0) throw IOException("el archivo quedó corto")
                            sink.write(buf, 0, k)
                            left -= k
                            counted.addAndGet(k.toLong()); sent.addAndGet(k.toLong())
                        }
                    }
                }
            }
            val call = client.newCall(Request.Builder().url(url).put(body).build())
            calls.add(call)
            try {
                call.execute().use { r ->
                    val etag = r.header("ETag")
                    if (r.isSuccessful && etag != null) return etag
                    sent.addAndGet(-counted.getAndSet(0))
                    if (r.code() == 403) fresh = true // el enlace firmado venció: se pide otro
                    if (!r.isSuccessful && isFull(r)) throw PartFailed(FULL)
                    if (++tries > 6) throw PartFailed("el bucket rechazó una parte (HTTP ${r.code()})")
                }
            } catch (e: Cancelled) {
                throw e
            } catch (e: PartFailed) {
                throw e
            } catch (e: IOException) {
                sent.addAndGet(-counted.getAndSet(0))
                if (stopped) throw Cancelled()
                // Un bucket lleno responde y corta mientras se envía («Broken pipe»): no se alcanza a leer por qué. Se le
                // mandan 4 bytes para saberlo (si los recibe, la parte de verdad los reemplaza)
                if (bucketSaysFull(url)) throw PartFailed(FULL)
                if (++tries > 6) throw if (homeOnline()) PartFailed("se cortó la conexión con el bucket") else e
            } finally {
                calls.remove(call)
            }
            pause(tries)
        }
    }

    private fun isFull(r: Response): Boolean =
        runCatching { r.peekBody(8192).string() }.getOrDefault("").contains(Regex("cap exceeded|quota|insufficient|storage limit", RegexOption.IGNORE_CASE))
    private fun bucketSaysFull(url: String): Boolean = runCatching {
        client.newCall(Request.Builder().url(url).put(RequestBody.create(null, "test".toByteArray())).build()).execute().use { !it.isSuccessful && isFull(it) }
    }.getOrDefault(false)
    private fun homeOnline() = runCatching { dev.tvchile.app.tv.NetWatch.online(ctx) }.getOrDefault(true)

    // Llama a /v1/mifuente con la clave de la API (cuerpo JSON)
    private fun api(body: JSONObject): JSONObject {
        val url = "${job.api.trimEnd('/')}/v1/mifuente" + (if (job.key.isNotEmpty()) "?key=${enc(job.key)}" else "")
        val req = Request.Builder().url(url).post(RequestBody.create(MediaType.parse("text/plain"), body.toString())).build()
        var tries = 0
        while (true) {
            val call = Net.client.newCall(req)
            calls.add(call)
            try {
                call.execute().use { r -> return JSONObject(r.body()?.string()?.ifBlank { "{}" } ?: "{}") }
            } catch (e: IOException) {
                if (stopped && body.optString("action") != "uploadAbort") throw Cancelled()
                if (++tries > 3) throw e
            } catch (e: org.json.JSONException) {
                if (++tries > 3) throw IOException("la API respondió algo raro")
            } finally {
                calls.remove(call)
            }
            if (!stopped) pause(tries)
        }
    }

    // ---------- Guardar en el teléfono mientras baja ----------
    private fun toPhone(name: String, mime: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && testPhoneDir == null) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("no pude crear el archivo en Descargas")
            try {
                (resolver.openOutputStream(uri) ?: throw IOException("no pude escribir en Descargas")).use { copyGrowing(it) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            return "carpeta Descargas"
        }
        // Android viejo: carpeta de la app (sin pedir permisos)
        val outDir = testPhoneDir ?: ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
        val out = File(outDir, name)
        try {
            out.outputStream().use { copyGrowing(it) }
        } catch (e: Throwable) {
            out.delete(); throw e
        }
        return out.absolutePath
    }

    // Copia el archivo a medida que crece (lo bajado de corrido), hasta el final
    private fun copyGrowing(out: OutputStream) {
        // El archivo puede no existir todavía (o reabrirse desde cero si el servidor no daba partes)
        awaitBytes(1)
        var pos = 0L
        val buf = ByteArray(BUF)
        while (true) {
            check()
            val avail = awaitBytes(pos + 1)
            if (pos >= avail) { if (finalSize >= 0) return else continue }
            RandomAccessFile(tmp, "r").use { raf ->
                raf.seek(pos)
                while (pos < avail) {
                    check()
                    val k = raf.read(buf, 0, minOf(buf.size.toLong(), avail - pos).toInt())
                    if (k < 0) break
                    out.write(buf, 0, k)
                    pos += k
                    copied.set(pos)
                }
            }
        }
    }

    // ---------- Aviso con avance, velocidad y lo que falta (1 vez por segundo) ----------
    private fun tick() {
        val es = Locale("es", "CL")
        val gotHist = ArrayDeque<Pair<Long, Long>>()
        val sentHist = ArrayDeque<Pair<Long, Long>>()
        fun rate(h: ArrayDeque<Pair<Long, Long>>, now: Long, v: Long): Double {
            h.addLast(now to v)
            while (h.size > 2 && now - h.first().first > 6000) h.removeFirst()
            val (t0, v0) = h.first()
            return if (now > t0) (v - v0) * 1000.0 / (now - t0) else 0.0
        }
        fun speed(bps: Double) = String.format(es, "%.1f MB/s", bps / 1048576.0)
        fun left(bytes: Long, bps: Double): String {
            if (bps < 1024 || bytes <= 0) return ""
            val s = (bytes / bps).toLong()
            return " · quedan " + when {
                s < 60 -> "$s s"
                s < 3600 -> "${(s + 59) / 60} min"
                else -> "${s / 3600} h ${(s % 3600) / 60} min"
            }
        }
        try {
            while (!stopped) {
                Thread.sleep(1000)
                if (stopped) break
                val now = System.currentTimeMillis()
                val g = got.get()
                val gr = rate(gotHist, now, g)
                val s = sent.get()
                val sr = rate(sentHist, now, s)
                val fin = finalSize
                val total = if (fin >= 0) fin else totalGuess
                val lines = ArrayList<String>()
                var pct = -1
                if (fin < 0) {
                    val dp = when {
                        segsTotal > 0 -> segsDone * 100 / segsTotal
                        total > 0 -> (minOf(g, total) * 100 / total).toInt()
                        else -> -1
                    }
                    pct = dp
                    val rest = if (total > 0) left(total - minOf(g, total), gr) else ""
                    lines.add("Bajando ${job.label}" + (if (dp >= 0) ": $dp%" else "") + " · " + speed(gr) + rest)
                }
                if (job.toBucket && (uploading || fin >= 0) && total > 0) {
                    val up = (minOf(s, total) * 100 / total).toInt()
                    val rest = if (fin >= 0) left(fin - s, sr) else ""
                    lines.add("Subiendo a tu fuente: $up% · " + speed(sr) + rest)
                    if (fin >= 0) pct = up
                } else if (job.toBucket && fin >= 0) {
                    lines.add(if (s > 0) "Terminando la subida a tu fuente…" else "Preparando la subida a tu fuente…")
                }
                if (job.toPhone && fin >= 0 && !job.toBucket) {
                    val cp = if (fin > 0) (minOf(copied.get(), fin) * 100 / fin).toInt() else 100
                    lines.add("Guardando en el teléfono: $cp%")
                    pct = cp
                }
                if (lines.isNotEmpty()) status(lines.joinToString("\n"), pct)
            }
        } catch (e: InterruptedException) {
        }
    }

    // ---------- HTTP y utilidades ----------
    // `raw`: los bytes tal cual (video: el largo y el rango son del archivo). Las listas sí van comprimidas (las de Vimeos
    // pesan 384 KB sin comprimir y 4 KB comprimidas)
    private fun req(url: String, range: String?, raw: Boolean = true): Request = Request.Builder().url(url).apply {
        header("User-Agent", job.ua)
        job.headers.forEach { (k, v) -> if (!k.equals("Range", true) && !k.equals("User-Agent", true) && !k.equals("Accept-Encoding", true)) header(k, v) }
        range?.let { header("Range", it) }
        if (raw) header("Accept-Encoding", "identity")
    }.build()

    private fun getBytes(url: String, off: Long, len: Long, raw: Boolean = true): ByteArray {
        var tries = 0
        while (true) {
            check()
            val call = client.newCall(req(url, if (len >= 0) "bytes=$off-${off + len - 1}" else null, raw))
            calls.add(call)
            try {
                call.execute().use { r ->
                    val code = r.code()
                    if (code in 200..299) return r.body()!!.bytes()
                    if (code == 403 || code == 401) throw IOException("el enlace venció, vuelve a tocar Descargar")
                    if (++tries > TRIES) throw IOException("HTTP $code")
                }
            } catch (e: Cancelled) {
                throw e
            } catch (e: IOException) {
                if (stopped) throw Cancelled()
                if (e.message?.contains("venció") == true || ++tries > TRIES) throw e
            } finally {
                calls.remove(call)
            }
            pause(tries)
        }
    }

    private fun getText(url: String) = String(getBytes(url, 0, -1, raw = false))

    private fun pause(tries: Int) {
        if (testFastRetry) { check(); sleep(50); return }
        val until = System.currentTimeMillis() + 10 * 60_000L
        while (!online() && System.currentTimeMillis() < until) { check(); sleep(2000) }
        val wait = minOf(30_000L, 2000L * tries.coerceAtLeast(1))
        var waited = 0L
        while (waited < wait) { check(); if (ignoringRange) throw RangeIgnored(); sleep(250); waited += 250 }
    }

    private fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { throw Cancelled() } }

    private fun online(): Boolean = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    private fun rangeStart(cr: String): Long? = cr.trim().removePrefix("bytes").trim().substringBefore('-').trim().toLongOrNull()

    // "largo@desde" (#EXT-X-BYTERANGE) → largo y desde (null: sigue al trozo anterior)
    private fun parseRange(v: String): Pair<Long, Long?>? {
        val p = v.trim().trim('"').split('@')
        val len = p[0].trim().toLongOrNull() ?: return null
        return len to p.getOrNull(1)?.trim()?.toLongOrNull()
    }

    private fun hexIv(v: String): ByteArray? {
        val hex = v.removePrefix("0x").removePrefix("0X")
        if (hex.length < 32) return null
        return ByteArray(16) { i -> ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte() }
    }

    // Sin IV en la lista: el número de secuencia del trozo en 16 bytes
    private fun seqIv(seq: Long): ByteArray {
        val b = ByteArray(16)
        for (i in 0 until 8) b[15 - i] = (seq shr (8 * i)).toByte()
        return b
    }

    private fun attr(line: String, name: String): String? =
        Regex("(?:^|[:,])$name=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
            ?: Regex("(?:^|[:,])$name=([^,\\s\"]+)").find(line)?.groupValues?.get(1)

    private fun resolve(base: String, ref: String): String =
        if (ref.startsWith("http://") || ref.startsWith("https://")) ref else URL(URL(base), ref).toString()

    private fun extOfUrl(u: String): String {
        val path = u.substringBefore('?').substringBefore('#').lowercase()
        return Regex("\\.(mkv|mp4|m4v|webm|mov|avi|ts|m2ts)$").find(path)?.value ?: ""
    }

    private fun contentExt(type: String?): String? = when (type?.substringBefore(';')?.trim()?.lowercase()) {
        "video/mp4" -> ".mp4"; "video/x-matroska", "application/x-matroska" -> ".mkv"
        "video/webm" -> ".webm"; "video/mp2t" -> ".ts"; "video/quicktime" -> ".mov"; else -> null
    }

    private fun mimeOf(ext: String) = when (ext) {
        ".mkv" -> "video/x-matroska"; ".webm" -> "video/webm"; ".ts" -> "video/mp2t"
        ".mov" -> "video/quicktime"; ".avi" -> "video/x-msvideo"; else -> "video/mp4"
    }

    private fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").replace(Regex("\\s+"), " ").trim().take(120).ifEmpty { "video" }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
