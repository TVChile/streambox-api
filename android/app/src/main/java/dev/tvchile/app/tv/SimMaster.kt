package dev.tvchile.app.tv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ConcurrentHashMap

/**
 * Lista principal ya armada para un capítulo de un canal simulado que sale de NetMirror («Mundo Natural», 29-11).
 * Sus documentales traen 10 pistas de audio (dos dicen «Spanish») y unos 30 subtítulos; En vivo no elige pista, así que
 * la lista que recibe el reproductor deja SOLO el audio latino (el mismo que elige NetMirror.kt al reproducir) y sin
 * subtítulos. El equipo ya bajó esa lista para revisar el latino: el reproductor la toma de aquí (0 pedidos de más).
 * Se queda mientras dura el enlace (puede volver a pedirse tras un error), máx. 6.
 */
object SimMaster {
    private const val TTL_MS = 3 * 3600_000L
    private const val MAX = 6
    private class E(val bytes: ByteArray, val at: Long)
    private val map = ConcurrentHashMap<String, E>()

    /** Deja solo la pista de audio [latino] (por su nombre) como la elegida y quita los subtítulos. */
    fun onlyLatino(master: String, latino: String?): String {
        val out = StringBuilder()
        var kept = false
        for (raw in master.replace("\r", "").split('\n')) {
            var l = raw
            if (l.startsWith("#EXT-X-MEDIA:") && l.contains("TYPE=SUBTITLES")) continue
            if (l.startsWith("#EXT-X-MEDIA:") && l.contains("TYPE=AUDIO")) {
                val name = Regex("NAME=\"([^\"]*)\"").find(l)?.groupValues?.get(1)
                if (kept || latino == null || name != latino) continue
                kept = true
                l = l.replace("DEFAULT=NO", "DEFAULT=YES")
                if (!l.contains("AUTOSELECT=")) l += ",AUTOSELECT=YES"
            }
            if (l.startsWith("#EXT-X-STREAM-INF:")) l = l.replace(Regex(",SUBTITLES=\"[^\"]*\""), "")
            out.append(l).append('\n')
        }
        // Sin la pista latina (no debería pasar: NetMirror.kt ya la comprobó) se deja la lista tal cual
        return bestOnly(if (kept) out.toString() else master)
    }

    /** Solo la calidad más alta (pedido del usuario, 30-11: «tienen que mostrarse en su máxima calidad»): el reproductor
     *  no puede partir ni bajar a otra. Se elige por resolución y, si empata, por BANDWIDTH. */
    fun bestOnly(master: String): String {
        val lines = master.split('\n')
        var best = -1; var bestPx = -1L; var bestBw = -1L
        for (i in lines.indices) {
            val l = lines[i]
            if (!l.startsWith("#EXT-X-STREAM-INF:") || i + 1 >= lines.size) continue
            val res = Regex("RESOLUTION=(\\d+)x(\\d+)").find(l)?.groupValues
            val px = if (res != null) res[1].toLong() * res[2].toLong() else 0L
            val bw = Regex("[^-]BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLong() ?: 0L
            if (px > bestPx || (px == bestPx && bw > bestBw)) { best = i; bestPx = px; bestBw = bw }
        }
        if (best < 0) return master
        val out = StringBuilder()
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            if (l.startsWith("#EXT-X-STREAM-INF:") && i != best) { i += 2; continue }
            out.append(l); if (i < lines.size - 1) out.append('\n')
            i++
        }
        return out.toString()
    }

    fun put(url: String, text: String) {
        val now = System.currentTimeMillis()
        map.entries.removeIf { now - it.value.at > TTL_MS }
        if (map.size >= MAX) map.entries.minByOrNull { it.value.at }?.let { map.remove(it.key) }
        map[url] = E(text.toByteArray(), now)
    }

    private fun get(url: String) = map[url]?.takeIf { System.currentTimeMillis() - it.at <= TTL_MS }?.bytes

    @OptIn(UnstableApi::class)
    fun wrap(up: DataSource.Factory, file: DataSource.Factory? = null): DataSource.Factory = DataSource.Factory { Src(up.createDataSource(), file?.createDataSource()) }

    // 26-12 (reportes «vivo-trabado» de Candy Candy: 5 cortes de ~4 s en 40 s): los capítulos que son un archivo (MP4 de
    // archive.org) iban por UNA conexión y archive.org entrega poco por cada una; ahora van por varias partes a la vez, como
    // las películas (ParallelFileDataSource). Solo las direcciones que puso el canal simulado (SimChannel.plan)
    private val files: MutableSet<String> = ConcurrentHashMap.newKeySet()
    fun file(url: String) { if (FILE.containsMatchIn(url)) { if (files.size > 60) files.clear(); files.add(url) } }
    private val FILE = Regex("""^https?://[^?]+\.(mp4|m4v|mkv)(\?|$)""", RegexOption.IGNORE_CASE)

    /** Fuente para esos archivos: partes a la vez, avisando a [tl] lo que llega (el vigilante del arranque lo mira). */
    @OptIn(UnstableApi::class)
    fun files(ua: String, up: DataSource.Factory, tl: TransferListener?): DataSource.Factory = DataSource.Factory {
        dev.tvchile.app.ParallelFileDataSource(ua, emptyMap(), pool, up.createDataSource()).also { d -> tl?.let { d.addTransferListener(it) } }
    }
    private val pool by lazy { java.util.concurrent.Executors.newCachedThreadPool(dev.tvchile.app.Bg.factory("sim-partes")) }

    @OptIn(UnstableApi::class)
    private class Src(val normal: DataSource, val parts: DataSource?) : DataSource {
        private var up: DataSource = normal
        private var mem: ByteArray? = null
        private var pos = 0
        private var uri: Uri? = null
        override fun addTransferListener(l: TransferListener) { normal.addTransferListener(l); parts?.addTransferListener(l) }
        override fun open(spec: DataSpec): Long {
            uri = spec.uri
            up = if (parts != null && files.isNotEmpty() && spec.uri.toString() in files) parts else normal
            val hit = if (map.isNotEmpty() && spec.position == 0L) get(spec.uri.toString()) else null
            if (hit != null) { mem = hit; pos = 0; return hit.size.toLong() }
            mem = null
            return up.open(spec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val m = mem ?: return up.read(buffer, offset, length)
            if (length == 0) return 0
            if (pos >= m.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, m.size - pos)
            System.arraycopy(m, pos, buffer, offset, n); pos += n
            return n
        }
        override fun getUri(): Uri? = if (mem != null) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem != null) emptyMap() else up.responseHeaders
        override fun close() { if (mem != null) { mem = null; return }; up.close() }
    }
}
