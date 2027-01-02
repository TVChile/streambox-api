package dev.tvchile.app

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URL

// Precarga de la "sesión" de un canal en vivo (1.9.96, pedido del usuario: TeleClásica seguía lenta al abrir).
//
// El servidor de TeleClásica (SRS 6) entrega primero una lista maestra que solo apunta a la lista real del video,
// con una sesión nueva (?hls_ctx=…). Ese primer paso tarda de 1 a 9 s (medido el 07-11: 1,1 / 2 / 3,7 / 8,3 /
// 8,7 s, y una vez ~20 s; la lista real y los trozos llegan en ~0,5 s). La sesión sigue sirviendo al menos 15 s sin usarla (a los
// 20 s ya no). Aquí se pide la maestra ANTES de reproducir (al abrir En vivo si el último canal fue este, o cuando
// el foco se detiene sobre el canal) y, si se reproduce dentro de 12 s, el reproductor entra directo a la lista
// real. Al tocar el canal sin precarga, también se abre aquí (no en el reproductor). Si la maestra no llega en
// 2,5 s se pide otra igual y se usa la que llegue primero (la demora es al azar: así no se espera la lenta).
// Además deja abierta la conexión segura con el servidor del canal (la reusa el reproductor).
//
// Solo se usa con una maestra de UNA sola calidad y sin pistas aparte (si no, el reproductor necesita la maestra
// para elegir calidad). Si la sesión ya no sirve, el reproductor vuelve a la maestra (no se saca nada de la página).
//
// Consumo (REGLA 1): 0 en el Worker y D1. Al servidor del canal, 1 petición chica (la maestra) por precarga, y
// a cambio el reproductor no la pide (2 si la primera tarda más de 2,5 s).
object LiveWarm {
    private const val FRESH_MS = 12_000L
    private const val HEDGE_MS = 2_500L

    private class Ready(val url: String, val at: Long)
    private val ready = HashMap<String, Ready>()
    private val inflight = HashMap<String, Deferred<String?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Empieza a abrir la sesión del canal (si no hay una fresca o ya en camino)
    @Synchronized fun warm(master: String, ua: String, headers: Map<String, String>) {
        if (!master.startsWith("http", true)) return
        ready[master]?.let { if (SystemClock.elapsedRealtime() - it.at < FRESH_MS) return }
        if (inflight[master]?.isActive == true) return
        inflight[master] = scope.async {
            // Los pedidos van sueltos (en scope, no como hijos): así el que pierde no hace esperar al resultado
            val first = scope.async { runCatching { session(master, ua, headers) }.getOrNull() }
            var u = withTimeoutOrNull(HEDGE_MS) { first.await() }
            if (u == null && first.isActive) {
                val second = scope.async { runCatching { session(master, ua, headers) }.getOrNull() }
                u = select<String?> { first.onAwait { it }; second.onAwait { it } }
                    ?: (if (first.isActive) first else second).await()
            }
            synchronized(this@LiveWarm) {
                inflight.remove(master)
                if (u != null) ready[master] = Ready(u, SystemClock.elapsedRealtime()) else ready.remove(master)
            }
            u
        }
    }

    // ¿Hay una sesión abriéndose ahora mismo? (para callar el canal anterior mientras se espera)
    @Synchronized fun pending(master: String): Boolean = inflight[master]?.isActive == true

    // La lista real con su sesión, si hay una fresca (o en camino: se espera, es mejor que empezar de cero); o null
    suspend fun take(master: String, maxWaitMs: Long = 25_000L): String? {
        val d: Deferred<String?>
        synchronized(this) {
            ready.remove(master)?.let { if (SystemClock.elapsedRealtime() - it.at < FRESH_MS) return it.url }
            d = inflight[master]?.takeIf { it.isActive } ?: return null
        }
        val u = withTimeoutOrNull(maxWaitMs) { d.await() } ?: return null
        synchronized(this) { ready.remove(master) }
        return u
    }

    private fun session(master: String, ua: String, headers: Map<String, String>): String? {
        // 02-01-2027: por las conexiones de En vivo (Net.liveClient), que son las que usa el reproductor: antes iba por las de
        // la app y la que quedaba abierta aquí no le servía (abría otra)
        val rb = okhttp3.Request.Builder().url(master).header("User-Agent", ua)
        for ((k, v) in headers) rb.header(k, v)
        return try {
            val (text, final) = client.newCall(rb.build()).execute().use { r ->
                if (!r.isSuccessful) return null
                (r.body()?.string() ?: return null) to r.request().url().toString()
            }
            // Varias calidades (RT, TV Chile…) o sin calidades: aquí no hay sesión que abrir, pero la lista que ya se bajó se
            // le entrega al reproductor (antes se botaba y él la pedía otra vez)
            if (!text.contains("#EXT-X-STREAM-INF")) { dev.tvchile.app.tv.LiveHead.putList(master, text, final); return null }
            if (text.contains("#EXT-X-MEDIA:") || dev.tvchile.app.tv.LiveHead.variants(text).size > 1) { dev.tvchile.app.tv.LiveMaster.store(master, text, final); return null }
            val uris = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            if (uris.size != 1) return null
            URL(URL(final), uris[0]).toString()
        } catch (_: Exception) { null }
    }
    private val client by lazy {
        Net.liveClient.newBuilder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()
    }
}
