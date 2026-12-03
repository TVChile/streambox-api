package dev.tvchile.app

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// videoapi.la desde el teléfono, para la CARRERA (1.9.203, pedido del usuario 18-11: «tarda una barbaridad en reproducir
// un título, sobre todo los de videoapi.la»). Antes videoapi.la iba sola y al final: primero se probaban las demás
// fuentes y los torrents (hasta 50 s cada uno sin gente compartiendo) y recién ahí se pedía otra vez a la API. Ahora el
// play trae sus datos en la carrera y el teléfono saca el m3u8 A LA VEZ que las demás (~1 s): si las de arriba fallan,
// ya está listo. Sin cuenta ni límite. Por título: 1 pedido a su página de embed (si no vino el reproductor) + 1 a su
// reproductor (hasta 4 si toca un servidor con el certificado vencido). 0 a la API.
object Videoapi {
    // Sus enlaces «atados» (i=0.3) solo responden al mismo agente con que se abrió el reproductor
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36"
    private val PLAYER = Regex("^https://vimeos\\.net/embed-[\\w-]+\\.html")
    private val PLAYER_IN_EMBED = Regex("src=\"(https://vimeos\\.net/embed-[^\"]+)\"")
    private val M3U8 = Regex("https?://[^\\s\"']+\\.m3u8[^\\s\"']*")
    private const val PLAYER_REFERER = "https://videoapp.zip/"
    private const val TRIES = 4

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
            val (code, html) = get(player, PLAYER_REFERER)
            if (code != 200) { if (code in 400..499) return last; throw IOException("videoapi.la: reproductor HTTP $code") }
            val url = m3u8In(html) ?: return last // sin enlace: aún se procesa («El video se está procesando») o no está
            if (!URL(url).host.equals("p3.vimeos.zip", true)) return url // p3: tuvo el certificado vencido
            last = url
        }
        return last
    }

    private val CODE = Regex("^https://vimeos\\.net/embed-([\\w-]{4,64})\\.html")
    /** El código de Vimeos de su reproductor (para guardarlo en la API: REGLA 6). */
    fun codeOf(player: String): String? = CODE.find(player)?.groupValues?.get(1)

    /** La dirección de su reproductor dentro de la página de embed. */
    fun playerIn(html: String): String? = PLAYER_IN_EMBED.find(html)?.groupValues?.get(1)

    /** El m3u8 dentro de la página de su reproductor (viene con las barras escapadas). */
    fun m3u8In(html: String): String? = M3U8.find(html.replace("\\/", "/"))?.value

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
}
