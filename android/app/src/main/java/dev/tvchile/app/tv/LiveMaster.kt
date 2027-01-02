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
//
// 02-01-2027 (canales de Mega al instante, ver LiveHead): se guarda con las direcciones completas (Meganoticias redirige a
// otro servidor: con direcciones relativas la recordada no servía), la de un enlace con permiso vale hasta 23 h (medido: el
// permiso vence en 8–17 min, pero las direcciones que trae adentro siguen sirviendo; dicen vencer a las 24 h) y se
// entrega con la calidad de partida primero (el reproductor baja siempre la lista de la primera). También la pueden dejar
// lista Mega.kt (apenas saca un enlace) y la precarga: antes solo se recordaba tras abrir el canal con ESE enlace.
@OptIn(UnstableApi::class)
object LiveMaster {
    private fun ttl(url: String) = if (url.contains("access_token=")) 23 * 60 * 60_000L else 20 * 60_000L
    private class E(val bytes: ByteArray, val at: Long)
    private val mem = ConcurrentHashMap<String, E>()
    @Volatile private var prefs: android.content.SharedPreferences? = null
    private val wall get() = System.currentTimeMillis()

    @Volatile private var app: Context? = null
    fun init(ctx: Context) {
        val same = app === ctx.applicationContext
        app = ctx.applicationContext
        if (prefs == null || !same) prefs = ctx.applicationContext.getSharedPreferences("livemaster", Context.MODE_PRIVATE)
    }
    /** Internet medido y si va el modo liviano: con eso elige el reproductor la calidad de partida (LiveHead.startVariant). */
    fun bps(): Long = app?.let { LiveBandwidth.get(it).bitrateEstimate } ?: 2_500_000L
    fun light(): Boolean = app?.let { LiveLight.isOn(it) } ?: false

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
        mem[url]?.let { e -> if (wall - e.at < ttl(url)) return e.bytes; mem.remove(url) }
        val v = prefs?.getString(url, null) ?: return null
        val at = v.substringBefore('|').toLongOrNull() ?: return null
        if (wall - at >= ttl(url)) { prefs?.edit()?.remove(url)?.apply(); return null }
        val b = v.substringAfter('|').toByteArray()
        mem[url] = E(b, at)
        return b
    }

    /** La principal de [url] (sin reordenar), o null si no está. */
    fun text(url: String): String? = get(url)?.let { String(it) }
    /** Deja lista la principal de [url] que se bajó aparte ([final] = a dónde redirigió el servidor). */
    fun store(url: String, text: String, final: String) {
        if (persistent(url)) put(url, text.toByteArray(), final) else fresh(url, LiveHead.absolute(text, final))
    }

    private fun put(url: String, bytes: ByteArray, final: String) {
        val text = LiveHead.absolute(String(bytes), final)
        if (!text.startsWith("#EXTM3U") || !text.contains("#EXT-X-STREAM-INF")) return // solo la principal
        val now = wall
        mem[url] = E(text.toByteArray(), now)
        // Cada enlace nuevo de Mega es otra dirección: las vencidas y las anteriores del mismo canal se borran (si no, el
        // archivo de ajustes crece sin fin); en memoria queda también la anterior (puede estar abriéndose ahora)
        val path = url.substringBefore('?')
        mem.entries.filter { it.key.substringBefore('?') == path }.sortedByDescending { it.value.at }.drop(2).forEach { mem.remove(it.key) }
        mem.entries.removeAll { now - it.value.at >= ttl(it.key) }
        prefs?.let { p ->
            val ed = p.edit()
            runCatching { for ((k, v) in p.all) if (k != url && k.substringBefore('?') == path || now - ((v as? String)?.substringBefore('|')?.toLongOrNull() ?: 0L) >= ttl(k)) ed.remove(k) }
            ed.putString(url, "$now|$text").apply()
        }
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
                get(url)?.let { raw ->
                    val b = runCatching { LiveHead.startFirst(String(raw), bps(), light()).toByteArray() }.getOrDefault(raw)
                    mem = b; pos = 0; return if (spec.length != C.LENGTH_UNSET.toLong()) minOf(spec.length, b.size.toLong()) else b.size.toLong() }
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
            else if (r == C.RESULT_END_OF_INPUT) record?.let { rec -> recUrl?.let { put(it, rec.toByteArray(), up.uri?.toString() ?: it) }; record = null }
            return r
        }
        override fun getUri(): Uri? = if (mem != null) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem != null) emptyMap() else up.responseHeaders
        override fun close() { if (mem != null) { mem = null; return }; record = null; up.close() }
    }
}
