package dev.tvchile.app

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Nuve+ desde la casa (pedido del usuario, 02-11): a Nuve+ solo se le pide algo al tocar Reproducir, y desde este
// equipo (la IP de la casa), nunca desde los servidores de la API. Una petición por play, una sola cuenta.
// 1. La lista de enlaces del título: {base}/stream/{type}/{id}.json (como Stremio).
// 2. Se elige el mejor que el equipo pueda reproducir (calidad, códec), como hacía la API (streams.js: describe/rank).
// 3. Se sigue la redirección de Nuve+ UNA vez (eso cuenta como la reproducción; si avisa límite, se nota aquí) y a
//    ExoPlayer se le pasa la dirección final del video: adelantar o retroceder no vuelve a pasar por Nuve+.
object Nuve {
    class NotFound(message: String) : Exception(message)
    class Limited(message: String) : Exception(message)

    data class Device(val maxq: Int, val hevc: Boolean, val av1: Boolean, val dv: Boolean, val uhdHevc: Boolean)
    data class Video(val url: String, val headers: Map<String, String>, val hls: Boolean)

    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val LIMIT_HEADER = Regex("^x-(?!ratelimit)[\\w-]*(limit|quota|blocked)", RegexOption.IGNORE_CASE)
    private val DECOY_PATH = Regex("/(notice|notices|limit|limited|quota|blocked|banned|denied|error|errors|captcha|warning|aviso)(/|\\.|$)", RegexOption.IGNORE_CASE)

    private fun quality(t: String) = when {
        Regex("2160p|\\b4k\\b|uhd", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 2160
        Regex("1440p|\\b2k\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 1440
        Regex("1080p|full ?hd|fhd", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 1080
        Regex("720p|\\bhd\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 720
        Regex("480p|\\bsd\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 480
        else -> 0
    }

    private class Cand(val url: String, val headers: Map<String, String>, val q: Int, val score: Int)

    // info = el `nuve` del play: { base, type, id }
    fun video(info: JSONObject, d: Device): Video {
        val base = info.getString("base").trimEnd('/')
        val type = info.getString("type")
        val id = URLEncoder.encode(info.getString("id"), "UTF-8").replace("%3A", ":")
        val (code, body) = get("$base/stream/$type/$id.json")
        if (code == 401 || code == 403) throw Limited("Nuve+ rechazó la cuenta (HTTP $code)")
        if (code == 429) throw Limited("Nuve+: demasiadas peticiones")
        if (code != 200) throw IOException("Nuve+ HTTP $code")
        val streams = JSONObject(body).optJSONArray("streams") ?: throw NotFound("Nuve+ no lo tiene")
        val cands = mutableListOf<Cand>()
        for (i in 0 until streams.length()) {
            val s = streams.optJSONObject(i) ?: continue
            val url = s.optString("url")
            if (!url.startsWith("http")) continue
            val t = "${s.optString("name")} ${s.optString("title")} ${s.optString("description")}"
            val q = quality(t)
            val hevc = Regex("\\b(h\\.?265|hevc|x265)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)
            val av1 = Regex("\\bav1\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)
            val dv = Regex("dolby ?vision|\\bdv\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)
            // Lo que el equipo no decodifica, al final (no se descarta: mejor algo que nada)
            val plays = !(hevc && !d.hevc) && !(av1 && !d.av1) && !(dv && !d.dv)
            val limit = if (q > 1080 && (!hevc || d.uhdHevc)) d.maxq.coerceAtLeast(1080) else 1080
            val fits = q <= limit
            val score = (if (plays) 100_000 else 0) + (if (fits) 10_000 else 0) + q
            val headers = mutableMapOf<String, String>()
            s.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders")?.optJSONObject("request")?.let { h ->
                h.keys().forEach { k -> headers[k] = h.getString(k) }
            }
            cands += Cand(url, headers, q, score)
        }
        if (cands.isEmpty()) throw NotFound("Nuve+ no lo tiene")
        val best = cands.maxByOrNull { it.score }!!
        return Video(resolve(best.url, best.headers), best.headers, best.url.contains(".m3u8"))
    }

    // Sigue las redirecciones a mano hasta salir del servidor de Nuve+ (como la API: health.js, modo "quick"). Pide 1
    // byte: no baja video. Si Nuve+ avisa límite (cabecera x-…-limit o página de aviso), Limited.
    private fun resolve(start: String, headers: Map<String, String>): String {
        val host = URL(start).host
        var url = start
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Range", "bytes=0-0")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            try {
                val code = c.responseCode
                if (c.headerFields.keys.any { it != null && LIMIT_HEADER.containsMatchIn(it) }) throw Limited("Nuve+ avisa límite de reproducciones")
                if (code == 429) throw Limited("Nuve+: demasiadas peticiones")
                val loc = c.getHeaderField("Location")
                if (code in 300..399 && loc != null) {
                    val next = URL(URL(url), loc)
                    if (DECOY_PATH.containsMatchIn(next.path)) throw Limited("Nuve+ redirige a un aviso")
                    if (!next.host.equals(host, true)) return next.toString() // salió de Nuve+: ese es el video
                    url = next.toString()
                    return@repeat
                }
                if (code == 401 || code == 403) throw Limited("Nuve+ rechazó la cuenta (HTTP $code)")
                if (code != 200 && code != 206) throw NotFound("Nuve+: el enlace no responde (HTTP $code)")
                return url // sin redirección: el video está ahí mismo
            } finally {
                c.disconnect()
            }
        }
        return url
    }

    private fun get(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "application/json")
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            code to body
        } finally {
            c.disconnect()
        }
    }
}
