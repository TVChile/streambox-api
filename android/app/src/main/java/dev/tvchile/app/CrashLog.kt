package dev.tvchile.app

import android.content.Context
import java.io.File

/**
 * Registro de cierres (1.9.229, el usuario: «al buscar y abrir las fichas muchas veces crashea y se cierra la app, no
 * siempre»). Cuando la app se cierra por un error, se guarda la causa en el equipo (filesDir/crash.txt) y, al volver a
 * abrirla, se manda una vez a /v1/diag («cierre») para poder arreglarlo. 0 peticiones si nunca se cierra.
 */
object CrashLog {
    private const val FILE = "crash.txt"

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { File(app.filesDir, FILE).writeText(describe(t, e)) }
            prev?.uncaughtException(t, e)
        }
        // Lo del cierre anterior (si hubo) se manda de fondo y se borra
        val f = File(app.filesDir, FILE)
        if (f.exists()) Thread {
            runCatching {
                val msg = f.readText().take(1400)
                val prefs = app.getSharedPreferences("tv", Context.MODE_PRIVATE)
                val base = prefs.getString("apiBase", "").orEmpty(); val key = prefs.getString("apiKey", "").orEmpty()
                if (base.isEmpty()) return@runCatching
                val url = base.trimEnd('/') + "/v1/diag?key=" + enc(key) +
                    "&src=cierre&v=" + enc(BuildConfig.VERSION_NAME) + "&msg=" + enc(msg)
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                try { if (c.responseCode in 200..299) f.delete() } finally { c.disconnect() }
            }
        }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** La causa en pocas líneas: el error, las líneas de la app (y de la causa de fondo). */
    internal fun describe(t: Thread, e: Throwable): String {
        val sb = StringBuilder("[${t.name}] ")
        var x: Throwable? = e
        var depth = 0
        while (x != null && depth < 3) {
            if (depth > 0) sb.append(" | causa: ")
            sb.append(x.javaClass.name).append(": ").append(x.message?.take(200) ?: "")
            val st = x.stackTrace
            val mine = st.filter { it.className.startsWith("dev.tvchile") }.take(6)
            (if (mine.isNotEmpty()) mine else st.take(4).toList()).forEach { sb.append(" @").append(it.className.substringAfterLast('.')).append('.').append(it.methodName).append(':').append(it.lineNumber) }
            st.firstOrNull()?.let { if (mine.isNotEmpty() && it !in mine) sb.append(" [en ").append(it.className.substringAfterLast('.')).append('.').append(it.methodName).append(']') }
            x = x.cause.takeIf { it !== x }
            depth++
        }
        return sb.toString()
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
