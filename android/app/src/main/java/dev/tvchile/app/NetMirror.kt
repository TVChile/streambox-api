package dev.tvchile.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// NetMirror (espejos de Netflix y de Prime Video) usando la API /newtv/ que no necesita pase (cookie t_hash_t).
// El catálogo se elige con la cabecera Ott: "nf" (Netflix) o "pv" (Prime, 1.9.165, pedido del usuario 15-11: trae
// latino + inglés en 1080p en muchos títulos que el de Netflix no tiene). Primero Netflix; si no lo tiene en latino,
// Prime.
// La URL de la API se resuelve desde dominios de descubrimiento (/checknewtv.php → token_hash en base64).
// Solo español latino: un título cuenta solo si su m3u8 trae una pista de audio "spa".
object NetMirror {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) Gecko/20100101 Firefox/136.0 /OS.GatuNewTV v1.0"
    private const val NEWTV_UA = UA
    private const val ID_TTL = 365L * 24 * 3600_000L // 1.9.271: el id de NetMirror de un título no cambia (antes 7 días)
    private const val API_URL_TTL = 6 * 3600_000L
    private const val BLOCK_PAUSE_MS = 10 * 60_000L // tras un bloqueo, no se le pide nada por 10 min (se levanta solo)
    private val AUDIO = Regex("#EXT-X-MEDIA:[^\\n]*TYPE=AUDIO[^\\n]*")
    // Castellano: el idioma `eu_spa`/`es-ES` ya queda fuera por el filtro de lang; además, por si vinieran como `spa`,
    // se descarta el nombre que lo diga ("European Spanish", "Castilian", "Castellano", "España"). Antes el regex
    // incluía "spain", que es subcadena de "Spanish" y rechazaba la pista latina ("5. Spanish").
    private val SPAIN = Regex("european|castil|españa", RegexOption.IGNORE_CASE)
    // NetMirror bloquea por un rato ante muchas peticiones seguidas y devuelve una página
    // "Too Many Requests / STOP Abuse / Netmirror.app" en vez del video o del JSON. No es "no lo tiene":
    // es "ocupado, esperar unos minutos". Ese texto nunca sale en una respuesta real.
    private val RATE_LIMITED = Regex("too many requests|stop abuse|netmirror\\.app", RegexOption.IGNORE_CASE)
    // Video falso de invitado: NetMirror sin pase devuelve SIEMPRE /files/220884/<res>/… con ?in=unknown en vez
    // de la película (el video tiene 10 min con el aviso «STOP Abuse»). Hay que reconocerlo y tratarlo como
    // "no funciona", no como "la película" (visto el 15-11: con audio parecía bien; el video era el aviso).
    private val PLACEHOLDER = Regex("/files/220884/|in=unknown")
    // Pase compartido: NetMirror publica un código en una imagen de su propia pantalla de acceso (el mismo para
    // todos). Hoy es "111111". Al autenticarnos con otp.php (cabecera Ott no requerida; solo X-Requested-With)
    // devuelve un usertoken que sirve para pedir el video real a player.php. Vence (comprobado el 15-11:
    // documentación del proyecto «projector-remote» lo describe como ~24 h), se refresca al primer fallo.
    private const val OTP_CODE = "111111"
    // Edad máxima que confiamos en un pase guardado antes de pedir otro
    private const val TOKEN_MAX_AGE_MS = 18 * 3600_000L

    private val NEWTV_DOMAINS = listOf(
        "aHR0cHM6Ly9tb2JpbGVkZXRlY3RzLmNvbQ==",
        "aHR0cHM6Ly9tb2JpbGVkZXRlY3QuYXBw",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LmFydA==",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LmNj",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LmNsaWNr",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0Lmluaw==",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LmxpdmU=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LnBybw==",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LnNob3A=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LnNpdGU=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LnNwYWNl",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LnN0b3Jl",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0LnZpcA==",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0Lndpa2k=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0Lnh5eg==",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5hcnQ=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5jYw==",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbmZv",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbms=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5saXZl",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5wcm8=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5zdG9yZQ==",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy50b3A=",
        "aHR0cHM6Ly9tb2JpZGV0ZWN0cy54eXo=",
    )

    class NotFound(message: String) : Exception(message)
    // NetMirror ocupado (bloqueo temporal por muchas peticiones): no es que no lo tenga; esperar unos minutos.
    class Busy(message: String) : Exception(message)

    // latinoName: el NAME de la pista latina en el m3u8 (Prime trae dos "Spanish": la 1.ª es latina y la 2.ª de
    // España; comprobado el 15-11 escuchándolas), para que el reproductor elija esa y no la otra
    data class Video(val url: String, val headers: Map<String, String>, val latinoName: String? = null, val master: String? = null)
    private val OTTS = listOf("nf", "pv")

    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs == null) prefs = ctx.applicationContext.getSharedPreferences("netmirror", Context.MODE_PRIVATE)
        SpaPick.init(ctx)
    }

    // Solo para pruebas: olvidar el pase y la URL de la API guardados, para empezar limpio cada vez
    @androidx.annotation.VisibleForTesting
    internal fun resetForTests(ctx: Context) {
        prefs = null
        init(ctx)
        prefs?.edit()?.clear()?.commit()
    }

    // Al abrir la app: la dirección de la API y el PASE quedan listos de fondo (1.9.172), así al tocar Reproducir no se
    // espera por ellos. Solo si faltan o el pase vence en menos de 2 h: a lo más 2 pedidos a NetMirror cada ~16 h
    fun warmUp() {
        val p = prefs ?: return
        if (android.os.Build.FINGERPRINT == "robolectric") return // pruebas: sin internet
        val tok = p.getString("usertoken", null)
        val passOk = !tok.isNullOrEmpty() && System.currentTimeMillis() - p.getLong("usertokenAt", 0L) < TOKEN_MAX_AGE_MS - 2 * 3600_000L
        if (p.getString("newTvBase", null) != null && passOk) return
        BgThread { runCatching { val api = resolveApiUrl(); if (!passOk) userToken(api, forceRefresh = true) } }.start()
    }

    // Pase guardado si no está vencido; si no, se pide uno nuevo con otp.php (código público). Se guarda en el
    // equipo para reutilizarlo en el próximo play.
    @Synchronized
    private fun userToken(apiBase: String, forceRefresh: Boolean = false): String {
        val p = prefs
        if (p != null && !forceRefresh) {
            val tok = p.getString("usertoken", null)
            val at = p.getLong("usertokenAt", 0L)
            if (!tok.isNullOrEmpty() && System.currentTimeMillis() - at < TOKEN_MAX_AGE_MS) return tok
        }
        // POST no: la cabecera "otp" se manda en GET como describe el servicio. No requiere "Ott".
        val (code, body) = http("$apiBase/newtv/otp.php", newTvHeaders(mapOf("otp" to OTP_CODE)))
        if (code != 200) throw IOException("NetMirror otp.php HTTP $code")
        if (RATE_LIMITED.containsMatchIn(body)) markBusy()
        val resp = JSONObject(body)
        val tok = resp.optString("usertoken")
        if (resp.optString("status") != "ok" || tok.isEmpty()) {
            val err = resp.optString("error_msg", "sin usertoken")
            throw IOException("NetMirror otp.php: $err")
        }
        p?.edit()?.putString("usertoken", tok)?.putLong("usertokenAt", System.currentTimeMillis())?.apply()
        return tok
    }

    fun needsPass(base: String) = false

    // Resuelve la URL de la API /newtv/ probando los dominios de descubrimiento
    @Synchronized
    private fun resolveApiUrl(cached: String? = null): String {
        if (cached != null) return cached
        val p = prefs
        if (p != null) {
            val saved = p.getString("newTvBase", null)
            val at = p.getLong("newTvBaseAt", 0)
            if (saved != null && System.currentTimeMillis() - at < API_URL_TTL) return saved
        }
        for (encoded in NEWTV_DOMAINS) {
            val domain = String(Base64.decode(encoded, Base64.DEFAULT)).trimEnd('/')
            try {
                val (code, body) = http(
                    "$domain/checknewtv.php",
                    newTvHeaders(),
                )
                if (code != 200) continue
                val tokenHash = JSONObject(body).optString("token_hash", "")
                if (tokenHash.isEmpty()) continue
                val apiUrl = String(Base64.decode(tokenHash, Base64.DEFAULT)).trimEnd('/')
                p?.edit()?.putString("newTvBase", apiUrl)?.putLong("newTvBaseAt", System.currentTimeMillis())?.apply()
                return apiUrl
            } catch (_: Exception) { /* siguiente dominio */ }
        }
        throw IOException("NetMirror: no se pudo resolver la URL de la API")
    }

    private fun newTvHeaders(extra: Map<String, String> = emptyMap(), ott: String = "nf"): Map<String, String> {
        val h = mutableMapOf(
            "Cache-Control" to "no-cache, no-store, must-revalidate",
            "Pragma" to "no-cache",
            "Expires" to "0",
            "X-Requested-With" to "NetmirrorNewTV v1.0",
            "User-Agent" to NEWTV_UA,
            "Accept" to "application/json, text/plain, */*",
            "Ott" to ott,
        )
        h.putAll(extra)
        return h
    }

    /** [any]: también sin español (LatinMix usa solo su video, el sonido latino sale de otra copia). */
    fun video(info: JSONObject, any: Boolean = false): Video {
        // En pausa por un bloqueo reciente: no se le pide nada (se trata como "ocupado")
        if (System.currentTimeMillis() < (prefs?.getLong("blockedUntil", 0L) ?: 0L)) throw Busy("NetMirror en pausa")
        val apiBase = resolveApiUrl(info.optString("newTvBase", "").ifEmpty { null })
        // Primero el espejo de Netflix y, si no lo tiene o no trae latino, el de Prime. Ocupado o error de red: se
        // corta ahí (no se sigue pidiendo)
        val misses = mutableListOf<String>()
        for (ott in OTTS) {
            try {
                return find(info, apiBase, ott, any)
            } catch (e: NotFound) {
                misses.add("${if (ott == "nf") "Netflix" else "Prime"}: ${e.message.orEmpty().removePrefix("NetMirror").trimStart(':', ' ')}")
            }
        }
        throw NotFound("NetMirror no lo tiene en latino (" + misses.joinToString("; ") + ")")
    }

    // Recuerda el bloqueo para no seguir pidiéndole por un rato (se levanta solo)
    private fun markBusy(): Nothing {
        prefs?.edit()?.putLong("blockedUntil", System.currentTimeMillis() + BLOCK_PAUSE_MS)?.apply()
        throw Busy("NetMirror ocupado")
    }

    private fun find(info: JSONObject, apiBase: String, ott: String, any: Boolean): Video {
        val type = info.getString("type")
        val imdb = info.getString("imdb")
        // El id que guardó la API es del catálogo de Netflix
        val show = if (ott == "nf" && info.has("id")) {
            JSONObject().put("id", info.getString("id")).put("title", info.optString("name"))
                .put("seasons", info.optJSONArray("seasons") ?: JSONArray())
        } else {
            lookup(apiBase, ott, type, imdb, info.getString("name"), info.optInt("year", 0))
                ?: throw NotFound("NetMirror no lo tiene")
        }
        // La ficha ya dice los idiomas: sin ningún español no se pide el video (menos pedidos, REGLA 1)
        if (!any && show.optBoolean("noSpanish")) throw NotFound("NetMirror: sin audio latino")
        val nmId: String
        if (type == "series") {
            val season = info.getInt("season")
            val episode = info.getInt("episode")
            nmId = (if (ott == "nf") info.optString("episodeId").ifEmpty { null } else null)
                ?: episodeId(apiBase, ott, show, season, episode)
                ?: throw NotFound("NetMirror no tiene el episodio")
        } else {
            nmId = show.getString("id")
        }
        return playId(apiBase, ott, nmId, info.optString("base", "https://net52.cc"), any)
    }

    /** Un capítulo o película por su id de NetMirror (canal simulado «Mundo Natural», 29-11): mismo camino que al
     *  reproducir (pase, player.php, lista y audio latino), sin buscar el título. 1–2 pedidos a su API + la lista. */
    fun byId(nmId: String, ott: String = "nf"): Video {
        if (System.currentTimeMillis() < (prefs?.getLong("blockedUntil", 0L) ?: 0L)) throw Busy("NetMirror en pausa")
        return playId(resolveApiUrl(), ott, nmId, "https://net52.cc")
    }

    private fun playId(apiBase: String, ott: String, nmId: String, base: String, any: Boolean = false): Video {
        // Con pase real: player.php devuelve un video_link con ?in=<token>. Sin él (o con el pase vencido) la
        // respuesta es status=otp y el video_link apunta a /files/220884/… (placeholder "STOP Abuse")
        var tok = userToken(apiBase)
        var player = JSONObject(apiCall(apiBase, "/newtv/player.php?id=$nmId", mapOf("Usertoken" to tok), ott))
        var rawUrl = player.optString("video_link")
        if (player.optString("status") == "otp" || PLACEHOLDER.containsMatchIn(rawUrl)) {
            // El pase ya no sirve: pedimos otro una sola vez y reintentamos
            tok = userToken(apiBase, forceRefresh = true)
            player = JSONObject(apiCall(apiBase, "/newtv/player.php?id=$nmId", mapOf("Usertoken" to tok), ott))
            rawUrl = player.optString("video_link")
        }
        if (rawUrl.isEmpty()) throw NotFound("NetMirror: player sin video")
        if (PLACEHOLDER.containsMatchIn(rawUrl)) throw NotFound("NetMirror: solo entrega el aviso «STOP» (pase rechazado)")
        val url = rawUrl
        val referer = player.optString("referer").ifEmpty { base.trimEnd('/') + "/" }
        val headers = mapOf("Referer" to referer, "Cookie" to "hd=on")
        val (code, m3u8) = http(url, headers + ("User-Agent" to NEWTV_UA))
        if (RATE_LIMITED.containsMatchIn(m3u8)) markBusy()
        if (code != 200 || !m3u8.startsWith("#EXTM3U")) throw IOException("NetMirror: m3u8 HTTP $code")
        // Red de seguridad: si el m3u8 también apunta al placeholder (no debería, pero por si acaso), lo rechazamos
        if (PLACEHOLDER.containsMatchIn(m3u8)) throw NotFound("NetMirror: m3u8 con placeholder")
        if (any) return Video(url, headers, null, m3u8)
        // La primera pista "spa" que no diga España: en Netflix "Spanish" es la latina ("European Spanish" la de
        // España). 07-12: cuando vienen DOS o más «Spanish» sin decir cuál es cuál, el orden NO es fijo (Shrek Tercero:
        // la 1.ª es de España; Shrek 2: la 1.ª es la latina): se escuchan una vez por título (SpaPick) y, mientras no
        // se sepa, va la primera (el reproductor cambia solo a la buena al saberse)
        val cands = AUDIO.findAll(m3u8).map { line ->
            val lang = Regex("LANGUAGE=\"([^\"]*)\"").find(line.value)?.groupValues?.get(1).orEmpty()
            val name = Regex("NAME=\"([^\"]*)\"").find(line.value)?.groupValues?.get(1).orEmpty()
            val uri = Regex("URI=\"([^\"]*)\"").find(line.value)?.groupValues?.get(1).orEmpty()
            Triple(lang, name, uri)
        }.filter { (lang, name, _) ->
            lang.matches(Regex("spa|es-419|es-mx|es-la", RegexOption.IGNORE_CASE)) && !SPAIN.containsMatchIn(name)
        }.toList()
        if (cands.isEmpty()) throw NotFound("NetMirror: sin audio latino")
        val picked = if (cands.size < 2) null else runCatching {
            SpaPick.choose(ott, url, cands.map { SpaPick.Cand(it.second, runCatching { URL(URL(url), it.third).toString() }.getOrDefault(it.third)) },
                headers + ("User-Agent" to NEWTV_UA))
        }.getOrNull()
        val latino = picked ?: cands.first().second
        MasterMemo.put(url, m3u8) // 1.9.206: el reproductor no la vuelve a pedir
        return Video(url, headers, latino.ifEmpty { null }, m3u8)
    }

    private fun lookup(apiBase: String, ott: String, type: String, imdb: String, name: String, year: Int): JSONObject? {
        // Netflix con la clave de siempre (lo ya guardado sigue sirviendo); Prime con la suya
        val key = if (ott == "nf") "id:$type:$imdb" else "id:$ott:$type:$imdb"
        prefs?.getString(key, null)?.let { saved ->
            val o = JSONObject(saved)
            if (System.currentTimeMillis() - o.optLong("at") < ID_TTL) return o.optJSONObject("show")
        }
        val nameNorm = norm(name)
        val found = JSONObject(apiCall(apiBase, "/newtv/search.php?s=${enc(name)}", ott = ott))
            .optJSONArray("searchResult") ?: JSONArray()
        val exact = mutableListOf<JSONObject>()
        val rest = mutableListOf<JSONObject>()
        for (i in 0 until found.length()) {
            val r = found.getJSONObject(i)
            if (norm(r.optString("t")) == nameNorm) exact.add(r) else rest.add(r)
        }
        // Pocos candidatos para no gastar peticiones (REGLA 1): el de nombre exacto va primero; el filtro por
        // tipo y año de abajo descarta los que no son.
        val candidates = (exact + rest).take(2)
        var show: JSONObject? = null
        for (r in candidates) {
            val post = JSONObject(apiCall(apiBase, "/newtv/post.php?id=${r.getString("id")}", mapOf("Lastep" to "", "Usertoken" to ""), ott))
            val series = post.optString("type") == "t" || (post.optJSONArray("episodes")?.let { eps -> (0 until eps.length()).any { !eps.isNull(it) } } ?: false)
            if (series != (type == "series")) continue
            if (year > 0 && kotlin.math.abs((post.optString("year").toIntOrNull() ?: 0) - year) > 1) continue
            val playId = post.optString("main_id").ifEmpty { r.getString("id") }
            val seasons = JSONArray()
            post.optJSONArray("season")?.let { s ->
                for (j in 0 until s.length()) s.getJSONObject(j).let {
                    // post.season[].s llega como "Season 1 (8 EP)" (antes era "1"): se saca el primer número de la cadena.
                    val n = Regex("\\d+").find(it.optString("s"))?.value?.toIntOrNull() ?: 0
                    seasons.put(JSONObject().put("n", n).put("id", it.optString("id")))
                }
            }
            show = JSONObject().put("id", playId).put("title", post.optString("title", name)).put("seasons", seasons)
            // Idiomas de la ficha ([{l: "Spanish", s: "spa"}…]): si los trae y ninguno es español, ni se pide el video
            post.optJSONArray("lang")?.takeIf { it.length() > 0 }?.let { langs ->
                val spanish = (0 until langs.length()).any { i ->
                    langs.optJSONObject(i)?.let { it.optString("s").startsWith("spa", true) || it.optString("s").startsWith("es", true) || it.optString("l").contains("spanish", true) } == true
                }
                if (!spanish) show.put("noSpanish", true)
            }
            break
        }
        prefs?.edit()?.putString(key, JSONObject().put("at", System.currentTimeMillis()).put("show", show ?: JSONObject.NULL).toString())?.apply()
        return show
    }

    private fun episodeId(apiBase: String, ott: String, show: JSONObject, season: Int, episode: Int): String? {
        val seasons = show.optJSONArray("seasons") ?: return null
        val sid = (0 until seasons.length()).map { seasons.getJSONObject(it) }.firstOrNull { it.optInt("n") == season }?.optString("id") ?: return null
        for (page in 1..5) {
            val d = JSONObject(apiCall(apiBase, "/newtv/episodes.php?id=$sid&page=$page", ott = ott))
            val eps = d.optJSONArray("episodes") ?: break
            for (i in 0 until eps.length()) {
                val e = eps.optJSONObject(i) ?: continue
                if (e.optString("ep").filter { it.isDigit() }.toIntOrNull() == episode) return e.optString("id")
            }
            if (d.optInt("nextPageShow", 0) == 0) break
        }
        return null
    }

    // ---------- Búsqueda en vivo (1.9.192): qué tiene NetMirror (Netflix y Prime) en latino AHORA ----------
    // search.php (~0,5 KB) + post.php de los primeros resultados (año, tipo e idiomas). Solo lo que trae español
    // ("spa"; en Netflix es el latino). Sin pase: no se pide video. ~3 pedidos por espejo, desde el equipo.
    // 16-12: con su carátula vertical (imgcdn.kim, sin cabeceras): mientras la API lo identifica, ya no sale un recuadro gris
    data class Found(val name: String, val year: Int?, val type: String, val img: String? = null)

    // NetMirror manda los idiomas como lista [{"l":"Spanish","s":"spa"}]; a veces como texto. Antes solo se leía
    // el texto y la búsqueda en vivo nunca encontraba nada (08-12, «di maria»).
    private val LANG_TEXT = Regex("['\"]s['\"]\\s*:\\s*['\"](spa|es|es-419)['\"]", RegexOption.IGNORE_CASE)
    private val LANG_CODE = Regex("^(spa|es|es-419)$", RegexOption.IGNORE_CASE)
    internal fun hasLatino(post: JSONObject): Boolean {
        val arr = post.optJSONArray("lang")
        if (arr != null) return (0 until arr.length()).any { LANG_CODE.matches(arr.optJSONObject(it)?.optString("s").orEmpty()) }
        return LANG_TEXT.containsMatchIn(post.optString("lang"))
    }

    fun searchLatino(q: String, max: Int = 3): List<Found> {
        if (System.currentTimeMillis() < (prefs?.getLong("blockedUntil", 0L) ?: 0L)) return emptyList()
        val apiBase = resolveApiUrl()
        val out = java.util.Collections.synchronizedList(ArrayList<Found>())
        val threads = OTTS.map { ott ->
            Thread {
                runCatching {
                    val found = JSONObject(apiCall(apiBase, "/newtv/search.php?s=${enc(q)}", ott = ott)).optJSONArray("searchResult") ?: return@runCatching
                    val ids = (0 until minOf(found.length(), max)).mapNotNull { found.optJSONObject(it)?.optString("id")?.takeIf { s -> s.isNotEmpty() } }
                    ids.map { id ->
                        Thread {
                            runCatching {
                                val post = JSONObject(apiCall(apiBase, "/newtv/post.php?id=$id", mapOf("Lastep" to "", "Usertoken" to ""), ott))
                                if (!hasLatino(post)) return@runCatching // «European Spanish» (eu_spa) no cuenta
                                val name = post.optString("title").ifEmpty { return@runCatching }
                                val img = if (ott == "pv") "https://imgcdn.kim/pv/v/$id.jpg" else "https://imgcdn.kim/poster/v/$id.jpg"
                                out.add(Found(name, post.optString("year").toIntOrNull(), if (post.optString("type") == "t") "series" else "movie", img))
                            }
                        }.also { it.start() }
                    }.forEach { it.join(6000) }
                }
            }.also { it.start() }
        }
        threads.forEach { it.join(8000) }
        return out.toList().distinctBy { it.name.lowercase() + it.year }
    }

    private fun apiCall(apiBase: String, path: String, extraHeaders: Map<String, String> = emptyMap(), ott: String = "nf"): String {
        val (code, body) = http(apiBase + path, newTvHeaders(extraHeaders, ott))
        if (code != 200) throw IOException("NetMirror HTTP $code")
        if (RATE_LIMITED.containsMatchIn(body)) markBusy()
        return body
    }

    private fun http(url: String, headers: Map<String, String>, post: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.instanceFollowRedirects = true
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (post != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(post.toByteArray()) }
        }
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            Pair(code, body)
        } finally {
            c.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    // 1.9.287 (optimización extrema): expresiones armadas UNA vez (antes se armaban de nuevo en cada llamada)
    private val RX_ACC = Regex("[\\u0300-\\u036f''`´]")
    private val RX_NON_ALNUM = Regex("[^a-z0-9]+")
    private fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(RX_ACC, "").replace(RX_NON_ALNUM, " ").trim()
}
