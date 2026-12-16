package dev.tvchile.app.tv

import android.content.Context
import org.chromium.net.CronetEngine
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// HTTP/3 para la API (22-11, optimización extrema; MODO PRUEBA, apagado de fábrica). Con HTTP/3 (QUIC) abrir una
// conexión cuesta un viaje de ida y vuelta menos y al reconectar casi nada; ayuda con Starlink o datos móviles. Usa
// Cronet, el motor de Chrome que traen los servicios de Google del equipo (0 MB más en la app). Queda en modo prueba
// porque en la 1.9.234 armar motores de Cronet al abrir la app hacía que se pegara al iniciar en las TV box lentas:
// primero se compara con los reportes de tiempos (`h3` en cada reporte) y recién ahí se decide si va de fábrica.
// Configuración → Modo prueba → «HTTP/3 para la API». El motor se arma de fondo la primera vez que se usa; mientras
// tanto, y si falla, todo va como siempre (OkHttp). Cada pedido por Cronet tiene un tope (se corta si no termina) y si
// Cronet falla 3 veces se deja de usar hasta cerrar la app. 0 peticiones nuevas.
object ApiNet {
    @Volatile private var engine: CronetEngine? = null
    @Volatile private var building = false
    @Volatile private var failures = 0
    @Volatile var used = false; private set
    private var app: Context? = null
    private val watchdog by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "api-h3-tope").apply { isDaemon = true } } }

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun enabled(): Boolean {
        val c = app ?: return false
        if (android.os.Build.FINGERPRINT == "robolectric" || failures >= 3) return false
        val p = c.getSharedPreferences("player", Context.MODE_PRIVATE)
        return p.getBoolean("testMode", false) && p.getBoolean("h3Api", false)
    }

    /** Conexión por HTTP/3 a la API si está encendido y el motor ya está listo; si no, null (va la de siempre). */
    fun open(u: String, host: String, maxMs: Long): HttpURLConnection? {
        if (!enabled()) { used = false; return null }
        val e = engine
        if (e == null) { build(host); return null }
        val c = runCatching { e.openConnection(URL(u)) as HttpURLConnection }.getOrNull() ?: return null
        watchdog.schedule({ runCatching { c.disconnect() } }, maxMs, TimeUnit.MILLISECONDS)
        used = true
        return c
    }

    fun failed() { failures++ }

    @Synchronized private fun build(host: String) {
        val ctx = app ?: return
        if (engine != null || building) return
        building = true
        dev.tvchile.app.BgThread({
            runCatching {
                runCatching { com.google.android.gms.net.CronetProviderInstaller.installProvider(ctx).let { com.google.android.gms.tasks.Tasks.await(it, 10, TimeUnit.SECONDS) } }
                engine = CronetEngine.Builder(ctx).enableQuic(true).enableHttp2(true).enableBrotli(true)
                    .addQuicHint(host, 443, 443).build()
            }.onFailure { failures = 3 } // sin Cronet en este equipo: no se vuelve a intentar
            building = false
        }, "api-h3").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }
}
