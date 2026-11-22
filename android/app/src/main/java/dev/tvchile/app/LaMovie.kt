package dev.tvchile.app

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
        val postType = if (type == "series") "series" else "movies"
        val postId = findPostId(base, postType, name, original, year) ?: throw NotFound("no lo tiene")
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

    // Busca el _id del post probando slugs derivados del nombre latino, luego del original (+/- año).
    // 2-3 peticiones máximo: en el caso típico (nombre latino + año) la 1.ª ya acierta.
    private fun findPostId(base: String, postType: String, name: String, original: String, year: Int?): String? {
        val candidates = linkedSetOf<String>()
        for (q in listOf(name, original).filter { it.isNotEmpty() }) {
            val s = slugify(q)
            if (year != null) candidates.add("$s-$year")
            candidates.add(s)
        }
        for (slug in candidates.take(3)) {
            val url = "$base/wp-api/v1/single/$postType?slug=" + URLEncoder.encode(slug, "UTF-8") + "&postType=$postType"
            val body = runCatching { apiGet(url, base) }.getOrNull() ?: continue
            val d = runCatching { JSONObject(body).optJSONObject("data") }.getOrNull() ?: continue
            val id = d.optInt("_id", 0).takeIf { it > 0 } ?: continue
            return id.toString()
        }
        return null
    }

    private fun episodeId(base: String, seriesId: String, season: Int, episode: Int): String? {
        val url = "$base/wp-api/v1/single/episodes/list?_id=$seriesId&season=$season&page=1&postsPerPage=50"
        val body = runCatching { apiGet(url, base) }.getOrNull() ?: return null
        val data = runCatching { JSONObject(body).optJSONObject("data") }.getOrNull() ?: return null
        val list = data.optJSONArray("episodes") ?: return null
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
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
