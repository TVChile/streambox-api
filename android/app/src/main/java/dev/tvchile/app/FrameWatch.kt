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

    // 16-12: cuándo fue la última tecla (FocusWall y En vivo la avisan): los cuadros que se dibujan sin ninguna tecla en
    // 1,5 s son «quietos» (animaciones que siguen solas: barritas, fundidos…); cuántos hay por segundo dice si algo
    // redibuja la pantalla sin parar mientras no se toca nada
    @Volatile private var lastKeyAt = 0L
    fun key() { lastKeyAt = android.os.SystemClock.uptimeMillis() }
    fun restMs() = android.os.SystemClock.uptimeMillis() - lastKeyAt

    // 16-12 (el usuario: «optimiza al máximo la navbar»): los cuadros dibujados mientras el menú lateral se abre, está
    // abierto o se cierra van además aparte (`menu` en el reporte: cuántos, lentos, mediana y 90 %). Se comparan por la hora
    // del cuadro (llegan después, en otro hilo) con cuándo se abrió y cerró el menú
    // 16-12 (el usuario: «al abrir por primera vez, tras instalar o tras una suspensión anda extremadamente pegada»):
    // los cuadros de los primeros 20 s después de abrir la app o de volver a ella tras un rato fuera van además aparte
    // (`inicio` en el reporte), para comparar ese momento con el resto
    @Volatile private var wakeFrom = 0L
    private const val WAKE_NS = 20_000_000_000L
    fun wake() { wakeFrom = System.nanoTime() }
    @Volatile private var menuFrom = Long.MAX_VALUE
    @Volatile private var menuTo = Long.MAX_VALUE
    fun menu(on: Boolean) {
        val t = System.nanoTime()
        if (on) { if (menuFrom == Long.MAX_VALUE || menuTo != Long.MAX_VALUE) { menuFrom = t; menuTo = Long.MAX_VALUE } }
        else if (menuFrom != Long.MAX_VALUE && menuTo == Long.MAX_VALUE) menuTo = t
    }

    /** 16-12: el hilo que recibe los avisos de cada cuadro, creado en el arranque de fondo (Boot) y no en la pantalla. */
    fun prepare() {
        if (Build.VERSION.SDK_INT < 24 || handler != null) return
        synchronized(this) {
            if (handler == null) handler = HandlerThread("cuadros", android.os.Process.THREAD_PRIORITY_BACKGROUND).also { it.start(); thread = it }.let { Handler(it.looper) }
        }
    }

    private class Stats(val name: String) {
        val since = android.os.SystemClock.uptimeMillis()
        var quiet = 0 // cuadros sin tecla en 1,5 s
        var gpuSum = 0L; var gpuN = 0; var delaySum = 0L // tarjeta gráfica (Android 12+) y espera antes del cuadro (ns/1000)
        var frames = 0; var slow = 0; var verySlow = 0
        val totals = IntArray(64) // histograma de cuadros por ms (0–63+)
        val slowSum = LongArray(7) // en ms·1000: teclas, animación, acomodar, dibujar, imágenes, comandos, tarjeta gráfica
        val worst = ArrayList<LongArray>() // los 3 peores: total + las 7 partes (ns)
        var keyFrames = 0; var keySlow = 0
        var menuFrames = 0; var menuSlow = 0; val menuTotals = IntArray(64) // con el menú lateral abierto o moviéndose
        var wakeFrames = 0; var wakeSlow = 0; val wakeTotals = IntArray(64); val wakeSum = LongArray(7) // primeros 20 s
    }

    private val PARTS = arrayOf("teclas", "animacion", "acomodar", "dibujar", "imagenes", "comandos", "grafica")

    private val listener = Window.OnFrameMetricsAvailableListener { w, m, _ -> runCatching { note(w, m) } }
    private val byWindow = java.util.WeakHashMap<Window, Stats>()

    /** Solo pantallas de la interfaz de TV (las del paquete tv y el reproductor si se abrió desde la TV). */
    private fun tracked(a: Activity) = a.javaClass.name.startsWith("dev.tvchile.app.tv.")

    fun resumed(a: Activity) {
        if (Build.VERSION.SDK_INT < 24 || !tracked(a)) return
        runCatching {
            val h = handler ?: run { prepare(); handler } ?: return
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
        val vsync = if (Build.VERSION.SDK_INT >= 26) m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) else System.nanoTime()
        if (wakeFrom > 0 && vsync >= wakeFrom && vsync - wakeFrom < WAKE_NS) {
            s.wakeFrames++; s.wakeTotals[(total / 1_000_000L).toInt().coerceIn(0, 63)]++
            if (total > SLOW_NS) { s.wakeSlow++; for (i in 0 until 7) s.wakeSum[i] += parts[i] / 1000 }
        }
        if (vsync >= menuFrom && vsync <= menuTo) {
            s.menuFrames++; s.menuTotals[(total / 1_000_000L).toInt().coerceIn(0, 63)]++
            if (total > SLOW_NS) s.menuSlow++
        }
        if (android.os.SystemClock.uptimeMillis() - lastKeyAt > 1500) s.quiet++
        s.delaySum += m.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION) / 1000
        if (Build.VERSION.SDK_INT >= 31) { val g = m.getMetric(FrameMetrics.GPU_DURATION); if (g > 0) { s.gpuSum += g / 1000; s.gpuN++ } }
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

    /** 16-12: ¿este equipo dibuja lento? (lo medido la última vez: mediana de los cuadros ≥ 25 ms; si nunca se midió, los
     *  equipos de poca memoria). Para bajar el ritmo de lo que se mueve solo (barritas de la guía). */
    fun slowUi(c: android.content.Context): Boolean {
        val p = c.getSharedPreferences("player", android.content.Context.MODE_PRIVATE)
        return if (p.contains("uiSlow")) p.getBoolean("uiSlow", false) else dev.tvchile.app.tv.LiveLight.weakDevice(c)
    }

    private fun pct(s: Stats, p: Double): Int = pct(s.totals, s.frames, p)
    private fun pct(totals: IntArray, frames: Int, p: Double): Int {
        val goal = (frames * p).toInt().coerceAtLeast(1); var acc = 0
        for (i in totals.indices) { acc += totals[i]; if (acc >= goal) return i }
        return 63
    }

    private fun report(ctx: android.content.Context, s: Stats) {
        if (s.frames < MIN_FRAMES) return
        // Lo medido decide si el equipo es «lento» para la próxima vez (con margen: entre 12 y 25 ms no cambia)
        if (s.name == "LiveActivity" || s.name == "TvActivity") runCatching {
            val p50 = pct(s, 0.5)
            val p = ctx.getSharedPreferences("player", android.content.Context.MODE_PRIVATE)
            if (p50 >= 25) p.edit().putLong("uiSlowAt", System.currentTimeMillis()).apply() // Calm
            val slow = if (p50 >= 25) true else if (p50 <= 12) false else null
            if (slow != null && (!p.contains("uiSlow") || p.getBoolean("uiSlow", false) != slow)) p.edit().putBoolean("uiSlow", slow).apply()
        }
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
            .put("px", "${dm.widthPixels}x${dm.heightPixels}")
            // 16-12: cuadros por segundo sin tocar nada (algo que redibuja solo), tarjeta gráfica y espera antes de cada cuadro
            .put("calma", dev.tvchile.app.tv.Calm.device(ctx)) // 01-01-2027: navegando sin preparar videos ni fondos
            .put("quietos", s.quiet).put("quietosPorSeg", "%.1f".format(java.util.Locale.US, s.quiet * 1000.0 / (android.os.SystemClock.uptimeMillis() - s.since).coerceAtLeast(1)))
            .put("demoraMedia", s.delaySum / s.frames.coerceAtLeast(1) / 1000)
            .also { if (s.gpuN > 0) it.put("graficaMedia", s.gpuSum / s.gpuN / 1000).put("graficaN", s.gpuN) }
            .also { if (s.wakeFrames >= 10) it.put("inicio", JSONObject().put("cuadros", s.wakeFrames).put("lentos", s.wakeSlow)
                .put("lentosPct", s.wakeSlow * 100 / s.wakeFrames).put("p50", pct(s.wakeTotals, s.wakeFrames, 0.5)).put("p90", pct(s.wakeTotals, s.wakeFrames, 0.9))
                .put("enLentos", JSONObject().also { o -> val t = s.wakeSum.sum().coerceAtLeast(1); for (i in 0 until 7) o.put(PARTS[i], s.wakeSum[i] * 100 / t) })) }
            .also { if (s.menuFrames >= 10) it.put("menu", JSONObject().put("cuadros", s.menuFrames).put("lentos", s.menuSlow)
                .put("lentosPct", s.menuSlow * 100 / s.menuFrames).put("p50", pct(s.menuTotals, s.menuFrames, 0.5)).put("p90", pct(s.menuTotals, s.menuFrames, 0.9))) })
    }
}
