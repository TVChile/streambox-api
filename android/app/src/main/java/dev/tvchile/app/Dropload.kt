package dev.tvchile.app

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// Dropload y SuperVideo (15-12, PlayLatinSRC): los dos sirven el MISMO archivo desde dropcdn.io (720p H.264). Su página
// (/e/<código>) trae el m3u8 dentro de un script empaquetado «eval(function(p,a,c,k,e,d)…)» que aquí se decodifica como
// TEXTO (nunca se ejecuta). El enlace va atado a quien lo saca (la API lo sacaba y aquí daba 403, como Vimeos: mismo
// programa de servidor), por eso se saca desde la casa, con el mismo User-Agent con que se reproduce, y se pide con el
// Referer del servidor. 1 pedido por play. Un archivo borrado dice «no longer available» → NotFound (la API lo olvida).
object Dropload {
    private val ORIGIN = mapOf("dropload" to "https://dr0pstream.com", "supervideo" to "https://superplayer.ws")
    // Se cambia solo en las pruebas (servidor local)
    internal var originOverride: String? = null
    private val PACKED = Regex("""\}\('([\s\S]*)',(\d+),(\d+),'([\s\S]*?)'\.split\('\|'\)""")
    private val WORD = Regex("""\b\w+\b""")
    private val FILE = Regex("""file\s*:\s*"(https://[^"]+\.m3u8[^"]*)"""")
    private val GONE = Regex("""no longer available|file (?:was )?(?:not found|deleted)|expired or has been deleted""", RegexOption.IGNORE_CASE)
    private const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

    class Video(val url: String, val headers: Map<String, String>)

    /** El texto del script empaquetado, decodificado (sin ejecutarlo). "" si no hay. */
    fun unpack(html: String): String {
        val m = PACKED.find(html) ?: return ""
        val p = m.groupValues[1]
        val a = m.groupValues[2].toInt()
        val n = m.groupValues[3].toInt()
        val k = m.groupValues[4].split('|')
        if (a !in 2..62 || n > 20000) return ""
        fun b(x: Int): String = (if (x >= a) b(x / a) else "") + DIGITS[x % a]
        val dic = HashMap<String, String>(n * 2)
        for (i in 0 until n) { val key = b(i); dic[key] = k.getOrNull(i)?.ifEmpty { null } ?: key }
        return WORD.replace(p) { dic[it.value] ?: it.value }
    }

    fun masterOf(html: String): String? = FILE.find(unpack(html).ifEmpty { html })?.groupValues?.get(1)

    /** El video del código en ese servidor; null si la página no lo trae. NotFound si el archivo ya no existe. */
    fun resolve(host: String, code: String, ua: String): Video? {
        val origin = originOverride ?: ORIGIN[host] ?: return null
        val c = URL("$origin/e/$code").openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", ua)
        c.setRequestProperty("Referer", "https://playlatinsrc.co/")
        // 25-12: SIN Accept-Language. El servidor firma el enlace con las cabeceras de quien pide la página: con esta
        // cabecera aquí y sin ella al pedir el video (el reproductor no la manda), respondía 403 SIEMPRE
        try {
            val status = c.responseCode
            if (status == 404) throw Gnula.NotFound("$host: ya no está")
            if (status != 200) throw IOException("$host HTTP $status")
            val html = c.inputStream.bufferedReader().use { it.readText() }
            if (GONE.containsMatchIn(html)) throw Gnula.NotFound("$host: ya no está")
            val url = masterOf(html) ?: return null
            SideSubs.put(url, SideSubs.inPage(html, "$origin/"))
            return Video(url, mapOf("Referer" to "$origin/"))
        } finally {
            c.disconnect()
        }
    }
}
