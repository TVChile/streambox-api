package dev.tvchile.app

import android.content.Context
import android.content.SharedPreferences
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

// 11-12 (el usuario: «se demora harto en reproducir una película, Amenaza explosiva se demora harto, mucho; la idea que
// ninguno tarde tanto»). El reporte: GnulaHD entregó un video de Vidara en el servidor s14-s1001604.97bf1.com, que no
// arrancó nunca (la app esperó 45 s antes de pasar a Nuve+); ese mismo servidor ya había dado trozos de 1,4 MB en 28 s en
// «Clayface» y «Avengers». Cada video de Vidara vive en un servidor fijo, así que el servidor lento se repite.
//
// Aquí se anotan los servidores de video que no arrancaron o arrancaron lentísimo (PlayerActivity, vigilante de
// arranque) durante 3 h, en el equipo (prefs `slowhosts`). Mientras estén anotados:
//  · GnulaHD prueba primero sus otros servidores (Filemoon, Savefiles) antes que un Vidara en un servidor anotado;
//  · en la carrera, un enlace de un servidor anotado solo gana si no hay otro listo (espera un poco a los demás).
// Nunca se descarta nada: solo se deja para después. Si un servidor anotado arranca bien, se borra. 0 peticiones.
object SlowHosts {
    private const val KEEP_MS = 3 * 3600_000L
    private const val MAX = 40
    private var prefs: SharedPreferences? = null
    private val mem = ConcurrentHashMap<String, Long>() // servidor → hasta cuándo (hora del equipo)

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("slowhosts", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        p.all.forEach { (k, v) -> (v as? Long)?.takeIf { it > now }?.let { mem[k] = it } }
        prefs = p
    }

    fun hostOf(url: String?): String? = url?.takeIf { it.startsWith("http") }?.let { runCatching { URL(it).host }.getOrNull() }?.lowercase()

    fun isSlow(host: String?): Boolean {
        if (host.isNullOrEmpty() || shared(host)) return false
        val until = mem[host] ?: return false
        if (until > System.currentTimeMillis()) return true
        mem.remove(host)
        return false
    }

    // 27-12 (el usuario: «probé otros títulos que reproducían con NetMirror y todos cargan con otras fuentes»): de este
    // servidor salen las LISTAS de todo NetMirror (el video viene de otro, distinto por título). Una película a gotas lo
    // anotaba y NetMirror quedaba para el final en todos los títulos por 3 h: nunca se anota
    private fun shared(h: String) = h == "imgcdn.kim" || h.endsWith(".imgcdn.kim")

    fun isSlowUrl(url: String?) = isSlow(hostOf(url))

    internal var allowLocal = false // solo las pruebas (servidores en 127.0.0.x)
    private fun local(h: String) = h == "localhost" || h.startsWith("127.") || h == "::1"

    internal fun reset() { mem.clear(); prefs?.edit()?.clear()?.apply() }

    /** No arrancó o arrancó lentísimo: queda para después durante 3 h. Nunca la propia casa (127.x: pruebas, proxys locales). */
    fun mark(host: String?) {
        if (host.isNullOrEmpty() || shared(host) || (local(host) && !allowLocal)) return
        val now = System.currentTimeMillis()
        mem[host] = now + KEEP_MS
        // Tope: se olvidan los más viejos (y los vencidos)
        mem.entries.removeIf { it.value <= now }
        while (mem.size > MAX) mem.entries.minByOrNull { it.value }?.let { mem.remove(it.key) } ?: break
        save()
    }

    /** Arrancó bien: deja de estar anotado. */
    fun forget(host: String?) {
        if (host.isNullOrEmpty() || mem.remove(host) == null) return
        save()
    }

    private fun save() {
        val p = prefs ?: return
        val snap = HashMap(mem)
        p.edit().clear().apply { snap.forEach { (k, v) -> putLong(k, v) } }.apply()
    }
}
