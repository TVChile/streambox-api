package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.robolectric.RobolectricTestRunner

// StreamWish y Voe (15-12, embed69): el video sale de la página, decodificada como texto (nunca se ejecuta nada)
@RunWith(RobolectricTestRunner::class)
class EmbedHostsTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test
    fun streamwishDeUnaPaginaReal() {
        // Página real de hanerix.com (espejo de StreamWish) guardada el 15-12: script empaquetado con `var links`
        val urls = EmbedHosts.streamwishLinks(res("embed69/streamwish.html"), "https://hanerix.com")
        // hls4 (en el mismo espejo) primero y después hls2 (su servidor de video, con el código)
        assertTrue(urls.toString(), urls[0].startsWith("https://hanerix.com/stream/") && urls[0].contains("master.m3u8"))
        assertTrue(urls.toString(), urls.any { it.contains("master.m3u8") && it.contains("2o88z0ec7fqi") })
    }

    @Test
    fun streamwishConDireccionRelativa() {
        val html = """<script>var links={"hls4":"/stream/abc/master.m3u8"};</script>"""
        assertEquals("https://hanerix.com/stream/abc/master.m3u8", EmbedHosts.streamwishIn(html, "https://hanerix.com"))
        assertNull(EmbedHosts.streamwishIn("<html>Page is loading, please wait...</html>", "https://hglink.to"))
    }

    @Test
    fun streamwishTodasLasListas() {
        // 15-12 (Watchmen): la página trae varias listas; se prueban todas (hls4 en el espejo, hls2, hls3 «master.txt»)
        val html = """<script>var links={"hls3":"https://b.cyou/x/hls3/01/abc_,l,n,.urlset/master.txt","hls2":"https://a.premilkyway.com/hls2/01/abc_,l,n,.urlset/master.m3u8?t=1","hls4":"/stream/abc/master.m3u8"};</script>"""
        assertEquals(listOf(
            "https://hanerix.com/stream/abc/master.m3u8",
            "https://a.premilkyway.com/hls2/01/abc_,l,n,.urlset/master.m3u8?t=1",
            "https://b.cyou/x/hls3/01/abc_,l,n,.urlset/master.txt",
        ), EmbedHosts.streamwishLinks(html, "https://hanerix.com"))
    }

    // Servidor local: /lenta no contesta nunca, /mala da 502, /buena entrega la lista tras 0,3 s
    private fun servidor(): ServerSocket {
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!srv.isClosed) {
                val sock = try { srv.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) {
                    sock.use { so ->
                        val r = so.getInputStream().bufferedReader()
                        val first = r.readLine() ?: return@use
                        while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                        val out = so.getOutputStream()
                        when {
                            first.contains("/lenta") -> Thread.sleep(30_000)
                            first.contains("/mala") -> out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            else -> {
                                Thread.sleep(300)
                                val b = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nindex.m3u8\n".toByteArray()
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(b)
                            }
                        }
                        out.flush()
                    }
                }
            }
        }
        return srv
    }

    @Test
    fun streamwishUsaLaPrimeraListaQueContesta() {
        val srv = servidor()
        try {
            val base = "http://127.0.0.1:${srv.localPort}"
            val t0 = System.nanoTime()
            val (url, _) = EmbedHosts.firstWorking(listOf("$base/lenta/master.m3u8", "$base/mala/master.m3u8", "$base/buena/master.m3u8"), emptyMap(), "UA")
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertEquals("$base/buena/master.m3u8", url)
            assertTrue("no esperó a la lenta ($ms ms)", ms < 4000)
            // El reproductor no la vuelve a pedir: queda en memoria
            assertTrue(MasterMemo.peek(url!!)!!.startsWith("#EXTM3U"))
            // Si ninguna sirve, dice por qué falló cada una
            val (none, why) = EmbedHosts.firstWorking(listOf("$base/mala/master.m3u8"), emptyMap(), "UA")
            assertNull(none)
            assertTrue(why, why.contains("HTTP 502"))
        } finally { srv.close() }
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
