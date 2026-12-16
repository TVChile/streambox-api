package dev.tvchile.app

import android.app.Activity
import android.content.Intent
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
    @Volatile var bootMs = -1L // 16-12: lo que tardó el hilo de arranque (Boot) en dejar listo lo de la primera pantalla
    @Volatile var appDone = 0L
    @Volatile private var done = false
    // 04-12: pasos del arranque (ms desde que Android lanzó el proceso), para saber dónde se va el tiempo entre App.onCreate
    // y la primera imagen (catálogo → En vivo, armar la pantalla, poner el canal…)
    private val marks = java.util.LinkedHashMap<String, Long>()
    @Volatile private var marksDone = false
    private fun launchAt(): Long = if (Build.VERSION.SDK_INT >= 24) Process.getStartElapsedRealtime() else appStart
    // 04-12 (el usuario: «sigue muy lenta al abrir»): el único reporte de la 1.9.352 mostró App.onCreate terminado al 1 s y la
    // primera pantalla creada recién a los 12,6 s. Todos los reportes en frío eran el PRIMERO de cada versión: el proceso lo
    // crea Android al terminar de instalar la actualización (aviso MY_PACKAGE_REPLACED → OptimizeReceiver) y la persona abre la
    // app segundos después; ese rato se contaba como «arranque». Ahora: `desdeLanzador` (desde que se pidió abrir la app hasta
    // la primera imagen, lo que de verdad se espera), `antesDeLanzador` (el proceso ya estaba esperando) y `previo` (> 2 s:
    // nació por otra cosa). Y las aperturas con el proceso ya vivo (cerrar y volver a abrir) también se miden (`tibio`)
    @Volatile private var warmAt = 0L
    @Volatile var importance = 0 // importancia del proceso en App.onCreate (100 = se abrió para una pantalla)
    private val appSteps = java.util.LinkedHashMap<String, Long>()
    private fun base(): Long = if (warmAt > 0) warmAt else launchAt()
    fun mark(k: String) { if (!marksDone) synchronized(marks) { if (!marks.containsKey(k)) marks[k] = SystemClock.elapsedRealtime() - base() } }
    /** Pasos dentro de App.onCreate (ms desde que empezó), para saber qué pesa ahí. */
    fun appStep(k: String) { if (appStart > 0) synchronized(appSteps) { appSteps[k] = SystemClock.elapsedRealtime() - appStart } }

    /** La pantalla que abre el lanzador (ACTION_MAIN): marca el comienzo; con el proceso ya vivo, empieza una medición tibia. */
    fun launcher(a: Activity, saved: android.os.Bundle?) {
        if (saved != null || a.intent?.action != Intent.ACTION_MAIN) return
        if (done) {
            done = false; marksDone = false; warmAt = SystemClock.elapsedRealtime()
            synchronized(marks) { marks.clear() }
            MainWatch.watch(a, "abrir-tibio", 8_000)
        } else MainWatch.watch(a, "abrir", 10_000) // alarga la vigilancia del arranque hasta 10 s después de la pantalla
        mark("lanzador")
    }

    fun first(a: Activity, pantalla: String) {
        if (done) return
        done = true
        val launch = base()
        val warm = warmAt > 0
        val frio = !warm && appStart > 0 && appStart - launch < 5_000 // el proceso nació (para esta pantalla o poco antes)
        val root = a.window?.decorView ?: return
        val l = object : ViewTreeObserver.OnDrawListener {
            var sent = false
            override fun onDraw() {
                if (sent) return
                sent = true
                val now = SystemClock.elapsedRealtime()
                Boot.uiShown() // 16-12: lo que puede esperar del arranque empieza unos segundos después
                root.post { runCatching { root.viewTreeObserver.removeOnDrawListener(this) } }
                val ev = JSONObject().put("pantalla", pantalla).put("frio", frio).put("primerCuadro", now - launch).put("ms", now - launch)
                marksDone = true
                val lz = synchronized(marks) { marks["lanzador"] }
                if (warm) ev.put("tibio", true)
                else {
                    if (appStart > 0) ev.put("proceso", appStart - launch)
                    if (appDone > 0 && appStart > 0) ev.put("app", appDone - appStart)
                    if (importance > 0) ev.put("importancia", importance)
                    if (Codecs.openMs >= 0) ev.put("decoListoMs", Codecs.openMs)
                    if (bootMs >= 0) ev.put("arranqueFondoMs", bootMs)
                    synchronized(appSteps) { if (appSteps.isNotEmpty()) ev.put("appPasos", JSONObject().apply { appSteps.forEach { (k, v) -> put(k, v) } }) }
                    if (lz != null && appDone > 0) {
                        val before = lz - (appDone - launch)
                        ev.put("antesDeLanzador", before).put("previo", before > 2_000)
                    }
                }
                if (lz != null) ev.put("desdeLanzador", now - launch - lz)
                synchronized(marks) { if (marks.isNotEmpty()) ev.put("pasos", JSONObject().apply { marks.forEach { (k, v) -> put(k, v) } }) }
                // 03-12: si el código de la app ya está optimizado por Android (`compilada`) o sigue «interpretado»
                // (`perfil` = código de la librería de perfiles: 1 compilada, 2 en espera, 3 compilada con otro perfil…).
                // De fondo: lee un archivo del sistema
                val ctx = a.applicationContext
                BgThread({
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
