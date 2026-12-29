package dev.tvchile.app

import android.app.Activity
import org.json.JSONObject

/** VidNest (29-12): películas en inglés hasta 4K. Solo para LatinMix (su video con el sonido latino de otra copia), nunca como
 *  fuente propia. Su página se abre en la ventana escondida de CineCalidad y se atrapa la lista del video, que después se lee
 *  sin permisos ni cabeceras. No agrega títulos ni pasa por la API. */
object VidNest {
    class Video(val url: String, val headers: Map<String, String>, val master: String)

    // La imagen mejorada y la pista en inglés la buscan a la vez: una sola ventana por película (el enlace sirve un buen rato)
    private var memo: Triple<String, Long, Video?>? = null
    @Synchronized fun video(a: Activity, tmdb: String, stop: () -> Boolean = { false }): Video? {
        memo?.takeIf { it.first == tmdb && android.os.SystemClock.elapsedRealtime() - it.second < 30 * 60_000L }?.let { return it.third }
        return open(a, tmdb, stop).also { if (it != null || !stop()) memo = Triple(tmdb, android.os.SystemClock.elapsedRealtime(), it) }
    }
    private fun open(a: Activity, tmdb: String, stop: () -> Boolean): Video? {
        val (u, h) = CineCalidad.captureVideo(a, "$BASE/movie/$tmdb", "$BASE/", stop) { isMaster(it) } ?: return null
        val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000; c.setRequestProperty("User-Agent", CineCalidad.UA); h.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val t = try { if (c.responseCode != 200) return null; c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
        return if (LatinMix.sizes(t).isEmpty()) null else Video(u, h, t)
    }
    internal fun isMaster(u: String) = u.substringBefore('?').endsWith("/master.m3u8")
    fun id(entries: List<JSONObject>): String? = entries.firstNotNullOfOrNull { it.optJSONObject("vidrift")?.optString("tmdb")?.takeIf { t -> t.isNotEmpty() } }
    private const val BASE = "https://vidnest.fun"
}
