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
    class Video(val url: String, val headers: Map<String, String>, val ua: String)

    // Espejos de StreamWish que entregan la página con el video (15-12: hglink.to y strwish muestran una página de
    // carga que arma todo con código; streamwish.to da 403 y awish 503). Se cambia en las pruebas
    internal var swMirrors = listOf("https://hanerix.com", "https://embedwish.com", "https://hglink.to", "https://streamwish.to")
    private val LINKS = Regex("""var\s+links\s*=\s*(\{[^}]*\})""")
    private val ANY_M3U8 = Regex("""https?://[^"'\s\\]+\.m3u8[^"'\s\\]*""")
    private val FILE = Regex("""file\s*:\s*["']([^"']+\.m3u8[^"']*)["']""")
    private val GONE = Regex("""file (?:was )?(?:not found|deleted)|no longer available|expired or has been deleted|video (?:is )?not found""", RegexOption.IGNORE_CASE)

    // ---------- StreamWish ----------
    /** La lista de video de un código de StreamWish (de una página ya bajada). null si la página no la trae. */
    internal fun streamwishIn(html: String, origin: String): String? {
        val text = Dropload.unpack(html).ifEmpty { html }
        LINKS.find(text)?.groupValues?.get(1)?.let { raw ->
            val o = runCatching { org.json.JSONObject(raw) }.getOrNull()
            if (o != null) {
                for (k in listOf("hls2", "hls4", "hls3")) {
                    val u = o.optString(k).replace("\\/", "/")
                    if (u.startsWith("http") && u.contains(".m3u8")) return u
                    if (u.startsWith("/") && u.contains(".m3u8")) return origin + u
                }
            }
        }
        return ANY_M3U8.find(text)?.value ?: FILE.find(text)?.groupValues?.get(1)?.let { if (it.startsWith("/")) origin + it else it }
    }

    fun streamwish(code: String, ua: String): Video? {
        var gone = 0
        var lastErr: Exception? = null
        for (origin in swMirrors) {
            val page = "$origin/e/$code"
            try {
                val (status, html) = get(page, ua, mapOf("Referer" to page))
                if (status == 404 || (status == 200 && GONE.containsMatchIn(html))) { gone++; continue }
                if (status != 200) continue
                val url = streamwishIn(html, origin) ?: continue
                return Video(url, mapOf("Referer" to "$origin/", "Origin" to origin), ua)
            } catch (e: Exception) { lastErr = e }
        }
        if (gone > 0) throw Gnula.NotFound("StreamWish: ya no está")
        if (lastErr != null) throw IOException("StreamWish: ${lastErr.message}")
        return null
    }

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
            if (src.startsWith("http")) return src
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
        c.setRequestProperty("Accept-Language", "es-419,es;q=0.9")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            code to body
        } finally { c.disconnect() }
    }
}
