package dev.tvchile.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Subtítulos en español e inglés para los videos que no los traen (28-12, pedido del usuario). Los da el servicio público de
 * OpenSubtitles para Stremio (sin cuenta ni clave), por IMDb y capítulo; van directo del equipo (0 a la API). Una consulta por
 * título al abrir el panel; los textos, solo al elegir un idioma, y se calzan solos (SubSync). Trae varias copias por idioma:
 * se bajan hasta [MAX] y se usa la que calce.
 */
object NetSubs {
    const val MAX = 10
    private const val BASE = "https://opensubtitles-v3.strem.io/subtitles"
    internal var baseForTests: String? = null
    class Cand(val url: String, val name: String)
    private val lists = ConcurrentHashMap<String, Map<String, List<Cand>>>()
    private val texts = ConcurrentHashMap<String, List<SubSync.Cue>>()

    fun key(path: String, season: Int, episode: Int): String? {
        val id = Regex("tt\\d+").find(path)?.value ?: return null
        return if (path.contains("/series/")) (if (season >= 0 && episode > 0) "series/$id:$season:$episode" else null) else "movie/$id"
    }

    /** Idioma («es», «en») → copias. Bloquea. Null = no respondió (se puede volver a preguntar). */
    fun list(key: String): Map<String, List<Cand>>? {
        lists[key]?.let { return it }
        val t = get("${baseForTests ?: BASE}/$key.json")?.toString(Charsets.UTF_8) ?: return null
        val a = runCatching { JSONObject(t).optJSONArray("subtitles") }.getOrNull() ?: return null
        val out = HashMap<String, ArrayList<Cand>>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val l = when (o.optString("lang")) { "spa", "spl", "ea", "es" -> "es"; "eng", "en" -> "en"; else -> continue }
            val u = o.optString("url"); if (!u.startsWith("http")) continue
            val name = o.optString("subtitleFileName") + " " + o.optString("movieReleaseName")
            if (PART.containsMatchIn(name)) continue // una mitad de la película no sirve
            out.getOrPut(l) { ArrayList() }.let { if (it.size < MAX && it.none { c -> c.url == u }) it += Cand(u, name) }
        }
        if (lists.size > 60) lists.clear()
        lists[key] = out
        return out
    }
    fun known(key: String) = lists[key]
    private val PART = Regex("""\b(cd|part|parte|disc)[ ._-]?[1-4]\b""", RegexOption.IGNORE_CASE)

    fun cues(url: String): List<SubSync.Cue>? {
        texts[url]?.let { return it }
        val b = get(url) ?: return null
        if (texts.size > 40) texts.clear()
        return SubSync.parse(String(SideSubs.toVtt(b), Charsets.UTF_8)).also { texts[url] = it }
    }

    private fun get(u: String): ByteArray? = runCatching {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 12000
        try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() }.takeIf { it.size < 4_000_000 } else null } finally { c.disconnect() }
    }.getOrNull()
}
