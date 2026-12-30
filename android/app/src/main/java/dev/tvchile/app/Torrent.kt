package dev.tvchile.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.common.PlaybackException
import org.json.JSONObject
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.swig.address
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.ip_filter
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.ln
import kotlin.math.min

// Peerflix (peerflix.mov): torrents en español. Pedido del usuario (02-11): solo en la app, solo audio LATINO y
// SIN COMPARTIR: el teléfono baja de los que tienen la película completa (seeds) y nunca le sube nada a nadie.
//
// Cómo se reproduce (como Stremio, pero dentro de la app): libtorrent baja los trozos ("piezas") del archivo y
// TorrentDataSource se los pasa a ExoPlayer leyendo el archivo a medida que llegan. Si ExoPlayer pide una pieza que
// aún no llegó, espera (el círculo de carga) mientras libtorrent la pide con urgencia.
//
// Trucos para que arranque rápido y no se trabe:
//  1. Se elige el torrent con más seeds entre los latinos, con un tamaño razonable para la red (no los de 60 GB) y
//     que el equipo pueda decodificar (4K/HEVC solo si lo soporta). Si hay varios buenos, se prueban los 2 mejores A
//     LA VEZ y se queda el que llega primero (los otros se borran al instante). A los 20 s sin nada, entran 2 más.
//  2. Primero se piden el comienzo y el final del archivo: ahí está el índice del MKV/MP4 (sin él no empieza ni se
//     puede adelantar). Por eso arranca en segundos y los saltos funcionan.
//  3. Ventana deslizante: las piezas que vienen justo después de lo que se está viendo llevan plazo ("deadline"):
//     libtorrent las pide a varios a la vez y a los más rápidos. Más adelante, ~250 MB con prioridad normal para
//     tener colchón. Lo que ya pasó o está lejos no se pide (ahorra datos y espacio).
//  4. Se anuncia a TODOS los trackers a la vez (más los extra) + DHT, con muchas conexiones al empezar: encuentra
//     gente en 1-3 s en vez de 10-20 s.
//  5. Episodios de una misma temporada en un solo torrent: se reutiliza el mismo (ya conectado) y el siguiente
//     episodio empieza casi al instante.
//  6. Si una pieza no llega en 45 s (nadie la tiene), se avisa al reproductor y pasa a la siguiente opción.
@UnstableApi
object Torrent {
    class NotFound(message: String) : Exception(message)

    // El motor de torrents viene solo para ARM (arm64-v8a y armeabi-v7a)
    val supported: Boolean = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "armeabi-v7a" }

    // Para elegir torrent: lo que el equipo puede reproducir
    data class Device(val maxq: Int, val hevc: Boolean, val av1: Boolean)

    data class Cand(
        val hash: String, val fileIdx: Int, val trackers: List<String>, val size: Long, val seeds: Int,
        val quality: Int, val score: Double, val title: String,
    )

    private val LATINO = Regex("""\blat(ino|am)?\b|🇲🇽|es-419|\bmx\b""", RegexOption.IGNORE_CASE)
    private val HEVC = Regex("""x265|hevc|h\.?265""", RegexOption.IGNORE_CASE)
    private val AV1 = Regex("""\bav1\b""", RegexOption.IGNORE_CASE)
    private val VIDEO_EXT = Regex("""\.(mkv|mp4|m4v|avi|webm|mov|ts)$""", RegexOption.IGNORE_CASE)
    // Trackers públicos extra (además de los que manda Peerflix): más gente encontrada al empezar
    private val EXTRA_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://open.tracker.cl:1337/announce",
        "https://tracker.tamersunion.org:443/announce",
    )
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private const val MARGIN = 800L shl 20 // espacio libre que se deja en el equipo (800 MB)
    private const val HEAD_BYTES = 4L shl 20 // comienzo del archivo (índice): 4 MB
    private const val TAIL_BYTES = 4L shl 20 // final del archivo (índice del MKV/MP4): 4 MB
    // 1.9.208 (pedido del usuario 18-11: «los torrent deben ser agresivos, sobre todo ellos, ya que son muy lentos»):
    // ventana urgente de 48 MB (antes 24), colchón de 400 MB con prioridad normal (antes 250) y, con wifi o cable, TODO
    // el resto del archivo con prioridad baja (antes nada): baja la película entera mientras se ve o en pausa, sin
    // quitarle velocidad a lo urgente. Ya cabía en el equipo (se elige un torrent que entra con 800 MB libres de sobra).
    // Sigue sin compartir (nadie desbloqueado). Con datos móviles, solo la ventana y el colchón
    private const val URGENT_BYTES = 48L shl 20 // con plazo, justo después de lo que se ve
    private const val AHEAD_BYTES = 400L shl 20 // colchón por adelantado
    @Volatile var wholeFile = false // con wifi o cable: el archivo entero (lo fija open())
    private const val PIECE_TIMEOUT_MS = 45_000L

    private var session: SessionManager? = null
    private var dir: File? = null
    private val active = mutableMapOf<String, TorrentHandle>() // hash -> torrent en la sesión
    private var current: Stream? = null

    // ---------- Lista de Peerflix (desde el teléfono) ----------

    // Un torrent concreto (p. ej. el magnet dual latino que entrega LaMovie): parsea el magnet, saca hash y
    // trackers, y arma un único Cand listo para open(). La calidad y el idioma se declaran por fuera (el que
    // llama ya los sabe). file_idx = -1: el que abra lo elegirá por tamaño (pickFile).
    fun candidatesFromMagnet(magnet: String, title: String, quality: Int = 1080): List<Cand> {
        val m = Regex("^magnet:\\?xt=urn:btih:([0-9a-fA-F]{40})").find(magnet) ?: return emptyList()
        val hash = m.groupValues[1].lowercase()
        val trackers = Regex("[?&]tr=([^&]+)").findAll(magnet).map { java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }.toList()
        return listOf(Cand(hash = hash, fileIdx = -1, trackers = trackers, size = 0L, seeds = 1, quality = quality, score = 1.0, title = title))
    }

    @Volatile internal var peerflixDownUntil = 0L // Peerflix no contestó hace poco: no se le pregunta

    // Los torrents latinos de este título, del mejor al peor. info = el `peerflix` del play: { base, type, id }
    fun candidates(ctx: Context, info: JSONObject, device: Device): List<Cand> {
        val base = info.getString("base").trimEnd('/')
        val type = info.getString("type")
        val id = info.getString("id")
        // 1.9.267: la API ya pidió la lista (Peerflix le responde a Cloudflare) y manda solo los latinos: 0 pedidos
        // desde la casa. Sin eso (API antigua o Peerflix lento), se pide como antes
        // 25-12: Peerflix dejó de contestar y cada play esperaba 15 s (a veces dos veces): ahora 4 s para conectar y 6 para
        // responder y, si no contesta, no se le vuelve a preguntar en 20 min (es solo el último respaldo)
        val streams = info.optJSONArray("streams") ?: run {
            if (SystemClock.elapsedRealtime() < peerflixDownUntil) throw IOException("Peerflix no está respondiendo")
            val c = URL("$base/stream/$type/${URLEncoder.encode(id, "UTF-8").replace("%3A", ":")}.json").openConnection() as HttpURLConnection
            c.connectTimeout = 4_000
            c.readTimeout = 6_000
            c.setRequestProperty("User-Agent", UA)
            val body = try {
                if (c.responseCode != 200) throw IOException("Peerflix HTTP ${c.responseCode}")
                c.inputStream.bufferedReader().use { it.readText() }
            } catch (e: IOException) {
                peerflixDownUntil = SystemClock.elapsedRealtime() + 20 * 60_000L
                throw e
            } finally {
                c.disconnect()
            }
            JSONObject(body).optJSONArray("streams")
        } ?: return emptyList()
        val free = freeSpace(storageDir(ctx))
        val minutes = if (type == "series") 45.0 else 110.0
        val out = mutableListOf<Cand>()
        for (i in 0 until streams.length()) {
            val s = streams.optJSONObject(i) ?: continue
            val hash = s.optString("infoHash").lowercase()
            if (!Regex("^[0-9a-f]{40}$").matches(hash)) continue
            val desc = s.optString("description")
            val langs = s.optJSONArray("languages")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            // Solo latino (pedido del usuario): es-419, la bandera de México o "Latino"/"Lat" en el nombre
            if (!langs.any { it.equals("es-419", true) || it.equals("es-MX", true) } && !LATINO.containsMatchIn(desc)) continue
            val seeds = if (s.has("seed")) s.optInt("seed") else 1
            if (seeds <= 0) continue // sin nadie que lo tenga completo: no arrancaría
            val size = s.optLong("sizebytes", 0L)
            if (size > 0 && size > free - MARGIN) continue // no cabe en el equipo
            val q = (s.optString("quality") + " " + s.optString("name")).let { t ->
                when {
                    Regex("4k|2160", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 2160
                    t.contains("1080") -> 1080
                    t.contains("720") -> 720
                    t.contains("480") -> 480
                    else -> 0
                }
            }
            if (q > device.maxq.coerceAtLeast(1080)) continue // 4K solo si la pantalla y el equipo lo aguantan
            if (HEVC.containsMatchIn(desc) && !device.hevc) continue
            if (AV1.containsMatchIn(desc) && !device.av1) continue
            val trackers = s.optJSONArray("sources")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") }
            }.orEmpty()
            // Puntaje: lo que más pesa es cuánta gente lo tiene (velocidad); luego que la tasa de bits sea razonable
            // (un archivo enorme necesita mucha más velocidad para no trabarse) y la calidad
            val kbps = if (size > 0) size * 8.0 / (minutes * 60) / 1000 else 6000.0
            var score = ln(1.0 + seeds) * 10
            score += when (q) { 1080 -> 4.0; 720 -> 2.5; 2160 -> 2.0; else -> 0.0 }
            score -= when { kbps > 25_000 -> 14.0; kbps > 15_000 -> 7.0; kbps > 10_000 -> 2.0; else -> 0.0 }
            if (Regex("""\.avi\b""", RegexOption.IGNORE_CASE).containsMatchIn(desc)) score -= 3.0
            out += Cand(hash, if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1, trackers, size, seeds, q, score, desc.lineSequence().firstOrNull().orEmpty())
        }
        return out.sortedByDescending { it.score }
    }

    // ---------- Sesión de libtorrent ----------

    private fun storageDir(ctx: Context): File {
        // Donde haya más espacio: la memoria interna o la "externa" (en muchos TV es la misma)
        val dirs = listOfNotNull(ctx.cacheDir, ctx.externalCacheDir).map { File(it, "torrents") }
        return dirs.maxByOrNull { freeSpace(it) } ?: File(ctx.cacheDir, "torrents")
    }

    private fun freeSpace(f: File): Long = runCatching {
        f.mkdirs()
        StatFs(f.path).availableBytes
    }.getOrDefault(0L)

    // ---------- 1.9.289 (optimización extrema de los torrents, pedido del usuario: «optimizar al máximo los torrents») ----------
    // a) La red DHT (la «guía» que dice quién tiene cada torrent) ya no se arma desde cero cada vez: al apagar la sesión
    //    se guardan en el equipo los nodos conocidos (`torrent_dht.bin`, solo eso: sin ajustes ni nada del usuario) y al
    //    encenderla se parte con ellos. Antes cada torrent esperaba a que la DHT se armara (varios segundos).
    // b) La ficha de cada torrent ya visto (qué archivos tiene y sus piezas) se guarda (`torrentmeta/<hash>.torrent`,
    //    hasta 200): la próxima vez (otro episodio, volver a verlo, Continuar viendo) no hay que pedírsela a la gente.
    // c) El motor se enciende apenas se toca Reproducir si hay torrents entre las opciones (`warm`), no recién a los
    //    2,5 s cuando les toca partir. Sigue sin compartir nada (sin torrents agregados no hay nada que subir).
    // Mismo motor (libtorrent: el más rápido que hay; cambiarlo no aceleraría). 0 peticiones a la API.
    private var app: Context? = null
    private fun dhtFile(ctx: Context) = File(ctx.filesDir, "torrent_dht.bin")
    private fun metaDir(ctx: Context) = File(ctx.filesDir, "torrentmeta")

    /** Enciende el motor de fondo (si este equipo lo tiene), para que la DHT ya esté armada cuando parta el torrent. */
    fun warm(ctx: Context) {
        if (!supported) return
        val c = ctx.applicationContext
        // 29-12: el hilo se arranca fuera del hilo de la pantalla (crearlo desde ahí llegó a trabarla en la TV box)
        dev.tvchile.app.BgThread({ runCatching { ensureSession(c) } }, "torrent-motor").apply { isDaemon = true }.start()
    }

    private fun saveDht(sm: SessionManager) = runCatching {
        val ctx = app ?: return@runCatching
        val f = org.libtorrent4j.swig.session_handle.save_dht_state
        val buf = org.libtorrent4j.swig.session_params.write_session_params_buf(sm.swig().session_state(f), f)
        val bytes = org.libtorrent4j.Vectors.byte_vector2bytes(buf)
        if (bytes.size > 16) { val tmp = File(dhtFile(ctx).path + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(dhtFile(ctx)) }
    }

    private fun saveMeta(h: TorrentHandle, hash: String) {
        val ctx = app ?: return
        val f = File(metaDir(ctx), "$hash.torrent")
        if (f.exists()) return
        Thread({ runCatching {
            val atp = org.libtorrent4j.swig.add_torrent_params()
            atp.set_ti(h.torrentFile().swig())
            val bytes = org.libtorrent4j.Vectors.byte_vector2bytes(org.libtorrent4j.swig.libtorrent.write_torrent_file_buf_ex(atp))
            if (bytes.size < 64) return@runCatching
            metaDir(ctx).mkdirs()
            val tmp = File(f.path + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(f)
            metaDir(ctx).listFiles()?.takeIf { it.size > 200 }?.let { fs -> fs.sortedBy { it.lastModified() }.take(fs.size - 200).forEach { it.delete() } }
        } }, "torrent-ficha").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    private fun loadMeta(hash: String): TorrentInfo? = runCatching {
        val f = File(metaDir(app ?: return null), "$hash.torrent")
        if (!f.exists()) null else TorrentInfo(f.readBytes()).also { f.setLastModified(System.currentTimeMillis()) }
    }.getOrNull()

    @Synchronized
    private fun ensureSession(ctx: Context): SessionManager {
        session?.let { if (it.isRunning) return it }
        app = ctx.applicationContext
        val d = storageDir(ctx)
        d.deleteRecursively() // restos de una vez anterior (la app se cerró de golpe)
        d.mkdirs()
        dir = d
        val sp = SettingsPack()
        fun int(k: settings_pack.int_types, v: Int) = sp.setInteger(k.swigValue(), v)
        fun bool(k: settings_pack.bool_types, v: Boolean) = sp.setBoolean(k.swigValue(), v)
        // ---- SIN COMPARTIR (pedido del usuario): nunca se le sube nada a nadie ----
        int(settings_pack.int_types.choking_algorithm, settings_pack.choking_algorithm_t.fixed_slots_choker.swigValue())
        int(settings_pack.int_types.unchoke_slots_limit, 0) // nadie queda "desbloqueado" para pedirnos piezas
        // OJO: aunque los cupos sean 0, libtorrent desbloquea a 1 al azar ("optimistic unchoke": max(1, cupos/5)) y la
        // app SUBÍA video (probado: 144 MB a un tercero). Con -1 se cae (error de libtorrent). Lo que sirve: que esa
        // ronda solo ocurra al encender la sesión (sin nadie conectado aún) y no se repita en 11 días (la sesión se
        // apaga al salir del reproductor). No subir de 1.000.000 s: con Int.MAX/2 se desborda adentro y se cae
        int(settings_pack.int_types.num_optimistic_unchoke_slots, 0)
        int(settings_pack.int_types.optimistic_unchoke_interval, 1_000_000)
        int(settings_pack.int_types.allowed_fast_set_size, 0) // tampoco las piezas "allowed fast" (se piden aun bloqueado)
        // SIN tope de subida a propósito: libtorrent cuenta ahí también los mensajes de control (saludo, pedidos de
        // piezas) y, con tope, frena la BAJADA (probado: con 1 byte/s no conectaba; con 100 KB/s bajaba a ~1 MB/s).
        // Lo que impide subir video es lo de arriba: nadie desbloqueado ni piezas "allowed fast" (probado: 0 bytes)
        int(settings_pack.int_types.seeding_piece_quota, 0)
        int(settings_pack.int_types.active_seeds, 0)
        bool(settings_pack.bool_types.enable_upnp, false) // no abre puertos en el router del usuario
        bool(settings_pack.bool_types.enable_natpmp, false)
        bool(settings_pack.bool_types.enable_lsd, false) // no se anuncia en la red local
        // ---- Velocidad: encontrar gente rápido y pedirle mucho ----
        bool(settings_pack.bool_types.enable_dht, true)
        bool(settings_pack.bool_types.announce_to_all_trackers, true)
        bool(settings_pack.bool_types.announce_to_all_tiers, true)
        bool(settings_pack.bool_types.prefer_udp_trackers, true)
        bool(settings_pack.bool_types.strict_end_game_mode, false) // pide la última parte de una pieza a varios
        bool(settings_pack.bool_types.smooth_connects, false) // conecta a muchos de golpe al empezar
        // Cuando ya bajó la ventana pedida el torrent queda "terminado" y, por defecto, corta a los seeds: al avanzar la
        // película habría que volver a encontrarlos (trabones). Así se mantienen conectados
        bool(settings_pack.bool_types.close_redundant_connections, false)
        int(settings_pack.int_types.connection_speed, 60) // conexiones nuevas por segundo
        int(settings_pack.int_types.torrent_connect_boost, 60) // conexiones inmediatas al agregar el torrent
        int(settings_pack.int_types.connections_limit, 300)
        int(settings_pack.int_types.peer_connect_timeout, 7)
        int(settings_pack.int_types.request_timeout, 15)
        int(settings_pack.int_types.piece_timeout, 10) // pieza urgente que no llega: se pide a otro
        int(settings_pack.int_types.max_out_request_queue, 1500)
        int(settings_pack.int_types.request_queue_time, 2)
        int(settings_pack.int_types.whole_pieces_threshold, 5)
        int(settings_pack.int_types.min_reconnect_time, 10)
        int(settings_pack.int_types.active_downloads, 8)
        int(settings_pack.int_types.active_limit, 8)
        int(settings_pack.int_types.tick_interval, 250)
        // a) con los nodos DHT guardados (si el archivo falla, como antes)
        val params = runCatching { dhtFile(ctx).takeIf { it.exists() }?.readBytes()?.let { SessionParams(it).also { p -> p.setSettings(sp) } } }.getOrNull() ?: SessionParams(sp)
        params.setPosixDiskIO() // escrituras normales al archivo: se pueden leer al instante desde ExoPlayer
        val sm = SessionManager(false)
        sm.start(params)
        // Los equipos de la red local (misma casa / Wi-Fi) van, por defecto, en una clase que se salta los cupos de
        // desbloqueo: se les subiría video aunque todo lo de arriba diga 0 (probado). Todos a la clase normal
        val ec = error_code()
        val classes = ip_filter()
        classes.add_rule(address.from_string("0.0.0.0", ec), address.from_string("255.255.255.255", ec), 1L)
        classes.add_rule(address.from_string("::", ec), address.from_string("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff", ec), 1L)
        sm.swig().set_peer_class_filter(classes)
        session = sm
        return sm
    }

    // Se sale del reproductor: se borra todo lo bajado y se apaga la sesión (no queda nada conectado de fondo)
    @Synchronized
    fun release() {
        current?.close()
        current = null
        val sm = session ?: return
        active.values.forEach { h -> runCatching { sm.remove(h, SessionHandle.DELETE_FILES) } }
        active.clear()
        saveDht(sm) // a) para partir con la DHT armada la próxima vez
        runCatching { sm.stop() }
        session = null
        dir?.let { d -> Thread { runCatching { d.deleteRecursively() } }.start() }
    }

    private fun add(sm: SessionManager, c: Cand): TorrentHandle {
        active[c.hash]?.takeIf { it.isValid }?.let { return it }
        val magnet = StringBuilder("magnet:?xt=urn:btih:").append(c.hash)
        (c.trackers + EXTRA_TRACKERS).distinct().forEach { magnet.append("&tr=").append(URLEncoder.encode(it, "UTF-8")) }
        val p = AddTorrentParams.parseMagnetUri(magnet.toString())
        loadMeta(c.hash)?.let { runCatching { p.setTorrentInfo(it) } } // b) la ficha ya guardada: no se pide a la gente
        p.setSavePath(dir!!.absolutePath)
        // Empieza ya (sin cola). Sin DEFAULT_DONT_DOWNLOAD: con él, al llegar la ficha del torrent quedaba "terminado"
        // y cortaba a los seeds antes de elegir las piezas (las piezas se eligen apenas llega la ficha: Stream.start)
        p.setFlags(p.getFlags()
            .and_(TorrentFlags.AUTO_MANAGED.inv())
            .and_(TorrentFlags.PAUSED.inv())
            .and_(TorrentFlags.SEQUENTIAL_DOWNLOAD.inv()))
        p.setMaxUploads(0) // nadie desbloqueado en este torrent (además del límite de la sesión)
        val ec = error_code()
        val h = TorrentHandle(sm.swig().add_torrent(p.swig(), ec))
        if (ec.value() != 0 || !h.isValid) throw IOException("torrent: ${ec.message()}")
        active[c.hash] = h
        return h
    }

    private fun drop(sm: SessionManager, hash: String) {
        val h = active.remove(hash) ?: return
        runCatching { sm.remove(h, SessionHandle.DELETE_FILES) }
    }

    // ---------- Abrir: probar los mejores a la vez y quedarse con el que llega primero ----------

    // alive: el reproductor sigue abierto (si se cerró, se deja de esperar). onStatus: texto para la pantalla de carga ("Conectando… 12 personas"). Lanza NotFound si ninguno arranca
    fun open(ctx: Context, cands: List<Cand>, alive: () -> Boolean, onStatus: (String) -> Unit): Stream {
        wholeFile = VideoStart.unmetered(ctx)
        if (cands.isEmpty()) throw NotFound("Peerflix no tiene este título en latino")
        val sm = ensureSession(ctx)
        // El mismo torrent (otro episodio de la temporada): se reutiliza, ya está conectado
        synchronized(this) {
            current?.let { cur -> cands.firstOrNull { it.hash == cur.hash } }?.let { c ->
                val h = active[c.hash]
                if (h != null && h.isValid && h.status().hasMetadata()) {
                    current?.close()
                    return Stream(h, c.hash, pickFile(h, c.fileIdx), dir!!).also { it.start(); current = it }
                }
            }
            // Lo de antes (otro título) se borra
            current?.close()
            current = null
            active.keys.filter { k -> cands.none { it.hash == k } }.forEach { drop(sm, it) }
        }
        val racing = mutableListOf<Cand>()
        val streams = mutableMapOf<String, Stream>()
        fun join(n: Int) = cands.filter { it !in racing }.take(n).forEach { c ->
            runCatching { add(sm, c) }.onSuccess { racing += c }
        }
        join(2)
        val t0 = SystemClock.elapsedRealtime()
        var widened = false
        var lastMsg = ""
        while (true) {
            if (Thread.interrupted() || !alive()) {
                synchronized(this) { racing.forEach { drop(sm, it.hash) } }
                throw InterruptedIOException()
            }
            val elapsed = SystemClock.elapsedRealtime() - t0
            var peers = 0
            var rate = 0
            for (c in racing.toList()) {
                val h = active[c.hash] ?: continue
                val st = h.status()
                peers += st.numPeers()
                rate += st.downloadPayloadRate()
                if (st.hasMetadata() && c.hash !in streams) {
                    saveMeta(h, c.hash) // b)
                    streams[c.hash] = Stream(h, c.hash, pickFile(h, c.fileIdx), dir!!).also { it.start() }
                }
                val s = streams[c.hash] ?: continue
                // Ganó: ya tiene el comienzo del archivo (lo que ExoPlayer pide primero)
                if (s.headReady()) {
                    synchronized(this) {
                        racing.filter { it.hash != c.hash }.forEach { drop(sm, it.hash) }
                        current = s
                    }
                    return s
                }
            }
            val msg = if (peers == 0) "Buscando el video…" else "Conectando… ${peers} ${if (peers == 1) "persona" else "personas"}" +
                if (rate > 0) " · ${"%.1f".format(rate / 1_048_576.0)} MB/s" else ""
            if (msg != lastMsg) onStatus(msg) // solo si cambió (no redibujar la pantalla cada 50 ms)
            lastMsg = msg
            // 20 s sin nada: entran los 2 siguientes; 50 s: no arranca (la siguiente fuente)
            if (!widened && elapsed > 20_000 && streams.values.none { it.anyProgress() }) {
                widened = true
                join(2)
            }
            if (elapsed > 50_000) {
                synchronized(this) { racing.forEach { drop(sm, it.hash) } }
                throw NotFound("El torrent no arrancó (sin gente compartiendo)")
            }
            Thread.sleep(if (streams.isEmpty()) 50 else 150) // la ficha recién llegada: elegir piezas al instante
        }
    }

    // El archivo de video del torrent: el que dice Peerflix o, si no lo dice, el video más grande
    private fun pickFile(h: TorrentHandle, fileIdx: Int): Int {
        val fs = h.torrentFile().files()
        if (fileIdx in 0 until fs.numFiles()) return fileIdx
        return (0 until fs.numFiles()).filter { VIDEO_EXT.containsMatchIn(fs.fileName(it)) }.maxByOrNull { fs.fileSize(it) }
            ?: (0 until fs.numFiles()).maxByOrNull { fs.fileSize(it) } ?: 0
    }

    fun statusText(): String? {
        val st = current?.handle?.takeIf { it.isValid }?.status() ?: return null
        val rate = st.downloadPayloadRate()
        return "Cargando… ${st.numPeers()} ${if (st.numPeers() == 1) "persona" else "personas"}" +
            if (rate > 0) " · ${"%.1f".format(rate / 1_048_576.0)} MB/s" else ""
    }

    // ---------- Un archivo del torrent, para leer mientras baja ----------

    class Stream(val handle: TorrentHandle, val hash: String, val fileIdx: Int, dir: File) {
        private val ti = handle.torrentFile()
        private val fs = ti.files()
        val size: Long = fs.fileSize(fileIdx)
        private val offset: Long = fs.fileOffset(fileIdx)
        private val pieceLen: Long = ti.pieceLength().toLong()
        private val numPieces = ti.numPieces()
        val first = (offset / pieceLen).toInt()
        val last = ((offset + size - 1) / pieceLen).toInt()
        val file = File(dir, fs.filePath(fileIdx))
        @Volatile var closed = false
        private var focus = -1
        private val headPieces = (first..min(last, pieceAt(HEAD_BYTES - 1))).toList()
        private val tailPieces = (min(last, pieceAt((size - TAIL_BYTES).coerceAtLeast(0)))..last).toList()

        fun pieceAt(pos: Long) = ((offset + pos) / pieceLen).toInt().coerceIn(0, numPieces - 1)
        fun bytesToPieceEnd(pos: Long) = (pieceAt(pos) + 1) * pieceLen - (offset + pos)

        fun start() {
            // Solo este archivo (los demás episodios o extras del torrent, nada)
            handle.prioritizeFiles(Array(fs.numFiles()) { if (it == fileIdx) Priority.DEFAULT else Priority.IGNORE })
            focusAt(0, force = true)
        }

        fun headReady() = handle.havePiece(first)
        fun anyProgress() = handle.status().totalWantedDone() > 0

        // Pone la ventana de descarga en la pieza `p`: plazo a las urgentes, prioridad normal al colchón y nada al resto
        @Synchronized
        fun focusAt(pos: Long, force: Boolean = false) {
            if (closed || !handle.isValid) return
            val p = pieceAt(pos)
            // Avanza la ventana cada 2 piezas (no en cada lectura); un salto la mueve al instante
            if (!force && focus >= 0 && p >= focus && p < focus + 2) return
            focus = p
            val urgent = (URGENT_BYTES / pieceLen).toInt().coerceAtLeast(3)
            val ahead = (AHEAD_BYTES / pieceLen).toInt().coerceAtLeast(urgent + 4)
            val prio = Array(numPieces) { Priority.IGNORE }
            for (i in headPieces) prio[i] = Priority.TOP_PRIORITY
            for (i in tailPieces) prio[i] = Priority.TOP_PRIORITY
            for (i in p..min(last, p + ahead)) prio[i] = if (i < p + urgent) Priority.TOP_PRIORITY else Priority.DEFAULT
            if (wholeFile) for (i in p + ahead + 1..last) prio[i] = Priority.LOW // el resto, cuando sobra velocidad
            handle.prioritizePieces(prio)
            val sw = handle.swig()
            sw.clear_piece_deadlines()
            // Comienzo y final primero (índice del archivo), luego lo que se va a ver, en orden
            var k = 0
            if (!handle.havePiece(first)) headPieces.forEach { if (!handle.havePiece(it)) sw.set_piece_deadline(it, 100 * k++) }
            tailPieces.forEach { if (!handle.havePiece(it)) sw.set_piece_deadline(it, 300 + 100 * k++) }
            for (i in p..min(last, p + urgent)) if (!handle.havePiece(i)) sw.set_piece_deadline(i, 200 + 250 * (i - p))
        }

        // Espera la pieza (ExoPlayer muestra "cargando"). Si en 45 s no llega, falla y pasa a otra opción
        fun waitFor(pos: Long) {
            val piece = pieceAt(pos)
            if (handle.havePiece(piece)) return
            focusAt(pos, force = focus < 0 || piece < focus || piece > focus + 2)
            val t0 = SystemClock.elapsedRealtime()
            while (!handle.havePiece(piece)) {
                if (closed) throw InterruptedIOException("cerrado")
                if (SystemClock.elapsedRealtime() - t0 > PIECE_TIMEOUT_MS) throw IOException("El torrent no avanza")
                try {
                    Thread.sleep(30)
                } catch (e: InterruptedException) {
                    throw InterruptedIOException()
                }
            }
        }

        fun close() {
            closed = true
        }
    }

    // ---------- ExoPlayer lee el archivo a medida que llega ----------

    class DataSource(private val s: Stream) : BaseDataSource(false) {
        private var raf: RandomAccessFile? = null
        private var uri: Uri? = null
        private var pos = 0L
        private var remaining = 0L
        private var opened = false

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            pos = dataSpec.position
            if (pos > s.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else s.size - pos
            s.focusAt(pos, force = true) // un salto: la ventana se mueve ahí al instante
            opened = true
            transferStarted(dataSpec)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return C.RESULT_END_OF_INPUT
            s.waitFor(pos)
            s.focusAt(pos)
            val f = raf ?: RandomAccessFile(s.file, "r").also { raf = it }
            val n = min(min(length.toLong(), remaining), s.bytesToPieceEnd(pos)).toInt()
            f.seek(pos)
            val r = f.read(buffer, offset, n)
            if (r < 0) throw IOException("El archivo del torrent terminó antes")
            pos += r
            remaining -= r
            bytesTransferred(r)
            return r
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            runCatching { raf?.close() }
            raf = null
            uri = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
