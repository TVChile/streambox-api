package dev.tvchile.app

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fluidez real en la TV (10-12, el usuario: «sigue faltando fluidez en TV box lentas, enfócate en TV»). Mientras se ve
 * una pantalla de la interfaz de TV, Android avisa cuánto tardó cada cuadro y en qué parte (FrameMetrics, Android 7+):
 * teclas, animación, acomodar (medir y ubicar), dibujar, pasar imágenes a la tarjeta gráfica y lo que tarda la tarjeta
 * gráfica. Al dejar la pantalla, si hubo movimiento, se anota un resumen en el reporte de tiempos (`fluidez` en
 * /v1/diag?list=1 → tiempos): cuántos cuadros, cuántos lentos, la mediana y el 90 %, en qué se fue el tiempo de los
 * lentos y los 3 peores. Así se ve en la TV box de verdad qué traba (lo que Robolectric no puede medir).
 * Consumo: 0 peticiones nuevas (va en el paquete del reporte de tiempos); como mucho 1 resumen por pantalla cada 15 min.
 * El aviso de cada cuadro llega en un hilo aparte (no en el de la pantalla).
 */
object FrameWatch {
    private const val SLOW_NS = 34_000_000L // más de 2 cuadros de 60 Hz
    private const val MIN_FRAMES = 60
    private const val GAP_MS = 15 * 60_000L
    private val lastSent = HashMap<String, Long>()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private class Stats(val name: String) {
        var frames = 0; var slow = 0; var verySlow = 0
        val totals = IntArray(64) // histograma de cuadros por ms (0–63+)
        val slowSum = LongArray(7) // en ms·1000: teclas, animación, acomodar, dibujar, imágenes, comandos, tarjeta gráfica
        val worst = ArrayList<LongArray>() // los 3 peores: total + las 7 partes (ns)
        var keyFrames = 0; var keySlow = 0
    }

    private val PARTS = arrayOf("teclas", "animacion", "acomodar", "dibujar", "imagenes", "comandos", "grafica")

    private val listener = Window.OnFrameMetricsAvailableListener { w, m, _ -> runCatching { note(w, m) } }
    private val byWindow = java.util.WeakHashMap<Window, Stats>()

    /** Solo pantallas de la interfaz de TV (las del paquete tv y el reproductor si se abrió desde la TV). */
    private fun tracked(a: Activity) = a.javaClass.name.startsWith("dev.tvchile.app.tv.")

    fun resumed(a: Activity) {
        if (Build.VERSION.SDK_INT < 24 || !tracked(a)) return
        runCatching {
            val h = handler ?: HandlerThread("cuadros", android.os.Process.THREAD_PRIORITY_BACKGROUND).also { it.start(); thread = it }
                .let { Handler(it.looper) }.also { handler = it }
            synchronized(byWindow) { byWindow[a.window] = Stats(a.javaClass.simpleName) }
            a.window.addOnFrameMetricsAvailableListener(listener, h)
        }
    }

    fun paused(a: Activity) {
        if (Build.VERSION.SDK_INT < 24 || !tracked(a)) return
        runCatching { a.window.removeOnFrameMetricsAvailableListener(listener) }
        val s = synchronized(byWindow) { byWindow.remove(a.window) } ?: return
        handler?.post { runCatching { report(a.applicationContext, s) } }
    }

    private fun note(w: Window, m: FrameMetrics) {
        if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
        val s = synchronized(byWindow) { byWindow[w] } ?: return
        val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val parts = longArrayOf(
            m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION), m.getMetric(FrameMetrics.ANIMATION_DURATION),
            m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION), m.getMetric(FrameMetrics.DRAW_DURATION),
            m.getMetric(FrameMetrics.SYNC_DURATION), m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION),
            m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION))
        s.frames++
        s.totals[(total / 1_000_000L).toInt().coerceIn(0, 63)]++
        val key = parts[0] > 0
        if (key) s.keyFrames++
        if (total > SLOW_NS) {
            s.slow++; if (key) s.keySlow++
            if (total > 100_000_000L) s.verySlow++
            for (i in 0 until 7) s.slowSum[i] += parts[i] / 1000
            val row = LongArray(8).also { it[0] = total; for (i in 0 until 7) it[i + 1] = parts[i] }
            s.worst.add(row); s.worst.sortByDescending { it[0] }; while (s.worst.size > 3) s.worst.removeAt(s.worst.size - 1)
        }
    }

    private fun pct(s: Stats, p: Double): Int {
        val goal = (s.frames * p).toInt().coerceAtLeast(1); var acc = 0
        for (i in s.totals.indices) { acc += s.totals[i]; if (acc >= goal) return i }
        return 63
    }

    private fun report(ctx: android.content.Context, s: Stats) {
        if (s.frames < MIN_FRAMES) return
        val now = System.currentTimeMillis()
        if (now - (lastSent[s.name] ?: 0L) < GAP_MS) return
        lastSent[s.name] = now
        val en = JSONObject()
        val totalSlowUs = s.slowSum.sum().coerceAtLeast(1)
        for (i in 0 until 7) en.put(PARTS[i], s.slowSum[i] * 100 / totalSlowUs) // % del tiempo de los cuadros lentos
        val peores = JSONArray()
        for (w in s.worst) peores.put(JSONObject().put("ms", w[0] / 1_000_000).also { o -> for (i in 0 until 7) o.put(PARTS[i], w[i + 1] / 1_000_000) })
        val dm = ctx.resources.displayMetrics
        TimingReport.add(ctx, "fluidez", JSONObject().put("pantalla", s.name).put("cuadros", s.frames)
            .put("lentos", s.slow).put("muyLentos", s.verySlow).put("lentosPct", s.slow * 100 / s.frames)
            .put("conTecla", s.keyFrames).put("conTeclaLentos", s.keySlow)
            .put("p50", pct(s, 0.5)).put("p90", pct(s, 0.9)).put("p99", pct(s, 0.99))
            .put("enLentos", en).put("peores", peores)
            .put("px", "${dm.widthPixels}x${dm.heightPixels}"))
    }
}
