package dev.tvchile.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

// LaMovie (lamovie.org, 15-11, pedido del usuario): trae torrents «Latino/Inglés Dual 1080p» por título.
// La API es pública y JSON (no hace falta login ni token). El Worker no le pide nada; se busca desde la casa al
// tocar Reproducir, como una persona que entra al sitio. Flujo:
//   1. /wp-api/v1/single/<movies|series>?slug=<slug>&postType=... → _id del post
//      Si falla, probar el slug con el nombre original, luego con la ruta /peliculas/... o /series/... (compatibilidad)
//   2. En series: /wp-api/v1/single/episodes/list?_id=<seriesId>&season=<n>&page=1&postsPerPage=50 → _id del episodio
//   3. /wp-api/v1/player?postId=<id>&demo=0 → "downloads" con `language` «Latino/Inglés Dual 1080p» y
//      `provider: "utorrent"` → magnet con el torrent
//   4. La app pasa el magnet a Torrent (Peerflix) para reproducirlo con audio latino y bajada en paralelo
// Sin dual: NotFound (la app pasa a la siguiente fuente). 2-4 peticiones por play (0 al Worker).
object LaMovie {
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val DUAL = Regex("""dual|latino\s*/\s*ingl[eé]s""", RegexOption.IGNORE_CASE)
    private val MAGNET = Regex("""^magnet:\?xt=urn:btih:[0-9a-fA-F]{40}""")

    class NotFound(message: String) : Exception(message)
    data class Magnet(val uri: String, val title: String)

    fun resolve(info: JSONObject): Magnet {
        // 1.9.267: la API ya lo buscó (LaMovie le responde a Cloudflare) y lo manda listo: 0 pedidos desde la casa
        info.optString("magnet").takeIf { MAGNET.containsMatchIn(it) }?.let { return Magnet(it, info.optString("title").ifEmpty { "Dual 1080p" }) }
        val base = info.optString("base").trimEnd('/').ifEmpty { throw NotFound("sin datos") }
        val type = info.optString("type")
        val name = info.optString("name")
        val original = info.optString("original")
        val year = info.optInt("year", 0).takeIf { it > 0 }
        val postId = findPostId(base, type, name, original, year) ?: throw NotFound("no lo tiene")
        val playerPostId = if (type == "series") episodeId(base, postId, info.optInt("season"), info.optInt("episode")) ?: throw NotFound("no tiene ese episodio") else postId
        val player = apiGet("$base/wp-api/v1/player?postId=$playerPostId&demo=0", base)
        val data = JSONObject(player).optJSONObject("data") ?: throw NotFound("player sin datos")
        val downloads = data.optJSONArray("downloads") ?: throw NotFound("sin descargas")
        for (i in 0 until downloads.length()) {
            val d = downloads.optJSONObject(i) ?: continue
            val lang = d.optString("language") + " " + d.optString("legacyLanguageLabel")
            if (!DUAL.containsMatchIn(lang)) continue
            val provider = d.optString("provider")
            val url = d.optString("url").trim()
            if (provider.equals("utorrent", true) && MAGNET.containsMatchIn(url)) {
                return Magnet(url, d.optString("quality").ifEmpty { "1080p" } + " · " + lang.trim())
            }
        }
        throw NotFound("sin torrent dual latino")
    }

    // 06-12 (el usuario: «no me aparece LaMovie… incluido One Piece»): antes se adivinaba la dirección (slug) y se pedía
    // /single/series, que NO existe (LaMovie usa «tvshows» y «animes»): ninguna serie funcionó nunca. Ahora su buscador
    // (1 pedido: trae tipo, nombre latino, original y año) y se elige el que calza por nombre y año ±1 (igual que la API)
    private val RX_YEAR_END = Regex("""\(\s*(?:19|20)\d\d\s*\)\s*$""")
    private val RX_YEAR_IN = Regex("""\((\d{4})\)\s*$""")
    private val RX_NON_ALNUM = Regex("[^a-z0-9]+")
    internal fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(RX_ACC, "")
        .replace(RX_YEAR_END, "").replace(RX_NON_ALNUM, " ").trim()

    internal fun pickPost(posts: JSONArray, type: String, name: String, original: String, year: Int?): String? {
        val types = if (type == "series") setOf("tvshows", "animes") else setOf("movies")
        val names = listOf(name, original).map(::norm).filter { it.isNotEmpty() }.toSet()
        for (i in 0 until posts.length()) {
            val p = posts.optJSONObject(i) ?: continue
            if (p.optString("type") !in types) continue
            val id = p.optInt("_id", 0).takeIf { it > 0 } ?: continue
            val py = p.optString("release_date").take(4).toIntOrNull() ?: RX_YEAR_IN.find(p.optString("title"))?.groupValues?.get(1)?.toIntOrNull()
            if (year != null && py != null && Math.abs(py - year) > 1) continue
            if (norm(p.optString("title")) in names || norm(p.optString("original_title")) in names) return id.toString()
        }
        return null
    }

    private fun findPostId(base: String, type: String, name: String, original: String, year: Int?): String? {
        for (q in listOf(name, original).filter { it.isNotEmpty() }.distinct().take(2)) {
            val body = runCatching { apiGet("$base/wp-api/v1/search?postType=any&q=" + URLEncoder.encode(q, "UTF-8") + "&postsPerPage=12", base) }.getOrNull() ?: continue
            val posts = runCatching { JSONObject(body).optJSONObject("data")?.optJSONArray("posts") }.getOrNull() ?: continue
            pickPost(posts, type, name, original, year)?.let { return it }
        }
        return null
    }

    private fun episodeId(base: String, seriesId: String, season: Int, episode: Int): String? {
        val url = "$base/wp-api/v1/single/episodes/list?_id=$seriesId&season=$season&page=1&postsPerPage=200"
        val body = runCatching { apiGet(url, base) }.getOrNull() ?: return null
        val data = runCatching { JSONObject(body).optJSONObject("data") }.getOrNull() ?: return null
        val list = data.optJSONArray("posts") ?: data.optJSONArray("episodes") ?: return null
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            if (e.optInt("season_number", season) != season) continue
            if (e.optInt("episodeNumber", -1) == episode || e.optInt("episode_number", -1) == episode) {
                return e.optInt("_id", 0).takeIf { it > 0 }?.toString()
            }
        }
        return null
    }

    private fun apiGet(url: String, base: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Referer", "$base/")
        c.setRequestProperty("Accept", "application/json")
        return try {
            val code = c.responseCode
            if (code != 200) throw IOException("LaMovie HTTP $code")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    // 1.9.287 (optimización extrema): expresiones armadas UNA vez (antes se armaban de nuevo en cada llamada)
    private val RX_ACC = Regex("[\\u0300-\\u036f]")
    private val RX_BAD = Regex("[^a-z0-9\\s-]")
    private val RX_SPACES = Regex("\\s+")
    private val RX_DASHES = Regex("-+")
    internal fun slugify(s: String): String {
        val norm = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(RX_ACC, "")
        return norm.replace(RX_BAD, " ").replace(RX_SPACES, "-").replace(RX_DASHES, "-").trim('-')
    }
}
