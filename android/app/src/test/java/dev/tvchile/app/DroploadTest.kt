package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

// Dropload/SuperVideo (15-12, PlayLatinSRC): el m3u8 sale del script empaquetado, decodificado como texto
class DroploadTest {
    // Mismo formato que la página real (eval(function(p,a,c,k,e,d)…)), con un diccionario chico
    private val page = """<html><script>eval(function(p,a,c,k,e,d){return p}('8({9:[{0:"1://2.3.4/5.6?t=7"}]})',36,10,'file|https|r1|dropcdn|io|master|m3u8|abc|setup|sources'.split('|'),0,{}))</script></html>"""

    @Test
    fun sacaElM3u8DelScriptEmpaquetado() {
        assertEquals("setup({sources:[{file:\"https://r1.dropcdn.io/master.m3u8?t=abc\"}]})", Dropload.unpack(page))
        assertEquals("https://r1.dropcdn.io/master.m3u8?t=abc", Dropload.masterOf(page))
        assertNull(Dropload.masterOf("<html>nada</html>"))
    }

    @Test
    fun pideConElUserAgentYReconoceArchivoBorrado() {
        val seen = ArrayList<String>()
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!srv.isClosed) {
                val sock = try { srv.accept() } catch (_: Exception) { break }
                sock.use { so ->
                    val r = so.getInputStream().bufferedReader()
                    val first = r.readLine() ?: return@use
                    val h = HashMap<String, String>()
                    while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) h[l.substring(0, i).lowercase()] = l.substring(i + 1).trim() }
                    synchronized(seen) { seen.add(h["user-agent"] + " | " + h["referer"] + (h["accept-language"]?.let { " | idioma" } ?: "")) }
                    val body = (if (first.contains("borrado")) "<b>File is no longer available as it expired or has been deleted.</b>" else page).toByteArray()
                    so.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush()
                    }
                }
            }
        }
        try {
            Dropload.originOverride = "http://127.0.0.1:${srv.localPort}"
            val v = Dropload.resolve("dropload", "abc123", "UA-de-prueba")!!
            assertEquals("https://r1.dropcdn.io/master.m3u8?t=abc", v.url)
            assertTrue(v.headers["Referer"]!!.startsWith("http://127.0.0.1"))
            // 25-12: sin Accept-Language (con ella el enlace salía firmado para otras cabeceras y el video daba 403 siempre)
            assertEquals("UA-de-prueba | https://playlatinsrc.co/", seen[0])
            try { Dropload.resolve("dropload", "borrado", "x"); fail("debía decir que ya no está") } catch (_: Gnula.NotFound) {}
        } finally {
            Dropload.originOverride = null
            srv.close()
        }
    }
}
