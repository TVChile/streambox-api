package dev.tvchile.app

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ConcurrentHashMap

// La lista m3u8 que ya bajó la carrera de fuentes, guardada un momento en memoria (1.9.206, pedido del usuario 18-11:
// «busca formas de que reproduzca extremadamente rápido»; eligió «no bajar dos veces la lista»). NetMirror y VidRift
// leen la lista maestra para saber si trae latino; antes el reproductor la volvía a pedir al servidor (un viaje más por
// internet, ~0,3–0,6 s desde Chile). Ahora el reproductor la toma de aquí. Vale 2 min y se entrega una sola vez
// (si el reproductor la vuelve a pedir, va al servidor como siempre). 0 peticiones; unos KB de memoria.
object MasterMemo {
    private const val TTL_MS = 2 * 60_000L
    private const val MAX = 8
    private class E(val bytes: ByteArray, val at: Long)
    private val map = ConcurrentHashMap<String, E>()

    fun put(url: String, text: String) {
        if (!url.startsWith("http") || !text.startsWith("#EXTM3U")) return
        val now = SystemClock.elapsedRealtime()
        map.entries.removeIf { now - it.value.at > TTL_MS }
        if (map.size >= MAX) map.keys.firstOrNull()?.let { map.remove(it) }
        map[url] = E(text.toByteArray(), now)
    }

    /** La lista guardada sin sacarla (el arranque en paralelo la lee; el reproductor la saca después) */
    fun peek(url: String): String? = map[url]?.takeIf { SystemClock.elapsedRealtime() - it.at <= TTL_MS }?.bytes?.toString(Charsets.UTF_8)

    fun take(url: String): ByteArray? {
        val e = map.remove(url) ?: return null
        return e.bytes.takeIf { SystemClock.elapsedRealtime() - e.at <= TTL_MS }
    }

    /** El reproductor lee primero de aquí la lista (desde el comienzo); lo demás va al servidor como siempre. */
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
            val hit = if (spec.position == 0L && spec.length == C.LENGTH_UNSET.toLong()) take(spec.uri.toString()) else null
            if (hit != null) { mem = hit; pos = 0; return hit.size.toLong() }
            mem = null
            return up.open(spec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val m = mem ?: return up.read(buffer, offset, length)
            if (length == 0) return 0
            if (pos >= m.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, m.size - pos)
            System.arraycopy(m, pos, buffer, offset, n)
            pos += n
            return n
        }
        override fun getUri(): Uri? = if (mem != null) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem != null) emptyMap() else up.responseHeaders
        override fun close() { if (mem != null) mem = null else up.close() }
    }
}
