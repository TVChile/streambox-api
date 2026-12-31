package dev.tvchile.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

// El COMIENZO del video guardado en el equipo (1.9.175, pedido del usuario 16-11: «que una película/serie reproduzca
// al instante»; eligió «Precargar el comienzo»). Cuando Prep deja un enlace listo al abrir la ficha, aquí se bajan
// los primeros ~10 s (o los de donde quedó, en «Continuar viendo") y se guardan en un caché de disco. Al tocar
// Reproducir, el reproductor los lee del equipo (CacheDataSource): la imagen sale casi en el acto.
// - Nunca Nuve+ ni torrents (Prep no los prepara; el reproductor no lee el caché para ellos).
// - Con wifi, cable o datos móviles (1.9.206; antes solo sin datos móviles).
// - Como mucho ~25 MB por título y 250 MB en total (se borra lo más viejo).
// Consumo: 0 API; lo que se baja es lo mismo que bajaría el reproductor al empezar (si se ve).
@OptIn(UnstableApi::class)
object VideoStart {
    private const val TAG = "VideoStart"
    // 1.9.195: 600 MB (antes 250): aquí van también los minutos adelantados mientras se ve (ReadAhead); lo más viejo
    // se borra solo
    private const val TOTAL_BYTES = 600L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 6L * 1024 * 1024 * 1024
    const val RESERVE_BYTES = 2L * 1024 * 1024 * 1024 // lo libre que nunca se toca
    private const val MAX_PER_TITLE = 25L * 1024 * 1024
    private const val TARGET_SEC = 10.0
    private const val DIRECT_BYTES = 4L * 1024 * 1024 // archivo directo (MP4/MKV): el comienzo
    // El reproductor parte suponiendo 4 Mb/s × 0,7 (1.9.206, «calidad media»; antes 10 Mb/s): guarda la calidad ≤ 2,8 Mb/s
    // (la elige MasterTrim.plan, el mismo que ordena la lista que lee el reproductor)

    @Volatile private var cache: SimpleCache? = null
    // Listas m3u8 ya guardadas, para avisarle al adelantador de trozos del reproductor (HlsPrefetcher)
    private val lists = ConcurrentHashMap<String, MutableMap<String, String>>()
    // 30-12: la calidad (lista de trozos) que se dejó guardada de cada enlace: el reproductor parte en esa (MasterTrim), aunque
    // entretanto haya cambiado lo que se sabe de la velocidad del servidor
    private val startVariants = ConcurrentHashMap<String, String>()
    fun startVariant(url: String): String? = startVariants[url]

    // 1.9.207 (pedido del usuario 18-11: «como YouTube… incluso puede cargar todo el video»): el tamaño del caché
    // depende del espacio libre del equipo: 600 MB siempre y, si hay lugar, la mitad de lo libre que pase de 2 GB,
    // hasta 6 GB. Así cabe una película entera bajada por adelantado (ReadAhead) sin llenar el equipo
    @Volatile var totalBytes = TOTAL_BYTES
        private set

    fun cache(ctx: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: run {
            // 1.9.252: carpeta nueva. En «vstart» pudieron quedar trozos de Vidara con medio trozo repetido (el servidor
            // entregaba la 1.ª parte para todas: ParallelHttpDataSource.RangeIgnored); se borra de fondo
            val app = ctx.applicationContext
            // 25-12: otra carpeta nueva: en «vstart2» quedaron trozos de ok.ru cortados a 256 KB (ver isWhole)
            for (name in listOf("vstart", "vstart2")) File(app.cacheDir, name).takeIf { it.exists() }?.let { old ->
                Thread { runCatching { SimpleCache.delete(old, StandaloneDatabaseProvider(app)) } }.apply { priority = Thread.MIN_PRIORITY }.start()
            }
            val dir = File(app.cacheDir, "vstart3")
            val free = runCatching { ctx.applicationContext.cacheDir.usableSpace }.getOrDefault(0L)
            totalBytes = (TOTAL_BYTES + ((free - RESERVE_BYTES).coerceAtLeast(0L) / 2)).coerceAtMost(MAX_TOTAL_BYTES)
            SimpleCache(dir, LeastRecentlyUsedCacheEvictor(totalBytes), StandaloneDatabaseProvider(ctx.applicationContext)).also { cache = it }
        }
    }

    /** Espacio libre que queda en el equipo (para no llenarlo al bajar por adelantado). */
    fun freeBytes(ctx: Context): Long = runCatching { ctx.applicationContext.cacheDir.usableSpace }.getOrDefault(0L)

    // Para el reproductor: lee primero lo guardado y lo que falta lo pide como siempre (no escribe mientras se ve)
    // 1.9.248 (reportes de trabadas): lo que se lee del disco NO cuenta para la velocidad que mide el reproductor (solo lo
    // que baja por internet). Antes, leer un trozo guardado (4 MB en 3 ms) hacía creer que había cientos de Mb/s y el
    // reproductor subía a una calidad que el internet real no alcanzaba (se trababa)
    fun wrap(ctx: Context, upstream: DataSource.Factory): DataSource.Factory = DataSource.Factory {
        val up = upstream.createDataSource()
        val c = CacheDataSource(cache(ctx), up, androidx.media3.datasource.FileDataSource(), null, CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR, diskMeter)
        NetOnlyMeter(c, up) { u -> cache(ctx).getCachedBytes(u, 0, Long.MAX_VALUE) }
    }

    // 1.9.278 (medición del arranque): cuánto leyó el reproductor del disco (comienzo guardado / adelanto). Lo pone a cero
    // PlayerActivity al abrir un video y lo manda en el reporte «reproducir» (`discoKb`)
    val diskRead = java.util.concurrent.atomic.AtomicLong()
    private val diskMeter = object : CacheDataSource.EventListener {
        override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) { diskRead.addAndGet(cachedBytesRead) }
        override fun onCacheIgnored(reason: Int) {}
    }

    private class NetOnlyMeter(private val inner: DataSource, private val net: DataSource, private val got: (String) -> Long = { -1 }) : DataSource {
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) = net.addTransferListener(transferListener)
        override fun open(dataSpec: DataSpec): Long {
            // 1.9.274: si el adelanto ya está bajando este trozo, se espera (máx. 30 s) y se lee del disco
            dataSpec.uri.toString().let { u -> dev.tvchile.app.ReadAhead.awaitIfFetching(u, 30_000) { got(u) } }
            // 22-11 / 30-12: si el comienzo guardado (al abrir la ficha) o el arranque en paralelo está bajando esto mismo (lista,
            // clave o trozo), se espera (máx. 6 s) y se lee del disco, en vez de pedirlo aparte por otra conexión
            if (dataSpec.position == 0L && !WholeStream.active(dataSpec.uri.toString()) && !SegShare.active(dataSpec.uri.toString())) inflight[dataSpec.uri.toString()]?.let { runCatching { it.await(KICK_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } }
            return inner.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = inner.read(buffer, offset, length)
        override fun getUri(): android.net.Uri? = inner.uri
        override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders
        override fun close() = inner.close()
    }

    /** Deja en el disco una lista de trozos que el reproductor ya leyó de internet (0 pedidos). */
    fun saveList(ctx: Context, uri: String, text: String) {
        if (fullyCached(ctx, uri)) return
        runCatching {
            val bytes = text.toByteArray()
            val ds = CacheDataSource.Factory().setCache(cache(ctx)).setUpstreamDataSourceFactory { androidx.media3.datasource.ByteArrayDataSource(bytes) }.createDataSource()
            cache(ctx).removeResource(uri) // un pedazo de otra vez no se mezcla
            CacheWriter(ds, DataSpec(Uri.parse(uri)), null, null).cache()
        }.onFailure { Log.w(TAG, "lista: ${it.message}") }
    }

    /** Cuánto del comienzo de este archivo está en el disco, de corrido. */
    fun headOnDisk(ctx: Context, uri: String): Long = runCatching { cache(ctx).getCachedLength(uri, 0, Long.MAX_VALUE).coerceAtLeast(0L) }.getOrDefault(0L)

    /** ¿Este trozo está ENTERO en el disco? (se sabe su largo y está todo) */
    fun fullyCached(ctx: Context, uri: String): Boolean {
        val c = cache(ctx)
        val len = c.getContentMetadata(uri).get("exo_len", -1L)
        return len > 0 && c.getCachedBytes(uri, 0, len) >= len
    }

    // Listas m3u8 guardadas de este enlace (dirección → texto)
    fun playlists(url: String): Map<String, String> = lists[url].orEmpty()

    @androidx.annotation.VisibleForTesting internal var testUnmetered: Boolean? = null
    fun unmetered(ctx: Context): Boolean = testUnmetered ?: try {
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered.not()
    } catch (_: Exception) { false }

    // 1.9.272: al tocar Reproducir se corta lo que se estaba bajando del comienzo (`stopPrecache`): el reproductor pide
    // los mismos trozos y, mientras otro los escribe, los baja aparte (los dos peleaban el internet en el arranque). Lo
    // que alcanzó a quedar guardado lo lee igual del disco
    private val precacheGen = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var activeWriter: CacheWriter? = null
    // 1.9.278: una LISTA (m3u8) que se está bajando NO se corta: es chica y el reproductor la necesita igual (antes se cortaba y
    // el reproductor volvía a pedirla desde cero: un viaje más a un servidor lento).
    // 30-12 (el usuario: «que parta lo más rápido posible, idealmente instantánea»): tampoco lo ESENCIAL para partir (las listas,
    // la clave y el PRIMER trozo del video y del audio): si se tocaba Reproducir con el primer trozo a medio bajar, se tiraba y
    // el reproductor lo pedía de nuevo desde cero. Ahora el reproductor lo espera y lo lee del disco (`inflight`). Lo que sigue
    // (completar ~10 s) sí se corta: el reproductor tiene todo el internet
    @Volatile private var activeEssential = false
    fun stopPrecache() { precacheGen.incrementAndGet(); if (!activeEssential) activeWriter?.cancel() }

    // Lo que se está bajando AHORA al disco desde el comienzo guardado o el arranque en paralelo (dirección → aviso de que
    // terminó). El reproductor, si llega a algo de aquí, lo espera y lo lee del disco; y ninguno de los dos pide lo que el otro
    // ya está bajando (30-12: antes el arranque y el reproductor pedían a la vez la lista principal y la del video, cada uno
    // por su conexión nueva: medio segundo a un segundo más con un servidor de Europa)
    private val inflight = ConcurrentHashMap<String, java.util.concurrent.CountDownLatch>()
    private fun reserve(uri: String): java.util.concurrent.CountDownLatch? =
        java.util.concurrent.CountDownLatch(1).takeIf { inflight.putIfAbsent(uri, it) == null }
    private fun release(uri: String, latch: java.util.concurrent.CountDownLatch?) { if (latch != null) { inflight.remove(uri, latch); latch.countDown() } }
    private fun awaitInflight(uri: String, ms: Long) { inflight[uri]?.let { runCatching { it.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS) } } }

    // ---------- Arranque en paralelo (22-11, el usuario: «optimización EXTREMA, sin afectar el funcionamiento»; eligió
    // «pedidos en paralelo») ----------
    // Los reportes mostraban que, ya con el enlace listo, el reproductor pedía de a uno: la lista principal → la del video
    // → la del audio → la clave → el primer trozo; cada viaje a esos servidores cuesta 0,3–0,5 s y el trozo en sí bajaba
    // en 0,4–0,8 s, pero llegaba 2–5 s después de la lista. Ahora, al tocar Reproducir, aquí se piden A LA VEZ (por pasos:
    // la principal; después video y audio juntos; después clave y primeros trozos juntos) y quedan en el disco; el
    // reproductor, si llega a algo que se está bajando aquí, lo espera y lo lee del disco (no lo pide dos veces).
    // Mismos pedidos que haría el reproductor (la misma calidad con que parte), solo que juntos. Nunca Nuve+, torrents,
    // DRM ni En vivo (los decide PlayerActivity). 0 peticiones a la API
    // 1.9.287: el reproductor espera lo que viene en camino como mucho 6 s (antes 10): con «Niña Viuda» (videoapi.la) esperó
    // 10 s a una conexión que goteaba y recién ahí pidió el trozo él mismo (19 s hasta la imagen)
    private const val KICK_WAIT_MS = 6_000L
    private val kickPool = java.util.concurrent.Executors.newFixedThreadPool(4, Bg.factory("arranque-video", android.os.Process.THREAD_PRIORITY_DEFAULT))
    // 1.9.287: las partes de cada trozo (las baja ParallelHttpDataSource, con pedido de respaldo si una se cuelga)
    private val kickParts = java.util.concurrent.Executors.newFixedThreadPool(6, Bg.factory("arranque-parte", android.os.Process.THREAD_PRIORITY_DEFAULT))

    // 12-12 (el usuario: «se demora en abrir» con «WWE King and Queen of the Ring», 57 s hasta la imagen): las listas m3u8
    // se pedían SIN comprimir aquí (arranque en paralelo y comienzo guardado: «Accept-Encoding: identity»), aunque el
    // reproductor sí las pide comprimidas (FLAG_ALLOW_GZIP) y las espera de aquí. Las de Vimeos traen 1.049 trozos con
    // direcciones de ~360 letras: 384 KB cada una (video, audio latino y audio original: ~1,1 MB) contra 4 KB comprimidas
    // (medido el 12-12 desde la sesión). Por un camino lento a su servidor (Europa) eso tapaba el arranque. Ahora toda
    // lista que se baja aquí va comprimida (OkHttp la descomprime solo; al disco va el texto normal)
    internal fun listSpec(uri: String): DataSpec = DataSpec.Builder().setUri(Uri.parse(uri)).setFlags(DataSpec.FLAG_ALLOW_GZIP).build()

    fun kickstart(ctx: Context, url: String, headers: Map<String, String>, ua: String, startSec: Double, latino: String?, maxq: Int) {
        if (!url.startsWith("http")) return
        val http = OkDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8000).setReadTimeoutMs(15000).setDefaultRequestProperties(headers).setGate(0)
        // 1.9.287: los trozos se bajan IGUAL que en el reproductor: por partes de 1 MB y, si una se queda goteando
        // (videoapi.la: 1 de cada 5), se pide otra vez por otra conexión (ParallelHttpDataSource.hedged). Antes iban por
        // UNA conexión sin respaldo y el reproductor quedaba esperando ese trozo lento. Las listas van por la conexión normal
        val ds = CacheDataSource.Factory().setCache(cache(ctx)).setUpstreamDataSourceFactory(
            androidx.media3.datasource.DataSource.Factory { ParallelHttpDataSource(ua, headers, kickParts, HlsPrefetcher().apply { skip = { true } }, http.createDataSource()) })
        // Baja [uri] al disco (ya reservada por quien llama) y avisa al terminar. 12-12: las LISTAS van comprimidas (gzip),
        // como las pide el reproductor (listSpec). [len]: solo el comienzo (el primer pedazo de un trozo)
        fun download(uri: String, latch: java.util.concurrent.CountDownLatch?, list: Boolean = false, len: Long = -1) {
            if (latch == null) return
            try { CacheWriter(ds.createDataSource(), if (list) listSpec(uri) else DataSpec.Builder().setUri(Uri.parse(uri)).setLength(len).build(), null, null).cache() }
            catch (e: Exception) { Log.w(TAG, "arranque: ${e.message}") }
            finally { release(uri, latch) }
        }
        // 30-12: lo reservado se baja en otro hilo. Nadie en estos hilos espera a otro de ellos (con 4 hilos, esperar adentro
        // podía trabarlos a todos y dejar al reproductor esperando 6 s algo que nunca partía)
        fun submit(uri: String, latch: java.util.concurrent.CountDownLatch?, list: Boolean = false, len: Long = -1) {
            if (latch == null) return
            runCatching { kickPool.execute { download(uri, latch, list, len) } }.onFailure { release(uri, latch) }
        }
        fun read(uri: String): String? = runCatching {
            DataSourceInputStream(ds.createDataSource(), listSpec(uri)).use { it.readBytes() }.toString(Charsets.UTF_8)
        }.getOrNull()
        // La clave / el trozo de inicio (#EXT-X-MAP) del trozo desde startSec y la dirección de ese trozo
        fun firstOf(base: String, playlist: String): Pair<List<String>, String?> {
            if (playlist.contains("#EXT-X-BYTERANGE")) return emptyList<String>() to null
            val out = ArrayList<String>()
            var t = 0.0; var dur = 0.0
            for (l in playlist.lines()) {
                val line = l.trim()
                when {
                    line.startsWith("#EXTINF:") -> dur = line.removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull() ?: 0.0
                    line.startsWith("#EXT-X-KEY") || line.startsWith("#EXT-X-MAP") ->
                        Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)?.let { out += URL(URL(base), it).toString() }
                    line.isNotEmpty() && !line.startsWith("#") -> {
                        if (t + dur > startSec) return out.takeLast(2) to URL(URL(base), line).toString()
                        t += dur; dur = 0.0
                    }
                }
            }
            return emptyList<String>() to null
        }
        // Lista ya en el disco: reserva su clave / comienzo y los manda a bajar a la vez que el primer trozo. Lo reservado queda reservado ANTES de que quien
        // llama avise que la lista está: así el reproductor los espera en vez de pedirlos aparte
        fun afterList(uri: String, text: String?) {
            val (extra, _) = text?.let { firstOf(uri, it) } ?: (emptyList<String>() to null)
            // 31-12 (GnulaHD «se pega»): en Vidara cada trozo tarda varios segundos en empezar a llegar: los primeros se piden juntos
            // apenas se conoce la lista; el reproductor se suma a ellos (WholeStream: no se piden dos veces)
            // Los demás servidores: el trozo con que se parte (SegShare: el reproductor lo lee por partes a medida que llega)
            if (text != null) hold(ctx, urisFrom(uri, text, startSec, 14.0).take(if (ParallelHttpDataSource.isCrowdShy(headers)) 4 else 1), ua, headers, 0, 12_000)
            val want = extra.distinct()
            for ((u, l) in want.filter { !fullyCached(ctx, it) }.associateWith { reserve(it) }) submit(u, l)
        }
        // 1) La lista principal se reserva YA (antes de que el reproductor la pida): así la espera en vez de pedirla aparte
        val known = lists[url]?.get(url) ?: MasterMemo.peek(url)
        val masterLatch = if (known == null && !fullyCached(ctx, url)) reserve(url) else null
        runCatching { kickPool.execute {
            var mLatch = masterLatch
            try {
                if (known == null && mLatch == null) awaitInflight(url, KICK_WAIT_MS) // ya la baja el comienzo guardado
                if (mLatch != null) try { CacheWriter(ds.createDataSource(), listSpec(url), null, null).cache() } catch (e: Exception) { Log.w(TAG, "arranque: ${e.message}") }
                val master = known ?: read(url) ?: return@execute
                if (!master.contains("#EXT-X-STREAM-INF")) { afterList(url, master); return@execute }
                // 05-12: la misma calidad y los mismos audios que bajará el reproductor al prepararse (MasterTrim)
                val pl = MasterTrim.plan(master, url, latino, maxq)
                val vUri = pl.variant ?: return@execute
                // 2) Las listas del video y de los audios, juntas: reservadas antes de avisar que la principal está. Lo que ya
                // está en el disco (bajado al abrir la ficha): su clave y comienzo igual. Lo que ya baja el comienzo guardado, nada
                val all = (listOf(vUri) + pl.audios).distinct()
                val mine = all.filter { !fullyCached(ctx, it) }.associateWith { reserve(it) }
                for (u in all.filter { it !in mine.keys }) afterList(u, read(u))
                release(url, mLatch); mLatch = null
                // 3) Cada lista, al llegar, reserva su clave y comienzo antes de avisar que está
                for ((u, l) in mine) if (l != null) runCatching { kickPool.execute {
                    try {
                        try { CacheWriter(ds.createDataSource(), listSpec(u), null, null).cache() } catch (e: Exception) { Log.w(TAG, "arranque: ${e.message}") }
                        afterList(u, read(u))
                    } finally { release(u, l) }
                } }.onFailure { release(u, l) }
            } catch (e: Exception) { Log.w(TAG, "arranque: ${e.message}") }
            finally { release(url, mLatch) }
        } }.onFailure { release(url, masterLatch) }
    }

    // Empieza a bajar estos trozos a la vez y los mantiene [ms] aunque nadie los esté leyendo todavía
    private val holder by lazy { java.util.concurrent.Executors.newSingleThreadScheduledExecutor(Bg.factory("trozos-listos")) }
    private fun hold(ctx: Context, uris: List<String>, ua: String, headers: Map<String, String>, prio: Int, ms: Long) {
        val want = uris.filter { !fullyCached(ctx, it) }
        if (ParallelHttpDataSource.isCrowdShy(headers)) {
            val all = want.map { WholeStream.join(DataSpec(Uri.parse(it)), ua, headers, prio) }
            runCatching { holder.schedule({ all.forEach { it.release() } }, ms, java.util.concurrent.TimeUnit.MILLISECONDS) }.onFailure { all.forEach { it.release() } }
        } else for (u in want) holdPool.execute { runCatching {
            val s = ParallelHttpDataSource.shared(u, ua, headers, prio)
            runCatching { holder.schedule({ s.release() }, ms, java.util.concurrent.TimeUnit.MILLISECONDS) }.onFailure { s.release() }
        } }
    }
    private val holdPool by lazy { java.util.concurrent.Executors.newCachedThreadPool(Bg.factory("arranque-trozo", android.os.Process.THREAD_PRIORITY_DEFAULT)) }
    // Los trozos desde [startSec] que suman [sec] segundos
    private fun urisFrom(base: String, playlist: String, startSec: Double, sec: Double): List<String> {
        val out = ArrayList<String>()
        segments(base, playlist, startSec, { u, _, _ -> out += u; 1 }, sec)
        return out.distinct()
    }

    // 12-12 (el usuario: «las imágenes y los pósters del catálogo tardan un exceso»): [stop] = la preparación ya no es la
    // actual (se enfocó otro título): deja de bajar el comienzo en el trozo siguiente. Antes, cada título del Catálogo en el
    // que el foco se quedaba 0,8 s seguía bajando hasta ~25 MB de video aunque ya se hubiera pasado a otro, y eso le
    // quitaba internet a los pósters
    /**
     * 14-12 (el usuario: «hay imágenes que tardan mucho»): al abrir una ficha, el comienzo del video (hasta 25 MB) se
     * bajaba a la vez que el fondo y el logo y les quitaba el internet. Ahora la ficha pide 3 s de preferencia y los
     * suelta apenas llegó el fondo.
     */
    @Volatile private var imagesUntil = 0L
    fun holdForImages() { imagesUntil = System.currentTimeMillis() + 3000 }
    fun imagesDone() { imagesUntil = 0L }

    /** [afterFirst]: se llama con lo esencial para partir ya en el disco (listas, clave y primer trozo); false = no bajar más.
     *  [calm]: se está viendo otro video (se deja listo el capítulo siguiente): sin abrir muchas conexiones. */
    fun precache(ctx: Context, url: String, hls: Boolean, headers: Map<String, String>, ua: String, startSec: Double, latino: String?, maxq: Int, stop: () -> Boolean = { false }, calm: Boolean = false, afterFirst: () -> Boolean = { true }) {
        // 1.9.206 (pedido del usuario 18-11: eligió «comienzo guardado con datos»): también con datos móviles (antes solo
        // con wifi o cable). Como mucho ~25 MB por título (con la calidad media de partida, ~3–6 MB)
        if (!url.startsWith("http")) return
        // 14-12: primero las imágenes de la ficha (fondo y logo); el video espera como mucho 3 s. 29-12: pero las listas y el
        // primer trozo (lo que hace falta para partir) van de una: si se tocaba Reproducir al tiro, no había nada listo
        fun images() { while (System.currentTimeMillis() < imagesUntil && !stop()) Thread.sleep(50) }
        val http = OkDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(6000).setReadTimeoutMs(10000).setDefaultRequestProperties(headers).setGate(1)
        // 31-12: un archivo, por las mismas partes que usa el reproductor (FileParts): si se toca Reproducir a medio bajar, sigue
        // con ellas. Mientras se ve otro video ([calm]: el capítulo siguiente), por una sola conexión como antes
        val parts = if (!hls && !calm && ParallelFileDataSource.shares(url, headers)) FileParts.of(url, ua, headers) else null
        // 26-12: los trozos HLS por varias conexiones, como el reproductor (antes por UNA: con un servidor lejano el comienzo no
        // alcanzaba a quedar listo antes de tocar Reproducir)
        val ds = CacheDataSource.Factory().setCache(cache(ctx)).setUpstreamDataSourceFactory(if (parts != null)
            androidx.media3.datasource.DataSource.Factory { ParallelFileDataSource(ua, headers, kickParts, http.createDataSource()) } else if (!hls) http else
            androidx.media3.datasource.DataSource.Factory { ParallelHttpDataSource(ua, headers, kickParts, HlsPrefetcher().apply { skip = { true } }, http.createDataSource(), prio = 1) })
        var budget = MAX_PER_TITLE
        val myGen = precacheGen.get()
        var essential = true // 30-12: lo de partir (listas, clave y primer trozo): no se corta al tocar Reproducir
        fun write(uri: String, pos: Long = 0, len: Long = androidx.media3.common.C.LENGTH_UNSET.toLong(), list: Boolean = false): Long {
            if (budget <= 0 || myGen != precacheGen.get() || stop()) return 0
            // 30-12: lo mismo ya viene en camino (el arranque en paralelo): se espera y se sigue con lo que quedó en el disco
            // (con partes compartidas no hace falta esperar: el reproductor lee las mismas partes a medida que llegan)
            val latch = if (pos == 0L && parts == null) reserve(uri) else null
            if (pos == 0L && parts == null && latch == null) { awaitInflight(uri, KICK_WAIT_MS); return cache(ctx).getCachedBytes(uri, 0, Long.MAX_VALUE).coerceAtLeast(0L) }
            var got = 0L
            try {
                val w = CacheWriter(ds.createDataSource(), DataSpec.Builder().setUri(uri).setPosition(pos).setLength(len)
                    .setFlags(if (list) DataSpec.FLAG_ALLOW_GZIP else 0).build(), null) { _, cached, _ -> got = cached }
                activeWriter = w; activeEssential = parts == null && (list || essential)
                try { w.cache() } catch (e: java.io.InterruptedIOException) { budget = 0; return got } finally {
                    if (activeWriter === w) { activeWriter = null; activeEssential = false }
                }
            } finally { release(uri, latch) }
            if (myGen != precacheGen.get() || stop()) budget = 0 // se tocó Reproducir (o se enfocó otro título): lo que falta ya no se baja aquí
            budget -= got
            return got
        }
        fun text(uri: String): String {
            write(uri, list = true)
            // 30-12: ya se tocó Reproducir (o se enfocó otro título) y la lista no alcanzó a quedar: no se baja aparte aquí
            if ((myGen != precacheGen.get() || stop() || budget <= 0) && !fullyCached(ctx, uri)) throw java.io.InterruptedIOException("ya no hace falta")
            return DataSourceInputStream(ds.createDataSource(), listSpec(uri)).use { it.readBytes() }.toString(Charsets.UTF_8)
        }
        try {
            if (!hls) {
                // Archivo directo (MP4/MKV): el comienzo y, 1.9.278, también el ÍNDICE del archivo, que el reproductor lee
                // antes de mostrar nada: en un MP4 sin «inicio rápido» está al final (moov) y en un MKV la tabla de saltos
                // (Cues) suele ir al final. Sin esto, el reproductor iba al final del archivo y volvía: dos viajes más al
                // servidor antes de la primera imagen (en la TV box, Mi fuente tardaba 3 s con el enlace listo al instante)
                // 31-12 (el usuario: «que cargue prácticamente instantáneo»): el índice va JUSTO DESPUÉS de los primeros 512 KB (antes,
                // recién tras 4 MB: con la ficha abierta 6 s todavía no estaba y se iba a buscar al tocar Reproducir) y, si se retoma a
                // mitad («Continuar viendo»), también el video de ESE minuto: antes no se guardaba y era lo que más tardaba
                val head = 512L * 1024
                parts?.let { it.resume = startSec > 1.0; it.cap = 2; it.until = DIRECT_BYTES }
                write(url, 0, head)
                if (budget > 0) indexOf(ds, http, url, head, parts?.size ?: -1L)?.let { (pos, len) -> write(url, pos, len) }
                val at = if (startSec > 1.0 && budget > 0) resumeAt(ds, url, startSec) else null
                at?.let { (pos, len) -> parts?.until = pos + len; parts?.pin(pos, pos + minOf(len, 1L shl 20)); write(url, pos, minOf(len, 1L shl 20)) }
                essential = false
                if (!afterFirst()) return
                images()
                if (budget <= 0) return
                parts?.cap = Int.MAX_VALUE
                if (at != null) write(url, at.first, at.second) else if (startSec <= 1.0) write(url, 0, DIRECT_BYTES)
                return
            }
            val saved = ConcurrentHashMap<String, String>().also { lists[url] = it }
            val master = text(url)
            saved[url] = master
            if (!master.contains("#EXT-X-STREAM-INF")) { segments(url, master, startSec, ::write, 0.001); essential = false; if (!afterFirst()) return; images(); segments(url, master, startSec, ::write); return }
            // Calidad que elegirá el reproductor (la más alta ≤ 2,8 Mb/s y ≤ la pantalla) y los audios que bajará al
            // prepararse: el latino y, si la lista no dice los CODECS (NetMirror), también el original (05-12, MasterTrim)
            val pl = MasterTrim.plan(master, url, latino, maxq)
            val vUri = pl.variant ?: return
            startVariants[url] = vUri
            val vText = text(vUri); saved[vUri] = vText
            val aTexts = pl.audios.map { a -> a to text(a).also { saved[a] = it } }
            segments(vUri, vText, startSec, ::write, 0.001)
            aTexts.firstOrNull()?.let { a -> segments(a.first, a.second, startSec, ::write, 0.001) }
            essential = false
            if (!afterFirst()) return
            images()
            // 31-12: los trozos del comienzo se bajan a la vez y, con wifi, 20 s: con trozos de 10–12 s (Vimeos, dropcdn) 10 s era UNO
            // solo, y en Vidara, de a uno, 10 s tardaban ~20. Si se toca Reproducir a medio bajar no se cortan (son justo los que
            // el reproductor necesita: se suma a ellos)
            val weak = dev.tvchile.app.tv.LiveLight.weakDevice(ctx)
            val goal = if (!calm && !weak && unmetered(ctx)) 20.0 else TARGET_SEC
            fun together(base: String, playlist: String, n: Int) {
                if (budget <= 0 || myGen != precacheGen.get() || stop()) return
                val writers = java.util.concurrent.ConcurrentLinkedQueue<CacheWriter>()
                val jobs = urisFrom(base, playlist, startSec, goal).filter { !fullyCached(ctx, it) }.take(8).map { u ->
                    java.util.concurrent.FutureTask {
                        if (myGen != precacheGen.get() || stop()) return@FutureTask
                        val latch = reserve(u) ?: return@FutureTask // ya la baja otro
                        try { CacheWriter(ds.createDataSource(), DataSpec(Uri.parse(u)), null, null).also { writers += it }.cache() }
                        catch (_: java.io.IOException) {} finally { release(u, latch) }
                    }
                }
                val pool = java.util.concurrent.Executors.newFixedThreadPool(n, Bg.factory("comienzo"))
                jobs.forEach { pool.execute(it) }
                pool.shutdown()
                while (!pool.awaitTermination(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (stop()) { writers.forEach { it.cancel() }; budget = 0 }
            }
            val calmN = if (calm || weak) 2 else 3
            together(vUri, vText, if (ParallelHttpDataSource.isCrowdShy(headers)) (if (calm || weak) 3 else 6) else calmN)
            // El latino, ~10 s; los otros audios (el original) solo su 1.er trozo: el reproductor lo baja al prepararse y
            // después lo deja (suena el latino)
            for ((n, at) in aTexts.withIndex()) if (n == 0) together(at.first, at.second, calmN) else segments(at.first, at.second, startSec, ::write, 0.001)
        } catch (e: Exception) {
            Log.w(TAG, "no se pudo guardar el comienzo: ${e.message}")
        }
    }

    // Dónde está el índice de un archivo directo que NO quedó en el comienzo guardado: (posición, largo), o null
    private fun indexOf(ds: CacheDataSource.Factory, http: DataSource.Factory, url: String, head: Long, size: Long): Pair<Long, Long>? = runCatching {
        // El largo total: si no quedó anotado (el comienzo se pidió por partes), se pregunta desde el final de lo guardado
        // sin leer nada (el servidor dice cuánto queda; se corta enseguida)
        var total = if (size > 0) size else androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache!!.getContentMetadata(url))
        if (total <= 0) total = http.createDataSource().let { d ->
            try { val left = d.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(head).build()); if (left > 0) head + left else -1L } finally { runCatching { d.close() } }
        }
        if (total <= head) return@runCatching null
        val b = DataSourceInputStream(ds.createDataSource(), DataSpec.Builder().setUri(Uri.parse(url)).setPosition(0).setLength(head).build())
            .use { s -> ByteArray(head.toInt()).let { buf -> var n = 0; while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }; buf.copyOf(n) } }
        val (from, to) = FileParts.indexAt(b, total) ?: return@runCatching if (b.size >= 2 && b[0].toInt() == 0x1A && b[1].toInt() == 0x45)
            minOf(2L * 1024 * 1024, total - head).let { len -> (total - len) to len } else null // MKV que no dice dónde: la cola
        if (to <= head) null else maxOf(from, head).let { p -> p to minOf(to - p, 8L * 1024 * 1024) }
    }.getOrNull()

    // Dónde empieza en el archivo el minuto en que se retoma: (posición, bytes de ~12 s). Lo calculan los mismos lectores del
    // reproductor con lo ya guardado (comienzo e índice): 0 pedidos. null si el archivo no trae índice
    private fun resumeAt(ds: CacheDataSource.Factory, url: String, startSec: Double): Pair<Long, Long>? = runCatching {
        val uri = Uri.parse(url)
        var map: androidx.media3.extractor.SeekMap? = null
        val out = object : androidx.media3.extractor.ExtractorOutput {
            override fun track(id: Int, type: Int): androidx.media3.extractor.TrackOutput = androidx.media3.extractor.DiscardingTrackOutput()
            override fun endTracks() {}
            override fun seekMap(seekMap: androidx.media3.extractor.SeekMap) { map = seekMap }
        }
        val d = ds.createDataSource()
        try {
            var total = -1L
            fun at(pos: Long): androidx.media3.extractor.DefaultExtractorInput {
                runCatching { d.close() }
                val left = d.open(DataSpec.Builder().setUri(uri).setPosition(pos).build())
                if (left > 0) total = pos + left
                return androidx.media3.extractor.DefaultExtractorInput(d, pos, total)
            }
            var input = at(0)
            val ex = androidx.media3.extractor.DefaultExtractorsFactory().createExtractors(uri, emptyMap()).firstOrNull { e ->
                try { e.sniff(input) } catch (_: java.io.EOFException) { false } finally { input.resetPeekPosition() } } ?: return@runCatching null
            ex.init(out)
            val ph = androidx.media3.extractor.PositionHolder()
            for (n in 0 until 50_000) {
                when (ex.read(input, ph)) {
                    androidx.media3.extractor.Extractor.RESULT_SEEK -> input = at(ph.position)
                    androidx.media3.extractor.Extractor.RESULT_END_OF_INPUT -> break
                }
                if (map != null) break
            }
            val m = map?.takeIf { it.isSeekable } ?: return@runCatching null
            val pos = m.getSeekPoints((startSec * 1_000_000).toLong()).first.position
            val dur = m.durationUs / 1_000_000.0
            val len = if (dur > 1 && total > 0) (total / dur * 12).toLong().coerceIn(1L shl 20, 8L shl 20) else 4L shl 20
            if (total > 0 && pos >= total) null else pos to len
        } finally { runCatching { d.close() } }
    }.onFailure { Log.w(TAG, "retomar: ${it.message}") }.getOrNull()

    // Los trozos desde startSec hasta juntar ~10 s (y la clave AES y el trozo de inicio, si los hay)
    private fun segments(base: String, playlist: String, startSec: Double, write: (String, Long, Long) -> Long, targetSec: Double = TARGET_SEC) {
        if (playlist.contains("#EXT-X-BYTERANGE")) return // trozos por rangos: el reproductor los pide distinto
        val unset = androidx.media3.common.C.LENGTH_UNSET.toLong()
        var t = 0.0
        var dur = 0.0
        var collected = 0.0
        for (l in playlist.lines()) {
            val line = l.trim()
            when {
                line.startsWith("#EXTINF:") -> dur = line.removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull() ?: 0.0
                line.startsWith("#EXT-X-KEY") || line.startsWith("#EXT-X-MAP") ->
                    Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)?.let { write(URL(URL(base), it).toString(), 0, unset) }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    if (t + dur > startSec) {
                        if (write(URL(URL(base), line).toString(), 0, unset) <= 0) return
                        collected += dur
                        if (collected >= targetSec) return
                    }
                    t += dur; dur = 0.0
                }
            }
        }
    }
}
