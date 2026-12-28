package dev.tvchile.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// VidRift (embed.vidrift.net, el reproductor de 7movies.ac), pedido del usuario 11-11: "dual gratis".
// Por TMDB entrega un m3u8 maestro que suele traer VARIAS pistas de audio en el mismo video (latino + inglés): el
// reproductor empieza en latino (pickAudio) y el inglés queda en el menú de audio.
//
// El Worker no le pide nada (su API exige las cabeceras de su página y el enlace va firmado): manda en el play
// `vidrift` = { embed, parent, type, tmdb, season?, episode? } y aquí, al tocar Reproducir:
//  1. boot: 1 petición con los datos del título (el maestro "BigBang", el "Vexon" y los doblajes de "Orion").
//  2. Se leen los maestros BigBang y Vexon (a la vez, solo la lista: nada de video) y se queda con el que trae
//     pista latina; entre los que la traen, el que además trae inglés y luego la mejor resolución.
//  3. Si ninguno trae latino: el doblaje latino de Orion (un solo idioma) y, si tampoco, se les pregunta a los
//     demás servidores de VidRift de a uno, hasta encontrar latino (tope de tiempo: no hace esperar de más).
// Sin latino → NotFound (la app pasa sola a la siguiente fuente). Solo latino: "Spanish" a secas es castellano.
//
// Cabeceras (1.9.138, pedido del usuario: "VidRift activalo y ve como solucionar el error 403"). La API de VidRift
// está detrás de Cloudflare: con solo User-Agent las peticiones caían en 403 (bot). Ahora se mandan las mismas que
// manda Chrome al hacer XHR desde 7movies.ac (Accept-Language, sec-ch-ua, sec-fetch-*). Son la primera línea;
// si Cloudflare igual lo rechaza por la huella TLS de HttpURLConnection, el siguiente paso (otra sesión) sería un
// respaldo con WebView, como hace Mega.kt.
object VidRift {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    // Cabeceras de un Chrome real haciendo fetch desde una página cruzada (no se pisan: las del .http() concretan Accept/Referer/Origin)
    private val BROWSER = mapOf(
        "Accept-Language" to "es-419,es;q=0.9,en;q=0.8",
        "sec-ch-ua" to "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\", \"Google Chrome\";v=\"131\"",
        "sec-ch-ua-mobile" to "?0",
        "sec-ch-ua-platform" to "\"Windows\"",
        "sec-fetch-dest" to "empty",
        "sec-fetch-mode" to "cors",
        "sec-fetch-site" to "cross-site",
    )
    private val SERVERS = listOf("orion", "titan", "atlas", "lyra", "selfhost", "evion", "vexon")
    private const val BUDGET_MS = 20_000L // tope para preguntar a los demás servidores

    class NotFound(message: String) : Exception(message)

    data class Video(val url: String, val headers: Map<String, String>, val dual: Boolean, val height: Int)

    // Lo que dice un maestro HLS: ¿trae latino?, ¿trae inglés?, la mejor resolución (alto)
    data class Master(val latino: Boolean, val english: Boolean, val height: Int, val audios: List<String> = emptyList())

    private val LATINO = Regex("""latin|latino|es[-_](419|mx|la|us)|\bmx\b|m[eé]xic""", RegexOption.IGNORE_CASE)
    private val ENGLISH = Regex("""\b(en|eng|english|ingl[eé]s|original)\b|en[-_](us|gb)""", RegexOption.IGNORE_CASE)
    private val OTHER = Regex("""latin|spanish|espa[nñ]|castel|portug|brazil|french|fran[cç]|german|deutsch|italian|hindi|tamil|telugu|arabic|turkish|japanese|korean|chinese|russian|polish|dub""", RegexOption.IGNORE_CASE)
    private val AUDIO = Regex("""#EXT-X-MEDIA:[^\n]*TYPE=AUDIO[^\n]*""", RegexOption.IGNORE_CASE)
    private val NAME = Regex("""NAME="([^"]*)"""", RegexOption.IGNORE_CASE)
    private val LANG = Regex("""LANGUAGE="([^"]*)"""", RegexOption.IGNORE_CASE)
    private val RES = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)

    fun parseMaster(text: String): Master {
        var latino = false
        var english = false
        val audios = mutableListOf<String>()
        for (m in AUDIO.findAll(text)) {
            val label = "${NAME.find(m.value)?.groupValues?.get(1).orEmpty()} ${LANG.find(m.value)?.groupValues?.get(1).orEmpty()}"
            NAME.find(m.value)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let { audios += it }
            if (LATINO.containsMatchIn(label)) latino = true
            else if (ENGLISH.containsMatchIn(label)) english = true
        }
        val height = RES.findAll(text).maxOfOrNull { it.groupValues[1].toIntOrNull() ?: 0 } ?: 0
        return Master(latino, english, height, audios)
    }

    // Etiqueta de un doblaje de Orion u otro servidor ("Orion · Latin American Spanish"): ¿es latino?
    fun isLatinoLabel(label: String): Boolean = LATINO.containsMatchIn(label.substringAfterLast('·'))

    // El enlace a reproducir, o NotFound si no trae latino (IOException si falla la red)
    // [want] «en» (28-12, el usuario: «¿y pistas de audio en inglés para los videos que no la tienen?»): el inglés solo
    // cuando alguien lo elige en el panel. Un video sin nombre de audio cuenta como inglés solo si el título es de
    // habla inglesa ([originalLang], de TMDB)
    fun resolve(info: JSONObject, want: String = "es", originalLang: String? = null): Video {
        val en = want == "en"
        fun good(m: Master) = if (en) m.english || (m.audios.isEmpty() && originalLang == "en") else m.latino
        fun label(l: String) = if (en) ENGLISH.containsMatchIn(l.substringAfterLast('·')) || (originalLang == "en" && !OTHER.containsMatchIn(l.substringAfterLast('·'))) else isLatinoLabel(l)
        val embed = info.getString("embed").trimEnd('/')
        val parent = info.getString("parent").trimEnd('/')
        val type = info.getString("type")
        val tmdb = info.getString("tmdb")
        val path = if (type == "series") "tv/$tmdb/${info.getInt("season")}/${info.getInt("episode")}" else "movie/$tmdb"
        val play = mapOf("Origin" to embed, "Referer" to "$embed/embed2/play")
        val (code, body) = http("$embed/api/boot/$path?shell=1", mapOf(
            "Accept" to "application/json", "x-embed-parent" to parent, "Origin" to parent, "Referer" to "$parent/"))
        if (code == 404) throw NotFound("no lo tiene")
        if (code != 200) throw IOException("el servidor respondió error $code")
        val meta = runCatching { JSONObject(body).optJSONObject("meta") }.getOrNull()
            ?: throw IOException("respuesta rara del servidor: " + body.take(80).replace(Regex("\\s+"), " "))
        val abs = { u: String -> if (u.startsWith("/")) embed + u else u }

        val subs = SideSubs.fromJson(meta, embed) // los que traiga aparte (28-12); los de la lista van solos
        var heard = emptyList<String>() // audios que traía (para el aviso si no hay latino)
        // 2) Maestros BigBang y Vexon, a la vez (solo la lista: unos KB)
        val masters = listOf(meta.optString("bigbangUrl"), meta.optString("vexonUrl")).filter { it.isNotEmpty() }.map(abs)
        if (masters.isNotEmpty()) {
            val pool = Executors.newFixedThreadPool(masters.size)
            try {
                val read = masters.map { u -> pool.submit(Callable { runCatching { val (c, t) = http(u, emptyMap()); if (c == 200) parseMaster(t).also { m -> if (good(m)) MasterMemo.put(u, t) } else null }.getOrNull() }) }
                    .mapIndexedNotNull { i, f -> runCatching { f.get(12, TimeUnit.SECONDS) }.getOrNull()?.let { masters[i] to it } }
                read.filter { good(it.second) }
                    .maxWithOrNull(compareBy<Pair<String, Master>>({ if (en) it.second.latino else it.second.english }, { it.second.height }))
                    ?.let { (u, m) -> SideSubs.put(u, subs); return Video(u, emptyMap(), m.english, m.height) }
                heard = read.flatMap { it.second.audios }.distinct()
            } finally {
                pool.shutdownNow()
            }
        }

        // 3) Doblaje latino de Orion (ya viene en el boot)
        latinoFrom(meta.optJSONArray("orionStreams"), abs, play, ok = ::label)?.let { SideSubs.put(it.url, subs + SideSubs.of(it.url)); return it }

        // 3b) Los demás servidores, hasta encontrar latino
        val token = meta.optString("playbackToken")
        val sinLatino = if (heard.isEmpty()) "no lo tiene en latino" else "no lo tiene en latino (trae: ${heard.take(4).joinToString(", ")})"
        if (token.isEmpty()) throw NotFound(sinLatino)
        // 25-12: de a 3 a la vez (antes de a uno: 7 servidores = 3–7 s para decir «no lo tengo»); gana el de más arriba
        val start = System.currentTimeMillis()
        val pool = Executors.newFixedThreadPool(3)
        fun ask(server: String): Video? {
            if (System.currentTimeMillis() - start > BUDGET_MS) return null
            val q = "$embed/api/source/$path?token=${enc(token)}&provider=$server&parent=${enc(parent.substringAfter("://"))}"
            val (c, t) = runCatching { http(q, mapOf("Accept" to "application/json, text/plain, */*", "x-embed-parent" to parent) + play) }.getOrNull() ?: return null
            if (c != 200) return null
            return latinoFrom(runCatching { JSONObject(t).optJSONArray("streams") }.getOrNull(), abs, play, server, ::label)?.also { SideSubs.put(it.url, SideSubs.of(it.url) + SideSubs.fromJsonText(t, embed) + subs) }
        }
        try {
            for (f in SERVERS.map { s -> pool.submit(Callable { ask(s) }) }) {
                val left = BUDGET_MS - (System.currentTimeMillis() - start)
                if (left <= 0) break
                runCatching { f.get(left, TimeUnit.MILLISECONDS) }.getOrNull()?.let { return it }
            }
        } finally { pool.shutdownNow() }
        throw NotFound(sinLatino)
    }

    // El primer doblaje latino de una lista de VidRift ({ url, name, provider })
    private fun latinoFrom(list: JSONArray?, abs: (String) -> String, play: Map<String, String>, server: String = "orion", ok: (String) -> Boolean = ::isLatinoLabel): Video? {
        list ?: return null
        for (i in 0 until list.length()) {
            val s = list.optJSONObject(i) ?: continue
            val url = s.optString("url")
            if (url.isEmpty()) continue
            val provider = s.optString("provider").ifEmpty { server }
            if (!ok(s.optString("name").ifEmpty { provider })) continue
            val u = abs(url)
            SideSubs.put(u, SideSubs.fromJson(s, u))
            // Orion exige el Referer de su reproductor también para el video
            return Video(u, if (u.contains("/api/orion/")) play else emptyMap(), false, 0)
        }
        return null
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun http(url: String, headers: Map<String, String>): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 12000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        // Cabeceras de navegador por defecto; las pasadas por la llamada ganan si pisan alguna (Accept/Origin/Referer).
        BROWSER.forEach { (k, v) -> c.setRequestProperty(k, v) }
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
