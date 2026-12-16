package dev.tvchile.app.tv

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Retroceder en CUALQUIER canal lo que ya se vio (30-11, pedido del usuario: «estoy viendo un canal, me dicen "qué lindo
 * eso" y no lo alcancé a ver: poder retroceder»; eligió 1 minuto y medio). La mayoría de los servidores guarda 0–1 min,
 * así que el retroceso de la 1.9.300 casi nunca aparecía. Ahora, en los canales HLS:
 *  1) los trozos de video (y sus claves) que el reproductor ya bajó quedan en el disco (caché de 200 MB que borra lo más
 *     viejo solo; nada se baja de más: es lo que ya pasó por la pantalla);
 *  2) cada vez que llega la lista del canal se le agregan delante los trozos que el servidor ya sacó, mientras estén en el
 *     disco y hasta ~1,5 min detrás de lo que se ve en vivo (+ el margen del vivo). El reproductor ve una «ventana» más
 *     larga y la barra de pausar y retroceder funciona igual que en los canales que sí guardan.
 * Solo hacia atrás hasta cuando se empezó a ver ese canal. No toca listas que terminan (VOD, canales simulados), de baja
 * latencia (#EXT-X-PART) ni con trozos por rango (#EXT-X-BYTERANGE): esas pasan tal cual.
 * Consumo (REGLA 1): 0 peticiones nuevas a la API y a los servidores de video; escribe en el disco lo que ya se bajó.
 */
@OptIn(UnstableApi::class)
object LiveRewind {
    const val BACK_MS = 90_000L                  // lo que se puede retroceder (pedido del usuario: 1 minuto y medio)
    private const val CACHE_BYTES = 200L * 1024 * 1024
    private const val CACHE_MAX = 1536L * 1024 * 1024 // con espacio libre, hasta 1,5 GB (pausas largas en 1080p)
    /** Pausa larga (1.9.310): como mucho este atraso se guarda; más allá, al seguir salta al vivo. */
    const val MAX_HOLD_MS = 30 * 60_000L
    /** Cuánto va atrasado lo que se ve respecto del vivo (lo fija LiveActivity cada segundo). Con pausa o atraso, la
     *  lista conserva desde ese punto (más el 1,5 min de retroceso) y los trozos nuevos se siguen bajando al disco. */
    @Volatile var holdMs = 0L
    @Volatile var holding = false
    private const val MIN_FREE = 400L * 1024 * 1024 // con menos espacio libre en el equipo no se guarda nada
    private const val MAX_LISTS = 8

    @Volatile private var cache: SimpleCache? = null
    @Volatile private var off = false

    fun cache(ctx: Context): SimpleCache? {
        if (off) return null
        cache?.let { return it }
        return synchronized(this) {
            cache ?: runCatching {
                val dir = File(ctx.applicationContext.cacheDir, "liverewind")
                val free = dir.parentFile?.usableSpace ?: 0L
                if (free < MIN_FREE) { off = true; return@runCatching null }
                // Lo que quepa sin apretar el equipo: la mitad de lo libre sobre 1 GB, entre 200 MB y 1,5 GB
                val size = ((free - 1024L * 1024 * 1024) / 2).coerceIn(CACHE_BYTES, CACHE_MAX)
                SimpleCache(dir, LeastRecentlyUsedCacheEvictor(size), StandaloneDatabaseProvider(ctx.applicationContext))
            }.getOrElse { off = true; null }?.also { cache = it }
        }
    }

    /**
     * 16-12 (reporte de trabas de la TV box de Entel: 0,7 s del hilo de la pantalla esperando abrir este guardado al armar
     * el reproductor del primer canal): si ya está abierto, se usa; si no, se abre DE FONDO y mientras tanto se sigue sin él
     * (las listas pasan directo, como cuando el canal recién parte). El arranque de la app (Boot) ya lo deja abierto.
     */
    @Volatile private var opening = false
    fun cacheIfReady(ctx: Context): SimpleCache? {
        if (off) return null
        cache?.let { return it }
        if (!opening && android.os.Build.FINGERPRINT != "robolectric") {
            opening = true
            val app = ctx.applicationContext
            dev.tvchile.app.Bg.thread("retroceder-abrir", android.os.Process.THREAD_PRIORITY_DEFAULT) { cache(app) }
        }
        return if (android.os.Build.FINGERPRINT == "robolectric") cache(ctx) else cache
    }

    /** 05-12 (Telegram en equipos con poco espacio): vacía lo guardado para retroceder (se vuelve a juntar solo al ver
     *  En vivo). Si el guardado no se abrió en esta sesión, se borra su carpeta del disco. */
    fun freeSpace(ctx: Context) {
        val c = cache
        if (c != null) { runCatching { c.keys.toList().forEach { k -> runCatching { c.removeResource(k) } } }; return }
        synchronized(this) {
            if (cache != null) return
            val dir = File(ctx.applicationContext.cacheDir, "liverewind")
            if (dir.exists()) runCatching { SimpleCache.delete(dir, StandaloneDatabaseProvider(ctx.applicationContext)) }
        }
    }

    // ---------- La lista con lo ya visto delante ----------

    /** Un trozo de la lista: su número (MEDIA-SEQUENCE), duración, dirección completa y sus etiquetas. */
    class Seg(val seq: Long, val durMs: Long, val uri: String, val tags: List<String>, val key: String?, val map: String?,
              val disc: Boolean, val dseq: Long)

    class Parsed(val header: List<String>, val segs: List<Seg>, val targetMs: Long)

    private val stores = LinkedHashMap<String, List<Seg>>(16, 0.75f, true)

    // Igual que resuelve el reproductor (así la dirección guardada en el disco es la misma que pide)
    private fun abs(base: String, u: String) = runCatching { androidx.media3.common.util.UriUtil.resolve(base, u.trim()) }.getOrDefault(u.trim())
    private val URI_ATTR = Regex("URI=\"([^\"]*)\"")
    private fun absAttr(base: String, line: String) = line.replace(URI_ATTR) { m -> "URI=\"" + abs(base, m.groupValues[1]) + "\"" }

    private val LIST_TAGS = setOf("#EXT-X-VERSION", "#EXT-X-TARGETDURATION", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS",
        "#EXT-X-START", "#EXT-X-SERVER-CONTROL", "#EXT-X-PART-INF", "#EXT-X-ALLOW-CACHE", "#EXT-X-I-FRAMES-ONLY", "#EXT-X-DEFINE",
        "#EXT-X-SKIP")

    /** null si la lista no se toca (no es de vivo, o trae cosas que no se saben juntar). */
    fun parse(text: String, base: String): Parsed? {
        if (!text.startsWith("#EXTM3U") || !text.contains("#EXTINF")) return null
        if (text.contains("#EXT-X-ENDLIST") || text.contains("#EXT-X-PLAYLIST-TYPE:VOD") ||
            text.contains("#EXT-X-PART") || text.contains("#EXT-X-PRELOAD-HINT") || text.contains("#EXT-X-BYTERANGE")) return null
        val header = ArrayList<String>()
        val segs = ArrayList<Seg>()
        var seq = 0L; var dseq = 0L; var target = 6000L
        var key: String? = null; var map: String? = null
        var pending = ArrayList<String>(); var dur = 0L; var disc = false; var inSegs = false
        for (raw in text.replace("\r", "").split('\n')) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            when {
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:") -> dseq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-TARGETDURATION:") -> {
                    target = ((l.substringAfter(':').trim().toDoubleOrNull() ?: 6.0) * 1000).toLong(); header += l
                }
                l.startsWith("#EXT-X-KEY:") -> { key = if (l.contains("METHOD=NONE")) null else absAttr(base, l); inSegs = true }
                l.startsWith("#EXT-X-MAP:") -> { map = absAttr(base, l); inSegs = true }
                l == "#EXT-X-DISCONTINUITY" -> { disc = true; dseq++; inSegs = true }
                l.startsWith("#EXTINF:") -> {
                    dur = ((l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0) * 1000).toLong()
                    pending += l; inSegs = true
                }
                // 1.9.336: solo las etiquetas de la lista van arriba. Las de un trozo (sobre todo la hora,
                // #EXT-X-PROGRAM-DATE-TIME, que muchos servidores —Claro— ponen solo antes del 1.er trozo) van con su
                // trozo: si quedaban arriba, al juntar lo guardado la hora del 1.er trozo del servidor pasaba al trozo
                // guardado más viejo (hasta 1,5 min antes), el reproductor ubicaba el video en otro momento y se quedaba
                // «cargando» con ~50 s bajados (TVN por Claro se reabría cada ~1,5 min).
                l.startsWith("#") -> if (l == "#EXTM3U") Unit
                    else if (inSegs || l.substringBefore(':') !in LIST_TAGS) { pending += l; inSegs = true }
                    else header += l
                else -> {
                    segs += Seg(seq, dur, abs(base, l), pending, key, map, disc, dseq)
                    seq++; pending = ArrayList(); dur = 0; disc = false
                }
            }
        }
        return if (segs.isEmpty()) null else Parsed(header, segs, target)
    }

    /**
     * Junta lo guardado antes ([old], del más viejo al más nuevo) con la lista nueva: delante de la lista del servidor van
     * los trozos guardados que siguen sin hueco y están en el disco ([cached]), hasta [BACK_MS] + el margen del vivo.
     */
    fun merge(old: List<Seg>?, now: Parsed, cached: (String) -> Boolean): List<Seg> {
        val first = now.segs.first().seq
        val before = old.orEmpty().filter { it.seq < first }
        // Con un hueco (se volvió al canal después de un rato, o la lista partió de nuevo) no se junta nada
        val joined = if (before.isNotEmpty() && before.last().seq == first - 1) before else emptyList()
        val hold = if (holding) holdMs.coerceIn(0, MAX_HOLD_MS) + 60_000L else 0L
        val keepMs = maxOf(now.segs.sumOf { it.durMs }, BACK_MS + 10_000L + 5 * now.targetMs + hold)
        val out = ArrayDeque<Seg>(now.segs)
        var total = now.segs.sumOf { it.durMs }
        for (s in joined.asReversed()) {
            if (total + s.durMs > keepMs || !cached(s.uri)) break
            out.addFirst(s); total += s.durMs
        }
        return out.toList()
    }

    fun render(header: List<String>, segs: List<Seg>): String {
        val sb = StringBuilder("#EXTM3U\n")
        header.forEach { sb.append(it).append('\n') }
        sb.append("#EXT-X-MEDIA-SEQUENCE:").append(segs.first().seq).append('\n')
        sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(segs.first().dseq).append('\n')
        var key: String? = null; var map: String? = null
        segs.forEachIndexed { i, s ->
            if (i > 0 && s.disc) sb.append("#EXT-X-DISCONTINUITY\n")
            if (s.key != key) { sb.append(s.key ?: "#EXT-X-KEY:METHOD=NONE").append('\n'); key = s.key }
            if (s.map != map && s.map != null) { sb.append(s.map).append('\n'); map = s.map }
            s.tags.forEach { sb.append(it).append('\n') }
            sb.append(s.uri).append('\n')
        }
        return sb.toString()
    }

    private fun listKey(u: String) = u.substringBefore('?')

    /** La lista que recibe el reproductor (o null para dejar la del servidor tal cual). */
    fun rewrite(text: String, requested: String, finalUrl: String, cached: (String) -> Boolean): String? {
        val now = parse(text, finalUrl) ?: return null
        val k = listKey(requested)
        val merged = synchronized(stores) {
            val m = merge(stores[k], now, cached)
            stores[k] = m
            while (stores.size > MAX_LISTS) stores.remove(stores.keys.first())
            m
        }
        return if (merged.size == now.segs.size) null else render(now.header, merged)
    }

    /** 14-12 (reporte de memoria): «listas N, trozos M». */
    fun summary(): String = synchronized(stores) { "listas ${stores.size}, trozos ${stores.values.sumOf { it.size }}" }

    internal fun clearForTests() { synchronized(stores) { stores.clear() } }

    // ---------- Fuentes de datos ----------

    private fun isCached(c: SimpleCache, uri: String): Boolean = runCatching {
        val len = ContentMetadata.getContentLength(c.getContentMetadata(uri))
        len > 0 && c.isCached(uri, 0, len)
    }.getOrDefault(false)

    /** Lista (manifest): se lee entera y se devuelve con lo ya visto delante. */
    // ---------- Pausa larga (1.9.310): con pausa o atraso se siguen bajando al disco los trozos nuevos ----------
    // El reproductor en pausa deja de bajar al llenar su memoria y los trozos salen del servidor antes de verlos: sin
    // esto, al seguir se saltaba al vivo. Un solo hilo de prioridad baja, de a un trozo, solo los que no están en el
    // disco; el reproductor después los lee de ahí (no se bajan dos veces).
    private val fetchQ = java.util.concurrent.Executors.newSingleThreadExecutor(dev.tvchile.app.Bg.factory("liverewind-pausa", android.os.Process.THREAD_PRIORITY_LOWEST))
    private val queued = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun keepFetching(c: SimpleCache, f: DataSource.Factory, segs: List<Seg>) {
        if (!holding) return
        for (s in segs) {
            if (isCached(c, s.uri) || !queued.add(s.uri)) continue
            fetchQ.execute {
                try {
                    if (holding && !isCached(c, s.uri))
                        androidx.media3.datasource.cache.CacheWriter(CacheDataSource(c, f.createDataSource()), DataSpec(Uri.parse(s.uri)), null, null).cache()
                } catch (_: Throwable) {} finally { queued.remove(s.uri) }
            }
        }
    }

    private class ListSource(private val f: DataSource.Factory, private val c: SimpleCache, private val direct: () -> Boolean) : DataSource {
        private val up: DataSource = f.createDataSource()
        private var mem: ByteArray? = null
        private var pos = 0
        private var uri: Uri? = null
        override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
        override fun open(spec: DataSpec): Long {
            uri = spec.uri
            // Al partir (08-12), la lista pasa tal cual, sin mirar el disco (como en el celular)
            if (spec.position != 0L || direct()) { mem = null; return up.open(spec) }
            up.open(spec)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) { val n = up.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
            val finalUrl = (up.uri ?: spec.uri).toString()
            val raw = out.toByteArray()
            up.close()
            val text = String(raw, Charsets.UTF_8)
            val r = runCatching { rewrite(text, spec.uri.toString(), finalUrl) { isCached(c, it) } }.getOrNull()
            if (holding) runCatching { parse(text, finalUrl)?.let { keepFetching(c, f, it.segs) } }
            mem = r?.toByteArray() ?: raw
            uri = up.uri ?: spec.uri
            pos = 0
            return mem!!.size.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val m = mem ?: return up.read(buffer, offset, length)
            if (length == 0) return 0
            if (pos >= m.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, m.size - pos)
            System.arraycopy(m, pos, buffer, offset, n); pos += n
            return n
        }
        // 1.9.404 (CAUSA de los canales de GTD que nunca partían en la TV y sí en el celular): al partir la lista pasa
        // directo (mem = null) y aquí se devolvía la dirección PEDIDA, no la final. Si el servidor manda la lista a otra
        // dirección (redirección), el reproductor armaba las direcciones de los trozos con la pedida: pedía trozos que
        // no existen, fallaba y la app reabría el canal una y otra vez. Ahora, la final (como el celular, sin ListSource)
        override fun getUri(): Uri? = if (mem == null) (up.uri ?: uri) else uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem == null) up.responseHeaders else emptyMap()
        override fun close() { if (mem != null) { mem = null; return }; up.close() }
    }

    /** Para HLS: las listas pasan por ListSource; los trozos, claves e inicios quedan en el disco al bajarse. */
    // 08-12 (el usuario: «en celular no pasa»; en la TV los canales se quedaban cargando y al cambiar y volver partían):
    // el disco de retroceder es lo que tiene la TV y no el celular. Todo pasa por una sola caché (SimpleCache) con un
    // candado único y su base de datos, que en una TV lenta, llena y con varios reproductores escribiendo a la vez
    // (el canal, el estacionado y la reserva) podía dejar esperando al canal que parte. Mientras el canal todavía no se
    // ve ([direct]), sus listas y trozos van directo, como en el celular; ya visto, se guardan como siempre (se puede
    // retroceder desde ese momento: unos segundos menos que antes)
    // 16-12: el guardado se busca cuando el reproductor crea cada fuente (en sus hilos, no en el de la pantalla) y, si aún se
    // está abriendo, sin él: las listas eligen en cada pedido (ListLater), los trozos al crearse (como antes)
    fun hlsFactory(ctx: Context, up: DataSource.Factory, direct: () -> Boolean = { false }): HlsMediaSource.Factory? {
        if (off) return null
        cacheIfReady(ctx)
        return HlsMediaSource.Factory { type ->
            val c = cache
            when (type) {
                C.DATA_TYPE_MANIFEST -> if (c != null) ListSource(up, c, direct) else ListLater(up, direct)
                C.DATA_TYPE_MEDIA, C.DATA_TYPE_MEDIA_INITIALIZATION, C.DATA_TYPE_DRM ->
                    if (direct() || c == null) up.createDataSource()
                    else CacheDataSource(c, up.createDataSource(), CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                else -> up.createDataSource()
            }
        }
    }

    /** La lista de un canal armado antes de que el guardado estuviera abierto: en cada pedido, con el guardado si ya está. */
    private class ListLater(private val f: DataSource.Factory, private val direct: () -> Boolean) : DataSource {
        private val up: DataSource = f.createDataSource()
        private var list: ListSource? = null
        private var cur: DataSource = up
        private val listeners = ArrayList<TransferListener>()
        override fun addTransferListener(l: TransferListener) { listeners.add(l); up.addTransferListener(l); list?.addTransferListener(l) }
        override fun open(spec: DataSpec): Long {
            val c = cache
            cur = if (c == null || off) up else list ?: ListSource(f, c, direct).also { s -> listeners.forEach { s.addTransferListener(it) }; list = s }
            return cur.open(spec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = cur.read(buffer, offset, length)
        override fun getUri(): Uri? = cur.uri
        override fun getResponseHeaders(): Map<String, List<String>> = cur.responseHeaders
        override fun close() = cur.close()
    }

    /** Fábrica del reproductor de En vivo: los HLS van por [hlsFactory]; lo demás (DASH, MP4…) como siempre. */
    class SourceFactory(private val def: DefaultMediaSourceFactory, private val hls: HlsMediaSource.Factory?) : MediaSource.Factory {
        override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider) = apply { def.setDrmSessionManagerProvider(p); hls?.setDrmSessionManagerProvider(p) }
        override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy) = apply { def.setLoadErrorHandlingPolicy(p); hls?.setLoadErrorHandlingPolicy(p) }
        override fun getSupportedTypes(): IntArray = def.supportedTypes
        override fun createMediaSource(item: MediaItem): MediaSource {
            val lc = item.localConfiguration
            val h = hls
            if (h != null && lc != null && Util.inferContentTypeForUriAndMimeType(lc.uri, lc.mimeType) == C.CONTENT_TYPE_HLS)
                return h.createMediaSource(item)
            return def.createMediaSource(item)
        }
    }
}
