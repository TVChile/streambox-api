package dev.tvchile.app

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * ¿Abren desde la casa los reproductores 4K que a la sesión le responden «no disponible en tu región»? (29-12, el usuario: «debes sí
 * o sí encontrar más fuentes 4k»). Una sola vez por versión, con el Catálogo a la vista y quieto y con wifi, abre cada uno en la
 * ventana escondida (como CineCalidad) con una película que existe en 4K y manda qué calidades trae a /v1/diag («fuentes4k»). Solo
 * mira: no reproduce ni guarda nada, y si el sitio pide comprobar que es una persona no se insiste. Al tener la respuesta, se
 * agrega como fuente de LatinMix o se borra este archivo.
 */
object FourKProbe {
    private const val LIST = "https://fbphdplay.top/api/players?imdb=tt15239678" // Duna: Parte dos
    fun later(a: Activity) {
        val p = a.getSharedPreferences("prueba4k", Activity.MODE_PRIVATE); val v = runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull() ?: return
        if (p.getString("v", null) == v || !VideoStart.unmetered(a) || dev.tvchile.app.tv.LiveLight.weakDevice(a)) return
        a.window.decorView.postDelayed({
            if (!seen(a) || p.getString("v", null) == v) return@postDelayed
            p.edit().putString("v", v).apply()
            Bg.thread("prueba-4k") { runCatching { run(a) } }
        }, 25_000)
    }
    private fun seen(a: Activity) = !a.isFinishing && (a as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
    private fun get(u: String, h: Map<String, String>): Pair<Int, String> {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 12_000; c.setRequestProperty("User-Agent", CineCalidad.UA); h.forEach { (k, x) -> c.setRequestProperty(k, x) }
        return try { val s = c.responseCode; s to ((if (s < 400) c.inputStream else c.errorStream)?.use { it.readBytes().take(200_000).toByteArray().toString(Charsets.UTF_8) }.orEmpty()) } finally { c.disconnect() }
    }
    private fun run(a: Activity) {
        val out = ArrayList<String>()
        val (s, b) = get(LIST, emptyMap()); out += "lista $s"
        val all = runCatching { JSONObject(b).getJSONArray("data") }.getOrNull()
        for (i in 0 until (all?.length() ?: 0)) {
            if (!seen(a)) { out += "se dejó la pantalla"; break }
            val o = all!!.getJSONObject(i); val u = o.optString("iframeUrl"); if (!u.startsWith("http")) continue
            val t = System.currentTimeMillis()
            out += o.optString("type") + ": " + runCatching {
                val (c, page) = get(u, mapOf("Referer" to "https://fbphdplay.top/"))
                if (c >= 400) return@runCatching "$c ${Regex("<[^>]+>").replace(page, " ").replace(Regex("\\s+"), " ").trim().take(80)}"
                val (m, h) = CineCalidad.captureVideo(a, u, "https://fbphdplay.top/", { !seen(a) }) { x -> ".m3u8" in x || ".mpd" in x } ?: return@runCatching "$c sin video"
                val (c2, l) = get(m, h)
                "$c video $c2 ${LatinMix.sizes(l).map { "${it.first}p ${it.second / 1000}k" }} ${Regex("CODECS=\"([^\"]+)").findAll(l).map { it.groupValues[1] }.distinct().take(3).toList()} ${URL(m).host}"
            }.getOrElse { "${it.javaClass.simpleName} ${it.message?.take(60)}" } + " (${(System.currentTimeMillis() - t) / 1000} s)"
        }
        dev.tvchile.app.tv.LiveSearch.diagPublic(a, "fuentes4k", out.joinToString(" | ").take(1400))
    }
}
