package dev.tvchile.app

import android.app.Activity
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.ViewTreeObserver
import org.json.JSONObject

// 22-11 (el usuario: «optimización EXTREMA en TV box lentos»; eligió «medir el arranque de la app»): cuánto tarda la
// app en abrir, en frío (el sistema crea el proceso) y en tibio (el proceso ya estaba). Va en el reporte de tiempos
// («arranque») una vez por proceso:
// - `proceso`: desde que Android lanzó el proceso hasta que empieza App.onCreate (cargar la app, clases)
// - `app`: lo que tarda App.onCreate (ajustes, Glide, red…)
// - `primerCuadro`: desde el lanzamiento hasta el primer cuadro dibujado de la primera pantalla (lo que se ve)
// - `pantalla`: cuál fue (En vivo de TV, celular, Catálogo…); `frio`: si el proceso se creó para esta apertura
// Sirve para encontrar el próximo cuello de botella con datos. 0 peticiones nuevas (va en el paquete de siempre)
object StartupReport {
    @Volatile var appStart = 0L
    @Volatile var appDone = 0L
    @Volatile private var done = false
    // 04-12: pasos del arranque (ms desde que Android lanzó el proceso), para saber dónde se va el tiempo entre App.onCreate
    // y la primera imagen (catálogo → En vivo, armar la pantalla, poner el canal…)
    private val marks = java.util.LinkedHashMap<String, Long>()
    @Volatile private var marksDone = false
    private fun launchAt(): Long = if (Build.VERSION.SDK_INT >= 24) Process.getStartElapsedRealtime() else appStart
    fun mark(k: String) { if (!marksDone) synchronized(marks) { if (!marks.containsKey(k)) marks[k] = SystemClock.elapsedRealtime() - launchAt() } }

    fun first(a: Activity, pantalla: String) {
        if (done) return
        done = true
        val launch = launchAt()
        val frio = appStart > 0 && appStart - launch < 5_000 // el proceso nació para abrir esta pantalla
        val root = a.window?.decorView ?: return
        val l = object : ViewTreeObserver.OnDrawListener {
            var sent = false
            override fun onDraw() {
                if (sent) return
                sent = true
                val now = SystemClock.elapsedRealtime()
                root.post { runCatching { root.viewTreeObserver.removeOnDrawListener(this) } }
                val ev = JSONObject().put("pantalla", pantalla).put("frio", frio).put("primerCuadro", now - launch).put("ms", now - launch)
                if (appStart > 0) ev.put("proceso", appStart - launch)
                if (appDone > 0 && appStart > 0) ev.put("app", appDone - appStart)
                marksDone = true
                synchronized(marks) { if (marks.isNotEmpty()) ev.put("pasos", JSONObject().apply { marks.forEach { (k, v) -> put(k, v) } }) }
                // 03-12: si el código de la app ya está optimizado por Android (`compilada`) o sigue «interpretado»
                // (`perfil` = código de la librería de perfiles: 1 compilada, 2 en espera, 3 compilada con otro perfil…).
                // De fondo: lee un archivo del sistema
                val ctx = a.applicationContext
                Thread({
                    runCatching {
                        val st = androidx.profileinstaller.ProfileVerifier.getCompilationStatusAsync().get(3, java.util.concurrent.TimeUnit.SECONDS)
                        ev.put("compilada", st.isCompiledWithProfile).put("perfil", st.profileInstallResultCode)
                        // 1.9.340: instalada de otro lado y sin compilar → ofrecer «Optimizar» una vez por versión
                        val code = st.profileInstallResultCode
                        root.post { runCatching { Updater.afterStartup(a, code) } }
                    }
                    runCatching { TimingReport.add(ctx, "arranque", ev) }
                }, "arranque-informe").apply { priority = Thread.MIN_PRIORITY }.start()
            }
        }
        runCatching { root.viewTreeObserver.addOnDrawListener(l) }
    }
}
