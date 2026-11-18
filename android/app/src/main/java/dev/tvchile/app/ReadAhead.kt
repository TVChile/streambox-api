package dev.tvchile.app

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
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
class ReadAhead(private val ctx: Context, private val url: String, private val hls: Boolean, headers: Map<String, String>, ua: String) {
    companion object {
        private const val TAG = "ReadAhead"
        const val AHEAD_MS = 5 * 60_000L // hasta 5 min por delante de lo que se ve
        private const val DIRECT_CHUNK = 4L * 1024 * 1024
    }

    private val http = DefaultHttpDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(8000).setReadTimeoutMs(15000).setDefaultRequestProperties(headers)
    // 1.9.201: los trozos HLS por partes con pedido de respaldo (ParallelHttpDataSource): un trozo que se queda
    // goteando (videoapi.la, 1 de cada 5) ya no frena el adelanto 10–25 s. Sin trozos por adelantado propios
    // (`noPrefetch` no conoce listas): este hilo ya va trozo por trozo
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(2) { r -> Thread(r, "adelanto-parte").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val noPrefetch = HlsPrefetcher()
    private val ds = CacheDataSource.Factory().setCache(VideoStart.cache(ctx)).setUpstreamDataSourceFactory(
        if (hls) androidx.media3.datasource.DataSource.Factory { ParallelHttpDataSource(ua, headers, pool, noPrefetch, http.createDataSource()) } else http)

    // HLS: las listas de trozos que el reproductor está usando (dirección → [(trozo, inicio en ms)]); se queda con las
    // 2 más recientes (video y, si va aparte, el audio): un cambio de calidad reemplaza la del video
    private class Seg(val uri: String, val startMs: Long)
    private val lists = ConcurrentHashMap<String, List<Seg>>()
    private val order = ArrayDeque<String>()
    @Volatile private var positionMs = 0L
    @Volatile private var bufferedMs = 0L
    @Volatile private var durationMs = 0L
    @Volatile private var stopped = false
    private var length = -1L
    // 1.9.202: lo que se está bajando ahora (para dejarlo si se salta lejos) y hasta cuándo se le cede la conexión
    // al reproductor tras un salto
    @Volatile private var writer: CacheWriter? = null
    @Volatile private var writingMs = -1L
    @Volatile private var pauseUntil = 0L
    private val wake = Object()
    private val thread = Thread({ loop() }, "adelanto").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }

    fun start() { thread.start() }
    fun stop() { stopped = true; thread.interrupt(); pool.shutdownNow(); noPrefetch.shutdown() }

    /** Lo avisa el reproductor a cada rato: dónde va, hasta dónde tiene en memoria y cuánto dura. */
    fun progress(position: Long, buffered: Long, duration: Long) { positionMs = position; bufferedMs = buffered; durationMs = duration }

    /**
     * Salto lejos (1.9.202): lo que se bajaba para el punto viejo se deja (si no sirve para el nuevo) y se esperan
     * 4 s antes de seguir, así el reproductor tiene toda la conexión para partir en el punto nuevo.
     */
    fun onSeek(target: Long) {
        positionMs = target; bufferedMs = target
        pauseUntil = android.os.SystemClock.elapsedRealtime() + 4_000
        val w = writingMs
        if (w >= 0 && (w < target - 10_000 || w >= target + AHEAD_MS)) writer?.cancel()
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
                line.isNotEmpty() && !line.startsWith("#") -> { runCatching { URL(base, line).toString() }.getOrNull()?.let { segs.add(Seg(it, t)) }; t += dur }
            }
        }
        if (segs.isEmpty()) return
        lists[uri] = segs
        order.remove(uri); order.addLast(uri)
        while (order.size > 2) lists.remove(order.removeFirst())
    }

    private fun loop() {
        try {
            Thread.sleep(3000) // primero que el reproductor arranque tranquilo
            while (!stopped) {
                val rest = pauseUntil - android.os.SystemClock.elapsedRealtime()
                if (rest > 0) { synchronized(wake) { wake.wait(rest) }; continue }
                val did = if (hls) stepHls() else stepDirect()
                if (!did) synchronized(wake) { wake.wait(2000) }
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) { Log.w(TAG, "adelanto detenido: ${e.message}") }
    }

    // HLS: el siguiente trozo que falta entre lo que el reproductor ya tiene y 5 min por delante
    private fun stepHls(): Boolean {
        val from = maxOf(bufferedMs, positionMs)
        val until = positionMs + AHEAD_MS
        for (segs in lists.values.toList()) {
            val next = segs.firstOrNull { it.startMs >= from && it.startMs < until && !cached(it.uri) } ?: continue
            write(next.uri, 0, C.LENGTH_UNSET.toLong(), next.startMs)
            return true
        }
        return false
    }

    // Archivo directo: de a 4 MB, desde donde termina lo que tiene el reproductor (proporcional a la duración)
    private fun stepDirect(): Boolean {
        val dur = durationMs
        if (dur <= 0) return false
        if (length < 0) length = runCatching { contentLength() }.getOrDefault(0L)
        if (length <= 0) return false
        val bps = length.toDouble() / dur
        val from = (maxOf(bufferedMs, positionMs) * bps).toLong()
        val until = minOf(length, ((positionMs + AHEAD_MS) * bps).toLong())
        var pos = from - from % DIRECT_CHUNK
        while (pos < until) {
            if (!VideoStart.cache(ctx).isCached(url, pos, DIRECT_CHUNK)) { write(url, pos, minOf(DIRECT_CHUNK, length - pos), (pos / bps).toLong()); return true }
            pos += DIRECT_CHUNK
        }
        return false
    }

    private fun cached(uri: String) = VideoStart.cache(ctx).getCachedBytes(uri, 0, Long.MAX_VALUE).let { it > 0 && VideoStart.cache(ctx).getContentMetadata(uri).get("exo_len", -1L).let { len -> len < 0 || it >= len } }

    private fun write(uri: String, pos: Long, len: Long, atMs: Long) {
        val w = CacheWriter(ds.createDataSource(), DataSpec.Builder().setUri(uri).setPosition(pos).setLength(len).build(), null, null)
        writer = w; writingMs = atMs
        try {
            runCatching { w.cache() }.onFailure {
                if (it is InterruptedException) throw it
                // Dejado por un salto (onSeek): se sigue enseguida con el punto nuevo, sin la espera de un error
                if (it !is java.io.InterruptedIOException || stopped) Thread.sleep(3000)
            }
        } finally { writer = null; writingMs = -1L }
    }

    private fun contentLength(): Long {
        val c = URL(url).openConnection() as java.net.HttpURLConnection
        c.requestMethod = "HEAD"; c.connectTimeout = 8000; c.readTimeout = 8000
        return try { c.contentLengthLong } finally { c.disconnect() }
    }
}
