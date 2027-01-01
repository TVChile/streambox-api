package dev.tvchile.app

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

// Minutos de video bajados por adelantado AL DISCO (1.9.195, pedido del usuario 17-11: «hay fuentes que aún se pegan
// mucho, debe descargar más minutos del video por adelantado»). El reproductor guarda en memoria como mucho 48 MB
// (~40 s de un 1080p): con un servidor lento eso se acababa y se trababa. Ahora, mientras se ve, un solo hilo de
// prioridad baja baja de corrido los trozos siguientes (HLS) o los bytes siguientes (archivo MP4/MKV/TS) hasta 5 min
// por delante de lo que se está viendo, al caché de disco (`cacheDir/vstart`, el mismo del comienzo guardado), y el
// reproductor los lee de ahí (VideoStart.wrap). No gasta memoria; el disco se recicla solo (los más viejos se borran).
// Una conexión, empezando donde termina lo que el reproductor ya tiene en memoria (no baja dos veces lo mismo).
// NUNCA para Nuve+ (REGLA 4: sin bajar por adelantado), torrents ni En vivo. Consumo: 0 API; los mismos datos que se
// verían (solo se pierde lo adelantado si se sale antes).
// 1.9.207 (pedido del usuario 18-11: «que no se pegue, como YouTube: mientras ves o pausas va otra barra precargando
// el video futuro, e incluso puede cargar todo el video»): con wifi o cable baja el video ENTERO por adelantado (si cabe
// en el caché, que ahora crece con el espacio libre del equipo: VideoStart.totalBytes, hasta 6 GB, nunca bajando de
// 1 GB libre); con datos móviles sigue con 5 min. Sigue bajando también en pausa. Lo ya visto que quedó más de 2 min
// atrás se borra del caché (deja lugar para lo que viene). La barra del reproductor muestra hasta dónde está bajado
// (`readyMs`, la 2.ª barra), como YouTube. Consumo: 0 API; datos: los del video (si se sale antes, lo bajado de más).
// 1.9.208 (pedido del usuario 18-11: «Nuve+ igual debe hacerlo pero menos agresivo, más normal»): modo TRANQUILO
// (`gentle`), solo para Nuve+, como un reproductor normal: hasta 3 min por delante (nunca el video entero), una sola
// conexión (sin partes en paralelo ni pedidos de respaldo), con el mismo agente que el reproductor, de a 16 MB y SOLO
// cuando el reproductor no está bajando (así nunca hay dos conexiones a la vez). 0 pedidos a la cuenta de Nuve+: todo
// sale del servidor de video (CDN) con el enlace que ya se está viendo (REGLA 4).
class ReadAhead(private val ctx: Context, private val url: String, private val hls: Boolean, private val headers: Map<String, String>, private val ua: String,
                private val gentle: Boolean = false,
                // 1.9.248: trozos que el reproductor ya está bajando por su cuenta (HlsPrefetcher): no se bajan dos veces
                private val busy: (String) -> Boolean = { false }) {
    companion object {
        private const val TAG = "ReadAhead"
        const val AHEAD_MS = 5 * 60_000L // hasta 5 min por delante de lo que se ve
        private const val DIRECT_CHUNK_FAST = 4L * 1024 * 1024
        private const val GENTLE_AHEAD_MS = 3 * 60_000L // Nuve+: 3 min por delante, como un reproductor normal
        // 12-12 (el usuario: «Nuve+ se pega mucho»; reportes: se pega a los 1–3 s de partir, 13–47 s, y después sigue
        // bien): el adelanto tranquilo podía empezar un pedazo de 16 MB antes de la 1.ª imagen o en un instante en que el
        // reproductor no bajaba, y no lo soltaba cuando el reproductor volvía a necesitar video: DOS conexiones al mismo
        // servidor lento (cdn2.latinostreams.xyz, 89–261 kb/s al partir) peleándose el internet justo al empezar, y en
        // contra de la REGLA 4 («una sola conexión a la vez»). Ahora: de a 4 MB, solo con la imagen a la vista y el
        // reproductor con 30 s guardados, y el pedazo se corta al instante si el reproductor vuelve a bajar (progress)
        private const val GENTLE_CHUNK = 4L * 1024 * 1024
        private const val GENTLE_CUSHION_MS = 30_000L
        private const val BEHIND_MS = 2 * 60_000L // lo visto hace más de 2 min se borra
        private const val MARGIN_BYTES = 300L * 1024 * 1024 // el caché nunca se llena hasta el borde
        private const val MIN_FREE_BYTES = 1L * 1024 * 1024 * 1024 // con menos de 1 GB libre en el equipo se borra lo de otras películas y baja solo 5 min
        private const val HARD_FREE_BYTES = 350L * 1024 * 1024 // con menos de esto no baja nada
        @androidx.annotation.VisibleForTesting @Volatile internal var testFree: Long? = null
        // 1.9.254 (el usuario: «se sigue pegando caleta»; reportes de Vidara: cada conexión entrega 1,3–3,5 Mb/s aunque
        // la casa tenga 40–68 Mb/s, y un 1080p pide ~3–4,5): los trozos HLS se bajan VARIOS A LA VEZ (cada uno por su
        // conexión), no de a uno. Nuve+ (modo tranquilo) sigue de a uno
        const val HLS_PARALLEL = 4
        // 1.9.274 (el usuario: «hay fuentes que todavía se pegan harto»; reportes: Vidara de GnulaHD entrega 1–2 Mb/s POR
        // CONEXIÓN con un video de 5 Mb/s y la casa con 30–68 Mb/s): si cada conexión rinde poco, se abren más a la vez
        // (hasta 8) para ir con margen (2,5 veces lo que pide el video)
        const val HLS_PARALLEL_MAX = 8
        // 1.9.279: con menos de esto cargado en el reproductor, el adelanto baja de a un trozo (ver stepHls)
        const val LOW_BUFFER_MS = 25_000L
        private const val SHY_START = 4 // Vidara: antes de la 1.ª imagen (cada trozo tarda 3–6 s en empezar a llegar)
        private const val WIDE_AHEAD = 4
        private const val CALM_READY_MS = 120_000L
        private const val FULL_PCT = 80 // % de la memoria de la app
        // 01-01-2027: equipo débil con esto listo por delante: el adelanto baja al doble de lo que se ve (ver pace)
        private const val PACE_READY_MS = 30_000L
        // 1.9.345 (04-12, pedido del usuario: «todas las fuentes al 100% en equipos flojos e internet lento»; reportes:
        // GnulaHD/Vidara con un video de 5 Mb/s se quedaba bajando de a 1 trozo —bajando=1— y nunca medía la velocidad de
        // una conexión para subir a varias: círculo vicioso). Con un video PESADO (≥ 3 Mb/s), aunque no se haya medido
        // todavía, se abren varias conexiones ya; los videos livianos (videoapi.la ~1,2 Mb/s) siguen de a uno hasta medir.
        const val HEAVY_BYTES_PER_MS = 3_000_000.0 / 8 / 1000 // 3 Mb/s en bytes por ms (~375)

        // 1.9.274: trozos que el adelanto está bajando AHORA. Si el reproductor llega a uno de ellos, espera a que termine
        // (va adelantado) y lo lee del disco, en vez de pedirlo otra vez desde cero por otra conexión (con servidores
        // lentos por conexión eran dos bajadas del mismo trozo y la del reproductor partía de cero)
        private val fetching = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CountDownLatch>()
        @androidx.annotation.VisibleForTesting @Volatile internal var testTight: Boolean? = null // pruebas: «falta espacio»

        /** [got]: cuánto hay bajado; si en 4 s no llegó nada más (conexión muerta), no se espera y lo pide el reproductor. */
        fun awaitIfFetching(uri: String, maxMs: Long, got: () -> Long = { -1 }) {
            val f = fetching[uri] ?: return
            if (WholeStream.active(uri) || SegShare.active(uri)) return // 31-12: el reproductor lee lo que ya llegó de ese mismo trozo
            val end = System.nanoTime() + maxMs * 1_000_000; var last = got(); var at = System.nanoTime()
            while (System.nanoTime() < end) {
                if (runCatching { f.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(true)) return
                val now = got(); if (now != last) { last = now; at = System.nanoTime() } else if (now >= 0 && System.nanoTime() - at > 4_000_000_000L) return
            }
        }
    }

    /** La app quedó atrás: primero se baja lo que solo tiene el reproductor en su memoria. */
    @Volatile var away = false
        set(v) { field = v; if (v) synchronized(wake) { wake.notifyAll() } }
    /** El mismo enlace otra vez: la barra parte en lo que ya había hasta que se cuente de nuevo. */
    fun seed(ms: Long) { readyMs = ms }
    /** Al volver a la app: lo que venía en camino se corta (la conexión murió) y se pide de nuevo. */
    fun wakeUp() { inflight.values.forEach { it.first.cancel() }; inflight.keys.forEach { fetching.remove(it)?.countDown() }; synchronized(wake) { wake.notifyAll() } }

    /** Hasta dónde (ms) está bajado de corrido desde lo que se ve: la 2.ª barra del reproductor. */
    @Volatile var readyMs = 0L
        private set
    // HLS: bytes y duración de lo bajado (para saber cuántos minutos caben en el caché)
    // (por lista: el video y el audio aparte suman su peso)
    private val wrote = ConcurrentHashMap<String, LongArray>()
    private var lastClean = 0L

    private val http = OkDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(8000).setReadTimeoutMs(15000).setDefaultRequestProperties(headers).setGate(if (gentle) -1 else 1)
    // 1.9.201: los trozos HLS por partes con pedido de respaldo (ParallelHttpDataSource): un trozo que se queda
    // goteando (videoapi.la, 1 de cada 5) ya no frena el adelanto 10–25 s. Sin trozos por adelantado propios
    // (`noPrefetch` no conoce listas): este hilo ya va trozo por trozo
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(4, Bg.factory("adelanto-parte", android.os.Process.THREAD_PRIORITY_LOWEST))
    // 1.9.254: los trozos que se están bajando a la vez (dirección → (escritor, inicio en ms))
    private val inflight = ConcurrentHashMap<String, Pair<CacheWriter, Long>>()
    val inflightCount get() = inflight.size
    private val segPool = java.util.concurrent.Executors.newFixedThreadPool(if (gentle) 1 else HLS_PARALLEL_MAX, Bg.factory("adelanto-trozo", android.os.Process.THREAD_PRIORITY_LOWEST))
    private val noPrefetch = HlsPrefetcher()
    private val chunk = if (gentle) GENTLE_CHUNK else DIRECT_CHUNK_FAST
    @Volatile private var playerLoading = false
    private val ds = CacheDataSource.Factory().setCache(VideoStart.cache(ctx)).setUpstreamDataSourceFactory(
        if (hls && !gentle) androidx.media3.datasource.DataSource.Factory { ParallelHttpDataSource(ua, headers, pool, noPrefetch, http.createDataSource(), prio = 1) } else http)

    // HLS: las listas de trozos que el reproductor está usando (dirección → [(trozo, inicio en ms)]); se queda con las
    // 2 más recientes (video y, si va aparte, el audio): un cambio de calidad reemplaza la del video
    private class Seg(val uri: String, val startMs: Long, val durMs: Long)
    private val lists = ConcurrentHashMap<String, List<Seg>>()
    private val order = ArrayDeque<String>()
    @Volatile private var positionMs = 0L
    @Volatile private var bufferedMs = 0L
    @Volatile private var durationMs = 0L
    @Volatile private var stopped = false
    private var length = -1L
    private var asks = 0; private var askedAt = 0L
    // 1.9.202: lo que se está bajando ahora (para dejarlo si se salta lejos) y hasta cuándo se le cede la conexión
    // al reproductor tras un salto
    @Volatile private var writer: CacheWriter? = null
    @Volatile private var writingMs = -1L
    @Volatile private var pauseUntil = 0L
    private val wake = Object()
    private val thread = BgThread({ loop() }, "adelanto").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }

    fun start() { thread.start() }
    @Volatile private var firstFrame = false
    /** El reproductor ya muestra imagen: recién ahí empieza a bajar por adelantado. */
    fun onFirstFrame() { firstFrame = true; synchronized(wake) { wake.notifyAll() } }
    fun stop() { stopped = true; thread.interrupt(); inflight.keys.forEach { fetching.remove(it)?.countDown() }; inflight.values.forEach { it.first.cancel() }; segPool.shutdownNow(); pool.shutdownNow(); noPrefetch.shutdown() }

    @Volatile private var lastLoadingNs = 0L // Nuve+: la última vez que el reproductor estaba bajando (no se le pisa; reloj real)
    @Volatile private var knownBps = 0.0 // bytes/ms que pide el video según el reproductor (del manifiesto, al instante)

    /** Lo avisa el reproductor a cada rato: dónde va, hasta dónde tiene en memoria, cuánto dura y qué bitrate pide. */
    fun progress(position: Long, buffered: Long, duration: Long, loading: Boolean = false, bitrate: Long = 0) {
        positionMs = position; bufferedMs = buffered; durationMs = duration; playerLoading = loading
        // Nuve+ (12-12): el reproductor necesita video otra vez → el adelanto suelta su conexión YA (una a la vez)
        if (gentle && loading) { lastLoadingNs = System.nanoTime(); writer?.cancel(); inflight.values.forEach { it.first.cancel() } }
        if (bitrate > 0) knownBps = bitrate / 8.0 / 1000.0
    }

    /** Nuve+ en HLS: los trozos salen de la lista que ya tiene el reproductor (sin pedirla otra vez). */
    @Synchronized fun onSegments(key: String, segs: List<Triple<String, Long, Long>>) {
        if (segs.isEmpty() || lists[key]?.size == segs.size) return
        lists[key] = segs.map { Seg(it.first, it.second, it.third) }
        order.remove(key); order.addLast(key)
        while (order.size > 2) lists.remove(order.removeFirst())
    }

    /**
     * Salto lejos (1.9.202): lo que se bajaba para el punto viejo se deja (si no sirve para el nuevo) y se esperan
     * 4 s antes de seguir, así el reproductor tiene toda la conexión para partir en el punto nuevo.
     */
    fun onSeek(target: Long) {
        positionMs = target; bufferedMs = target
        pauseUntil = android.os.SystemClock.elapsedRealtime() + 4_000
        val w = writingMs
        if (w >= 0 && (w < target - 10_000 || w >= target + AHEAD_MS)) writer?.cancel()
        for ((_, job) in inflight) if (job.second < target - 10_000 || job.second >= target + AHEAD_MS) job.first.cancel()
        synchronized(wake) { wake.notifyAll() }
    }

    /** Una lista de trozos que el reproductor acaba de leer (o pidió un trozo de ella). */
    @Synchronized fun onPlaylist(uri: String, text: String) {
        if (!text.contains("#EXTINF") || text.contains("#EXT-X-BYTERANGE")) return
        val base = runCatching { URL(uri) }.getOrNull() ?: return
        var t = 0L
        var dur = 0L
        val segs = ArrayList<Seg>()
        for (line in text.lineSequence().map { it.trim() }) {
            when {
                line.startsWith("#EXTINF:") -> dur = ((line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0) * 1000).toLong()
                line.isNotEmpty() && !line.startsWith("#") -> { runCatching { URL(base, line).toString() }.getOrNull()?.let { segs.add(Seg(it, t, dur)) }; t += dur }
            }
        }
        if (segs.isEmpty()) return
        // 29-12: la lista queda en el disco: al volver a abrir el mismo enlace, los trozos tienen la MISMA dirección (varios
        // servidores ponen una clave nueva en cada lista) y lo ya bajado se reconoce
        if (!gentle && text.contains("#EXT-X-ENDLIST")) runCatching { segPool.execute {
            VideoStart.saveList(ctx, uri, text)
            // Lo que ya estaba en el disco dice cuánto pesa el video (cuántos minutos caben) sin tener que bajar nada antes
            if (!wrote.containsKey(uri)) {
                var b = 0L; var d = 0L
                for (sg in segs) if (sg.durMs > 0 && cached(sg.uri)) { b += VideoStart.cache(ctx).getCachedBytes(sg.uri, 0, Long.MAX_VALUE); d += sg.durMs }
                if (d > 0) wrote.putIfAbsent(uri, longArrayOf(b, d))
            }
        } }
        lists[uri] = segs
        order.remove(uri); order.addLast(uri)
        while (order.size > (if (activeKnown) 4 else 2)) lists.remove(order.removeFirst())
    }

    // 29-12 (el usuario con «Zootopia 2»: «no se ve la precarga»): el reproductor lee primero la lista de UNA calidad y después la de
    // la que va a mostrar. Las dos quedaban aquí como si fueran video y audio: se bajaba la película en dos calidades y la 2.ª barra
    // contaba solo lo que tenían ambas. [now] es la calidad que se ve; las demás de [variants] se sueltan
    @Volatile private var activeKnown = false
    @Synchronized fun onVariant(now: String, variants: Collection<String>): Boolean {
        if (!lists.containsKey(now) || now !in variants) return false
        activeKnown = true
        for (k in lists.keys.toList()) if (k != now && k in variants) {
            lists.remove(k)?.forEach { inflight[it.uri]?.first?.cancel() }
            order.remove(k)
        }
        return true
    }

    // Poco espacio en el equipo (29-12): antes, con menos de 1 GB libre, el adelanto se detenía del todo aunque ese espacio lo ocupara
    // lo bajado de OTRAS películas. Ahora se borra eso primero (lo más antiguo) y, si igual queda poco, sigue con 5 min por delante
    @Volatile private var scarce = false
    private var roomAt = 0L
    private fun makeRoom(): Boolean {
        val free = testFree ?: VideoStart.freeBytes(ctx)
        scarce = free < MIN_FREE_BYTES
        if (!scarce) return true
        val now = System.nanoTime() / 1_000_000
        if (roomAt == 0L || now - roomAt > 10_000) {
            roomAt = now
            val mine = HashSet<String>().apply { add(url); for (l in lists.values.toList()) for (s in l) add(s.uri); addAll(lists.keys) }
            val cache = VideoStart.cache(ctx)
            if (!hls || lists.isNotEmpty()) for ((k, _) in cache.keys.toList().filter { it !in mine }.map { k -> k to (cache.getCachedSpans(k).maxOfOrNull { it.lastTouchTimestamp } ?: 0L) }.sortedBy { it.second }) {
                if ((testFree ?: VideoStart.freeBytes(ctx)) > MIN_FREE_BYTES + MARGIN_BYTES) break
                if (cache.getCachedBytes(k, 0, Long.MAX_VALUE) > 64 * 1024) runCatching { cache.removeResource(k) } // las listas pesan nada y sirven
            }
        }
        return free > HARD_FREE_BYTES
    }

    private fun loop() {
        try {
            // 1.9.274: parte al tiro (los reportes: con Vidara el primer trozo tardaba hasta 9 s por UNA conexión y el
            // adelanto esperaba la primera imagen). Hasta que se ve la imagen, solo 2 trozos a la vez y siempre DESPUÉS de
            // lo que pide el reproductor (no le pelea esos); con la imagen, todos los que hagan falta
            Thread.sleep(300)
            while (!stopped) {
                val rest = pauseUntil - android.os.SystemClock.elapsedRealtime()
                if (rest > 0) { synchronized(wake) { wake.wait(rest) }; continue }
                // Nuve+: solo cuando el reproductor no está bajando (una conexión a la vez)
                // 1.9.274: sin el freno de la 1.9.272 («si el reproductor tiene menos de 12 s, esperar»): en los servidores
                // lentos por conexión (Vidara) eso es SIEMPRE, y justo ahí bajar varios trozos a la vez es lo que alcanza
                // Nuve+ (12-12): además, solo con la imagen a la vista y 30 s guardados en el reproductor
                val gentleWait = gentle && (playerLoading || !firstFrame || bufferedMs - positionMs < GENTLE_CUSHION_MS ||
                    (lastLoadingNs != 0L && System.nanoTime() - lastLoadingNs < 1_500_000_000L))
                val did = if (gentleWait || hold() || !makeRoom()) false
                    else if (hls) stepHls() else if (firstFrame || gentle) stepDirect() else false // archivo: el mismo archivo que baja el reproductor, recién con la imagen
                runCatching { updateReady(); cleanBehind() }
                if (!did) synchronized(wake) { wake.wait(if (gentle) 1000 else (maxOf(if (calm()) restUntil else 0L, if (paced()) paceUntil else 0L) - System.nanoTime() / 1_000_000).let { if (it in 1..2000) it else 2000 }) }
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) { Log.w(TAG, "adelanto detenido: ${e.message}") }
    }

    // Cuánto por delante: con datos móviles 5 min; con wifi o cable todo lo que quepa en el caché (el video entero)
    private fun aheadMs(bytesPerMs: Double): Long {
        if (gentle) return GENTLE_AHEAD_MS
        if (!VideoStart.unmetered(ctx) || scarce) return AHEAD_MS
        if (bytesPerMs <= 0) return AHEAD_MS // aún no se sabe cuánto pesa: primero 5 min
        val budget = VideoStart.totalBytes - MARGIN_BYTES
        return maxOf(AHEAD_MS, (budget / bytesPerMs).toLong())
    }

    // Cuánto rinde UNA conexión (bytes por ms, promedio que se va moviendo) y cuántas abrir a la vez para ir con margen
    @Volatile private var connRate = 0.0
    private val shy = ParallelHttpDataSource.isCrowdShy(headers)
    private fun noteRate(r: Double) { connRate = if (connRate <= 0) r else connRate * 0.7 + r * 0.3 }
    private fun parallel(needDirect: Double = 0.0): Int {
        val need = maxOf(hlsBytesPerMs(), knownBps, needDirect) // bytes de video (y audio) por ms de película (medido o del manifiesto)
        val per = connRate
        if (need <= 0 || per <= 0) return HLS_PARALLEL
        return kotlin.math.ceil(need * 2.5 / per).toInt().coerceIn(HLS_PARALLEL, HLS_PARALLEL_MAX)
    }

    // 1.9.282 (el usuario: «Gnula se pega»; reportes de «Las Mejores», servidor de Vidara: 1080p de 5 Mb/s y ~1,5 Mb/s
    // por conexión, con el adelanto bajando de a UN trozo por la regla de la 1.9.279 → un trozo tardó 24 s y se trabó):
    // con poco cargado se bajan los trozos MÁS CERCANOS, pero tantos a la vez como hagan falta para ir 1,5 veces más
    // rápido que el video según lo que rinde UNA conexión. videoapi.la (una conexión rinde más que el video) sigue de a
    // uno, como pidió la 1.9.279; Vidara/GnulaHD (servidor que limita cada conexión) baja ~4–6 cercanos a la vez
    private fun lowParallel(needDirect: Double = 0.0): Int {
        val need = maxOf(hlsBytesPerMs(), knownBps, needDirect)
        val per = connRate
        // Aún no se midió una conexión: si el video es PESADO (servidor que limita cada conexión, como GnulaHD/Vidara)
        // se abren varias YA, sin esperar; si es liviano (videoapi.la), de a uno hasta medir (1.9.279).
        if (per <= 0) return if (need >= HEAVY_BYTES_PER_MS) HLS_PARALLEL else 1
        if (need <= 0) return 1
        return kotlin.math.ceil(need * 1.5 / per).toInt().coerceIn(1, parallel(needDirect))
    }

    private fun hlsBytesPerMs(): Double = lists.keys.sumOf { k -> wrote[k]?.let { if (it[1] > 0) it[0].toDouble() / it[1] else 0.0 } ?: 0.0 }

    // HLS: el siguiente trozo que falta entre lo que el reproductor ya tiene y lo que cabe por delante
    private fun stepHls(): Boolean {
        // Antes de la primera imagen se dejan los primeros ~12 s al reproductor (y a su adelantador en memoria)
        val from = maxOf(bufferedMs, positionMs) + (if (!firstFrame && !gentle) 12_000L else 0L)
        val until = positionMs + aheadMs(hlsBytesPerMs())
        // 1.9.279 (el usuario: «videoapi.la se pega siempre al inicio»; reportes: trabadas a los 3–30 s, con 0,1 s cargado y
        // 4–6 trozos del adelanto bajando a la vez, mientras el trozo que el reproductor necesitaba tardaba 23 s): con POCO
        // video cargado, el adelanto baja de a UN trozo (el más cercano) y el resto del internet queda para el que se
        // necesita ya; con margen (≥ LOW_BUFFER_MS), varios a la vez como siempre. No es el freno quitado en la 1.9.274
        // (ahí no bajaba NADA): uno sigue bajando siempre
        val low = bufferedMs - positionMs < LOW_BUFFER_MS
        // 07-12: servidor que castiga muchas conexiones a la vez (Vidara): el adelanto va de a UN trozo, en orden (de a
        // uno rinde más que 8 a la vez; ver ParallelHttpDataSource.isCrowdShy)
        // 26-12: ese «castigo» era la conexión HTTP/2 compartida (ver isCrowdShy). 31-12: de 4 a 8 según lo que rinde cada una (más los del reproductor
        // y los 3 que siguen). En modo ancho las partes de todos los trozos comparten 16 conexiones: 4 trozos bastan para llenarlas. Un
        // servidor que pidió calma (403/429/503), 1 por 3 min
        val segHost = lists.values.firstOrNull()?.firstOrNull()?.uri?.let { android.net.Uri.parse(it).host }
        val room = if (gentle) 1 else HostGate.room(segHost, playerLoading) // 29-12: lo que acepta el servidor, dejándole una al reproductor
        val max = minOf(room, if (gentle || calm() || paced() || full() || ParallelHttpDataSource.isCool(segHost)) 1 else if (!firstFrame) (if (shy) SHY_START else 2) else if (shy) parallel()
            else if (ParallelHttpDataSource.isWide(segHost, headers)) WIDE_AHEAD else if (low) lowParallel() else parallel())
        // Poco cargado y más descargas en camino que las que hacen falta: se cortan las más lejanas y quedan las más
        // cercanas. Lo que alcanzaron a bajar queda en el disco y se retoma desde ahí
        if (low && firstFrame && !gentle && inflight.size > max) {
            inflight.entries.sortedBy { it.value.second }.drop(max).forEach { it.value.first.cancel() }
        }
        var launched = false
        // 29-12: el hueco de lo que solo está en la memoria del reproductor se llena apenas hay 2 min listos por delante o si la app
        // quedó atrás (antes recién con TODO lo demás bajado: si no cabía entera, nunca)
        if (inflight.size < max && (away || readyMs - positionMs > 120_000) && fillGap()) nearGap(from)?.let { launch(it); launched = true }
        // Los trozos que faltan más cercanos entre todas las listas (video y audio avanzan juntos), varios a la vez
        while (inflight.size < max && !stopped) {
            val (key, next) = lists.entries.toList().mapNotNull { (k, segs) ->
                segs.firstOrNull { it.startMs >= from && it.startMs < until && !inflight.containsKey(it.uri) && !cached(it.uri) && !busy(it.uri) && !gaveUp(it.uri) }?.let { k to it }
            }.minByOrNull { it.second.startMs } ?: break
            launch(next, key)
            launched = true
        }
        // 29-12 («al salirme de la app y volver se perdió la precarga»): lo que el reproductor bajó él mismo está solo en su
        // memoria: al volver a abrir quedaba un hueco justo donde se iba y la barra no mostraba nada de lo que seguía. Cuando
        // ya no falta nada por delante, se baja también ese tramo (de a uno; solo con wifi o cable)
        if (!launched && inflight.isEmpty() && fillGap()) {
            val seg = lists.values.toList().mapNotNull { segs ->
                segs.firstOrNull { it.startMs + it.durMs > positionMs && it.startMs < until && !cached(it.uri) && !busy(it.uri) && !gaveUp(it.uri) }
            }.minByOrNull { it.startMs }
            if (seg != null) { launch(seg); launched = true }
        }
        // Con trozos en camino no se espera los 2 s de siempre: se despierta apenas termine uno
        return launched
    }

    private fun nearGap(until: Long) = lists.values.toList().mapNotNull { segs ->
        segs.firstOrNull { it.startMs + it.durMs > positionMs && it.startMs < until && !inflight.containsKey(it.uri) && !cached(it.uri) && !busy(it.uri) && !gaveUp(it.uri) }
    }.minByOrNull { it.startMs }

    // 30-12 (TV box de Entel congelada, con la memoria llena): en un equipo débil, con 2 min listos en el disco y el reproductor con
    // margen, el adelanto va de a UN trozo y descansa lo mismo que tardó en bajarlo: igual baja la película entera, sin quitarle el
    // procesador a la pantalla. Y en cualquier equipo, con la memoria casi llena baja de a poco (salvo que al video le falte)
    private val weak by lazy { dev.tvchile.app.tv.LiveLight.weakDevice(ctx) || FrameWatch.slowUi(ctx) }
    @androidx.annotation.VisibleForTesting internal var testWeak: Boolean? = null
    @androidx.annotation.VisibleForTesting internal var testMem: Int? = null
    @Volatile private var restUntil = 0L
    private fun calm() = (testWeak ?: weak) && firstFrame && bufferedMs - positionMs >= 15_000L && readyMs - positionMs >= CALM_READY_MS
    private fun full() = firstFrame && bufferedMs - positionMs >= 10_000L && (testMem ?: MemWatch.usedPct()) >= FULL_PCT
    // Llena: uno cada 3 s (nunca detenido del todo: lo ocupado puede ser basura que Android todavía no limpia)
    private fun hold(): Boolean = (System.nanoTime() / 1_000_000).let { now -> if (full()) inflight.isNotEmpty() || now < endedAt + 3_000 else calm() && now < restUntil || paced() && now < paceUntil }
    // 01-01-2027 (TV box de Entel: «comenzó con tirones… por memoria o procesador»): bajaba la película lo más rápido que daba el
    // internet (22 Mb/s, 5 veces lo que pide) justo cuando recién partía: descifrar y escribir todo eso le quitaba el procesador
    // al video. En un equipo débil, con 15 s en el reproductor y 30 s por delante, baja de a un trozo y al DOBLE de lo que se ve:
    // la película igual queda entera en el disco en la mitad de su duración, y con menos de eso listo va a toda marcha como siempre
    @Volatile private var paceUntil = 0L
    private fun paced() = (testWeak ?: weak) && !gentle && firstFrame && bufferedMs - positionMs >= 15_000L && readyMs - positionMs >= PACE_READY_MS
    private fun notePace(t0: Long, mediaMs: Long) { paceUntil = if (!paced()) 0L /* lo bajado a toda marcha no cuenta como deuda */ else maxOf(paceUntil, t0) + (mediaMs / testPace / lists.size.coerceAtLeast(1)).toLong().coerceIn(0, 15_000) }
    @androidx.annotation.VisibleForTesting internal var testPace = 2.0
    @Volatile private var endedAt = 0L

    // Baja un trozo HLS entero al disco, por su propia conexión
    private fun launch(next: Seg, key: String? = null) {
        val w = CacheWriter(ds.createDataSource(), DataSpec.Builder().setUri(next.uri).build(), null, null)
        inflight[next.uri] = w to next.startMs
        fetching[next.uri] = java.util.concurrent.CountDownLatch(1)
        runCatching { segPool.execute {
            try {
                val t0 = System.nanoTime() / 1_000_000 // reloj que corre también en las pruebas
                val ok = runCatching { w.cache() }.onFailure { if (it !is java.io.InterruptedIOException && it !is InterruptedException) noteFail(next.uri) }.isSuccess
                val got = VideoStart.cache(ctx).getCachedBytes(next.uri, 0, Long.MAX_VALUE)
                val took = System.nanoTime() / 1_000_000 - t0
                restUntil = t0 + took * 2; endedAt = t0 + took; notePace(t0, next.durMs)
                if (ok && got > 64 * 1024 && took > 50) noteRate(got.toDouble() / took)
                if (key != null && got > 0 && next.durMs > 0) wrote.getOrPut(key) { LongArray(2) }.let { synchronized(it) { it[0] += got; it[1] += next.durMs } }
            } finally {
                fetching.remove(next.uri)?.countDown()
                inflight.remove(next.uri)
                synchronized(wake) { wake.notifyAll() } // se libera un lugar: el siguiente trozo parte ya
            }
        } }.onFailure { inflight.remove(next.uri) }
    }

    private fun fillGap() = !gentle && firstFrame && bufferedMs - positionMs >= LOW_BUFFER_MS && VideoStart.unmetered(ctx)

    // Archivo directo: de a 4 MB, desde donde termina lo que tiene el reproductor (proporcional a la duración)
    // 15-12 (REGLA 8): varios pedazos a la vez (como los trozos HLS: tantos como hagan falta según lo que rinde UNA
    // conexión, 4–8; con poco cargado, los más cercanos), cada uno por su conexión. Antes de a UNO: con un servidor que
    // entrega poco por conexión (archive.org) el adelanto nunca alcanzaba. Mientras el reproductor está bajando, se parte
    // 8 MB más allá de lo suyo (no se baja dos veces lo que él ya pide); Nuve+ (tranquilo) sigue de a uno
    private fun stepDirect(): Boolean {
        val dur = durationMs
        if (dur <= 0) return false
        // 31-12: el tamaño que ya sabe el reproductor; si no, se pregunta. Un servidor con todas sus conexiones ocupadas (mp4upload)
        // rechazaba esa pregunta y el adelanto quedaba apagado toda la película: ahora se vuelve a intentar
        if (length <= 0) {
            length = FileParts.sizeOf(url)
            val t = System.nanoTime() / 1_000_000
            if (length <= 0 && asks < 8 && (asks == 0 || t - askedAt > 3_000)) { asks++; length = runCatching { contentLength() }.getOrDefault(-1L); askedAt = System.nanoTime() / 1_000_000 }
        }
        if (length <= 0) return false
        val bps = length.toDouble() / dur
        val frontier = (maxOf(bufferedMs, positionMs) * bps).toLong()
        val until = minOf(length, ((positionMs + aheadMs(bps)) * bps).toLong())
        if (gentle) {
            var pos = frontier - frontier % chunk
            while (pos < until) {
                if (!VideoStart.cache(ctx).isCached(url, pos, chunk)) { write(url, pos, minOf(chunk, length - pos), (pos / bps).toLong()); return true }
                pos += chunk
            }
            return false
        }
        val from = frontier + (if (playerLoading) 2 * chunk else 0L)
        val low = bufferedMs - positionMs < LOW_BUFFER_MS
        // 27-12 (Mr. Bean de archive.org): en un servidor que da poco por conexión, con poco video cargado el reproductor usa
        // TODAS las conexiones para lo que viene ahora (FileParts); el adelanto le peleaba el internet con pedazos lejanos
        val host = android.net.Uri.parse(url).host
        if (low && playerLoading && (ParallelHttpDataSource.isWide(host, headers) || HostGate.limited(host))) {
            inflight.values.forEach { it.first.cancel() }
            return false
        }
        val max = minOf(HostGate.room(host, playerLoading), if (shy || calm() || paced() || full()) 1 else if (low) lowParallel(bps) else parallel(bps))
        if (low && inflight.size > max) inflight.entries.sortedBy { it.value.second }.drop(max).forEach { it.value.first.cancel() }
        var launched = false
        var pos = from - from % chunk
        while (pos < until && inflight.size < max && !stopped) {
            val key = "$url#$pos"
            val len = minOf(chunk, length - pos)
            if (!inflight.containsKey(key) && !VideoStart.cache(ctx).isCached(url, pos, len) && !gaveUp(key)) {
                launchPart(pos, len, bps)
                launched = true
            }
            pos += chunk
        }
        // 29-12: lo que solo está en la memoria del reproductor, también al disco (ver stepHls)
        if (!launched && inflight.isEmpty() && fillGap()) {
            pos = (positionMs * bps).toLong().let { it - it % chunk }
            while (pos < until) {
                val len = minOf(chunk, length - pos)
                if (!VideoStart.cache(ctx).isCached(url, pos, len) && !gaveUp("$url#$pos")) { launchPart(pos, len, bps); launched = true; break }
                pos += chunk
            }
        }
        return launched
    }

    private fun launchPart(at: Long, len: Long, bps: Double) {
        val key = "$url#$at"
        val w = CacheWriter(ds.createDataSource(), DataSpec.Builder().setUri(url).setPosition(at).setLength(len).build(), null, null)
        inflight[key] = w to (at / bps).toLong()
        runCatching { segPool.execute {
            try {
                val t0 = System.nanoTime() / 1_000_000
                val ok = runCatching { w.cache() }.onFailure { if (it !is java.io.InterruptedIOException && it !is InterruptedException) noteFail(key) }.isSuccess
                val took = System.nanoTime() / 1_000_000 - t0
                restUntil = t0 + took * 2; endedAt = t0 + took; notePace(t0, (len / bps).toLong())
                if (ok && took > 50) noteRate(len.toDouble() / took)
            } finally {
                inflight.remove(key)
                synchronized(wake) { wake.notifyAll() }
            }
        } }.onFailure { inflight.remove(key) }
    }

    // La 2.ª barra: hasta dónde está bajado de corrido desde lo que se ve (en HLS, lo que tienen el video y el audio)
    private fun updateReady() {
        val pos = positionMs
        if (hls) {
            if (lists.isEmpty()) return // aún no se leen las listas: vale lo de antes (seed)
            var ready = -1L
            for (segs in lists.values.toList()) {
                // 1.9.254: desde donde termina lo que el reproductor ya tiene en memoria (antes desde lo que se ve: como
                // eso no está en el disco, la cuenta daba siempre 0 y el reporte de trabadas decía «disco 0»)
                val start = maxOf(pos, bufferedMs)
                var i = segs.indexOfLast { it.startMs <= start }.coerceAtLeast(0)
                var end = start
                while (i < segs.size && cached(segs[i].uri)) { end = segs[i].startMs + segs[i].durMs; i++ }
                ready = if (ready < 0) end else minOf(ready, end)
            }
            readyMs = maxOf(ready, pos)
        } else {
            val dur = durationMs
            if (dur <= 0 || length <= 0) return
            val bps = length.toDouble() / dur
            val at = (pos * bps).toLong()
            val got = VideoStart.cache(ctx).getCachedLength(url, at, length - at)
            readyMs = if (got > 0) pos + (got / bps).toLong() else pos
        }
    }

    // Lo visto hace más de 2 min se borra (cada 15 s): deja lugar para lo que viene y nunca se borra lo de adelante
    // 15-12 (REGLA 8: «atrasar al instante, incluso lejos»): solo si hace falta espacio (el caché pasa del 75 % de su
    // tamaño o el equipo queda con poco libre). Con espacio, todo lo visto queda en el disco y atrasar a cualquier punto
    // ya visto sale del equipo, sin internet. Lo más viejo lo borra igual el caché solo (LRU) al llenarse
    private fun cleanBehind() {
        val now = System.nanoTime() / 1_000_000
        if (lastClean != 0L && now - lastClean < 15_000) return
        lastClean = now
        val behind = positionMs - BEHIND_MS
        if (behind <= 0) return
        val cache = VideoStart.cache(ctx)
        val tight = testTight ?: (cache.cacheSpace > VideoStart.totalBytes * 3 / 4 || VideoStart.freeBytes(ctx) < MIN_FREE_BYTES * 2)
        if (!tight) return
        if (hls) {
            for (segs in lists.values.toList()) for (sg in segs) {
                if (sg.startMs + sg.durMs >= behind) break
                if (cache.getCachedBytes(sg.uri, 0, Long.MAX_VALUE) > 0) cache.removeResource(sg.uri)
            }
        } else {
            val dur = durationMs
            if (dur <= 0 || length <= 0) return
            val limit = (behind * (length.toDouble() / dur)).toLong()
            for (span in cache.getCachedSpans(url).toList()) if (span.isCached && span.position + span.length < limit) cache.removeSpan(span)
        }
    }

    private fun cached(uri: String) = VideoStart.cache(ctx).getCachedBytes(uri, 0, Long.MAX_VALUE).let { it > 0 && VideoStart.cache(ctx).getContentMetadata(uri).get("exo_len", -1L).let { len -> len < 0 || it >= len } }

    // 1.9.248: un trozo que falla 2 veces se salta (antes se reintentaba cada 3 s para siempre y el adelanto no avanzaba)
    // 29-12: pasado 1 min se prueba de nuevo (One Piece en mp4upload: unos rechazos pasajeros dejaban al adelanto sin nada que
    // bajar el resto del capítulo, y el reproductor sin colchón)
    private val failed = ConcurrentHashMap<String, LongArray>()
    private fun noteFail(k: String) { failed.compute(k) { _, o -> longArrayOf((o?.get(0) ?: 0L) + 1, System.nanoTime() / 1_000_000) } }
    private fun gaveUp(k: String): Boolean = failed[k]?.let { f ->
        if (System.nanoTime() / 1_000_000 - f[1] > 60_000) { failed.remove(k); false } else f[0] >= 2 } ?: false

    private fun write(uri: String, pos: Long, len: Long, atMs: Long) {
        val w = CacheWriter(ds.createDataSource(), DataSpec.Builder().setUri(uri).setPosition(pos).setLength(len).build(), null, null)
        writer = w; writingMs = atMs
        try {
            runCatching { w.cache() }.onFailure {
                if (it is InterruptedException) throw it
                if (it !is java.io.InterruptedIOException) noteFail(uri)
                // Dejado por un salto (onSeek): se sigue enseguida con el punto nuevo, sin la espera de un error
                if (it !is java.io.InterruptedIOException || stopped) Thread.sleep(3000)
            }
        } finally { writer = null; writingMs = -1L }
    }

    private fun contentLength(): Long {
        val c = URL(url).openConnection() as java.net.HttpURLConnection
        c.requestMethod = "HEAD"; c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", ua); headers.forEach { (k, v) -> c.setRequestProperty(k, v) } // el mismo agente que el reproductor
        return try { if (c.responseCode in 200..299) c.contentLengthLong else -1L } finally { c.disconnect() }
    }
}
