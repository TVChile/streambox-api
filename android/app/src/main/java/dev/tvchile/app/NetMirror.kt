package dev.tvchile.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// NetMirror (espejo de Netflix) desde el teléfono. Desde el 24-10 NetMirror no da su pase (cookie t_hash_t) a IPs de
// servidores (403 desde Cloudflare y GitHub), pero sí a la conexión de la casa, como el plugin "CNC Verse Mobile" de
// CloudStream. La API dice qué título es (play: "netmirror": nombre en inglés, año, temporada y episodio, y el id de
// NetMirror si ya lo conoce); aquí se saca el pase (1 vez cada ~14 h, ~40 s; después, en segundo plano al abrir la app),
// se busca el título, se pide su m3u8 y se revisa que traiga audio latino ("spa"; "eu_spa" es el de España).
object NetMirror {
    const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 5 Build/TQ3A.230901.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/149.0.0.0 Mobile Safari/537.36 /OS.Gatu v3.0"
    private const val PASS_UA = "Mozilla/5.0 (Linux; Android 12; RMX2117 Build/SP1A.210812.016; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/147.0.7727.55 Mobile Safari/537.36 /OS.Gatu v3.0"
    // El paso del anuncio va con el agente por defecto del plugin (Windows Chrome) y siguiendo su redirección
    private const val AD_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36"
    private const val PASS_TTL = 14 * 3600_000L // la cookie dura ~15 h
    private const val PASS_POLLS = 7 // responde "Waiting for your ads click" unas 3-4 veces antes de "All Done"
    private const val ID_TTL = 7 * 24 * 3600_000L // id de un título en NetMirror (o que no lo tiene)
    private val ADDHASH = Regex("data-addhash=\"([^\"]+)\"")
    private val HASH = Regex("t_hash_t=([^;]+)")
    private val AUDIO = Regex("#EXT-X-MEDIA:[^\\n]*TYPE=AUDIO[^\\n]*")
    private val SPAIN = Regex("europe|spain|castil|españa", RegexOption.IGNORE_CASE)

    // No lo tiene o no trae latino: el título no se puede ver por aquí (no es un fallo de red)
    class NotFound(message: String) : Exception(message)

    data class Video(val url: String, val headers: Map<String, String>)

    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs == null) prefs = ctx.applicationContext.getSharedPreferences("netmirror", Context.MODE_PRIVATE)
    }

    // Al abrir la app: si ya se usó NetMirror y el pase venció, se saca uno nuevo en segundo plano (así el play no
    // espera los ~40 s). Si nunca se usó, nada: no se le pide nada a NetMirror sin necesidad
    fun warmUp() {
        val p = prefs ?: return
        val base = p.getString("base", null) ?: return
        if (validPass(base) != null) return
        Thread { runCatching { pass(base) } }.start()
    }

    fun needsPass(base: String) = validPass(base) == null

    private fun validPass(base: String): String? {
        val p = prefs ?: return null
        if (p.getString("base", null) != base) return null
        val hash = p.getString("hash", null) ?: return null
        return if (System.currentTimeMillis() - p.getLong("at", 0) < PASS_TTL) hash else null
    }

    @Synchronized
    private fun pass(base: String, force: Boolean = false): String {
        if (!force) validPass(base)?.let { return it }
        // Igual que el plugin "CNC Verse Mobile" (que funciona en el teléfono): cada cabecera cuenta
        val (homeCode, home) = http("$base/mobile/home?app=1", mapOf("User-Agent" to PASS_UA, "X-Requested-With" to "app.netmirror.netmirrornew"))
        val addhash = ADDHASH.find(home)?.groupValues?.get(1) ?: throw IOException("NetMirror pase: portada HTTP $homeCode sin addhash")
        val host = URL(base).host
        // Lo que respondió cada paso: si el pase no sale, va en el error (la app lo muestra y se lo pasa a la API)
        val ad = runCatching { http("https://userver.$host/?hee5=$addhash&a=y&t=${Math.random()}", mapOf("User-Agent" to AD_UA)).first.toString() }.getOrElse { it.javaClass.simpleName }
        var last = ""
        var sawCookie = false
        repeat(PASS_POLLS) {
            Thread.sleep(10_000)
            val (_, body, cookies) = http(
                "$base/mobile/verify2.php",
                mapOf("User-Agent" to PASS_UA, "X-Requested-With" to "XMLHttpRequest", "Content-Type" to "application/x-www-form-urlencoded"),
                post = "verify=" + URLEncoder.encode(addhash, "UTF-8"),
            )
            last = body.take(60)
            if (body.contains("\"statusup\":\"All Done\"")) {
                val hash = cookies.firstNotNullOfOrNull { HASH.find(it)?.groupValues?.get(1) }
                sawCookie = cookies.isNotEmpty()
                if (hash != null) {
                    prefs?.edit()?.putString("base", base)?.putString("hash", hash)?.putLong("at", System.currentTimeMillis())?.apply()
                    return hash
                }
            }
        }
        throw IOException("NetMirror pase: anuncio $ad, verify2 $last${if (sawCookie) " (cookies sin t_hash_t)" else ""}")
    }

    // El video con audio latino del título que dice la API. NotFound si no lo tiene; IOException si no se pudo saber
    fun video(info: JSONObject): Video {
        val base = info.getString("base").trimEnd('/')
        return try {
            find(info, base, pass(base))
        } catch (e: PassExpired) {
            find(info, base, pass(base, force = true)) // un solo reintento con un pase nuevo
        }
    }

    private class PassExpired : IOException("NetMirror: pase vencido")

    private fun find(info: JSONObject, base: String, hash: String): Video {
        val type = info.getString("type")
        val imdb = info.getString("imdb")
        val show = if (info.has("id")) JSONObject().put("id", info.getString("id")).put("title", info.optString("name")).put("seasons", info.optJSONArray("seasons") ?: JSONArray())
            else lookup(base, hash, type, imdb, info.getString("name"), info.optInt("year", 0)) ?: throw NotFound("NetMirror no lo tiene")
        val title = show.optString("title")
        val nmId: String
        val playTitle: String
        if (type == "series") {
            val season = info.getInt("season")
            val episode = info.getInt("episode")
            nmId = info.optString("episodeId").ifEmpty { null } ?: episodeId(base, hash, show, season, episode) ?: throw NotFound("NetMirror no tiene el episodio")
            playTitle = "$title S${season}E$episode"
        } else {
            nmId = show.getString("id")
            playTitle = title
        }
        val list = JSONArray(api(base, hash, "/mobile/playlist.php?id=$nmId&t=${enc(playTitle)}&tm=${now()}"))
        val sources = list.optJSONObject(0)?.optJSONArray("sources") ?: throw NotFound("NetMirror: playlist sin video")
        var file: String? = null
        for (i in 0 until sources.length()) {
            val s = sources.getJSONObject(i)
            if (file == null || s.optString("label").contains("auto", true)) file = s.optString("file").ifEmpty { file }
        }
        val url = URL(URL(base), file ?: throw NotFound("NetMirror: playlist sin video")).toString()
        if (url.contains("in=unknown")) throw PassExpired()
        val headers = mapOf("Referer" to "$base/", "Cookie" to "hd=on")
        val (code, m3u8) = http(url, headers + ("User-Agent" to UA))
        if (code != 200 || !m3u8.startsWith("#EXTM3U")) throw IOException("NetMirror: m3u8 HTTP $code")
        val latino = AUDIO.findAll(m3u8).any { line ->
            val lang = Regex("LANGUAGE=\"([^\"]*)\"").find(line.value)?.groupValues?.get(1).orEmpty()
            val name = Regex("NAME=\"([^\"]*)\"").find(line.value)?.groupValues?.get(1).orEmpty()
            lang.matches(Regex("spa|es-419|es-mx|es-la", RegexOption.IGNORE_CASE)) && !SPAIN.containsMatchIn(name)
        }
        if (!latino) throw NotFound("NetMirror: sin audio latino")
        return Video(url, headers)
    }

    // IMDb → { id, title, seasons } en NetMirror (búsqueda por nombre + año de su ficha). Guardado ID_TTL
    private fun lookup(base: String, hash: String, type: String, imdb: String, name: String, year: Int): JSONObject? {
        val key = "id:$type:$imdb"
        prefs?.getString(key, null)?.let { saved ->
            val o = JSONObject(saved)
            if (System.currentTimeMillis() - o.optLong("at") < ID_TTL) return o.optJSONObject("show")
        }
        val found = JSONObject(api(base, hash, "/mobile/search.php?s=${enc(name)}&t=${now()}")).optJSONArray("searchResult") ?: JSONArray()
        var show: JSONObject? = null
        var checked = 0
        for (i in 0 until found.length()) {
            val r = found.getJSONObject(i)
            if (norm(r.optString("t")) != norm(name) || checked++ >= 3) continue
            val post = JSONObject(api(base, hash, "/mobile/post.php?id=${r.getString("id")}&t=${now()}"))
            val eps = post.optJSONArray("episodes")
            val series = eps != null && (0 until eps.length()).any { !eps.isNull(it) }
            if (series != (type == "series")) continue
            if (year > 0 && kotlin.math.abs((post.optString("year").toIntOrNull() ?: 0) - year) > 1) continue
            val seasons = JSONArray()
            post.optJSONArray("season")?.let { s -> for (j in 0 until s.length()) s.getJSONObject(j).let { seasons.put(JSONObject().put("n", it.optString("s").toIntOrNull() ?: 0).put("id", it.optString("id"))) } }
            show = JSONObject().put("id", r.getString("id")).put("title", post.optString("title", name)).put("seasons", seasons)
            break
        }
        prefs?.edit()?.putString(key, JSONObject().put("at", System.currentTimeMillis()).put("show", show ?: JSONObject.NULL).toString())?.apply()
        return show
    }

    private fun episodeId(base: String, hash: String, show: JSONObject, season: Int, episode: Int): String? {
        val seasons = show.optJSONArray("seasons") ?: return null
        val sid = (0 until seasons.length()).map { seasons.getJSONObject(it) }.firstOrNull { it.optInt("n") == season }?.optString("id") ?: return null
        for (page in 1..5) {
            val d = JSONObject(api(base, hash, "/mobile/episodes.php?s=$sid&series=${show.getString("id")}&t=${now()}&page=$page"))
            val eps = d.optJSONArray("episodes") ?: break
            for (i in 0 until eps.length()) {
                val e = eps.optJSONObject(i) ?: continue
                if (e.optString("ep").filter { it.isDigit() }.toIntOrNull() == episode) return e.optString("id")
            }
            if (d.optInt("nextPageShow", 0) == 0) break
        }
        return null
    }

    private fun api(base: String, hash: String, path: String): String {
        val (code, body) = http(
            base + path,
            mapOf("User-Agent" to UA, "Cookie" to "t_hash_t=$hash; ott=nf; hd=on", "Referer" to "$base/home", "X-Requested-With" to "app.netmirror.netmirrornew"),
        )
        if (code != 200) throw IOException("NetMirror HTTP $code")
        if (body.contains("\"Invalid User\"")) throw PassExpired()
        return body
    }

    private fun http(url: String, headers: Map<String, String>, post: String? = null, follow: Boolean = true): Triple<Int, String, List<String>> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.instanceFollowRedirects = follow
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (post != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(post.toByteArray()) }
        }
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            val cookies = c.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }
            Triple(code, body, cookies)
        } finally {
            c.disconnect()
        }
    }

    private fun now() = System.currentTimeMillis() / 1000
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("[\\u0300-\\u036f'’`´]"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
}
