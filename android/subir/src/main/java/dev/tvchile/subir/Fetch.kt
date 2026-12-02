package dev.tvchile.subir

import android.net.Uri
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Traer el video desde un enlace (01-12, pedidos del usuario: «que le pueda dar el enlace del torrent», «un enlace
 * directo como site.com/video.mp4, .mkv, .avi o cualquier formato» y «que descargue y suba lo más rápido posible»).
 *  - Enlace directo: si el servidor deja pedir por partes (Range), cada parte de 2 GB se baja directo a su archivo
 *    con VARIAS conexiones a la vez (trozos de 8 MB; sigue donde quedó: los trozos listos quedan anotados al lado);
 *    si no deja, se baja entero primero con una conexión.
 *  - Torrent (magnet o enlace a un .torrent): libtorrent, SIN COMPARTIR (igual que la app de TV): solo el archivo de
 *    video más grande. Corre de fondo ([TorrentRun]) y la subida va tomando cada parte de 2 GB apenas está completa:
 *    la parte que toca se baja primero (prioridad alta), así la 1.ª se sube mientras baja el resto.
 */
object Fetch {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    private val VIDEO_EXT = Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|wmv|webm|ts|m2ts|mpg|mpeg|flv|3gp|ogv|vob|divx|rmvb)$")
    private const val CHUNK = 8L shl 20 // trozo de un enlace directo (8 MB)
    const val CONNS = 6 // conexiones a la vez en un enlace directo

    fun isTorrent(link: String) = link.startsWith("magnet:", true) || Regex("(?i)\\.torrent(\\?|$)").containsMatchIn(link)

    /** Nombre aproximado para adivinar el título antes de bajar nada. */
    fun guessName(link: String): String {
        if (link.startsWith("magnet:", true)) {
            Regex("[?&]dn=([^&]+)").find(link)?.let { return runCatching { URLDecoder.decode(it.groupValues[1], "UTF-8") }.getOrDefault(it.groupValues[1]) }
            return "video"
        }
        val path = runCatching { Uri.parse(link).lastPathSegment }.getOrNull() ?: return "video"
        return runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
    }

    // ---------- Enlace directo ----------

    class Remote(val url: String, val name: String, val size: Long, val ranges: Boolean)

    private fun open(url: String, range: String?): HttpURLConnection {
        var u = url
        repeat(8) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000; c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept-Encoding", "identity")
            if (range != null) c.setRequestProperty("Range", range)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IOException("el enlace redirige sin destino")
                c.disconnect()
                u = URL(URL(u), loc).toString()
                return@repeat
            }
            if (code >= 400) { c.disconnect(); throw IOException("el servidor del video respondió $code") }
            return c
        }
        throw IOException("demasiadas redirecciones")
    }

    /** Pregunta nombre, tamaño y si deja pedir por partes (1 pedido de 1 byte). */
    fun probe(link: String): Remote {
        val c = open(link, "bytes=0-0")
        try {
            val total = c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull()
            val ranges = c.responseCode == 206 && total != null
            val size = total ?: c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            if (size <= 0) throw IOException("el servidor no dice cuánto pesa el video")
            val type = c.contentType?.lowercase() ?: ""
            if (type.startsWith("text/html")) throw IOException("el enlace abre una página, no un video. Usa el enlace directo al archivo")
            var name = c.getHeaderField("Content-Disposition")?.let { d ->
                Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                    ?: Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)
            } ?: guessName(c.url.toString())
            name = name.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim().ifEmpty { "video" }
            if (!name.contains('.')) name += when {
                "matroska" in type -> ".mkv"; "webm" in type -> ".webm"; "avi" in type -> ".avi"; "mp2t" in type -> ".ts"; else -> ".mp4"
            }
            return Remote(c.url.toString(), name, size, ranges)
        } finally { c.disconnect() }
    }

    /**
     * Baja [from, from+len) del enlace a [to]. Con partes (Range): [CONNS] conexiones a la vez, cada una pide trozos de
     * 8 MB y escribe en su lugar; los trozos listos se anotan en «<archivo>.ok» (sigue donde quedó). Sin partes: una
     * conexión, desde cero si se corta. progress recibe lo bajado de esta parte.
     */
    fun range(r: Remote, from: Long, len: Long, to: File, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        if (!r.ranges) { single(r, len, to, cancelled, progress); return }
        val okFile = File(to.path + ".ok")
        val chunks = ((len + CHUNK - 1) / CHUNK).toInt()
        val done = java.util.Collections.synchronizedSet(HashSet<Int>())
        if (to.exists() && okFile.exists()) okFile.readLines().mapNotNullTo(done) { it.trim().toIntOrNull() }
        else { to.delete(); okFile.delete() }
        if (done.size >= chunks && to.length() == len) { okFile.delete(); progress(len); return }
        RandomAccessFile(to, "rw").use { it.setLength(len) }
        val bytes = AtomicLong(done.sumOf { i -> minOf(CHUNK, len - i * CHUNK) })
        val next = AtomicInteger(0)
        val failure = arrayOfNulls<Throwable>(1)
        val okOut = java.io.FileOutputStream(okFile, true).bufferedWriter()
        val workers = (1..minOf(CONNS, chunks)).map {
            Thread {
                try {
                    RandomAccessFile(to, "rw").use { out ->
                        val buf = ByteArray(256 shl 10)
                        while (failure[0] == null) {
                            val i = next.getAndIncrement()
                            if (i >= chunks) break
                            if (i in done) continue
                            val a = i * CHUNK
                            val b = minOf(len, a + CHUNK)
                            var tries = 0
                            while (true) {
                                if (cancelled()) throw IOException("detenido")
                                var got = 0L
                                try {
                                    val c = open(r.url, "bytes=${from + a}-${from + b - 1}")
                                    try {
                                        if (c.responseCode != 206) throw IOException("el servidor dejó de aceptar partes")
                                        c.inputStream.use { input ->
                                            out.seek(a)
                                            while (got < b - a) {
                                                if (cancelled()) throw IOException("detenido")
                                                val n = input.read(buf, 0, minOf(buf.size.toLong(), b - a - got).toInt())
                                                if (n < 0) break
                                                out.write(buf, 0, n); got += n
                                                bytes.addAndGet(n.toLong())
                                            }
                                        }
                                    } finally { c.disconnect() }
                                    if (got < b - a) throw IOException("el servidor cortó el trozo")
                                    break
                                } catch (e: IOException) {
                                    bytes.addAndGet(-got) // ese trozo se vuelve a pedir entero
                                    if (e.message == "detenido" || ++tries > 12) throw e
                                    Thread.sleep(minOf(30_000L, 2_000L * tries))
                                }
                            }
                            done.add(i)
                            synchronized(okOut) { okOut.write("$i\n"); okOut.flush() }
                        }
                    }
                } catch (e: Throwable) { synchronized(failure) { if (failure[0] == null) failure[0] = e } }
            }.apply { isDaemon = true; start() }
        }
        try {
            while (workers.any { it.isAlive }) {
                progress(bytes.get())
                workers.forEach { it.join(1500) }
            }
        } finally { runCatching { okOut.close() } }
        failure[0]?.let { throw (it as? IOException ?: IOException(it.message ?: "error al bajar")) }
        if (done.size < chunks) throw IOException("faltaron trozos del video")
        okFile.delete()
        progress(len)
    }

    // Servidor sin partes: una conexión, todo de una vez
    private fun single(r: Remote, len: Long, to: File, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        var tries = 0
        while (true) {
            try {
                to.delete()
                val c = open(r.url, null)
                try {
                    c.inputStream.use { input ->
                        java.io.FileOutputStream(to).use { out ->
                            val buf = ByteArray(1 shl 20)
                            var done = 0L
                            var shown = 0L
                            while (done < len) {
                                if (cancelled()) throw IOException("detenido")
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), len - done).toInt())
                                if (n < 0) break
                                out.write(buf, 0, n); done += n
                                if (done - shown > 8_000_000) { shown = done; progress(done) }
                            }
                        }
                    }
                } finally { c.disconnect() }
                if (to.length() < len) throw IOException("el servidor cortó el video")
                progress(len)
                return
            } catch (e: IOException) {
                if (e.message == "detenido" || ++tries > 6) throw e
                Thread.sleep(minOf(30_000L, 3_000L * tries))
            }
        }
    }

    // ---------- Torrent ----------

    // Trackers públicos grandes: se suman a los del torrent (más gente encontrada)
    private val TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://open.tracker.cl:1337/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.theoks.net:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://opentracker.io:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
        "http://tracker.opentrackr.org:1337/announce",
    )

    private fun session(dht: File): SessionManager {
        val sp = SettingsPack()
        fun int(k: settings_pack.int_types, v: Int) = sp.setInteger(k.swigValue(), v)
        fun bool(k: settings_pack.bool_types, v: Boolean) = sp.setBoolean(k.swigValue(), v)
        // SIN COMPARTIR (como la app de TV, Torrent.kt): nadie desbloqueado, sin «allowed fast», sin sembrar.
        // Sin tope de subida a propósito: con tope libtorrent frena también la BAJADA (probado en la app de TV)
        int(settings_pack.int_types.choking_algorithm, settings_pack.choking_algorithm_t.fixed_slots_choker.swigValue())
        int(settings_pack.int_types.unchoke_slots_limit, 0)
        int(settings_pack.int_types.num_optimistic_unchoke_slots, 0)
        int(settings_pack.int_types.optimistic_unchoke_interval, 1_000_000)
        int(settings_pack.int_types.allowed_fast_set_size, 0)
        int(settings_pack.int_types.seeding_piece_quota, 0)
        int(settings_pack.int_types.active_seeds, 0)
        // 1.3 (el usuario: «en la app de torrent descarga mucho más rápido»): como las apps de torrent normales, se abre
        // un puerto en el router (UPnP / NAT-PMP) y se busca gente en la red local. Así la gente que también está detrás
        // de un router puede conectarse con este celular (antes solo se podía llegar a quien tuviera el puerto abierto:
        // pocas personas). NO cambia lo de compartir: sigue sin subirle video a nadie (lo de arriba)
        bool(settings_pack.bool_types.enable_upnp, true)
        bool(settings_pack.bool_types.enable_natpmp, true)
        bool(settings_pack.bool_types.enable_lsd, true)
        bool(settings_pack.bool_types.enable_incoming_utp, true)
        bool(settings_pack.bool_types.enable_outgoing_utp, true)
        bool(settings_pack.bool_types.enable_incoming_tcp, true)
        bool(settings_pack.bool_types.enable_outgoing_tcp, true)
        int(settings_pack.int_types.max_peerlist_size, 4000)
        // Encontrar gente rápido y pedirle mucho (igual que la app de TV)
        bool(settings_pack.bool_types.enable_dht, true)
        bool(settings_pack.bool_types.announce_to_all_trackers, true)
        bool(settings_pack.bool_types.announce_to_all_tiers, true)
        bool(settings_pack.bool_types.prefer_udp_trackers, true)
        bool(settings_pack.bool_types.smooth_connects, false)
        bool(settings_pack.bool_types.close_redundant_connections, false)
        int(settings_pack.int_types.connection_speed, 60)
        int(settings_pack.int_types.torrent_connect_boost, 60)
        int(settings_pack.int_types.connections_limit, 300)
        int(settings_pack.int_types.peer_connect_timeout, 7)
        int(settings_pack.int_types.request_timeout, 15)
        int(settings_pack.int_types.max_out_request_queue, 1500)
        int(settings_pack.int_types.min_reconnect_time, 10)
        int(settings_pack.int_types.request_queue_time, 3)
        int(settings_pack.int_types.whole_pieces_threshold, 5)
        // Con los nodos de la red DHT guardados la vez anterior (si no hay o fallan, desde cero)
        val p = runCatching { dht.takeIf { it.exists() }?.readBytes()?.let { SessionParams(it).also { x -> x.setSettings(sp) } } }.getOrNull() ?: SessionParams(sp)
        p.setPosixDiskIO()
        val sm = SessionManager(false).also { it.start(p) }
        // Los equipos de la misma red (casa / wifi) van por defecto en una clase que se salta los cupos: se les subiría
        // video aunque todo lo de arriba diga 0 (probado en la app de TV). Todos a la clase normal
        runCatching {
            val ec = org.libtorrent4j.swig.error_code()
            val classes = org.libtorrent4j.swig.ip_filter()
            classes.add_rule(org.libtorrent4j.swig.address.from_string("0.0.0.0", ec), org.libtorrent4j.swig.address.from_string("255.255.255.255", ec), 1L)
            classes.add_rule(org.libtorrent4j.swig.address.from_string("::", ec), org.libtorrent4j.swig.address.from_string("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff", ec), 1L)
            sm.swig().set_peer_class_filter(classes)
        }
        return sm
    }

    private fun saveDht(sm: SessionManager, dht: File) = runCatching {
        val f = org.libtorrent4j.swig.session_handle.save_dht_state
        val buf = org.libtorrent4j.swig.session_params.write_session_params_buf(sm.swig().session_state(f), f)
        val bytes = org.libtorrent4j.Vectors.byte_vector2bytes(buf)
        if (bytes.size > 16) { val tmp = File(dht.path + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(dht) }
    }

    /**
     * Un torrent bajando de fondo (en su propio hilo). La subida pregunta [have] por cada parte y le dice con [focus]
     * cuál necesita primero. Se apaga con [stop] (el archivo queda; lo borra quien lo usó).
     */
    class TorrentRun(private val link: String, private val dir: File, private val dht: File) {
        @Volatile var file: File? = null; private set
        @Volatile var size = 0L; private set
        @Volatile var error: Throwable? = null; private set
        @Volatile var finished = false; private set
        @Volatile var status = "Buscando el torrent…"; private set
        @Volatile var downloaded = 0L; private set
        @Volatile private var stopped = false
        @Volatile private var handle: TorrentHandle? = null
        @Volatile private var focusRange: LongRange? = null
        private var fileOffset = 0L
        private var pieceLen = 1L
        private var numPieces = 0
        private val thread = Thread({ run() }, "torrent").apply { isDaemon = true }

        fun start(): TorrentRun { thread.start(); return this }
        fun stop() { stopped = true; thread.join(15_000) }

        private fun pieces(a: Long, b: Long): IntRange {
            val first = ((fileOffset + a) / pieceLen).toInt()
            val last = ((fileOffset + b - 1) / pieceLen).toInt().coerceAtMost(numPieces - 1)
            return first..last
        }

        /** ¿Está completo [a, b) del archivo? */
        fun have(a: Long, b: Long): Boolean {
            if (finished) return true
            val h = handle ?: return false
            return runCatching { pieces(a, b).all { h.havePiece(it) } }.getOrDefault(false)
        }

        /** La parte [a, b) se necesita primero: sus piezas van con prioridad alta. */
        fun focus(a: Long, b: Long) { focusRange = a until b; applyFocus() }

        private fun applyFocus() {
            val h = handle ?: return
            val r = focusRange ?: return
            runCatching {
                val top = pieces(r.first, r.last + 1)
                val first = pieces(0, size).first
                val last = pieces(0, size).last
                val prio = Array(numPieces) { i -> if (i < first || i > last) Priority.IGNORE else if (i in top) Priority.TOP_PRIORITY else Priority.DEFAULT }
                h.prioritizePieces(prio)
            }
        }

        private fun run() {
            dir.mkdirs()
            val sm = session(dht)
            try {
                // 1.4 (el usuario: «desde la 1.3 se queda todo el tiempo buscando torrent»). Antes la ficha del torrent
                // (qué archivos trae) se pedía con fetchMagnet: esperaba callado hasta 10 min, después SACABA el torrent de la
                // sesión (perdiendo a la gente ya encontrada) y lo volvía a agregar, y en cada reintento empezaba de cero.
                // Ahora se agrega una sola vez y la ficha llega en el mismo torrent (como la app de TV, Torrent.kt.add);
                // mientras tanto se ve cuánta gente y cuántos nodos de la red hay. La ficha se guarda en la carpeta del
                // trabajo (meta.torrent): un reintento no la vuelve a buscar
                val meta = File(dir, "meta.torrent")
                var saved: TorrentInfo? = runCatching { if (meta.length() > 64) TorrentInfo(meta.readBytes()) else null }.getOrNull()
                val magnet = if (link.startsWith("magnet:", true)) link else {
                    if (saved == null) {
                        val c = open(link, null)
                        val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
                        if (bytes.size > 20_000_000) throw IOException("el archivo .torrent es demasiado grande")
                        saved = TorrentInfo(bytes)
                        runCatching { meta.writeBytes(bytes) }
                    }
                    "magnet:?xt=urn:btih:" + saved!!.infoHash().toHex()
                }
                val p = AddTorrentParams.parseMagnetUri(magnet + TRACKERS.joinToString("") { "&tr=" + Uri.encode(it) })
                saved?.let { runCatching { p.setTorrentInfo(it) } }
                p.setSavePath(dir.absolutePath)
                p.setFlags(p.getFlags()
                    .and_(TorrentFlags.AUTO_MANAGED.inv())
                    .and_(TorrentFlags.PAUSED.inv())
                    .and_(TorrentFlags.SEQUENTIAL_DOWNLOAD.inv()))
                p.setMaxUploads(0) // nadie desbloqueado en este torrent (además de lo de la sesión): no se comparte
                val ec = error_code()
                val h = TorrentHandle(sm.swig().add_torrent(p.swig(), ec))
                if (ec.value() != 0 || !h.isValid) throw IOException("no se pudo empezar el torrent: ${ec.message()}")
                TRACKERS.forEach { t -> runCatching { h.addTracker(AnnounceEntry(t)) } }
                val t0 = System.currentTimeMillis()
                var lastAsk = t0
                while (!h.status().hasMetadata()) {
                    if (stopped) return
                    val now = System.currentTimeMillis()
                    val secs = (now - t0) / 1000
                    if (secs > 15 * 60) throw IOException("no se encontró el torrent en 15 minutos (nadie lo comparte, el enlace está mal o la red bloquea los torrents)")
                    if (now - lastAsk > 60_000) { lastAsk = now; runCatching { h.forceReannounce() }; runCatching { h.forceDHTAnnounce() } }
                    val st = h.status()
                    status = "Buscando el torrent… ${secs / 60}:${(secs % 60).toString().padStart(2, '0')} · ${st.numPeers()} personas · " +
                        "${runCatching { sm.dhtNodes() }.getOrDefault(0)} nodos de la red" +
                        (if (secs > 120) ". Si estás con datos móviles, tu compañía puede estar bloqueando los torrents: prueba con wifi" else "")
                    Thread.sleep(1000)
                }
                val ti = saved ?: h.torrentFile() ?: throw IOException("el torrent no trajo su ficha")
                if (saved == null) runCatching {
                    val atp = org.libtorrent4j.swig.add_torrent_params()
                    atp.set_ti(ti.swig())
                    val bytes = org.libtorrent4j.Vectors.byte_vector2bytes(org.libtorrent4j.swig.libtorrent.write_torrent_file_buf_ex(atp))
                    if (bytes.size > 64) { val tmp = File(meta.path + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(meta) }
                }
                if (stopped) return
                val fs = ti.files()
                val idx = (0 until fs.numFiles()).filter { VIDEO_EXT.containsMatchIn(fs.fileName(it)) }.maxByOrNull { fs.fileSize(it) }
                    ?: (0 until fs.numFiles()).maxByOrNull { fs.fileSize(it) } ?: throw IOException("el torrent no trae archivos")
                size = fs.fileSize(idx)
                fileOffset = fs.fileOffset(idx)
                pieceLen = ti.pieceLength().toLong()
                numPieces = ti.numPieces()
                val f = File(dir, fs.filePath(idx))
                val free = dir.usableSpace + (if (f.exists()) f.length() else 0)
                val need = size + (if (size > UploadJob.PART) UploadJob.PART else 0) + 150_000_000L
                if (free < need) throw IOException("Falta espacio en el teléfono: el video pesa ${gb(size)} y hacen falta ${gb(need)} libres (hay ${gb(free)}).")
                val prio = Array(fs.numFiles()) { if (it == idx) Priority.DEFAULT else Priority.IGNORE }
                h.prioritizeFiles(prio)
                handle = h
                file = f
                applyFocus()
                var lastDone = -1L
                var lastMove = System.currentTimeMillis()
                var lastAnnounce = System.currentTimeMillis()
                while (!stopped) {
                    val st = h.status()
                    val done = runCatching { h.fileProgress()[idx] }.getOrDefault(st.totalWantedDone())
                    downloaded = done
                    if (done >= size) break
                    val now = System.currentTimeMillis()
                    if (done != lastDone) { lastDone = done; lastMove = now }
                    if (now - lastMove > 20 * 60_000L) throw IOException("el torrent no avanza hace 20 minutos (nadie lo está compartiendo)")
                    val rate = st.downloadPayloadRate()
                    // Con poca gente o sin bajar nada, se vuelve a preguntar a trackers y DHT cada 2 min
                    if ((st.numPeers() < 5 || rate == 0) && now - lastAnnounce > 120_000) {
                        lastAnnounce = now
                        runCatching { h.forceReannounce() }; runCatching { h.forceDHTAnnounce() }
                    }
                    // «45 % · 1,6 GB de 3,6 GB · 2,3 MB/s · faltan 15 min · 5 personas (40 la tienen completa)»
                    val known = st.numComplete().takeIf { it > 0 }
                    status = "Torrent: ${done * 100 / size}% · ${gb(done)} de ${gb(size)} · ${mbs(rate.toLong())} · ${left(size - done, rate.toLong())} · " +
                        "${st.numPeers()} personas (${st.numSeeds()} con la película completa" + (known?.let { ", $it en total" } ?: "") + ")"
                    Thread.sleep(1000)
                }
                if (stopped) return
                if (!f.exists() || f.length() < size) throw IOException("el archivo del torrent quedó incompleto")
                finished = true
                status = "Torrent completo"
                runCatching { sm.remove(h) } // deja el archivo y sale de la sesión: no se comparte nada
                handle = null
            } catch (e: Throwable) {
                if (!stopped) error = e
            } finally {
                saveDht(sm, dht) // la próxima vez parte con la red DHT armada (encuentra gente más rápido)
                runCatching { sm.stop() }
            }
        }
    }

    fun mbs(bps: Long) = String.format(java.util.Locale.US, "%.1f MB/s", bps / 1_048_576.0)

    /** «faltan 1 h 20 min» con lo que queda y la velocidad (bytes por segundo). */
    fun left(bytes: Long, bps: Long): String {
        if (bps <= 0) return "calculando tiempo"
        val s = bytes / bps
        return when {
            s < 60 -> "falta menos de 1 min"
            s < 3600 -> "faltan ${s / 60} min"
            s < 360_000 -> "faltan ${s / 3600} h ${(s % 3600) / 60} min"
            else -> "faltan más de 100 h"
        }
    }

    /** Velocidad suavizada (promedio de los últimos ~20 s) a partir de cuántos bytes van. */
    class Rate {
        private var lastBytes = -1L
        private var lastAt = 0L
        @Volatile var bps = 0L; private set
        fun update(bytes: Long): Long {
            val now = System.nanoTime()
            if (lastBytes >= 0 && bytes >= lastBytes) {
                val dt = (now - lastAt) / 1e9
                if (dt >= 0.5) {
                    val cur = ((bytes - lastBytes) / dt).toLong()
                    bps = if (bps == 0L) cur else (bps * 0.8 + cur * 0.2).toLong()
                    lastBytes = bytes; lastAt = now
                }
            } else { lastBytes = bytes; lastAt = now }
            return bps
        }
    }

    fun gb(b: Long) = if (b >= 1e9) String.format(java.util.Locale.US, "%.2f GB", b / 1e9) else "${b / 1_000_000} MB"
}
