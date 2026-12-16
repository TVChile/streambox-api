package dev.tvchile.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

// 04-12 (el usuario: «al abrirla por primera vez, al cerrarla y abrirla o al instalar una versión nueva anda lentísima…
// hay un cuello de botella ahí» y «sigue glitcheando al ir de Catálogo a En vivo»): los reportes de arranque del TV box
// muestran 3–15 s hasta la primera imagen con App.onCreate en ~1 s, pero no QUÉ ocupa el hilo de la pantalla el resto.
// Este vigilante lo anota: durante unos segundos (al abrir la app y al volver a En vivo desde otra sección) un hilo de
// fondo «toca» el hilo de la pantalla cada 100 ms; si no responde en 250 ms, mira qué está haciendo (la pila) y al
// terminar manda las trabas más largas en el reporte de tiempos («traba»): cuánto duró cada una, cuándo y dónde estaba
// el código. Nada se ve ni cambia. Consumo: 0 peticiones nuevas (va en el paquete de tiempos de siempre)
object MainWatch {
    private const val TICK_MS = 100L
    private const val STALL_MS = 250L
    @Volatile private var until = 0L
    @Volatile private var running = false
    private var label = ""
    private var t0 = 0L
    private val stalls = ArrayList<JSONObject>()

    /** Vigila el hilo de la pantalla durante [ms] y después manda lo anotado con el nombre [what]. */
    @Synchronized fun watch(ctx: Context, what: String, ms: Long) {
        if (android.os.Build.FINGERPRINT == "robolectric") return
        val now = SystemClock.elapsedRealtime()
        if (running) { until = maxOf(until, now + ms); return }
        running = true; until = now + ms; label = what; t0 = now; stalls.clear()
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        val mainThread = Looper.getMainLooper().thread
        BgThread({
            try {
                while (SystemClock.elapsedRealtime() < until) {
                    val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                    val sent = SystemClock.elapsedRealtime()
                    main.postAtFrontOfQueue { answered.set(true) }
                    Thread.sleep(STALL_MS)
                    if (answered.get()) { Thread.sleep(TICK_MS); continue }
                    // Trabado: dónde está el código (se muestrea hasta que responda, quedando con lo más repetido)
                    val seen = HashMap<String, Int>()
                    while (!answered.get() && SystemClock.elapsedRealtime() - sent < 20_000) {
                        place(mainThread.stackTrace)?.let { seen[it] = (seen[it] ?: 0) + 1 }
                        Thread.sleep(50)
                    }
                    val dur = SystemClock.elapsedRealtime() - sent
                    synchronized(this) {
                        stalls.add(JSONObject().put("ms", dur).put("en", sent - t0)
                            .put("donde", seen.entries.sortedByDescending { it.value }.take(2).joinToString(" | ") { it.key }))
                    }
                }
            } catch (_: Throwable) {}
            send(app)
        }, "vigia").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }.start()
    }

    // Las líneas de la pila que dicen algo: las primeras del código de la app y, antes, las del sistema/librería donde está
    private fun place(st: Array<StackTraceElement>): String? {
        if (st.isEmpty()) return null
        val top = st.take(3).joinToString(" < ") { short(it) }
        val ours = st.filter { it.className.startsWith("dev.tvchile") }.take(3).joinToString(" < ") { short(it) }
        return if (ours.isEmpty()) top else "$top ⇐ $ours"
    }
    private fun short(e: StackTraceElement) = e.className.substringAfterLast('.') + "." + e.methodName + ":" + e.lineNumber

    @Synchronized private fun send(ctx: Context) {
        running = false
        val total = stalls.sumOf { it.optLong("ms") }
        val top = stalls.sortedByDescending { it.optLong("ms") }.take(8)
        val ev = JSONObject().put("que", label).put("trabas", stalls.size).put("trabadoMs", total)
            .put("lista", JSONArray().apply { top.forEach { put(it) } })
        stalls.clear()
        runCatching { TimingReport.add(ctx, "traba", ev) }
    }
}
