package dev.tvchile.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Informe de rendimiento del equipo real (1.9.178, pedido del usuario 17-11: «busca de manera profunda cuellos de
// botella, consumo de RAM, CPU… sobre todo al abrir la app, pero no solo ahí»). Sin equipo en la sesión no se puede
// medir una TV de verdad, así que la app se mide sola y manda UN informe por versión y por equipo (a los 3 min de uso,
// desde la 2.ª vez que se abre esa versión: la 1.ª después de actualizar es atípica) a la API (`POST /v1/perf`).
// Mide: los tiempos de cada paso al abrir (marcas), los cuadros trabados por etapa (FrameMetrics: arranque, guía
// abierta, pantalla completa, catálogo), el procesador gastado por cada hilo (/proc/self/task: video, imágenes, guía,
// sonido…), la memoria (Java, nativa, gráficos) y el recolector de basura. No guarda nada personal: modelo del equipo,
// versión de Android, RAM, núcleos y los números.
// Consumo: medir cuesta casi nada (contar cuadros y leer unos archivos de /proc una vez); 1 petición al Worker y
// 1 escritura en D1 por equipo y por versión.
object Perf {
    private val t0: Long = if (Build.VERSION.SDK_INT >= 24) Process.getStartElapsedRealtime() else SystemClock.elapsedRealtime()
    private val marks = LinkedHashMap<String, Long>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile var stage = "arranque"

    // Cuadros por etapa: total, >17 ms, >34 ms, >100 ms, peor (ms)
    private class Frames { var n = 0; var j17 = 0; var j34 = 0; var j100 = 0; var worst = 0L }
    private val frames = LinkedHashMap<String, Frames>()

    fun mark(name: String) { synchronized(marks) { if (name !in marks) marks[name] = SystemClock.elapsedRealtime() - t0 } }

    /** Cuenta los cuadros de la ventana de esta pantalla (Android 7+). */
    fun watch(a: Activity) {
        if (Build.VERSION.SDK_INT < 24) return
        runCatching {
            a.window.addOnFrameMetricsAvailableListener({ _, m, _ ->
                val ms = m.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000
                synchronized(frames) {
                    val f = frames.getOrPut(stage) { Frames() }
                    f.n++; if (ms > 17) f.j17++; if (ms > 34) f.j34++; if (ms > 100) f.j100++; if (ms > f.worst) f.worst = ms
                }
            }, main)
        }
    }

    // Procesador gastado por cada hilo del proceso (ms), los que más gastan primero
    private fun threads(): JSONArray {
        val hz = runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK) }.getOrDefault(100L).coerceAtLeast(1)
        val byName = HashMap<String, Long>()
        File("/proc/self/task").listFiles()?.forEach { t ->
            runCatching {
                val s = File(t, "stat").readText()
                val name = s.substring(s.indexOf('(') + 1, s.lastIndexOf(')'))
                    .replace(Regex("[-#:]?\\d+$"), "") // «glide-source-thread-3» → «glide-source-thread»
                val f = s.substring(s.lastIndexOf(')') + 2).split(' ')
                val ms = (f[11].toLong() + f[12].toLong()) * 1000 / hz // utime + stime
                byName.merge(name, ms, Long::plus)
            }
        }
        return JSONArray().also { a -> byName.entries.sortedByDescending { it.value }.take(25).forEach { a.put(JSONObject().put("hilo", it.key).put("ms", it.value)) } }
    }

    fun report(ctx: Context): JSONObject {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        val mem = JSONObject()
            .put("javaUsadaMB", (rt.totalMemory() - rt.freeMemory()) / 1048576).put("javaMaxMB", rt.maxMemory() / 1048576)
            .put("nativaMB", Debug.getNativeHeapAllocatedSize() / 1048576)
            .put("equipoLibreMB", mi.availMem / 1048576).put("equipoBajo", mi.lowMemory)
        if (Build.VERSION.SDK_INT >= 23) runCatching {
            val d = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            for (k in listOf("summary.java-heap", "summary.native-heap", "summary.graphics", "summary.code", "summary.total-pss"))
                d.getMemoryStat(k)?.let { mem.put(k.removePrefix("summary."), it.toLong() / 1024) }
        }
        val gc = JSONObject()
        if (Build.VERSION.SDK_INT >= 23) for (k in listOf("art.gc.gc-count", "art.gc.gc-time", "art.gc.blocking-gc-count", "art.gc.blocking-gc-time"))
            Debug.getRuntimeStat(k)?.let { gc.put(k.removePrefix("art.gc."), it) }
        val fr = JSONObject()
        synchronized(frames) { for ((k, f) in frames) fr.put(k, JSONObject().put("cuadros", f.n).put("mas17ms", f.j17).put("mas34ms", f.j34).put("mas100ms", f.j100).put("peorMs", f.worst)) }
        val mk = JSONObject(); synchronized(marks) { for ((k, v) in marks) mk.put(k, v) }
        val dm = ctx.resources.displayMetrics
        return JSONObject()
            .put("version", BuildConfig.VERSION_NAME)
            .put("equipo", JSONObject().put("marca", Build.MANUFACTURER).put("modelo", Build.MODEL).put("android", Build.VERSION.SDK_INT)
                .put("ramMB", mi.totalMem / 1048576).put("claseMemoria", am.memoryClass).put("pocaRam", am.isLowRamDevice)
                .put("nucleos", Runtime.getRuntime().availableProcessors()).put("pantalla", "${dm.widthPixels}x${dm.heightPixels}@${dm.densityDpi}")
                .put("liviano", runCatching { dev.tvchile.app.tv.LiveLight.isOn(ctx) }.getOrDefault(false)))
            .put("vivoSeg", (SystemClock.elapsedRealtime() - t0) / 1000)
            .put("marcasMs", mk).put("cuadros", fr).put("memoria", mem).put("gc", gc).put("hilosMs", threads())
    }

    /** Manda el informe a los 3 y a los 20 min de abrir En vivo, una vez por versión (desde la 2.ª apertura de esa versión). */
    fun scheduleSend(a: Activity) {
        val app = a.applicationContext
        val p = app.getSharedPreferences("perf", Context.MODE_PRIVATE)
        val v = BuildConfig.VERSION_CODE
        if (p.getInt("sent", 0) == v) return
        val opens = if (p.getInt("ver", 0) == v) p.getInt("opens", 0) + 1 else 1
        p.edit().putInt("ver", v).putInt("opens", opens).apply()
        if (opens < 2 || Build.FINGERPRINT == "robolectric" || scheduled) return
        scheduled = true
        // Dos informes: a los 3 min (arranque) y a los 20 min (uso normal: guía, zapping, catálogo…), si la app sigue abierta
        send(app, p, v, "3min", 180_000L)
        send(app, p, v, "20min", 1_200_000L)
    }
    @Volatile private var scheduled = false

    private fun send(app: Context, p: android.content.SharedPreferences, v: Int, phase: String, after: Long) {
        main.postDelayed({
            if (p.getString("sent_$phase", "") == "$v") return@postDelayed
            Thread({
                runCatching {
                    dev.tvchile.app.tv.Api.ensureConfigBlocking(app)
                    val base = dev.tvchile.app.tv.Api.base().trimEnd('/'); val key = dev.tvchile.app.tv.Api.key()
                    if (base.isEmpty()) return@runCatching
                    val dev = p.getString("id", null) ?: java.util.UUID.randomUUID().toString().take(8).also { p.edit().putString("id", it).apply() }
                    val body = JSONObject().put("device", dev).put("phase", phase).put("report", report(app)).toString().toByteArray()
                    val c = URL("$base/v1/perf?key=${java.net.URLEncoder.encode(key, "UTF-8")}").openConnection() as HttpURLConnection
                    c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = 10000
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body) }
                    if (c.responseCode in 200..299) p.edit().putString("sent_$phase", "$v").apply().also { if (phase == "20min") p.edit().putInt("sent", v).apply() }
                    c.disconnect()
                }
            }, "perf").apply { priority = Thread.MIN_PRIORITY }.start()
        }, after)
    }
}
