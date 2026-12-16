package dev.tvchile.app

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Reporte de tiempos (1.9.253, pedido del usuario 21-11: «que envíe reportes de todo: cuánto se demora en abrir cada
 * ficha, cuánto en reproducir cada título y esas cosas»).
 *
 * Cada pantalla anota lo que tardó (`add`): abrir una ficha (`ficha`), empezar a ver una película o serie (`reproducir`,
 * con cada paso: API, carrera de fuentes, primera imagen), una búsqueda (`busqueda`), un canal en vivo (`canal`) y el
 * inicio del catálogo (`catalogo`). Se juntan en el equipo y se mandan en paquetes a `POST /v1/diag?src=tiempos` (se ven
 * en `/v1/diag?list=1` → `tiempos` y `resumen`). Consumo: como mucho 1 envío cada 3 min mientras se usa la app (o al
 * juntar 25), +1 al salir del reproductor si quedó algo; cada envío es 1 petición al Worker, 1 lectura y 1 escritura de D1.
 * Sin usar la app, nada.
 */
object TimingReport {
    private const val MIN_GAP_MS = 3 * 60_000L
    private const val BATCH = 25
    private const val MAX_QUEUE = 60
    private val queue = ArrayList<JSONObject>()
    @Volatile private var lastSent = 0L
    @Volatile private var appCtx: Context? = null

    /** Milisegundos desde [since] (reloj de arranque del equipo). */
    fun since(since: Long) = SystemClock.elapsedRealtime() - since

    @Synchronized fun add(ctx: Context, kind: String, ev: JSONObject) {
        appCtx = ctx.applicationContext
        ev.put("k", kind).put("t", System.currentTimeMillis()).put("red", net(ctx))
        // 22-11: qué ciudad de Cloudflare atendió a la API y a la web (cabecera cf-ray, Api.noteColo): ¿Santiago u otra?
        ev.put("colo", dev.tvchile.app.tv.Api.apiColo).put("coloWeb", dev.tvchile.app.tv.Api.webColo)
            .put("h3", dev.tvchile.app.tv.ApiNet.used) // HTTP/3 para la API (modo prueba)
        // 1.9.406: conexiones seguras salvadas con la raíz nueva de Sectigo (GTD) o rechazadas de verdad (ExtraTrust)
        if (!ev.has("cert")) ExtraTrust.note().takeIf { it.isNotEmpty() }?.let { ev.put("cert", it.take(300)) }
        queue.add(ev)
        while (queue.size > MAX_QUEUE) queue.removeAt(0)
        // Canal caído (08-12, el usuario: «creo que no llegan los reportes de señal caída»): sale al momento, sin esperar
        // los 3 min (si la app se cerraba antes, se perdía). Es raro: ~1 petición por aviso.
        if (kind == "caido" || queue.size >= BATCH || System.currentTimeMillis() - lastSent >= MIN_GAP_MS) flush(ctx)
    }

    /** Lo que quedó juntado se manda ya (al salir del reproductor o dejar la app). */
    @Synchronized fun flush(ctx: Context? = appCtx) {
        ctx ?: return
        if (queue.isEmpty()) return
        val items = JSONArray().apply { queue.forEach { put(it) } }
        queue.clear()
        lastSent = System.currentTimeMillis()
        if (android.os.Build.FINGERPRINT == "robolectric") { sentForTests.add(items); return } // en las pruebas no sale nada
        val app = ctx.applicationContext
        BgThread({
            runCatching {
                kotlinx.coroutines.runBlocking { dev.tvchile.app.tv.Api.ensureConfig(app) }
                val base = dev.tvchile.app.tv.Api.base().trimEnd('/')
                if (base.isEmpty()) return@runCatching
                val u = "$base/v1/diag?src=tiempos&key=" + URLEncoder.encode(dev.tvchile.app.tv.Api.key(), "UTF-8") +
                    "&v=" + URLEncoder.encode(BuildConfig.VERSION_NAME, "UTF-8")
                val c = URL(u).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("Content-Type", "application/json")
                val body = JSONObject().put("events", items)
                    .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
                    .put("weak", dev.tvchile.app.tv.LiveLight.weakDevice(app))
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                try { c.responseCode } finally { c.disconnect() }
            }
        }, "tiempos").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    internal val sentForTests = ArrayList<JSONArray>()

    private fun net(ctx: Context): String = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "sin red"
        when {
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "cable"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "móvil"
            else -> "otra"
        }
    }.getOrDefault("?")
}
