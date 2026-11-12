package dev.tvchile.app

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// GnulaHD (12-11, pedido del usuario): latino hasta 1080p. La API ya ubicó el título y manda en el play
// `gnula` = { servers: [{ host: "vidara"|"savefiles", code }], ua } (solo servidores latinos, Vidara primero).
// Aquí, al tocar Reproducir, se saca el enlace desde el teléfono:
//   - Vidara (1080p): POST /api/stream → streaming_url. El enlace lleva la IP de quien lo pide: por eso se pide
//     desde aquí y no desde la API.
//   - Savefiles (720p, respaldo): POST /dl → el m3u8 sale en la página.
// 1 petición por servidor (2 a lo más). Sin cuenta. Si ninguno da el enlace: NotFound (la siguiente fuente).
object Gnula {
    // Se cambian solo en las pruebas (servidor local)
    internal var vidaraBase = "https://vidara.to"
    internal var savefilesBase = "https://savefiles.com"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private val M3U8 = Regex("""https?://[^\s"'<>]+\.m3u8[^\s"'<>]*""")

    class NotFound(message: String) : Exception(message)
    class Video(val url: String, val headers: Map<String, String>, val ua: String)

    fun resolve(info: JSONObject): Video {
        val ua = info.optString("ua").ifEmpty { UA }
        val servers = info.optJSONArray("servers") ?: throw NotFound("sin servidores")
        var lastError: Exception? = null
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            val code = s.optString("code").takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) } ?: continue
            try {
                val v = when (s.optString("host")) {
                    "vidara" -> vidara(code, ua)
                    "savefiles" -> savefiles(code, ua)
                    else -> null
                }
                if (v != null) return v
            } catch (e: IOException) {
                lastError = e
            }
        }
        lastError?.let { throw it }
        throw NotFound("GnulaHD no dio el video")
    }

    private fun vidara(code: String, ua: String): Video? {
        val page = "$vidaraBase/e/$code"
        val body = JSONObject().put("filecode", code).put("device", "desktop")
            .put("codecs", org.json.JSONArray().put("h264").put("aac")).toString()
        val (status, text) = post("$vidaraBase/api/stream", body, "application/json",
            mapOf("User-Agent" to ua, "Referer" to page, "Origin" to vidaraBase, "Accept" to "application/json"))
        if (status != 200) throw IOException("Vidara HTTP $status")
        val url = runCatching { JSONObject(text).optString("streaming_url") }.getOrDefault("")
        return if (url.startsWith("http")) Video(url, mapOf("Referer" to page), ua) else null
    }

    private fun savefiles(code: String, ua: String): Video? {
        val page = "$savefilesBase/e/$code"
        val form = "op=embed&file_code=" + URLEncoder.encode(code, "UTF-8") + "&auto=1&referer=" +
            URLEncoder.encode("https://ww3.gnulahd.nu/", "UTF-8")
        val (status, text) = post("$savefilesBase/dl", form, "application/x-www-form-urlencoded",
            mapOf("User-Agent" to ua, "Referer" to page, "Origin" to savefilesBase))
        if (status != 200) throw IOException("Savefiles HTTP $status")
        val url = M3U8.find(text)?.value ?: return null
        return Video(url, mapOf("Referer" to page), ua)
    }

    private fun post(url: String, body: String, type: String, headers: Map<String, String>): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", type)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return try {
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            Pair(code, text)
        } finally {
            c.disconnect()
        }
    }
}
