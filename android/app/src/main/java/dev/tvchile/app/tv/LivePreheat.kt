package dev.tvchile.app.tv

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

// Precarga liviana del zapping (1.9.183, pedido del usuario 17-11: «la precarga optimizarla al máximo, que use cosas
// más lite pero que hagan la pega»). Desde la 1.9.185 ENCENDIDA de fábrica (pedido del usuario); la alternativa es la reserva (un 2.º reproductor que deja el canal siguiente preparado). Con la precarga liviana no hay
// 2.º reproductor: un solo hilo de prioridad baja mantiene «caliente» el canal siguiente (DNS, conexión segura abierta
// y sus listas al día, cada 20 s); al cambiar, el reproductor principal lo abre con todo eso listo. Usa mucha menos
// memoria; se compara con el monitor de recursos (tiempo de partida de cada canal) para ver si parte igual de rápido.
// Solo canales normales (m3u8 sin DRM); Mega y page: siguen con su precarga de siempre. 0 peticiones a la API.
object LivePreheat {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
    // 1.9.185: encendida de fábrica (pedido del usuario 17-11) y fuera del modo prueba (Configuración → Imagen y reproductor)
    fun on(ctx: Context) = prefs(ctx).getBoolean("lightPreload", true)
    fun set(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("lightPreload", v).apply() }

    @Volatile private var target: String? = null
    private val exec = LowPriority.idle1(LowPriority.factory("precarga"))

    /** Mantiene caliente [url] (lista principal y la de mejor calidad) hasta que se pida otro o se llame [stop]. */
    fun warm(url: String, ua: String, headers: Map<String, String>) {
        if (target == url) return
        target = url
        exec.execute { loop(url, ua, headers) }
    }

    fun stop() { target = null }
    fun isWarm(url: String) = target == url

    private fun loop(url: String, ua: String, headers: Map<String, String>) {
        while (target == url) {
            runCatching {
                val master = get(url, ua, headers)
                // Lista de la mejor calidad (la que elige el reproductor en vivo); si no es lista maestra, ya está
                variant(url, master)?.let { get(it, ua, headers) }
            }
            // Cada 20 s (la conexión sigue abierta y el servidor no la cierra), mirando cada segundo si cambió el canal
            for (i in 0 until 20) { if (target != url) return; Thread.sleep(1000) }
        }
    }

    private fun get(u: String, ua: String, headers: Map<String, String>): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", ua)
        for ((k, v) in headers) c.setRequestProperty(k, v)
        return try { c.inputStream.use { it.readBytes().decodeToString() } } finally { /* sin disconnect: la conexión queda abierta para reusarla */ }
    }

    /** La variante de más BANDWIDTH de una lista maestra, como dirección completa (o null si no es maestra). */
    fun variant(base: String, master: String): String? {
        if (!master.contains("#EXT-X-STREAM-INF")) return null
        var best: String? = null; var bw = -1L
        val lines = master.lines()
        for (i in lines.indices) {
            val l = lines[i]
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val b = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue
            if (b > bw) { bw = b; best = uri }
        }
        return best?.let { URL(URL(base), it).toString() }
    }
}
