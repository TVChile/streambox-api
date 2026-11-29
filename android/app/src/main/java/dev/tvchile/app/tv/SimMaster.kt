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
        return if (kept) out.toString() else master
    }

    fun put(url: String, text: String) {
        val now = System.currentTimeMillis()
        map.entries.removeIf { now - it.value.at > TTL_MS }
        if (map.size >= MAX) map.entries.minByOrNull { it.value.at }?.let { map.remove(it.key) }
        map[url] = E(text.toByteArray(), now)
    }

    private fun get(url: String) = map[url]?.takeIf { System.currentTimeMillis() - it.at <= TTL_MS }?.bytes

    @OptIn(UnstableApi::class)
    fun wrap(up: DataSource.Factory): DataSource.Factory = DataSource.Factory { Src(up.createDataSource()) }

    @OptIn(UnstableApi::class)
    private class Src(val up: DataSource) : DataSource {
        private var mem: ByteArray? = null
        private var pos = 0
        private var uri: Uri? = null
        override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
        override fun open(spec: DataSpec): Long {
            uri = spec.uri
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
