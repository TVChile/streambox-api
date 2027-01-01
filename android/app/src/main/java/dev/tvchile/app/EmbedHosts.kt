package dev.tvchile.app

import android.app.Activity
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// StreamWish, Vidhide y Voe (15-12, embed69, pedido del usuario: «empieza con embed69 y StreamWish/Voe/Vidhide»).
// La API manda solo el CÓDIGO del servidor (hoster) y aquí, desde la casa, se saca el video: sus enlaces van atados a
// quien los saca (como Vimeos y Dropload), por eso nunca los saca la API.
//   · StreamWish: su página en un espejo que responde a programas (hanerix, embedwish…) trae un script empaquetado
//     «eval(function(p,a,c,k,e,d)…)» que se decodifica como TEXTO (Dropload.unpack, nunca se ejecuta) con
//     `var links={hls2, hls3, hls4}`. 1–2 pedidos, sin ventana.
//   · Voe: primero por HTTP (la página manda a otro dominio y trae el video cifrado en un JSON: rot13 + base64 + corrimiento
//     + reverso); si su control anti-robots (DDoS-Guard) no deja, la ventana escondida.
//   · Vidhide: cambió a un reproductor nuevo que arma el video con código cifrado: siempre la ventana escondida
//     (CineCalidad.captureVideo, la misma de Filemoon).
// Un archivo borrado → NotFound (la API lo olvida). Nada se le pide a nadie fuera de tocar Reproducir.
object EmbedHosts {
    /** `alts`: todas las listas que trae la página (StreamWish: hls4, hls2, hls3), para probarlas a la vez */
    class Video(val url: String, val headers: Map<String, String>, val ua: String, val alts: List<String> = emptyList())

    // Espejos de StreamWish que entregan la página con el video (15-12: hglink.to y strwish muestran una página de
    // carga que arma todo con código; streamwish.to da 403 y awish 503). Se cambia en las pruebas
    internal var swMirrors = listOf("https://hanerix.com", "https://embedwish.com", "https://hglink.to", "https://streamwish.to")
    private val LINKS = Regex("""var\s+links\s*=\s*(\{[^}]*\})""")
    private val ANY_M3U8 = Regex("""https?://[^"'\s\\]+\.m3u8[^"'\s\\]*""")
    private val FILE = Regex("""file\s*:\s*["']([^"']+\.m3u8[^"']*)["']""")
    private val GONE = Regex("""file (?:was )?(?:not found|deleted)|no longer available|expired or has been deleted|video (?:is )?not found""", RegexOption.IGNORE_CASE)

    // ---------- StreamWish ----------
    /**
     * Todas las listas de video de un código de StreamWish (de una página ya bajada), en orden: hls4 (en el propio espejo),
     * hls2 y hls3 (otro servidor; su lista se llama «master.txt»). Vacía si la página no trae ninguna.
     * 15-12 (Watchmen, el usuario con foto: «embed69 no funcionó: streamwish: el video no respondió»): antes se usaba
     * solo la primera (hls2) y su servidor tardó más de 5 s en contestar; ahora se prueban todas a la vez.
     */
    internal fun streamwishLinks(html: String, origin: String): List<String> {
        val text = Dropload.unpack(html).ifEmpty { html }
        val out = ArrayList<String>()
        fun add(raw: String) {
            val u = raw.replace("\\/", "/")
            val abs = when { u.startsWith("http") -> u; u.startsWith("/") -> origin + u; else -> return }
            if (abs !in out) out.add(abs)
        }
        LINKS.find(text)?.groupValues?.get(1)?.let { raw ->
            runCatching { org.json.JSONObject(raw) }.getOrNull()?.let { o ->
                for (k in listOf("hls4", "hls2", "hls3")) {
                    val u = o.optString(k)
                    if (u.contains(".m3u8") || u.contains("/master.txt")) add(u)
                }
            }
        }
        if (out.isEmpty()) (ANY_M3U8.find(text)?.value ?: FILE.find(text)?.groupValues?.get(1))?.let { add(it) }
        return out
    }

    /** La primera lista de video de un código de StreamWish (de una página ya bajada). null si la página no la trae. */
    internal fun streamwishIn(html: String, origin: String): String? = streamwishLinks(html, origin).firstOrNull()

    fun streamwish(code: String, ua: String): Video? {
        var gone = 0
        var lastErr: Exception? = null
        for (origin in swMirrors) {
            val page = "$origin/e/$code"
            try {
                val (status, html) = get(page, ua, mapOf("Referer" to page))
                if (status == 404 || (status == 200 && GONE.containsMatchIn(html))) { gone++; continue }
                if (status != 200) continue
                val urls = streamwishLinks(html, origin).ifEmpty { null } ?: continue
                SideSubs.inPage(html, page).let { subs -> urls.forEach { SideSubs.put(it, subs) } }
                return Video(urls[0], mapOf("Referer" to "$origin/", "Origin" to origin), ua, urls)
            } catch (e: Exception) { lastErr = e }
        }
        if (gone > 0) throw Gnula.NotFound("StreamWish: ya no está")
        if (lastErr != null) throw IOException("StreamWish: ${lastErr.message}")
        return null
    }

    /**
     * De varias listas de video del mismo título, la primera que de verdad entrega una lista (#EXTM3U), pidiéndolas A LA VEZ
     * (15-12, Watchmen: el servidor de la 1.ª tardó más de 5 s en contestar y se daba por muerto aunque hubiera otras).
     * Cada una tiene 8 s para conectar y 14 s para contestar (sus servidores arman la lista en el momento: a veces tardan);
     * la que gana queda en [MasterMemo] (el reproductor no la vuelve a pedir) y las demás se cortan.
     * Devuelve la dirección (o null) y, si ninguna sirvió, por qué falló cada una («premilkyway.com: no contestó en 14 s»).
     */
    fun firstWorking(urls: List<String>, headers: Map<String, String>, ua: String, waitMs: Long = 16_000L): Pair<String?, String> {
        if (urls.isEmpty()) return null to "sin listas"
        val done = java.util.concurrent.LinkedBlockingQueue<Pair<String?, String>>()
        val conns = java.util.concurrent.ConcurrentHashMap<String, HttpURLConnection>()
        for (u in urls) Thread {
            val name = shortHost(u)
            val r: Pair<String?, String> = try {
                val c = URL(u).openConnection() as HttpURLConnection
                conns[u] = c
                c.connectTimeout = 8000; c.readTimeout = 14_000
                c.setRequestProperty("User-Agent", ua)
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                val code = c.responseCode
                if (code !in 200..299) null to "$name: HTTP $code"
                else {
                    val text = c.inputStream.use { inp ->
                        val bo = java.io.ByteArrayOutputStream(); val buf = ByteArray(16_384)
                        while (bo.size() < 2_000_000) { val n = inp.read(buf); if (n < 0) break; bo.write(buf, 0, n) }
                        bo.toString("UTF-8")
                    }
                    if (!text.trimStart().startsWith("#EXTM3U")) null to "$name: no entregó una lista"
                    else {
                        val fin = c.url.toString().takeIf { it.startsWith("https") || !u.startsWith("https") } ?: u
                        MasterMemo.put(fin, text.trimStart())
                        if (fin != u) SideSubs.put(fin, SideSubs.of(u))
                        fin to "$name: bien"
                    }
                }
            } catch (x: java.net.SocketTimeoutException) { null to "$name: no contestó a tiempo"
            } catch (x: java.net.UnknownHostException) { null to "$name: el servidor no existe"
            } catch (x: java.net.ConnectException) { null to "$name: rechazó la conexión"
            } catch (x: Exception) { null to "$name: ${(x.message ?: x.javaClass.simpleName).take(60)}"
            } finally { conns.remove(u) }
            done.add(r)
        }.apply { isDaemon = true; start() }
        val why = ArrayList<String>()
        val end = System.nanoTime() + waitMs * 1_000_000
        repeat(urls.size) {
            val left = (end - System.nanoTime()) / 1_000_000
            val r = if (left > 0) done.poll(left, java.util.concurrent.TimeUnit.MILLISECONDS) else null
            if (r == null) { why.add("no contestaron a tiempo"); conns.values.forEach { runCatching { it.disconnect() } }; return null to why.joinToString("; ") }
            if (r.first != null) { conns.values.forEach { runCatching { it.disconnect() } }; return r }
            why.add(r.second)
        }
        return null to why.joinToString("; ")
    }

    private fun shortHost(u: String): String =
        runCatching { URL(u).host.split('.').takeLast(2).joinToString(".") }.getOrNull() ?: "servidor"

    // ---------- Voe ----------
    private val VOE_REDIRECT = Regex("""window\.location\.href\s*=\s*['"]([^'"]+)['"]""")
    private val VOE_JSON = Regex("""<script type="application/json">([\s\S]*?)</script>""")
    private val NOISE = listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")

    /** El video de la página de Voe (su JSON cifrado), o null. */
    internal fun voeIn(html: String): String? {
        val raw = VOE_JSON.find(html)?.groupValues?.get(1)?.trim()
        if (raw != null) runCatching {
            val parsed = org.json.JSONTokener(raw).nextValue()
            val enc = (if (parsed is org.json.JSONArray) parsed.optString(0) else parsed as? String) ?: return@runCatching
            var s = enc.map { ch ->
                when (ch) {
                    in 'a'..'z' -> 'a' + (ch - 'a' + 13) % 26
                    in 'A'..'Z' -> 'A' + (ch - 'A' + 13) % 26
                    else -> ch
                }
            }.joinToString("")
            for (n in NOISE) s = s.replace(n, "")
            val step1 = String(android.util.Base64.decode(pad(s), android.util.Base64.DEFAULT), Charsets.ISO_8859_1)
            val shifted = step1.map { (it.code - 3).toChar() }.joinToString("").reversed()
            val json = org.json.JSONObject(String(android.util.Base64.decode(pad(shifted), android.util.Base64.DEFAULT), Charsets.UTF_8))
            val src = json.optString("source").ifEmpty { json.optString("direct_access_url") }
            if (src.startsWith("http")) { SideSubs.put(src, SideSubs.fromJson(json, null)); return src }
        }
        return Regex("""["'](https?://[^"']+?\.m3u8[^"']*?)["']""").find(html)?.groupValues?.get(1)
    }

    private fun pad(s: String): String { val t = s.replace(Regex("\\s"), ""); return t + "=".repeat((4 - t.length % 4) % 4) }

    fun voe(a: Activity, code: String): Video? {
        val ua = CineCalidad.UA
        var page = "https://voe.sx/e/$code"
        try {
            repeat(2) {
                val (status, html) = get(page, ua, emptyMap())
                if (status == 404) throw Gnula.NotFound("Voe: ya no está")
                if (status == 200) {
                    val next = VOE_REDIRECT.find(html)?.groupValues?.get(1)
                    if (next != null && html.length < 4000) { page = next; return@repeat }
                    if (GONE.containsMatchIn(html)) throw Gnula.NotFound("Voe: ya no está")
                    voeIn(html)?.let { return Video(it, mapOf("Referer" to page), ua) }
                    // 25-12 (reportes, 10 de 10): Voe pide «Confirme que es humano» (ALTCHA). No se salta: a la siguiente
                    // fuente al tiro (antes 25 s con la ventana escondida sin que saliera nunca)
                    if (html.contains("altcha", true)) return null
                }
                return@repeat
            }
        } catch (e: Gnula.NotFound) { throw e } catch (_: Exception) { }
        // Control anti-robots u otra página: la ventana escondida (un navegador de verdad)
        val (url, headers) = CineCalidad.captureVideo(a, "https://voe.sx/e/$code", "https://embed69.org/") { u ->
            u.contains(".m3u8") || (u.contains(".mp4") && !u.contains("/ads"))
        } ?: return null
        return Video(url, headers, ua)
    }

    // ---------- Vidhide ----------
    // ---------- ok.ru ----------
    // 23-12 (RetroTVE, pedido del usuario: «integra RetroTVE y DoramasFlix»): muchas de sus series están en ok.ru. Su
    // página de video (ok.ru/videoembed/<número>) trae en `data-options` un JSON con la lista HLS (`ondemandHls`, varias
    // calidades) y los MP4 por calidad. El enlace va atado a quien lo saca (lleva su IP): siempre desde la casa. 1 pedido.
    private val OK_OPTIONS = Regex("""data-options="([^"]+)"""")
    private val OK_BLOCKED = Regex("""Видео заблокировано|video (?:has been|was) (?:blocked|deleted)|Видео не найдено|vp_video_stub|не найден или заблокирован""", RegexOption.IGNORE_CASE)
    private val OK_ORDER = listOf("full", "quad", "hd", "sd", "low", "lowest", "mobile")

    /** La lista (o el MP4 de más calidad) de una página de ok.ru ya bajada; null si no trae video. */
    internal fun okruIn(html: String): Pair<String, Boolean>? {
        val raw = OK_OPTIONS.find(html)?.groupValues?.get(1) ?: return null
        val opts = runCatching { org.json.JSONObject(unescape(raw)) }.getOrNull() ?: return null
        val fv = opts.optJSONObject("flashvars") ?: return null
        val md = fv.optJSONObject("metadata") ?: runCatching { org.json.JSONObject(fv.optString("metadata")) }.getOrNull() ?: return null
        val subs = SideSubs.fromJson(md, "https://ok.ru/")
        md.optString("ondemandHls").takeIf { it.startsWith("http") }?.let { SideSubs.put(it, subs); return it to true }
        md.optString("hlsManifestUrl").takeIf { it.startsWith("http") }?.let { SideSubs.put(it, subs); return it to true }
        val vids = md.optJSONArray("videos") ?: return null
        val list = (0 until vids.length()).mapNotNull { vids.optJSONObject(it) }.filter { it.optString("url").startsWith("http") }
        return list.minByOrNull { OK_ORDER.indexOf(it.optString("name")).let { i -> if (i < 0) 99 else i } }?.optString("url")?.let { SideSubs.put(it, subs); it to false }
    }
    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&#34;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** hls: si es la lista HLS (si no, un MP4). */
    class OkVideo(val url: String, val hls: Boolean, val headers: Map<String, String>)

    fun okru(code: String, ua: String): OkVideo? {
        val page = "https://ok.ru/videoembed/$code"
        val (status, html) = get(page, ua, mapOf("Referer" to "https://ok.ru/"))
        if (status == 404 || (status == 200 && OK_BLOCKED.containsMatchIn(html) && !html.contains("data-options"))) throw Gnula.NotFound("ok.ru: ya no está")
        if (status != 200) throw IOException("ok.ru: HTTP $status")
        val (url, hls) = okruIn(html) ?: run { if (OK_BLOCKED.containsMatchIn(html)) throw Gnula.NotFound("ok.ru: bloqueado"); return null }
        return OkVideo(url, hls, mapOf("Referer" to "https://ok.ru/", "Origin" to "https://ok.ru"))
    }

    // ---------- mp4upload, Uqload, Sendvid, YourUpload, Mixdrop y Vidsonic ----------
    // 26-12 (pedido del usuario: «que las fuentes den todo de sí, idealmente todo su catálogo, da igual el reproductor que
    // tenga»): los servidores que más usan LatAnime, JKAnime, MonosChinos, AnimeNeon, GnulaHD y PlayLatinSRC y que la app no
    // sabía abrir (1 de cada 4 capítulos de LatAnime solo estaba ahí). Todos traen el video en su página (como texto; los
    // «empaquetados» se decodifican sin ejecutar nada); el enlace va atado a quien lo saca: 1 pedido desde la casa. Los que
    // piden comprobar que es una persona (Doodstream, Voe, Vidhide) no se saltan: no van.
    private val PAGE_HOSTS = mapOf(
        "mp4upload" to "https://www.mp4upload.com/embed-%s.html", "uqload" to "https://uqload.vc/embed-%s.html",
        "sendvid" to "https://sendvid.com/embed/%s", "yourupload" to "https://www.yourupload.com/embed/%s",
        "mixdrop" to "https://mxdrop.to/e/%s", "vidsonic" to "https://vidsonic.net/e/%s",
        // 01-01 (el usuario con Los Simpson T38:E1: «Gnula está ultramega pegado»): vids.st, el primer servidor de lo nuevo de GnulaHD:
        // el MISMO archivo 1080p que Vidara, en MP4 directo y por partes (medido: 33 Mb/s por conexión contra 1 de ese Vidara)
        "vidsst" to "https://vids.st/e/%s")
    fun handles(host: String) = host == "okru" || host in PAGE_HOSTS
    // Se cambia solo en las pruebas (servidor local)
    internal var pageOverride: ((host: String, code: String) -> String)? = null
    private val PAGE_GONE = Regex("""^\s*not found\s*$|video removed|novideo\.mp4|can't find the (?:video|file)|no longer available|expired or has been deleted|file (?:was )?(?:not found|deleted)|video (?:is )?not found""", RegexOption.IGNORE_CASE)
    private val VIDEO_SRC = Regex("""<(?:video|source)[^>]*?\ssrc="(https?://[^"]+\.mp4[^"]*)"""")
    private val SRC_JS = Regex("""src\s*:\s*["'](https?://[^"']+\.mp4[^"']*)["']""")
    private val OG_VIDEO = Regex("""property="og:video(?::secure_url)?"\s+content="(https?://[^"]+)"""")
    private val WURL = Regex("""MDCore\.wurl\s*=\s*"([^"]+)"""")
    private val SONIC = Regex("""_0x\w+\s*=\s*'([0-9a-fA-F|]{60,})'""")

    private val VIDS_URL = Regex("""(?:const|let|var)\s+\w+\s*=\s*"(https?:(?:\\?/){2}[^"]+?\.(?:mp4|mkv|m3u8)[^"]*)"""")

    /** El video de la página (ya bajada) de uno de esos servidores: dirección y si es una lista HLS. null si no lo trae. */
    internal fun pageVideo(host: String, html: String): Pair<String, Boolean>? = when (host) {
        "uqload" -> Dropload.masterOf(html)?.let { it to true }
            ?: (SRC_JS.find(html) ?: Regex("""sources\s*:\s*\[["'](https?://[^"']+\.mp4[^"']*)["']""").find(html))?.let { it.groupValues[1] to false }
        "mixdrop" -> WURL.find(Dropload.unpack(html))?.groupValues?.get(1)?.let { (if (it.startsWith("//")) "https:$it" else it) to false }
        "vidsonic" -> SONIC.find(html)?.groupValues?.get(1)?.replace("|", "")?.let { hex ->
            val s = runCatching { hex.chunked(2).map { it.toInt(16).toChar() }.joinToString("").reversed() }.getOrDefault("")
            if (s.startsWith("http")) s to s.contains(".m3u8") else null
        }
        "yourupload" -> OG_VIDEO.find(html)?.let { unescape(it.groupValues[1]) to false }
        "vidsst" -> VIDS_URL.find(html)?.groupValues?.get(1)?.replace("\\/", "/")?.let { it to it.contains(".m3u8") }
        else -> (VIDEO_SRC.find(html) ?: SRC_JS.find(html) ?: OG_VIDEO.find(html))?.let { unescape(it.groupValues[1]) to false }
    }

    /** ok.ru y los de [PAGE_HOSTS]: el video de un código (1 pedido). NotFound si el archivo ya no existe. */
    fun page(host: String, code: String, ua: String): OkVideo? {
        if (host == "okru") return okru(code, ua)
        val url = pageOverride?.invoke(host, code) ?: PAGE_HOSTS[host]?.format(code) ?: return null
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", ua) // las mismas cabeceras que el reproductor (ver Dropload.kt)
        try {
            val status = c.responseCode
            if (status == 404) throw Gnula.NotFound("$host: ya no está")
            if (status != 200) throw IOException("$host: HTTP $status")
            val html = c.inputStream.bufferedReader().use { it.readText() }
            // El sitio puede haber cambiado de dominio (mxdrop.to → mxdrop.st): el Referer es el de la página final
            val fin = c.url
            val origin = "${fin.protocol}://${fin.authority}"
            val v = pageVideo(host, html)
            if (v == null || v.first.contains("novideo")) { if (PAGE_GONE.containsMatchIn(html)) throw Gnula.NotFound("$host: ya no está"); return null }
            val headers = mapOf("Referer" to "$origin/")
            // Sendvid entrega un video de relleno de 36 KB cuando no quiere dar el de verdad (visto el 26-12 en 3 de 3): nunca
            // se reproduce algo falso
            if (host == "sendvid" && (size(v.first, headers, ua) ?: Long.MAX_VALUE) < 2_000_000) throw IOException("sendvid: entregó un video de relleno")
            SideSubs.put(v.first, SideSubs.inPage(html, fin.toString()))
            return OkVideo(v.first, v.second, headers)
        } finally { c.disconnect() }
    }

    /** El tamaño del archivo (pidiendo 1 byte), o null si no lo dice. */
    internal fun size(url: String, headers: Map<String, String>, ua: String): Long? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.setRequestProperty("User-Agent", ua); c.setRequestProperty("Range", "bytes=0-0")
        headers.forEach { (k, x) -> c.setRequestProperty(k, x) }
        try { c.responseCode; c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: c.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 1 } } finally { c.disconnect() }
    }.getOrNull()

    // Dirección de un reproductor → (servidor, código), para los que la app sabe abrir (GnulaHD entrega direcciones)
    private val BY_URL = listOf(
        "vidsst" to Regex("""//(?:www\.)?vids\.st/(?:e|v)/(\d{4,12})""", RegexOption.IGNORE_CASE),
        "vidara" to Regex("""//(?:www\.)?vidara+\.[a-z]+/(?:e/)?([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE),
        "filemoon" to Regex("""//(?:www\.)?(?:byse[a-z0-9]*|filemoon)\.[a-z]+/(?:e|d)/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE),
        "okru" to Regex("""//(?:www\.|m\.)?ok\.ru/video(?:embed)?/(\d{5,20})""", RegexOption.IGNORE_CASE),
        "savefiles" to Regex("""//(?:www\.)?savefiles\.[a-z]+/(?:e/)?([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE),
        "mp4upload" to Regex("""//(?:www\.)?mp4upload\.com/(?:embed-)?([A-Za-z0-9]{8,20})""", RegexOption.IGNORE_CASE),
        "uqload" to Regex("""//(?:www\.)?uqload\.[a-z]+/(?:embed-)?([A-Za-z0-9]{8,20})""", RegexOption.IGNORE_CASE),
        "mixdrop" to Regex("""//(?:www\.)?(?:mixdrop|mxdrop)\.[a-z]+/[ef]/([A-Za-z0-9]{6,32})""", RegexOption.IGNORE_CASE),
        "vidsonic" to Regex("""//(?:www\.)?vidsonic\.[a-z]+/e/([A-Za-z0-9]{6,32})""", RegexOption.IGNORE_CASE),
    )
    fun codeIn(url: String): Pair<String, String>? {
        for ((h, re) in BY_URL) re.find(url)?.let { return h to it.groupValues[1] }
        return null
    }
    /** Orden de preferencia de los servidores de un mismo título (el lugar en [BY_URL]). */
    fun order(host: String) = BY_URL.indexOfFirst { it.first == host }.let { if (it < 0) 99 else it }

    fun vidhide(a: Activity, code: String): Video? {
        val (url, headers) = CineCalidad.captureVideo(a, "https://morencius.com/embed/$code", "https://embed69.org/") { u ->
            u.contains(".m3u8")
        } ?: return null
        return Video(url, headers, CineCalidad.UA)
    }

    private fun get(url: String, ua: String, headers: Map<String, String>): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", ua)
        // 25-12: sin Accept-Language: la página y el video se piden con las mismas cabeceras (ver Dropload.kt)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            code to body
        } finally { c.disconnect() }
    }
}
