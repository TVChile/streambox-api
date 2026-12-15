package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// StreamWish y Voe (15-12, embed69): el video sale de la página, decodificada como texto (nunca se ejecuta nada)
@RunWith(RobolectricTestRunner::class)
class EmbedHostsTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test
    fun streamwishDeUnaPaginaReal() {
        // Página real de hanerix.com (espejo de StreamWish) guardada el 15-12: script empaquetado con `var links`
        val url = EmbedHosts.streamwishIn(res("embed69/streamwish.html"), "https://hanerix.com")
        assertTrue(url, url!!.startsWith("https://") && url.contains("master.m3u8") && url.contains("2o88z0ec7fqi"))
    }

    @Test
    fun streamwishConDireccionRelativa() {
        val html = """<script>var links={"hls4":"/stream/abc/master.m3u8"};</script>"""
        assertEquals("https://hanerix.com/stream/abc/master.m3u8", EmbedHosts.streamwishIn(html, "https://hanerix.com"))
        assertNull(EmbedHosts.streamwishIn("<html>Page is loading, please wait...</html>", "https://hglink.to"))
    }

    // Cifra como Voe: JSON → base64 → al revés → +3 a cada letra → base64 → ruido → rot13
    private fun voeEncode(json: String): String {
        val b1 = android.util.Base64.encodeToString(json.toByteArray(), android.util.Base64.NO_WRAP)
        val shifted = b1.reversed().map { (it.code + 3).toChar() }.joinToString("")
        val b2 = android.util.Base64.encodeToString(shifted.toByteArray(Charsets.ISO_8859_1), android.util.Base64.NO_WRAP)
        val noisy = b2.substring(0, 4) + "@$" + b2.substring(4, 9) + "^^" + b2.substring(9)
        return noisy.map { ch ->
            when (ch) {
                in 'a'..'z' -> 'a' + (ch - 'a' + 13) % 26
                in 'A'..'Z' -> 'A' + (ch - 'A' + 13) % 26
                else -> ch
            }
        }.joinToString("")
    }

    @Test
    fun voeDescifraElJson() {
        val enc = voeEncode("""{"source":"https://cdn.voe-video.net/engine/hls2/01/abc/master.m3u8?t=xyz"}""")
        val html = """<html><script type="application/json">["$enc"]</script></html>"""
        assertEquals("https://cdn.voe-video.net/engine/hls2/01/abc/master.m3u8?t=xyz", EmbedHosts.voeIn(html))
        assertNull(EmbedHosts.voeIn("<html>DDoS-Guard</html>"))
    }
}
