package dev.tvchile.app

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

// GnulaHD (12-11, pedido del usuario): latino hasta 1080p. A los servidores (Cloudflare) GnulaHD no les muestra el
// sitio (protección contra espejos), así que se busca desde aquí, la casa, al tocar Reproducir: como una persona que
// entra al sitio. La API manda en el play `gnula` = { base, type, name, original, year, images, season?, episode? }.
//   1. Buscador (/?s=nombre latino; si no, el original) → tarjetas con año
//   2. La ficha (hasta 2): se confirma por las imágenes de TMDB (o nombre y año iguales). Película: _gnrdPid/_gnrdTok;
//      serie: cada episodio con data-s/data-e/data-id/data-t
//   3. /wp-json/gnrd/v1/player → { p } ofuscado (XOR de 4 bytes) → idiomas y servidores. Solo el LATINO.
//   4. Vidara (1080p; el enlace lleva la IP del equipo) y, si falla, Savefiles (720p)
// 4-6 peticiones por play. Sin cuenta. Sin latino: NotFound (la siguiente fuente).
object Gnula {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    // Se cambian solo en las pruebas (servidor local)
    internal var vidaraBase = "https://vidara.to"
    internal var savefilesBase = "https://savefiles.com"
    private val M3U8 = Regex("""https?://[^\s"'<>]+\.m3u8[^\s"'<>]*""")
    private val CARD = Regex("""<a class="gnrd-card(?:\s[^"]*)?" href="([^"]+)" title="([^"]+)">([\s\S]*?)</a>""")
    private val CARD_YEAR = Regex("""<div class="gnrd-card-metaline">[\s\S]*?<span>((?:19|20)\d\d)</span>""")
    private val EPC = Regex("""class="gnrd-epc"[^>]*>""")
    // 06-12 (pedido del usuario: «agrega Filemoon como respaldo de GnulaHD»): su servidor «Byse»/Filemoon (byse.sx,
    // filemoon.sx, bysekoze…). El mismo código sirve en todos sus dominios

    class NotFound(message: String) : Exception(message)
    class Video(val url: String, val headers: Map<String, String>, val ua: String, val servers: List<Server> = emptyList(), val latino: String? = null, val hls: Boolean = true)
    data class Card(val url: String, val title: String, val year: Int?)
    data class Server(val host: String, val code: String)

    /**
     * [onServers]: los servidores latinos apenas se conocen (REGLA 6: sus códigos se guardan aunque ninguno dé el video).
     * [check]: comprueba el video de cada servidor (13-12, «El asesinato de JonBenét Ramsey»: el Vidara que entregó
     * GnulaHD no respondió, GnulaHD entera se daba por fallida y sus otros servidores nunca se probaban; la vez
     * siguiente «Filemoon guardado» sí funcionó). Devuelve la dirección comprobada o null (el siguiente servidor).
     * [lastResort]: si ninguno sirvió, Filemoon con la ventana escondida (lo mismo que «Filemoon guardado»).
     */
    fun resolve(info: JSONObject, onServers: ((List<Server>) -> Unit)? = null, check: ((Video) -> String?)? = null,
                lastResort: ((Server) -> Video?)? = null): Video {
        val base = info.optString("base").trimEnd('/').ifEmpty { throw NotFound("sin datos") }
        val type = info.optString("type")
        fun ask(pid: String, tok: String, page: String): Pair<Int, String> {
            val (code, body) = http("$base/wp-json/gnrd/v1/player?id=$pid&t=" + URLEncoder.encode(tok, "UTF-8"), mapOf("Referer" to page, "Accept" to "application/json"))
            return code to (if (code == 200) runCatching { JSONObject(body).optString("p") }.getOrDefault("") else "")
        }
        // 31-12 (el usuario: «Gnula podría abrir un poco más rápido»): el id y el token del título (o del capítulo) no cambian: con
        // ellos recordados se va directo a sus servidores (1 pedido en vez de 3). Si ya no sirven, el camino de siempre
        val known = knownToken(info)
        var got = known?.let { ask(it.first, it.second, it.third) }
        if (got == null || got.second.isEmpty()) {
            if (known != null) forgetToken(info)
            got = locate(info, base, type).let { ask(it.first, it.second, it.third) }
        }
        val (code, p) = got
        if (code != 200) throw IOException("GnulaHD servidores HTTP $code")
        if (p.isEmpty()) throw NotFound("no trae servidores")
        val servers = latinServers(unpack(p))
        if (servers.isEmpty()) throw NotFound("no lo tiene en latino")
        onServers?.invoke(servers)
        return pickVideo(servers, check, lastResort).let { Video(it.url, it.headers, it.ua, servers, it.latino, it.hls) } // REGLA 6: sus códigos se guardan en la API
    }

    // 19-12 (el usuario: «busca la forma de obtener el video reproducible lo antes posible de cada fuente»): la página
    // del título en GnulaHD se recuerda en el equipo (prefs `gnulapage`, 30 días, hasta 300): la próxima vez se va
    // directo a ella (1 pedido) en vez de buscar en el sitio (1–2 pedidos más). Si ya no sirve, se olvida y se busca
    private const val PAGE_KEEP_MS = 30L * 86_400_000
    private var pages: android.content.SharedPreferences? = null
    fun init(ctx: android.content.Context) {
        if (pages == null) pages = ctx.applicationContext.getSharedPreferences("gnulapage", android.content.Context.MODE_PRIVATE)
    }
    private fun pageKey(info: JSONObject) = "${info.optString("type")}|${info.optString("name")}|${info.optString("original")}|${info.optInt("year", 0)}"
    private fun knownPage(info: JSONObject): String? {
        val v = pages?.getString(pageKey(info), null) ?: return null
        val at = v.substringBefore(' ').toLongOrNull() ?: return null
        return if (System.currentTimeMillis() - at < PAGE_KEEP_MS) v.substringAfter(' ').takeIf { it.startsWith("http") } else null
    }
    private fun rememberPage(info: JSONObject, url: String) {
        val p = pages ?: return
        runCatching {
            if (p.all.size > 800) p.edit().clear().apply()
            p.edit().putString(pageKey(info), "${System.currentTimeMillis()} $url").apply()
        }
    }
    private fun forgetPage(info: JSONObject) { pages?.edit()?.remove(pageKey(info))?.apply() }
    private fun tokenKey(info: JSONObject, season: Int = info.optInt("season"), ep: Int = info.optInt("episode")) = "t|${pageKey(info)}" + (if (info.optString("type") == "series") "|$season|$ep" else "")
    private fun knownToken(info: JSONObject): Triple<String, String, String>? {
        val v = pages?.getString(tokenKey(info), null)?.split(' ') ?: return null
        if (v.size != 4 || System.currentTimeMillis() - (v[0].toLongOrNull() ?: 0L) > PAGE_KEEP_MS) return null
        return Triple(v[1], v[2], v[3])
    }
    private fun forgetToken(info: JSONObject) { pages?.edit()?.remove(tokenKey(info))?.apply() }
    // Lo de este título (en una serie, también los 3 capítulos que siguen: al pasar al siguiente ya no se abre la página)
    private fun rememberToken(info: JSONObject, page: String, url: String, own: Pair<String, String>) {
        val p = pages ?: return
        runCatching {
            val e = p.edit(); val now = System.currentTimeMillis()
            fun put(k: String, v: Pair<String, String>) { if (' ' !in v.first && ' ' !in v.second) e.putString(k, "$now ${v.first} ${v.second} $url") }
            put(tokenKey(info), own)
            if (info.optString("type") == "series") {
                val s = info.optInt("season"); val n = info.optInt("episode")
                for (i in 1..3) episode(page, s, n + i)?.let { put(tokenKey(info, s, n + i), it) }
            }
            e.apply()
        }
    }
    /** Solo para las pruebas: olvida todo y apaga la memoria de páginas. */
    internal fun resetPages() { pages?.edit()?.clear()?.commit(); pages = null }

    // Lo que se saca de la página del título: (id, token) de la película o del episodio pedido
    private fun fromPage(page: String, info: JSONObject, type: String): Pair<String, String>? {
        if (type == "series") return episode(page, info.optInt("season"), info.optInt("episode")) ?: throw NotFound("no tiene ese episodio")
        val pid = Regex("""_gnrdPid\s*=\s*(\d+)""").find(page)?.groupValues?.get(1)
        val tok = Regex("""_gnrdTok\s*=\s*"([^"]+)"""").find(page)?.groupValues?.get(1)
        return if (pid != null && tok != null) Pair(pid, tok) else null
    }

    // La película o el episodio: (id, token, dirección de la ficha)
    private fun locate(info: JSONObject, base: String, type: String): Triple<String, String, String> {
        knownPage(info)?.let { url ->
            val r = runCatching {
                val (pc, page) = http(url, mapOf("Referer" to "$base/"))
                if (pc == 200) fromPage(page, info, type)?.let { rememberToken(info, page, url, it); Triple(it.first, it.second, url) } else null
            }
            r.getOrNull()?.let { return it }
            // Un episodio que la página no trae todavía sigue siendo «no lo tiene» (la página es la buena)
            (r.exceptionOrNull() as? NotFound)?.let { throw it }
            forgetPage(info)
        }
        val name = info.optString("name")
        val original = info.optString("original")
        val year = info.optInt("year", 0).takeIf { it > 0 }
        val images = info.optJSONArray("images")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() } } ?: emptyList()
        val tried = HashSet<String>()
        for (q in listOf(name, original).filter { it.isNotEmpty() }.distinct()) {
            if (tried.size >= 2) break
            // 31-12: primero su buscador JSON (0,4 KB y la mitad del tiempo que la página de resultados, ~200 KB); la página, solo si
            // ahí no está (18-11: el JSON tampoco depende del diseño de la página)
            for (light in listOf(true, false)) {
            if (tried.size >= 2) break
            val found = if (light) jsonCards(base, q) else {
                val (code, html) = http("$base/?s=" + URLEncoder.encode(q, "UTF-8"), mapOf("Referer" to "$base/"))
                if (code != 200) throw IOException("GnulaHD buscador HTTP $code")
                parseCards(html)
            }
            val cards = found.filter { (year == null || it.year == null || Math.abs(it.year - year) <= 1) && it.url !in tried }
                .sortedByDescending { same(it.title, name) || same(it.title, original) }
            for (k in cards.take(2 - tried.size)) {
                tried.add(k.url)
                val (pc, page) = http(k.url, mapOf("Referer" to "$base/"))
                if (pc != 200) continue
                val sameArt = images.any { page.contains(it) }
                if (!sameArt && !((same(k.title, name) || same(k.title, original)) && k.year == year)) continue
                rememberPage(info, k.url) // es la página del título (también si ese episodio aún no está)
                fromPage(page, info, type)?.let { rememberToken(info, page, k.url, it); return Triple(it.first, it.second, k.url) }
            }
            }
        }
        throw NotFound("no lo tiene")
    }

    internal fun parseJsonCards(body: String): List<Card> = runCatching {
        val a = JSONObject(body).optJSONArray("results") ?: JSONArray()
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o ->
            val url = o.optString("url").ifEmpty { return@let null }
            Card(url, decode(o.optString("title")), o.optString("year").take(4).toIntOrNull())
        } }
    }.getOrDefault(emptyList())

    private fun jsonCards(base: String, q: String): List<Card> = runCatching {
        val (code, body) = http("$base/wp-json/gnrd/v1/search?q=" + URLEncoder.encode(q, "UTF-8"), mapOf("Referer" to "$base/", "Accept" to "application/json"))
        if (code == 200) parseJsonCards(body) else emptyList()
    }.getOrDefault(emptyList())

    internal fun parseCards(html: String): List<Card> = CARD.findAll(html).map { m ->
        Card(m.groupValues[1], decode(m.groupValues[2]), CARD_YEAR.find(m.groupValues[3])?.groupValues?.get(1)?.toIntOrNull())
    }.toList()

    internal fun episode(html: String, season: Int, ep: Int): Pair<String, String>? {
        for (m in EPC.findAll(html)) {
            val a = m.value
            fun attr(n: String) = Regex("""data-$n="([^"]*)"""").find(a)?.groupValues?.get(1)
            if (attr("s")?.toIntOrNull() == season && attr("e")?.toIntOrNull() == ep) {
                val id = attr("id"); val t = attr("t")
                if (!id.isNullOrEmpty() && !t.isNullOrEmpty()) return Pair(id, t)
            }
        }
        return null
    }

    internal fun unpack(p: String): JSONObject {
        val b = Base64.decode(p, Base64.DEFAULT)
        val k = intArrayOf(103, 78, 55, 100)
        for (i in b.indices) b[i] = (b[i].toInt() xor k[i and 3]).toByte()
        return JSONObject(String(b, Charsets.UTF_8))
    }

    // Servidores latinos que sabemos abrir; Vidara primero (1080p)
    internal fun latinServers(data: JSONObject): List<Server> {
        val out = ArrayList<Server>()
        val langs = data.optJSONArray("langs") ?: JSONArray()
        for (i in 0 until langs.length()) {
            val l = langs.optJSONObject(i) ?: continue
            val label = l.optString("label").trim()
            if (!RX_LAT.containsMatchIn(label) && l.optString("flag") != "MX") continue
            val servers = l.optJSONArray("servers") ?: continue
            for (j in 0 until servers.length()) {
                val src = servers.optJSONObject(j)?.optString("src") ?: continue
                // 26-12: también ok.ru (casi todos sus estrenos), Vidsonic, uqload… (antes solo Vidara, Filemoon y Savefiles)
                EmbedHosts.codeIn(src)?.let { (h, code) -> if (out.none { it.host == h && it.code == code }) out.add(Server(h, code)) }
            }
        }
        // Vidara primero (1080p); después Filemoon (1080p, otro servidor), ok.ru, Savefiles (720p) y los demás
        return out.sortedBy { EmbedHosts.order(it.host) }
    }

    // Hilos para sacar los servidores a la vez (de fondo; nunca desde la pantalla)
    private val parallel = java.util.concurrent.Executors.newCachedThreadPool(Bg.factory("gnula-srv"))
    private const val SERVER_TIMEOUT_MS = 14_000L // un servidor que no contesta no frena al resto

    private fun pickVideo(servers: List<Server>, check: ((Video) -> String?)? = null, lastResort: ((Server) -> Video?)? = null): Video {
        var lastError: Exception? = null
        // Filemoon ya viene comprobado (CineCalidad.direct lee su master); los demás, con [check] si lo hay
        fun checked(s: Server, v: Video): Video? {
            if (check == null || s.host == "filemoon") return v
            val ok = check(v) ?: run { lastError = IOException("${s.host}: el video no respondió"); return null }
            return Video(ok, v.headers, v.ua, latino = v.latino, hls = v.hls)
        }
        // 11-12 (Amenaza explosiva: 45 s esperando un Vidara que no arrancaba): un video en un servidor que hace poco no
        // arrancó o arrancó lentísimo (SlowHosts) queda para el final; se prueban antes los otros servidores
        var slow: Pair<Server, Video>? = null
        // 19-12 (el usuario: «obtener el video reproducible lo antes posible de cada fuente»; reportes: GnulaHD tardaba
        // 11–20 s porque probaba sus servidores DE A UNO, cada uno con su comprobación): todos los servidores se sacan y
        // comprueban A LA VEZ; gana el de más prioridad que sirva (Vidara → Filemoon → Savefiles): se espera a los de
        // más arriba mientras sigan, pero nunca a los de más abajo. Los que quedan corriendo se cortan
        class Res(val v: Video? = null, val slow: Video? = null, val err: Exception? = null)
        val jobs = servers.map { s ->
            parallel.submit(java.util.concurrent.Callable {
                try {
                    val v = byCode(s.host, s.code) ?: return@Callable Res()
                    if (SlowHosts.isSlowUrl(v.url)) Res(slow = v) else checked(s, v)?.let { Res(v = it) } ?: Res()
                } catch (e: CineCalidad.NotFound) { Res() /* Filemoon sin audio latino */
                } catch (e: NotFound) { Res() /* ese servidor ya no lo tiene */
                } catch (e: IOException) { Res(err = e) }
            })
        }
        try {
            for ((i, j) in jobs.withIndex()) {
                val r = try { j.get(SERVER_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.TimeoutException) {
                    Res(err = IOException("${servers[i].host}: no respondió"))
                } catch (e: java.util.concurrent.ExecutionException) { Res(err = e.cause as? Exception) }
                r.err?.let { lastError = it }
                r.v?.let { return it }
                if (r.slow != null && slow == null) slow = servers[i] to r.slow
            }
        } finally { jobs.forEach { it.cancel(true) } }
        slow?.let { (s, v) -> checked(s, v)?.let { return it } } // ninguno mejor: el lento igual sirve
        // 13-12: el camino rápido de Filemoon no sirvió: su ventana escondida (~6 s), solo si todo lo demás falló
        if (lastResort != null) for (s in servers) if (s.host == "filemoon") {
            try { lastResort(s)?.let { return it } }
            catch (e: CineCalidad.NotFound) { /* sin audio latino */ }
            catch (e: Exception) { lastError = e }
        }
        lastError?.let { throw it }
        throw NotFound("los servidores no dieron el video")
    }

    /** REGLA 6 (02-12): el video de un servidor con SOLO su código (guardado en la API), sin pasar por GnulaHD. */
    fun byCode(host: String, code: String): Video? = when (host) {
        "vidara" -> vidara(code)
        "filemoon" -> filemoon(code)
        "savefiles" -> savefiles(code)
        else -> EmbedHosts.page(host, code, UA)?.let { Video(it.url, it.headers, UA, hls = it.hls) }
    }

    // Filemoon por el camino rápido de CineCalidad (pide /api/videos/<código> desde la casa y descifra la dirección,
    // ~0,5 s; comprueba que el master responde). Sin ventana escondida: si no sirve, el siguiente servidor
    private fun filemoon(code: String): Video? =
        CineCalidad.direct(code)?.let { Video(it.url, it.headers, CineCalidad.UA, latino = it.latino) }

    private fun vidara(code: String): Video? {
        val page = "$vidaraBase/e/$code"
        val body = JSONObject().put("filecode", code).put("device", "desktop").put("codecs", JSONArray().put("h264").put("aac")).toString()
        val (status, text) = post("$vidaraBase/api/stream", body, "application/json", mapOf("Referer" to page, "Origin" to vidaraBase, "Accept" to "application/json"))
        if (status == 404) throw NotFound("Vidara: ya no está")
        if (status != 200) throw IOException("Vidara HTTP $status")
        val url = runCatching { JSONObject(text).optString("streaming_url") }.getOrDefault("")
        SideSubs.put(url, SideSubs.fromJsonText(text, page))
        return if (url.startsWith("http")) Video(url, mapOf("Referer" to page), UA) else null
    }

    private fun savefiles(code: String): Video? {
        val page = "$savefilesBase/e/$code"
        val form = "op=embed&file_code=" + URLEncoder.encode(code, "UTF-8") + "&auto=1&referer=" + URLEncoder.encode("https://ww3.gnulahd.nu/", "UTF-8")
        val (status, text) = post("$savefilesBase/dl", form, "application/x-www-form-urlencoded", mapOf("Referer" to page, "Origin" to savefilesBase))
        if (status == 404) throw NotFound("Savefiles: ya no está")
        if (status != 200) throw IOException("Savefiles HTTP $status")
        val url = M3U8.find(text)?.value ?: return null
        SideSubs.put(url, SideSubs.inPage(text, page))
        return Video(url, mapOf("Referer" to page), UA)
    }

    // 1.9.287 (optimización extrema): expresiones armadas UNA vez (antes se armaban de nuevo en cada llamada)
    private val RX_ACC = Regex("[\\u0300-\\u036f'’`´]")
    private val RX_NON_ALNUM = Regex("[^a-z0-9]+")
    private val RX_LAT = Regex("latino|^lat$", RegexOption.IGNORE_CASE)
    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(RX_ACC, "").replace(RX_NON_ALNUM, " ").trim()
    private fun same(a: String, b: String) = b.isNotEmpty() && norm(a) == norm(b)
    private fun decode(s: String) = s.replace("&amp;", "&").replace("&#039;", "'").replace("&#39;", "'").replace("&#8217;", "'").replace("&quot;", "\"").replace("&#8211;", "–")

    private fun http(url: String, headers: Map<String, String>): Pair<Int, String> = request(url, null, null, headers)
    private fun post(url: String, body: String, type: String, headers: Map<String, String>) = request(url, body, type, headers)

    private fun request(url: String, body: String?, type: String?, headers: Map<String, String>): Pair<Int, String> {
        // 1.9.198: GnulaHD por el motor de Chrome si el proveedor la bloquea (GnulaNet); Vidara/Savefiles, lo de siempre
        return if (GnulaNet.applies(url)) GnulaNet.run(url) { exchange(it, body, type, headers) } else exchange(URL(url).openConnection() as HttpURLConnection, body, type, headers)
    }

    private fun exchange(c: HttpURLConnection, body: String?, type: String?, headers: Map<String, String>): Pair<Int, String> {
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        // 25-12: solo al sitio; a los servidores de video, las mismas cabeceras que el reproductor (ver Dropload.kt)
        if (type == null) c.setRequestProperty("Accept-Language", "es-419,es;q=0.9")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", type)
        }
        return try {
            if (body != null) c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            Pair(code, text)
        } finally {
            c.disconnect()
        }
    }
}
