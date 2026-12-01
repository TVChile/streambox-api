package dev.tvchile.subir

import android.net.Uri
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Traer el video desde un enlace (01-12, pedido del usuario: «que le pueda dar el enlace del torrent» y «un enlace
 * directo como site.com/video.mp4 o .mkv, .avi o cualquier formato»): el teléfono lo baja y después se sube como
 * cualquier video elegido del teléfono.
 *  - Enlace directo: si el servidor deja pedir por partes (Range), cada parte de 2 GB se baja directo a su archivo
 *    (no hace falta guardar el video entero); si no deja, se baja entero primero.
 *  - Torrent (magnet o enlace a un .torrent): libtorrent, SIN COMPARTIR (igual que la app de TV): solo el archivo de
 *    video más grande; al terminar se saca de la sesión y no se le sube nada a nadie.
 */
object Fetch {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    private val VIDEO_EXT = Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|wmv|webm|ts|m2ts|mpg|mpeg|flv|3gp|ogv|vob|divx|rmvb)$")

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

    /** Baja [from, from+len) del enlace a [to]; sigue donde quedó si ya hay algo. */
    fun range(r: Remote, from: Long, len: Long, to: File, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        var tries = 0
        while (to.length() < len) {
            if (cancelled()) throw IOException("detenido")
            val have = to.length()
            try {
                val c = if (r.ranges) open(r.url, "bytes=${from + have}-${from + len - 1}") else open(r.url, null)
                try {
                    if (r.ranges && c.responseCode != 206) throw IOException("el servidor dejó de aceptar partes")
                    if (!r.ranges && have > 0) { to.delete() } // sin partes: desde cero
                    c.inputStream.use { input ->
                        RandomAccessFile(to, "rw").use { out ->
                            out.seek(to.length())
                            val buf = ByteArray(1 shl 20)
                            var done = to.length()
                            var shown = done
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
                tries = 0
            } catch (e: IOException) {
                if (e.message == "detenido" || ++tries > 12) throw e
                Thread.sleep(minOf(30_000L, 2_000L * tries))
            }
        }
        progress(len)
    }

    // ---------- Torrent ----------

    private fun session(): SessionManager {
        val sp = SettingsPack()
        fun int(k: settings_pack.int_types, v: Int) = sp.setInteger(k.swigValue(), v)
        fun bool(k: settings_pack.bool_types, v: Boolean) = sp.setBoolean(k.swigValue(), v)
        // SIN COMPARTIR (como la app de TV, Torrent.kt): nadie desbloqueado, sin «allowed fast», sin sembrar
        int(settings_pack.int_types.choking_algorithm, settings_pack.choking_algorithm_t.fixed_slots_choker.swigValue())
        int(settings_pack.int_types.unchoke_slots_limit, 0)
        int(settings_pack.int_types.num_optimistic_unchoke_slots, 0)
        int(settings_pack.int_types.optimistic_unchoke_interval, 1_000_000)
        int(settings_pack.int_types.allowed_fast_set_size, 0)
        int(settings_pack.int_types.seeding_piece_quota, 0)
        int(settings_pack.int_types.active_seeds, 0)
        bool(settings_pack.bool_types.enable_upnp, false)
        bool(settings_pack.bool_types.enable_natpmp, false)
        bool(settings_pack.bool_types.enable_lsd, false)
        bool(settings_pack.bool_types.enable_dht, true)
        bool(settings_pack.bool_types.announce_to_all_trackers, true)
        bool(settings_pack.bool_types.announce_to_all_tiers, true)
        int(settings_pack.int_types.connections_limit, 200)
        val p = SessionParams(sp)
        p.setPosixDiskIO()
        return SessionManager(false).also { it.start(p) }
    }

    private val TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
    )

    /**
     * Baja el video del torrent a [dir] y devuelve el archivo. Bloquea hasta terminar.
     * status: texto para el aviso; pct: avance 0–100 (o -1 mientras busca).
     */
    fun torrent(link: String, dir: File, cancelled: () -> Boolean, status: (String, Int) -> Unit): File {
        dir.mkdirs()
        val sm = session()
        try {
            status("Buscando el torrent…", -1)
            val ti: TorrentInfo = if (link.startsWith("magnet:", true)) {
                val m = link + TRACKERS.joinToString("") { "&tr=" + Uri.encode(it) }
                val bytes = sm.fetchMagnet(m, 600, dir) ?: throw IOException("no se encontró el torrent (nadie lo comparte o el enlace está mal)")
                TorrentInfo.bdecode(bytes)
            } else {
                val c = open(link, null)
                val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
                if (bytes.size > 20_000_000) throw IOException("el archivo .torrent es demasiado grande")
                TorrentInfo(bytes)
            }
            val fs = ti.files()
            val idx = (0 until fs.numFiles()).filter { VIDEO_EXT.containsMatchIn(fs.fileName(it)) }.maxByOrNull { fs.fileSize(it) }
                ?: (0 until fs.numFiles()).maxByOrNull { fs.fileSize(it) } ?: throw IOException("el torrent no trae archivos")
            val size = fs.fileSize(idx)
            val file = File(dir, fs.filePath(idx))
            val free = dir.usableSpace + (if (file.exists()) file.length() else 0)
            val need = size + minOf(size, UploadJob.PART).let { if (size > UploadJob.PART) it else 0 } + 150_000_000L
            if (free < need) throw IOException("Falta espacio en el teléfono: el video pesa ${gb(size)} y hacen falta ${gb(need)} libres (hay ${gb(free)}).")
            val prio = Array(fs.numFiles()) { if (it == idx) Priority.DEFAULT else Priority.IGNORE }
            sm.download(ti, dir, null, prio, null, torrent_flags_t())
            val h = sm.find(ti.infoHash()) ?: throw IOException("no se pudo empezar el torrent")
            var lastDone = -1L
            var lastMove = System.currentTimeMillis()
            while (true) {
                if (cancelled()) throw IOException("detenido")
                val st = h.status()
                val done = h.fileProgress()?.getOrNull(idx) ?: st.totalWantedDone()
                if (done >= size) break
                if (done != lastDone) { lastDone = done; lastMove = System.currentTimeMillis() }
                if (System.currentTimeMillis() - lastMove > 15 * 60_000L) throw IOException("el torrent no avanza hace 15 minutos (nadie lo está compartiendo)")
                val rate = st.downloadPayloadRate()
                status("Bajando el torrent: ${gb(done)} de ${gb(size)} · ${st.numPeers()} personas" +
                    if (rate > 0) " · ${String.format(java.util.Locale.US, "%.1f", rate / 1_048_576.0)} MB/s" else "", (done * 100 / size).toInt())
                Thread.sleep(1500)
            }
            runCatching { sm.remove(h) } // deja el archivo, deja de estar en la sesión (no se comparte nada)
            if (!file.exists() || file.length() < size) throw IOException("el archivo del torrent quedó incompleto")
            return file
        } finally {
            runCatching { sm.stop() }
        }
    }

    fun gb(b: Long) = if (b >= 1e9) String.format(java.util.Locale.US, "%.2f GB", b / 1e9) else "${b / 1_000_000} MB"
}
