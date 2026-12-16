package dev.tvchile.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Reporte de trabadas (1.9.241, pedido del usuario: «que la app deje reporte cada vez que una fuente se pegue… viendo
 * una película le falte video y tenga que ir a buscar más mostrando el loading, así para saber por qué se pegan tanto»).
 *
 * Cada vez que una película o serie YA empezada se queda sin video y muestra la ruedita (no al abrir ni justo después
 * de adelantar/atrasar), [PlayerActivity] arma una foto del momento (fuente, servidor, cuánto había cargado, lo bajado
 * al disco por adelantado, velocidad medida, calidad, red, cuánto tardaron los últimos trozos) y, cuando vuelve el
 * video, cuánto duró. Se juntan y se mandan a la API (`POST /v1/diag?src=pegada`, se ven en `/v1/diag?list=1` →
 * `stalls`). Consumo: como mucho 1 envío por minuto mientras haya trabadas (+1 al salir del reproductor si quedó algo),
 * cada uno 1 petición al Worker y 1 escritura de D1; sin trabadas, nada.
 */
object StallReport {
    private const val MIN_GAP_MS = 60_000L
    private const val MAX_QUEUE = 30
    private val queue = ArrayList<JSONObject>()
    @Volatile private var lastSent = 0L

    @Synchronized fun add(ctx: Context, ev: JSONObject) {
        queue.add(ev)
        while (queue.size > MAX_QUEUE) queue.removeAt(0)
        if (System.currentTimeMillis() - lastSent >= MIN_GAP_MS) flush(ctx)
    }

    @Synchronized fun flush(ctx: Context) {
        if (queue.isEmpty()) return
        val items = JSONArray().apply { queue.forEach { put(it) } }
        queue.clear()
        lastSent = System.currentTimeMillis()
        if (android.os.Build.FINGERPRINT == "robolectric") return // en las pruebas no sale nada
        val app = ctx.applicationContext
        BgThread({
            runCatching {
                kotlinx.coroutines.runBlocking { dev.tvchile.app.tv.Api.ensureConfig(app) }
                val base = dev.tvchile.app.tv.Api.base().trimEnd('/')
                if (base.isEmpty()) return@runCatching
                val u = "$base/v1/diag?src=pegada&key=" + URLEncoder.encode(dev.tvchile.app.tv.Api.key(), "UTF-8") +
                    "&v=" + URLEncoder.encode(BuildConfig.VERSION_NAME, "UTF-8") + "&msg=" + URLEncoder.encode(summary(items), "UTF-8")
                val c = URL(u).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("Content-Type", "application/json")
                val body = JSONObject().put("events", items)
                    .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
                    .put("weak", dev.tvchile.app.tv.LiveLight.weakDevice(app))
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                try { c.responseCode } finally { c.disconnect() }
            }
        }, "pegadas").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    // Una línea para la lista: «3 trabadas · GnulaHD (vidara.to) 4,2 s · …»
    private fun summary(items: JSONArray): String {
        val parts = (0 until items.length()).map { items.getJSONObject(it) }.groupBy { it.optString("src") + " (" + it.optString("host") + ")" }
            .map { (k, v) -> "$k ×${v.size}, ${"%.1f".format(v.sumOf { it.optLong("ms") } / 1000.0)} s" }
        return "${items.length()} trabada(s) · " + parts.joinToString(" · ")
    }
}
