package dev.tvchile.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Quién usa el equipo al abrir la app (17-12, el usuario: «la app se pega harto, anda lenta, a tirones, las animaciones
 * trabadas, el canal pegado con sonido entrecortado… al abrir la app; luego con el paso del tiempo anda mejor»).
 *
 * Los reportes `fluidez` y `traba` decían QUE el equipo estaba ocupado al abrir (8 de cada 10 cuadros lentos, la pantalla
 * esperando 1–2 s a la tarjeta gráfica, un hilo nuevo tardando 1,4 s en partir), pero no QUIÉN lo ocupaba. Aquí se mide
 * en ventanas de 30 s, leyendo lo que Linux anota de cada hilo de la app (`/proc/self/task/<hilo>/stat` y `schedstat`, solo
 * del propio proceso: sin permisos):
 * - `cpu`: cuánto procesador usó cada hilo (agrupados por nombre: «glide-source-thread-#», «DefaultDispatcher-worker-#»…);
 * - `espera`: cuánto estuvo LISTO para correr sin que le tocara procesador (si es alta en la pantalla, RenderThread o el
 *   reproductor, el procesador está copado: por la app o por otras apps del equipo);
 * - `fallos`: lecturas del almacenamiento para traer código o datos que no estaban en memoria (fallos de página mayores:
 *   altos justo después de instalar una versión o de una suspensión larga).
 * Además, del proceso entero: procesador total y su porcentaje de lo que da el equipo, lectura y escritura en el
 * almacenamiento, recolección de memoria (GC), datos bajados y la velocidad de cada núcleo al terminar. Y qué hizo la app en
 * ese rato ([mark]: canal visto, cada tarea de fondo que salió…).
 *
 * Ventanas: `arranque` (los primeros 30 s desde que la app se ve), `luego` (de 150 a 180 s, para comparar con el equipo
 * ya tranquilo) y `despertar` (30 s al volver a la app tras más de 30 s fuera). Solo con la interfaz de TV a la vista.
 * Van en el paquete del reporte de tiempos (`cpu` en /v1/diag?list=1 → tiempos). Consumo: 0 peticiones nuevas; leer los
 * archivos de unos 70 hilos dos veces por ventana (milisegundos, en un hilo de fondo).
 */
object CpuWatch {
    private const val WINDOW_MS = 30_000L
    private const val LATER_FROM_MS = 150_000L
    private val robo = android.os.Build.FINGERPRINT == "robolectric"
    private val main = Handler(Looper.getMainLooper())
    private val tick: Long by lazy { runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK) }.getOrDefault(100L).coerceAtLeast(1L) }

    private class Th(val name: String, val cpuNs: Long, val waitNs: Long, val majflt: Long)
    private class Proc(val cpuMs: Long, val majflt: Long, val readKb: Long, val writeKb: Long, val rxKb: Long,
                       val gcN: Long, val gcMs: Long, val gcBlockN: Long, val gcBlockMs: Long)
    private class Win(val que: String, val from: Long) {
        @Volatile var threads: Map<String, Th> = emptyMap()
        @Volatile var proc: Proc? = null
        val marks = ArrayList<String>()
    }

    @Volatile private var open: Win? = null
    @Volatile private var lastWake = 0L
    @Volatile private var opened = false
    private lateinit var app: Context

    /** La app pasó a estar a la vista (App): la 1.ª vez del proceso abre la ventana `arranque`; al volver tras más de
     *  30 s fuera ([awayMs]), `despertar` (como mucho 1 cada 15 min). */
    fun visible(ctx: Context, awayMs: Long) {
        if (robo) return
        app = ctx.applicationContext
        if (!opened) { opened = true; begin("arranque") { scheduleLater() }; return }
        if (awayMs < 30_000L || open != null) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastWake < 15 * 60_000L) return
        lastWake = now
        begin("despertar")
    }

    /** Algo que hizo la app en la ventana abierta (se anota con los ms desde que empezó). */
    fun mark(what: String) {
        val w = open ?: return
        synchronized(w.marks) { if (w.marks.size < 30) w.marks.add("$what@${SystemClock.elapsedRealtime() - w.from}") }
    }

    private fun scheduleLater() {
        // 01-01-2027: medir también cuesta (0,6 s de procesador en una TV box): «luego» como mucho 1 vez cada 12 h
        val p = app.getSharedPreferences("crashlog", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - p.getLong("cpuLater", 0L) < 12 * 3600_000L) return
        p.edit().putLong("cpuLater", System.currentTimeMillis()).apply()
        main.postDelayed({ if (open == null && tvFront()) begin("luego") }, LATER_FROM_MS - WINDOW_MS)
    }

    private fun begin(que: String, then: (() -> Unit)? = null) {
        val from = SystemClock.elapsedRealtime()
        val w = Win(que, from) // se abre ya (las marcas cuentan desde aquí); lo de antes se lee de fondo
        open = w
        Bg.thread("cpu-medir") {
            runCatching { w.threads = threads(); w.proc = proc() }
            main.postDelayed({ close(w, then) }, (WINDOW_MS - (SystemClock.elapsedRealtime() - from)).coerceAtLeast(1000))
        }
    }

    private fun tvFront(): Boolean = (app as? App)?.front()?.javaClass?.name?.let { it.startsWith("dev.tvchile.app.tv.") || it == PlayerActivity::class.java.name } == true

    private fun close(w: Win, then: (() -> Unit)? = null) {
        if (open === w) open = null
        if (!tvFront()) { then?.invoke(); return } // se dejó la app (o es la del celular): no se manda
        Bg.thread("cpu-medir") {
            runCatching { report(w) }
            then?.let { main.post(it) }
        }
    }

    private fun report(w: Win) {
        val ms = SystemClock.elapsedRealtime() - w.from
        val p0 = w.proc ?: return
        if (ms < 5_000) return
        val now = threads(); val p = proc()
        val cores = Runtime.getRuntime().availableProcessors()
        // Por grupo de nombre: lo usado en la ventana (los hilos que ya estaban restan lo de antes; los nuevos, desde cero)
        class G(var cpu: Long = 0, var wait: Long = 0, var flt: Long = 0, var n: Int = 0)
        val groups = HashMap<String, G>()
        for ((tid, t) in now) {
            val b = w.threads[tid]
            val g = groups.getOrPut(t.name) { G() }
            g.cpu += t.cpuNs - (b?.cpuNs ?: 0); g.wait += t.waitNs - (b?.waitNs ?: 0); g.flt += t.majflt - (b?.majflt ?: 0); g.n++
        }
        fun line(name: String, g: G) = "$name${if (g.n > 1) " ×${g.n}" else ""}: cpu ${g.cpu / 1_000_000} ms, espera ${g.wait / 1_000_000} ms, fallos ${g.flt}"
        val top = groups.entries.sortedByDescending { it.value.cpu }.take(12)
        val keys = listOf("pantalla", "RenderThread", "ExoPlayer:Playb", "ExoPlayer:Loade", "MediaCodec_loop", "HeapTaskDaemon")
        val ev = JSONObject().put("que", w.que).put("ms", ms).put("nucleos", cores)
            .put("cpuMs", p.cpuMs - p0.cpuMs)
            .put("carga", ((p.cpuMs - p0.cpuMs) * 100 / (ms * cores).coerceAtLeast(1)).toInt())
            .put("fallos", p.majflt - p0.majflt)
            .put("leidoKb", p.readKb - p0.readKb).put("escritoKb", p.writeKb - p0.writeKb)
            .put("bajadoKb", p.rxKb - p0.rxKb)
            .put("gc", "${p.gcN - p0.gcN} (${p.gcMs - p0.gcMs} ms), bloqueantes ${p.gcBlockN - p0.gcBlockN} (${p.gcBlockMs - p0.gcBlockMs} ms)")
            .put("hilos", now.size)
            .put("top", JSONArray().apply { top.forEach { put(line(it.key, it.value)) } })
            .put("clave", JSONArray().apply { keys.forEach { k -> groups[k]?.let { put(line(k, it)) } } })
        freq()?.let { ev.put("mhz", it) }
        synchronized(w.marks) { if (w.marks.isNotEmpty()) ev.put("hechos", JSONArray(w.marks)) }
        TimingReport.add(app, "cpu", ev)
    }

    // ---------- Lectura de /proc (solo el propio proceso) ----------

    private fun threads(): Map<String, Th> {
        val out = HashMap<String, Th>()
        val pid = android.os.Process.myPid().toString()
        val tids = File("/proc/self/task").list() ?: return out
        for (tid in tids) runCatching {
            val stat = File("/proc/self/task/$tid/stat").readText()
            val l = stat.indexOf('('); val r = stat.lastIndexOf(')')
            if (l < 0 || r < l) return@runCatching
            val comm = stat.substring(l + 1, r)
            val f = stat.substring(r + 2).split(' ') // desde el campo 3 (estado): índice = campo − 3
            val majflt = f.getOrNull(9)?.toLongOrNull() ?: 0L
            val ticks = (f.getOrNull(11)?.toLongOrNull() ?: 0L) + (f.getOrNull(12)?.toLongOrNull() ?: 0L)
            // schedstat: ns corriendo, ns esperando turno, veces que corrió (más preciso que los ticks)
            val ss = runCatching { File("/proc/self/task/$tid/schedstat").readText().trim().split(' ') }.getOrNull()
            val run = ss?.getOrNull(0)?.toLongOrNull() ?: (ticks * 1_000_000_000L / tick)
            val wait = ss?.getOrNull(1)?.toLongOrNull() ?: 0L
            val name = if (tid == pid) "pantalla" else comm.replace(Regex("[0-9]+"), "#")
            out[tid] = Th(name, run, wait, majflt)
        }
        return out
    }

    private fun proc(): Proc {
        var cpu = 0L; var flt = 0L
        runCatching {
            val s = File("/proc/self/stat").readText()
            val f = s.substring(s.lastIndexOf(')') + 2).split(' ')
            flt = f.getOrNull(9)?.toLongOrNull() ?: 0L
            cpu = ((f.getOrNull(11)?.toLongOrNull() ?: 0L) + (f.getOrNull(12)?.toLongOrNull() ?: 0L)) * 1000L / tick
        }
        var rd = 0L; var wr = 0L
        runCatching {
            File("/proc/self/io").readLines().forEach { ln ->
                if (ln.startsWith("read_bytes:")) rd = ln.substringAfter(':').trim().toLong() / 1024
                if (ln.startsWith("write_bytes:")) wr = ln.substringAfter(':').trim().toLong() / 1024
            }
        }
        fun gc(k: String) = runCatching { android.os.Debug.getRuntimeStat(k)?.toLong() ?: 0L }.getOrDefault(0L)
        return Proc(cpu, flt, rd, wr, rxKb(), gc("art.gc.gc-count"), gc("art.gc.gc-time"),
            gc("art.gc.blocking-gc-count"), gc("art.gc.blocking-gc-time"))
    }

    private fun rxKb(): Long = runCatching { android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()).coerceAtLeast(0) / 1024 }.getOrDefault(0L)

    /** Velocidad de cada núcleo (MHz) y la máxima permitida: si al abrir van lentos, el equipo está frenado (calor, ahorro). */
    private fun freq(): String? = runCatching {
        val cores = Runtime.getRuntime().availableProcessors()
        val cur = (0 until cores).map { i ->
            runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq").readText().trim().toLong() / 1000 }.getOrNull()
        }
        if (cur.all { it == null }) return@runCatching null
        val max = runCatching { File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq").readText().trim().toLong() / 1000 }.getOrNull()
        cur.joinToString(",") { it?.toString() ?: "?" } + (max?.let { " (máx $it)" } ?: "")
    }.getOrNull()
}
