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
            override fun onActivityDestroyed(a: Activity) = mark("cierra", a)
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        })
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val report = build(app, t, e)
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
    }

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
