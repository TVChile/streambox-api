package dev.tvchile.app.tv

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

// Lista principal de los canales de Mega (mdstrm.com) recordada (22-11, el usuario: «optimización EXTREMA»; eligió
// «canales lentos»). Los reportes de Mega 2: el enlace ya estaba guardado (0,02 s) pero su lista principal tardaba
// 2,1–2,8 s en responder (el servidor la arma en cada pedido) y solo dice qué calidades hay. Ahora la que llegó bien se
// recuerda 20 min (en memoria y en el equipo: también al abrir la app) y el reproductor la lee de ahí al instante; las
// listas de cada calidad y los trozos se piden como siempre. Si con la recordada el canal falla antes de verse, se
// olvida y se pide de nuevo (LiveActivity). Solo mdstrm.com. Consumo: 0 API; un pedido lento menos por cambio de canal
@OptIn(UnstableApi::class)
object LiveMaster {
    private const val TTL_MS = 20 * 60_000L
    private class E(val bytes: ByteArray, val at: Long)
    private val mem = ConcurrentHashMap<String, E>()
    @Volatile private var prefs: android.content.SharedPreferences? = null
    private val wall get() = System.currentTimeMillis()

    fun init(ctx: Context) { if (prefs == null) prefs = ctx.applicationContext.getSharedPreferences("livemaster", Context.MODE_PRIVATE) }

    // Mega (mdstrm): recordada 20 min, también en el equipo
    private fun persistent(url: String) = url.contains("mdstrm.com", true) && url.contains(".m3u8", true)
    private fun eligible(url: String) = persistent(url) || freshGet(url) != null

    // 1.9.349: la lista principal que acaba de bajar la precarga liviana (LivePreheat), de cualquier canal. Vale 60 s
    // (mientras el canal está caliente se renueva cada 20 s): así es la misma que pediría el reproductor, con sus
    // permisos al día. Solo en memoria
    private const val FRESH_MS = 60_000L
    private val freshMem = ConcurrentHashMap<String, E>()
    fun fresh(url: String, text: String) {
        if (!text.startsWith("#EXTM3U") || !text.contains("#EXT-X-STREAM-INF")) return // solo la principal
        freshMem[url] = E(text.toByteArray(), System.nanoTime() / 1_000_000)
        if (freshMem.size > 8) freshMem.entries.minByOrNull { it.value.at }?.let { freshMem.remove(it.key) }
    }
    private fun freshGet(url: String): ByteArray? {
        val e = freshMem[url] ?: return null
        if (System.nanoTime() / 1_000_000 - e.at < FRESH_MS) return e.bytes
        freshMem.remove(url); return null
    }

    private fun get(url: String): ByteArray? {
        freshGet(url)?.let { return it }
        if (!persistent(url)) return null
        mem[url]?.let { e -> if (wall - e.at < TTL_MS) return e.bytes; mem.remove(url) }
        val v = prefs?.getString(url, null) ?: return null
        val at = v.substringBefore('|').toLongOrNull() ?: return null
        if (wall - at >= TTL_MS) { prefs?.edit()?.remove(url)?.apply(); return null }
        val b = v.substringAfter('|').toByteArray()
        mem[url] = E(b, at)
        return b
    }

    private fun put(url: String, bytes: ByteArray) {
        val text = String(bytes)
        if (!text.startsWith("#EXTM3U") || !text.contains("#EXT-X-STREAM-INF")) return // solo la principal
        val now = wall
        mem[url] = E(bytes, now)
        prefs?.edit()?.putString(url, "$now|$text")?.apply()
    }

    /** ¿Se está usando la recordada para este enlace? (si el canal falla antes de verse, se olvida) */
    fun has(url: String) = eligible(url) && get(url) != null
    fun forget(url: String) { freshMem.remove(url); mem.remove(url); prefs?.edit()?.remove(url)?.apply() }

    fun wrap(up: DataSource.Factory): DataSource.Factory = DataSource.Factory { Src(up.createDataSource()) }

    private class Src(private val up: DataSource) : DataSource {
        private var mem: ByteArray? = null
        private var pos = 0
        private var uri: Uri? = null
        private var record: ByteArrayOutputStream? = null
        private var recUrl: String? = null
        override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
        override fun open(spec: DataSpec): Long {
            uri = spec.uri
            val url = spec.uri.toString()
            if (eligible(url) && spec.position == 0L && spec.httpBody == null) {
                get(url)?.let { b -> mem = b; pos = 0; return if (spec.length != C.LENGTH_UNSET.toLong()) minOf(spec.length, b.size.toLong()) else b.size.toLong() }
                if (persistent(url)) { record = ByteArrayOutputStream(); recUrl = url }
            }
            return up.open(spec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val m = mem
            if (m != null) {
                if (pos >= m.size) return C.RESULT_END_OF_INPUT
                val n = minOf(length, m.size - pos)
                System.arraycopy(m, pos, buffer, offset, n); pos += n
                return n
            }
            val r = up.read(buffer, offset, length)
            if (r > 0) record?.let { if (it.size() < 64 * 1024) it.write(buffer, offset, r) else record = null }
            else if (r == C.RESULT_END_OF_INPUT) record?.let { rec -> recUrl?.let { put(it, rec.toByteArray()) }; record = null }
            return r
        }
        override fun getUri(): Uri? = if (mem != null) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem != null) emptyMap() else up.responseHeaders
        override fun close() { if (mem != null) { mem = null; return }; record = null; up.close() }
    }
}
