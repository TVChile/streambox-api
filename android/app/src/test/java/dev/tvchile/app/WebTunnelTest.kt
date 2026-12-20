package dev.tvchile.app

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

// 20-12 (1.9.497, «One Piece la última temporada no carga»): el túnel por el que sale la ventana escondida cuando el
// proveedor bloquea el sitio de Filemoon. Solo hace el CONNECT y pasa los bytes tal cual (la conexión segura sigue siendo
// del navegador). Servidores locales: no sale a internet
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebTunnelTest {
    private var echo: ServerSocket? = null

    @After fun after() {
        WebTunnel.stop()
        WebTunnel.onHost = null
        runCatching { echo?.close() }
    }

    /** Un «servidor» que devuelve todo lo que recibe. */
    private fun echoServer(): Int {
        val ss = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        echo = ss
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching { s.use { val buf = ByteArray(8192); while (true) { val n = s.getInputStream().read(buf); if (n < 0) break; s.getOutputStream().write(buf, 0, n) } } }
                }
            }
        }
        return ss.localPort
    }

    private fun statusLine(inp: InputStream): String = WebTunnel.readHead(inp)?.substringBefore("\r\n") ?: ""

    @Test fun conectaYPasaLosBytesTalCual() {
        val target = echoServer()
        val seen = CopyOnWriteArrayList<String>()
        WebTunnel.onHost = { h, enc -> seen += "$h|$enc" }
        val port = WebTunnel.start()
        Socket("127.0.0.1", port).use { c ->
            c.soTimeout = 5000
            c.getOutputStream().write("CONNECT 127.0.0.1:$target HTTP/1.1\r\nHost: 127.0.0.1:$target\r\nProxy-Connection: keep-alive\r\n\r\n".toByteArray())
            assertEquals("HTTP/1.1 200 Connection Established", statusLine(c.getInputStream()))
            // Lo que va después (en la app, la conexión segura del navegador) pasa tal cual, en los dos sentidos
            val data = ByteArray(300_000) { (it * 31 % 256).toByte() }
            thread(isDaemon = true) { c.getOutputStream().write(data); c.getOutputStream().flush() }
            val back = ByteArray(data.size)
            DataInputStream(c.getInputStream()).readFully(back)
            assertArrayEquals(data, back)
        }
        assertEquals(listOf("127.0.0.1|false"), seen.toList())
    }

    @Test fun soloConnect() {
        val port = WebTunnel.start()
        Socket("127.0.0.1", port).use { c ->
            c.soTimeout = 5000
            c.getOutputStream().write("GET http://ejemplo.com/ HTTP/1.1\r\nHost: ejemplo.com\r\n\r\n".toByteArray())
            assertTrue(statusLine(c.getInputStream()).startsWith("HTTP/1.1 405"))
        }
    }

    @Test fun sitioQueNoContestaDa502() {
        val closed = ServerSocket(0).let { val p = it.localPort; it.close(); p }
        val port = WebTunnel.start()
        Socket("127.0.0.1", port).use { c ->
            c.soTimeout = 15000
            c.getOutputStream().write("CONNECT 127.0.0.1:$closed HTTP/1.1\r\n\r\n".toByteArray())
            assertTrue(statusLine(c.getInputStream()).startsWith("HTTP/1.1 502"))
        }
    }

    @Test fun alApagarSeCortaLoAbierto() {
        val target = echoServer()
        val port = WebTunnel.start()
        Socket("127.0.0.1", port).use { c ->
            c.soTimeout = 5000
            c.getOutputStream().write("CONNECT 127.0.0.1:$target HTTP/1.1\r\n\r\n".toByteArray())
            assertEquals("HTTP/1.1 200 Connection Established", statusLine(c.getInputStream()))
            WebTunnel.stop()
            val r = runCatching { c.getInputStream().read() }.getOrDefault(-1)
            assertEquals(-1, r)
        }
        // Se puede volver a encender (otra ventana más tarde)
        assertTrue(WebTunnel.start() > 0)
    }

    @Test fun leeElSitioYElPuerto() {
        assertEquals("bysedikamoum.com" to 443, WebTunnel.authority("bysedikamoum.com:443"))
        assertEquals("bysedikamoum.com" to 443, WebTunnel.authority("bysedikamoum.com"))
        assertEquals("::1" to 8443, WebTunnel.authority("[::1]:8443"))
        assertNull(WebTunnel.authority("bysedikamoum.com:x"))
        assertNull(WebTunnel.authority(":443"))
    }
}
