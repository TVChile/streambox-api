package dev.tvchile.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Registro de cierres. 1.9.229: si la app se cierra por un error, guarda la causa y la manda a /v1/diag («cierre»).
 * 1.9.230 (pedido del usuario: «que si la app crashea se envíe a la nube el problema con log y todo»): el reporte va
 * COMPLETO —el error entero con todas sus causas, las últimas pantallas abiertas, el equipo, la memoria y el registro
 * de la app (lo último que anotó antes de cerrarse)— y se intenta mandar EN EL MOMENTO (hasta 3 s); si no alcanza o no
 * hay internet, queda guardado (filesDir/crash.json) y se manda al volver a abrir la app. 0 peticiones si nunca se cierra.
 */
object CrashLog {
    private const val FILE = "crash.json"
    private val screens = ArrayDeque<String>() // últimas pantallas: «hh:mm:ss abre/cierra Pantalla»

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) = mark("abre", a)
            override fun onActivityResumed(a: Activity) = mark("ve", a)
            override fun onActivityDestroyed(a: Activity) { mark("cierra", a); MemWatch.closed(a) }
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        })
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                // 09-12: sin memoria (OutOfMemoryError) armar el reporte entero puede fallar: primero se suelta lo que se
                // pueda y, si igual falla, se guarda uno mínimo (así llega al volver a abrir la app)
                if (e is OutOfMemoryError) runCatching { com.bumptech.glide.Glide.get(app).clearMemory() }
                val report = runCatching { build(app, t, e) }.getOrElse {
                    JSONObject().put("error", "[${t.name}] ${e.javaClass.name}: ${e.message}".take(400))
                        .put("version", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE)
                        .put("memoriaAntes", MemWatch.last(app)).toString()
                }
                val f = File(app.filesDir, FILE)
                f.writeText(report)
                // Se intenta mandar ya (la app igual se va a cerrar); como mucho 3 s
                val th = Thread { if (send(app, report, 2500)) f.delete() }
                th.start(); th.join(3000)
            }
            prev?.uncaughtException(t, e)
        }
        // Lo que quedó de un cierre anterior (sin internet o sin tiempo) se manda de fondo
        val f = File(app.filesDir, FILE)
        File(app.filesDir, "crash.txt").delete() // formato viejo (1.9.229)
        if (f.exists()) Thread { runCatching { if (send(app, f.readText(), 8000)) f.delete() } }
            .apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        // 06-12 (el usuario: «estaba viendo Madagascar 2 y crasheó la app»; no llegó ningún reporte): los cierres que no
        // son un error de Kotlin/Java no pasan por el manejador de arriba: un error en una librería NATIVA (video, AV1,
        // torrents), la app CONGELADA (ANR) o Android matándola por MEMORIA. Desde Android 11 el sistema guarda por qué
        // terminó el proceso: al abrir se lee y, si la app estaba a la vista, se manda una vez como «cierre».
        if (Build.VERSION.SDK_INT >= 30 && Build.FINGERPRINT != "robolectric")
            Thread { runCatching { exitReasons(app) } }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    @android.annotation.TargetApi(30)
    private fun exitReasons(app: Application) {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val prefs = app.getSharedPreferences("crashlog", Context.MODE_PRIVATE)
        val seen = prefs.getLong("exitAt", 0L)
        // La primera vez (recién instalada esta versión) se mira lo de las últimas 24 h: así llega el cierre que hizo
        // actualizar la app
        val from = if (seen == 0L) System.currentTimeMillis() - 24 * 3600_000L else seen
        val all = am.getHistoricalProcessExitReasons(app.packageName, 0, 8)
        all.maxOfOrNull { it.timestamp }?.let { if (it > seen) prefs.edit().putLong("exitAt", it).apply() }
        val list = all.filter { it.timestamp > from }
        if (list.isEmpty()) return
        for (x in list) {
            val reason = when (x.reason) {
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "error en una librería nativa"
                android.app.ApplicationExitInfo.REASON_ANR -> "la app se congeló (ANR)"
                android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "Android la cerró por falta de memoria"
                android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android la cerró por usar demasiados recursos"
                android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "no pudo iniciar"
                android.app.ApplicationExitInfo.REASON_SIGNALED -> "cerrada por el sistema (señal ${x.status})"
                else -> null
            } ?: continue
            // Matarla por memoria con la app atrás es lo normal en Android: solo cuenta si estaba a la vista
            val visible = x.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            if (!visible && x.reason != android.app.ApplicationExitInfo.REASON_CRASH_NATIVE && x.reason != android.app.ApplicationExitInfo.REASON_ANR) continue
            val trace = runCatching { x.traceInputStream?.use { it.readBytes() } }.getOrNull()
            val text = trace?.let { b ->
                if (x.reason == android.app.ApplicationExitInfo.REASON_ANR) String(b).take(20_000)
                // Nativo (Android 12+): viene en formato binario; se guardan los textos legibles (librería, función, señal)
                else nativeText(Regex("[\\x20-\\x7e]{6,}").findAll(String(b, Charsets.ISO_8859_1)).map { it.value }.distinct().toList())
            }
            val hora = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(java.util.Date(x.timestamp))
            val o = JSONObject()
                .put("error", "[sistema] $reason · ${x.description ?: ""} · ${if (visible) "a la vista" else "atrás"}".take(600))
                .put("version", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE)
                .put("hora", hora)
                .put("equipo", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                .put("memoria", "proceso: PSS ${x.pss shr 10} MB, RSS ${x.rss shr 10} MB")
                .put("importancia", x.importance)
                .put("memoriaAntes", MemWatch.last(app)) // 09-12: la última medición antes de que Android la cerrara
                .apply { if (text != null) put("traza", text) }
            send(app, o.toString(), 8000)
        }
    }

    /**
     * 15-12 (cierre nativo de la TV box de Entel: el reporte se cortaba a las 15.000 letras y el hilo que se cerró no
     * alcanzaba a salir): primero va el tramo del hilo que se cerró (el que tiene «abort»), después lo demás.
     */
    private val ABORT = Regex("abort|Runtime::Abort|__libc_fatal|LogMessage|AssertNoPendingException|art_sigsegv|SIGSEGV|SIGABRT")
    internal fun nativeText(lines: List<String>): String {
        // La señal y el mensaje van arriba (primeras ~8 líneas); el primer «abort» después de ellas es el hilo que se cerró
        val i = lines.withIndex().drop(8).firstOrNull { ABORT.containsMatchIn(it.value) }?.index
        if (i == null) return lines.joinToString("\n").take(15_000)
        val from = (i - 4).coerceAtLeast(8); val to = (i + 70).coerceAtMost(lines.size)
        val head = lines.take(8) + listOf("== hilo que se cerró ==") + lines.subList(from, to) + listOf("== demás hilos ==")
        return (head + lines.subList(8, from) + lines.subList(to, lines.size)).joinToString("\n").take(15_000)
    }

    /** La última pantalla anotada y las últimas pantallas (para el reporte de memoria, MemWatch) */
    fun lastScreen(): String = synchronized(screens) { screens.lastOrNull().orEmpty() }
    fun screensNow(): List<String> = synchronized(screens) { screens.toList() }

    private fun mark(what: String, a: Activity) = synchronized(screens) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        screens.addLast("$t $what ${a.javaClass.simpleName}")
        while (screens.size > 15) screens.removeFirst()
    }

    private fun build(ctx: Context, t: Thread, e: Throwable): String {
        val rt = Runtime.getRuntime()
        val o = JSONObject()
            .put("error", CrashLogText.describe(t, e))
            .put("version", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE)
            .put("hora", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(java.util.Date()))
            .put("hilo", t.name)
            .put("equipo", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            .put("interfaz", ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).getString("uiMode", "") ?: "")
            .put("memoria", "usada ${(rt.totalMemory() - rt.freeMemory()) shr 20} MB de ${rt.maxMemory() shr 20} MB")
            .put("pantallas", JSONArray(synchronized(screens) { screens.toList() }))
            .put("memoriaAntes", MemWatch.last(ctx)) // 09-12: la última medición del vigilante de memoria
            .put("traza", android.util.Log.getStackTraceString(e).take(20_000))
            .put("registro", logcat().takeLast(25_000))
        return o.toString()
    }

    // Lo último que anotó la app en el registro de Android (solo el de esta app: no necesita permisos)
    private fun logcat(): String = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "400", "-v", "time", "--pid=${android.os.Process.myPid()}"))
        val out = p.inputStream.bufferedReader().use { it.readText() }
        p.destroy(); out
    }.getOrDefault("")

    private fun send(ctx: Context, report: String, timeout: Int): Boolean = runCatching {
        val prefs = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)
        val base = prefs.getString("apiBase", "").orEmpty(); val key = prefs.getString("apiKey", "").orEmpty()
        if (base.isEmpty()) return false
        val url = base.trimEnd('/') + "/v1/diag?src=cierre&key=" + java.net.URLEncoder.encode(key, "UTF-8") + "&v=" + BuildConfig.VERSION_NAME
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
        try { c.outputStream.use { it.write(report.toByteArray()) }; c.responseCode in 200..299 } finally { c.disconnect() }
    }.getOrDefault(false)
}

/** El error en pocas líneas (lo que sale en la lista de cierres): el tipo, el mensaje y las líneas de la app. */
internal object CrashLogText {
    fun describe(t: Thread, e: Throwable): String {
        val sb = StringBuilder("[${t.name}] ")
        var x: Throwable? = e
        var depth = 0
        while (x != null && depth < 4) {
            if (depth > 0) sb.append(" | causa: ")
            sb.append(x.javaClass.name).append(": ").append(x.message?.take(300) ?: "")
            val st = x.stackTrace
            val mine = st.filter { it.className.startsWith("dev.tvchile") }.take(6)
            (if (mine.isNotEmpty()) mine else st.take(4).toList()).forEach { sb.append(" @").append(it.className.substringAfterLast('.')).append('.').append(it.methodName).append(':').append(it.lineNumber) }
            x = x.cause.takeIf { it !== x }
            depth++
        }
        return sb.toString()
    }
}
