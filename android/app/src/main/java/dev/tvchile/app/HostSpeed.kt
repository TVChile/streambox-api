package dev.tvchile.app

import android.content.Context
import android.content.SharedPreferences
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Velocidad recordada de cada servidor de video (16-12, pedido del usuario: «que obtengan lo más rápido posible el
 * video, y que precarguen hacia delante igual que YouTube»).
 *
 * YouTube recuerda qué tan rápido le llega el video y parte en la calidad que alcanza. La app partía SIEMPRE suponiendo
 * 4 Mb/s (PlayerActivity.START_BPS): con un servidor que entrega 1,7 Mb/s (el Filemoon de CineCalidad en la casa del
 * usuario) elegía el 1080p de 2,4 Mb/s y se pegaba a los 2 s (Lilo y Stitch: 11 s parado; Zootopia 2: 9 s). Aquí queda lo
 * que de verdad entregó cada servidor mientras el reproductor bajaba (el «ritmo» de PlayerActivity, en bits por segundo)
 * y la próxima vez el reproductor, la lista arreglada (MasterTrim) y el comienzo guardado (VideoStart) parten con esa
 * calidad. Nunca más de lo de siempre (4 Mb/s: el primer trozo chico) ni menos de 0,5 Mb/s. Lo de un día malo no queda
 * para siempre: cada medición nueva pesa la mitad y lo guardado vence a los 7 días. Prefs `hostspeed`, hasta 80
 * servidores. 0 peticiones.
 */
object HostSpeed {
    private const val MAX = 80
    private const val KEEP_MS = 7 * 24 * 3600_000L
    const val MIN_BPS = 500_000L
    @Volatile private var prefs: SharedPreferences? = null
    private val mem = ConcurrentHashMap<String, LongArray>() // servidor → [bits/s, cuándo]

    fun init(ctx: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val p = ctx.applicationContext.getSharedPreferences("hostspeed", Context.MODE_PRIVATE)
            // 26-12: lo medido de Vimeos era con UNA conexión y ahora van 3: se olvida una vez (si no, partiría en una calidad
            // más baja de la que alcanza)
            if (!p.contains("_vimeos3")) p.edit().apply { p.all.keys.filter { it.contains("vimeos") }.forEach { remove(it) }; putBoolean("_vimeos3", true) }.commit()
            for ((k, v) in p.all) {
                val parts = (v as? String)?.split(',') ?: continue
                val bps = parts.getOrNull(0)?.toLongOrNull() ?: continue
                val at = parts.getOrNull(1)?.toLongOrNull() ?: continue
                mem[k] = longArrayOf(bps, at)
            }
            prefs = p
        }
    }

    fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** Lo que entregó este servidor la última vez (bits/s), o null si no se sabe. */
    fun known(url: String): Long? {
        val h = hostOf(url) ?: return null
        val e = mem[h] ?: return null
        if (System.currentTimeMillis() - e[1] !in 0..KEEP_MS) return null
        return e[0]
    }

    /** La estimación con que parte el reproductor para este enlace (bits/s): lo recordado, entre 0,5 Mb/s y [default]. */
    fun startBps(url: String, default: Long): Long = known(url)?.coerceIn(MIN_BPS, default) ?: default

    /** Anota lo medido (bits/s). Mitad lo de antes y mitad lo nuevo; un solo servidor por enlace. */
    fun record(url: String, bps: Long) {
        val h = hostOf(url) ?: return
        if (bps <= 0) return
        val now = System.currentTimeMillis()
        val old = mem[h]?.takeIf { now - it[1] in 0..KEEP_MS }?.get(0)
        val v = if (old == null) bps else (old + bps) / 2
        mem[h] = longArrayOf(v, now)
        val p = prefs ?: return
        val ed = p.edit().putString(h, "$v,$now")
        if (mem.size > MAX) mem.entries.sortedBy { it.value[1] }.take(mem.size - MAX).forEach { mem.remove(it.key); ed.remove(it.key) }
        ed.apply()
    }

    /** Solo para las pruebas. */
    internal fun clear() { mem.clear(); prefs?.edit()?.clear()?.apply() }
}
