package dev.tvchile.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// MovieDays (1.9.272, 22-11): la API entrega solo los reproductores de CineLink (moviedays.top/<código>, guardados 12 h)
// y el MP4 se saca AQUÍ, en la carrera, a la vez que las demás fuentes (antes el play de la API esperaba hasta 1,5 s a
// que el Worker lo sacara). 2 pedidos chicos: la página (trae el configId) y su config (trae el MP4). Sin cuenta; el MP4
// no va atado a la IP (comprobado el 21-11) y es H.264: se ve en cualquier equipo
object MovieDays {
    class NotFound(msg: String) : Exception(msg)

    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    private val CONFIG = Regex("const configId = \"([0-9a-f]{16,64})\"")

    /** El MP4 del primer reproductor que responda (como mucho 2). */
    fun resolve(md: JSONObject): String {
        val list = md.optJSONArray("embeds")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            .filter { it.startsWith("https://") }
        if (list.isEmpty()) throw NotFound("sin reproductores")
        var last: Exception = NotFound("sin MP4")
        for (u in list.take(2)) {
            try { return mp4(u) } catch (e: Exception) { last = e }
        }
        throw last
    }

    private fun mp4(embed: String): String {
        val id = CONFIG.find(get(embed, null))?.groupValues?.get(1) ?: throw NotFound("la página no trae el video")
        val base = URL(embed).let { "${it.protocol}://${it.host}" }
        val cfg = JSONObject(get("$base/get_video_config.php?id=$id&r=${System.currentTimeMillis()}", embed))
        val src = cfg.optJSONArray("sources") ?: throw NotFound("sin fuentes")
        for (i in 0 until src.length()) src.optJSONObject(i)?.optString("file")?.takeIf { it.startsWith("https://") }?.let { SideSubs.put(it, SideSubs.fromJson(cfg, embed)); return it }
        throw NotFound("sin MP4")
    }

    private fun get(url: String, referer: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "*/*")
        referer?.let { c.setRequestProperty("Referer", it) }
        try {
            if (c.responseCode !in 200..299) throw NotFound("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
}
