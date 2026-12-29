package dev.tvchile.app

import android.app.Activity
import org.json.JSONObject

/** VidNest (29-12): películas y series en inglés hasta 4K. Solo para LatinMix (su video con el sonido latino de otra copia), nunca como
 *  fuente propia. Su página se abre en la ventana escondida de CineCalidad y se atrapa la lista del video, que después se lee
 *  sin permisos ni cabeceras. No agrega títulos ni pasa por la API. */
object VidNest {
    class Video(val url: String, val headers: Map<String, String>, val master: String)

    // La imagen mejorada y la pista en inglés la buscan a la vez: una sola ventana por película (el enlace sirve un buen rato)
    private var memo: Triple<String, Long, Video?>? = null
    @Synchronized fun video(a: Activity, what: String, stop: () -> Boolean = { false }): Video? {
        memo?.takeIf { it.first == what && android.os.SystemClock.elapsedRealtime() - it.second < (if (it.third == null) 60_000L else 30 * 60_000L) }?.let { return it.third } // un «sin video» puede ser pasajero
        return open(a, what, stop).also { if (it != null || !stop()) memo = Triple(what, android.os.SystemClock.elapsedRealtime(), it) }
    }
    private fun open(a: Activity, what: String, stop: () -> Boolean): Video? {
        val (u, h) = CineCalidad.captureVideo(a, "$BASE/$what", "$BASE/", stop) { isMaster(it) } ?: return null
        val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000; c.setRequestProperty("User-Agent", CineCalidad.UA); h.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val t = try { if (c.responseCode != 200) return null; c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
        return if (LatinMix.sizes(t).isEmpty()) null else Video(u, h, t)
    }
    internal fun isMaster(u: String) = u.substringBefore('?').endsWith("/master.m3u8")
    /** «movie/603» o «tv/1396/5/14» (numeración de TMDB, la que ya traduce la API para VidRift), o null. */
    fun id(entries: List<JSONObject>): String? = entries.firstNotNullOfOrNull { it.optJSONObject("vidrift") }?.let { v -> v.optString("tmdb").takeIf { it.isNotEmpty() }?.let { t -> episode(entries)?.let { (s, e) -> "tv/$t/$s/$e" } ?: "movie/$t" } }
    /** El capítulo con la numeración de TMDB; null en una película. */
    fun episode(entries: List<JSONObject>): Pair<Int, Int>? = entries.firstNotNullOfOrNull { it.optJSONObject("vidrift") }?.takeIf { it.optInt("season", -1) >= 0 && it.has("episode") }?.let { it.optInt("season") to it.optInt("episode") }
    private const val BASE = "https://vidnest.fun"
}
