package dev.tvchile.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// NasriPlay (nsrplay.space): el servidor (Cloudflare) no alcanza su API, así que el enlace se saca aquí, desde el
// teléfono. El Worker manda en el play `nasriplay` = { api, key, type, tmdb, season?, episode? }. Se piden las
// fuentes, se elige el servidor latino con enlace directo (vimeos, libre i=0.0) y se reproduce tal cual (sin
// cabeceras: el enlace libre funciona desde cualquier red).
object NasriPlay {
    private val LATINO = Regex("latino", RegexOption.IGNORE_CASE)
    private val FREE = Regex("[?&]i=0\\.0(?:&|$)")

    class NotFound(message: String) : Exception(message)

    // El enlace m3u8 latino directo, o lanza NotFound si no lo tiene (IOException si falla la red)
    fun resolve(info: JSONObject): String {
        val api = info.getString("api").trimEnd('/')
        val key = info.getString("key")
        val type = info.getString("type")
        val tmdb = info.getString("tmdb")
        val path = if (type == "series")
            "/api/v1/embed/sources/tv/$tmdb/${info.getInt("season")}/${info.getInt("episode")}"
        else
            "/api/v1/embed/sources/movie/$tmdb"
        val (code, body) = http(api + path, mapOf("X-API-Key" to key, "Accept" to "application/json"))
        if (code != 200) throw IOException("NasriPlay HTTP $code")
        val servers = JSONObject(body).optJSONArray("servers") ?: JSONArray()
        var fallback: String? = null
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            val url = s.optString("directUrl")
            if (url.isEmpty() || !LATINO.containsMatchIn(s.optString("language"))) continue
            if (FREE.containsMatchIn(url)) return url // libre (i=0.0): el mejor
            if (fallback == null) fallback = url
        }
        return fallback ?: throw NotFound("NasriPlay no lo tiene")
    }

    private fun http(url: String, headers: Map<String, String>): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.instanceFollowRedirects = true
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            Pair(code, body)
        } finally {
            c.disconnect()
        }
    }
}
