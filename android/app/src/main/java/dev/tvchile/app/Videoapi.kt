package dev.tvchile.app

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// videoapi.la desde el teléfono, para la CARRERA (1.9.203, pedido del usuario 18-11: «tarda una barbaridad en reproducir
// un título, sobre todo los de videoapi.la»). Antes videoapi.la iba sola y al final: primero se probaban las demás
// fuentes y los torrents (hasta 50 s cada uno sin gente compartiendo) y recién ahí se pedía otra vez a la API. Ahora el
// play trae sus datos en la carrera y el teléfono saca el m3u8 A LA VEZ que las demás (~1 s): si las de arriba fallan,
// ya está listo. Sin cuenta ni límite.
//
// 06-12 (el usuario: «Vimeos cambió su página y ahora pide un paso extra con una clave»): antes el reproductor de Vimeos
// (vimeos.net/embed-<código>.html) traía el m3u8 escrito en el HTML; ahora la página es un FORMULARIO que se reenvía
// por POST con un token de desafío (pg_challenge/pg_credential/pg_retry_ticket…) y la respuesta trae el m3u8. El POST
// solo lo acepta con la cabecera `Origin: https://vimeos.net` (comprobado: con Origin basta; sin Origin, lo rechaza).
// El enlace que sale queda atado a la IP que hizo el POST: por eso lo saca el teléfono (o la extensión, en la web),
// desde la casa, y lo reproduce con la misma conexión. Ya no hay enlaces «libres/atados» (i=0.0/i=0.3): todos se sacan
// con GET→POST. Por título: 1 pedido a su página de embed (si no vino el reproductor) + 1 GET + 1 POST a su reproductor.
object Videoapi {
    // El agente de PC con que se abre el reproductor (el enlace se saca y se reproduce con el mismo)
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36"
    private val PLAYER = Regex("^https://vimeos\\.net/embed-[\\w-]+\\.html")
    private val PLAYER_IN_EMBED = Regex("src=\"(https://vimeos\\.net/embed-[^\"]+)\"")
    private val M3U8 = Regex("https?://[^\\s\"']+\\.m3u8[^\\s\"']*")
    private const val PLAYER_REFERER = "https://videoapp.zip/"
    private const val ORIGIN = "https://vimeos.net" // el POST del desafío solo se acepta con este Origin
    private const val TRIES = 4

    // Formulario de desafío (06-12): <form action="…"> con <input type="hidden" name=".." value="..">
    private val FORM_ACTION = Regex("<form[^>]*\\baction=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val INPUT_TAG = Regex("<input\\b[^>]*>", RegexOption.IGNORE_CASE)
    // Servidor de su CDN con el certificado vencido: si toca ese, se pide otro enlace
    private val BAD_HOST = Regex("^p3\\.vimeos\\.zip$", RegexOption.IGNORE_CASE)

    // 06-12 (2.º cambio de Vimeos, el usuario: «LaMovie no funciona»): además del POST, CADA pedido del video (lista y
    // trozos, `/hls2/pg/…?pg=<32 hex>&…`) debe llevar la cabecera `X-XVS-Playback: <credential>` (64 hex), que viene en la
    // respuesta del POST (`XVSPlaybackGuard.create({url, credential})`). Sin ella, 403 (comprobado una vez desde la
    // sesión: trozo con la cabecera 200 / 2,7 MB; sin ella 403; no hace falta Origin ni Referer). Se recuerda por el `pg`
    // de la dirección (en memoria y en el equipo, 3 h = lo que dura el enlace) y la pone `Net.client` (`Net.vimeosGuard`)
    // a todo pedido que la necesite: reproductor, adelanto al disco, comienzo guardado y descargas, sin tocar cada uno.
    const val GUARD_HEADER = "X-XVS-Playback"
    private val PG = Regex("[?&]pg=([0-9a-f]{32})")
    private val GRANT = Regex("\"credential\"\\s*:\\s*\"([0-9a-f]{64})\"")
    private const val GRANT_MS = 3 * 3600_000L
    private const val GRANT_KEEP = 40
    private val grants = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    @Volatile private var prefs: android.content.SharedPreferences? = null

    /** Lo llama Net.install: lee las credenciales guardadas en el equipo (sobreviven a cerrar la app). */
    fun init(ctx: android.content.Context) {
        val p = ctx.getSharedPreferences("vimeos", android.content.Context.MODE_PRIVATE)
        prefs = p
        val now = System.currentTimeMillis()
        p.all.forEach { (pg, v) ->
            val (c, t) = (v as? String)?.split('|')?.let { it.getOrNull(0) to it.getOrNull(1)?.toLongOrNull() } ?: return@forEach
            if (c != null && t != null && now - t < GRANT_MS) grants.putIfAbsent(pg, c to t)
        }
    }

    /** La credencial para un pedido del video de Vimeos, o null si la dirección no la necesita o no se conoce. */
    fun credentialFor(url: String): String? {
        // Solo la RUTA (la consulta de Vimeos también trae «ps=/hls2/pg/…» y no debe contar en otros servidores)
        if (!url.substringBefore('?').contains("/hls2/pg/")) return null
        val pg = PG.find(url)?.groupValues?.get(1) ?: return null
        val (c, t) = grants[pg] ?: return null
        return c.takeIf { System.currentTimeMillis() - t < GRANT_MS }
    }

    /** Anota la credencial de la respuesta del POST para la lista que entregó. */
    fun rememberGrant(m3u8: String, html: String) {
        val pg = PG.find(m3u8)?.groupValues?.get(1) ?: return
        val c = GRANT.find(html)?.groupValues?.get(1) ?: return
        val now = System.currentTimeMillis()
        grants[pg] = c to now
        val p = prefs ?: return
        runCatching {
            val e = p.edit().putString(pg, "$c|$now")
            // Como mucho GRANT_KEEP: se borran las vencidas y, si sobran, las más viejas
            val old = p.all.mapNotNull { (k, v) -> (v as? String)?.substringAfter('|')?.toLongOrNull()?.let { k to it } }
                .filter { it.first != pg }.sortedBy { it.second }
            val over = old.size + 1 - GRANT_KEEP
            old.forEachIndexed { i, (k, t) -> if (i < over || now - t >= GRANT_MS) { e.remove(k); grants.remove(k) } }
            e.apply()
        }
    }

    class NotFound(msg: String) : Exception(msg)
    class Got(val url: String, val player: String)

    /** Datos de la carrera (`videoapi`: { url?, player?, embed?, referer? }) → el m3u8. NotFound si no lo tiene. */
    fun resolve(va: JSONObject): Got {
        va.optString("url").takeIf { it.startsWith("http") && it.contains(".m3u8") }?.let { u ->
            return Got(u, va.optString("player").ifEmpty { u })
        }
        val player = va.optString("player").takeIf { PLAYER.containsMatchIn(it) } ?: run {
            val embed = va.optString("embed").takeIf { it.startsWith("https://") } ?: throw NotFound("videoapi.la: sin datos")
            val (code, html) = get(embed, va.optString("referer").ifEmpty { "https://videoapi.la/" })
            if (code == 404) throw NotFound("videoapi.la no lo tiene")
            if (code != 200) throw IOException("videoapi.la: página HTTP $code")
            playerIn(html) ?: throw NotFound("videoapi.la no lo tiene")
        }
        return Got(extract(player) ?: throw NotFound("videoapi.la: sin video"), player)
    }

    /** El m3u8 de su reproductor, o null si no trae (p. ej. «El video se está procesando»). */
    fun extract(player: String): String? {
        if (!PLAYER.containsMatchIn(player)) return null
        var last: String? = null
        repeat(TRIES) {
            val url = solveOnce(player) ?: return last
            if (!BAD_HOST.containsMatchIn(runCatching { URL(url).host }.getOrNull() ?: "")) return url
            last = url // p3 (certificado vencido): se pide otro servidor
        }
        return last
    }

    // Un intento: GET el reproductor → (m3u8 directo, formato viejo | formulario de desafío → POST con Origin) → m3u8.
    // null = no lo tiene / «se está procesando» (ni m3u8 ni formulario).
    private fun solveOnce(player: String): String? {
        val (code, page) = get(player, PLAYER_REFERER)
        if (code != 200) { if (code in 400..499) return null; throw IOException("videoapi.la: reproductor HTTP $code") }
        // 15-12 («Valor sentimental»: «File is no longer available as it expired or has been deleted»): el video ya no
        // existe en Vimeos. Es definitivo: no lo tiene (así la API puede ocultar el título si nadie más lo tiene)
        if (GONE.containsMatchIn(page)) throw NotFound("vimeos: el video fue borrado")
        m3u8In(page)?.let { SideSubs.put(it, SideSubs.inPage(page, player)); return it } // por si vuelve el formato viejo (m3u8 en el HTML)
        val action = formActionIn(page) ?: return null
        val url = URL(URL(player), action).toString()
        val (c2, html) = post(url, player, formBodyIn(page))
        if (c2 != 200) { if (c2 in 400..499) return null; throw IOException("videoapi.la: autorización HTTP $c2") }
        // 28-12: sus subtítulos vienen en esta misma página, aparte del video (SideSubs)
        return m3u8In(html)?.also { rememberGrant(it, html); SideSubs.put(it, SideSubs.inPage(html, player)) }
    }

    private val GONE = Regex("no longer available|expired or has been deleted|file (?:was|has been) deleted|File not found", RegexOption.IGNORE_CASE)
    private val CODE = Regex("^https://vimeos\\.net/embed-([\\w-]{4,64})\\.html")
    /** El código de Vimeos de su reproductor (para guardarlo en la API: REGLA 6). */
    fun codeOf(player: String): String? = CODE.find(player)?.groupValues?.get(1)

    /** La dirección de su reproductor dentro de la página de embed. */
    fun playerIn(html: String): String? = PLAYER_IN_EMBED.find(html)?.groupValues?.get(1)

    /** El m3u8 dentro de la página de su reproductor (viene con las barras escapadas). */
    fun m3u8In(html: String): String? = M3U8.find(html.replace("\\/", "/"))?.value

    /** La dirección a la que se reenvía el formulario de desafío (06-12), o null si la página no es un formulario. */
    fun formActionIn(html: String): String? = FORM_ACTION.find(html)?.groupValues?.get(1)

    /** Los campos ocultos del formulario de desafío, como cuerpo `x-www-form-urlencoded`. */
    fun formBodyIn(html: String): String = INPUT_TAG.findAll(html).mapNotNull { m ->
        val tag = m.value
        val name = attr(tag, "name") ?: return@mapNotNull null
        "${enc(name)}=${enc(attr(tag, "value") ?: "")}"
    }.joinToString("&")

    private fun attr(tag: String, name: String): String? =
        Regex("\\b$name=\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String, referer: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 7000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Referer", referer)
        return try {
            val code = c.responseCode
            code to (if (code in 200..299) c.inputStream.bufferedReader().use { it.readText() } else "")
        } finally {
            c.disconnect()
        }
    }

    private fun post(url: String, referer: String, body: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 5000
        c.readTimeout = 8000
        c.doOutput = true
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Referer", referer)
        c.setRequestProperty("Origin", ORIGIN) // imprescindible: sin esto, Vimeos rechaza el POST del desafío
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        return try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            code to (if (code in 200..299) c.inputStream.bufferedReader().use { it.readText() } else "")
        } finally {
            c.disconnect()
        }
    }
}
