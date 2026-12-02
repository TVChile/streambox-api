package dev.tvchile.app

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

// 02-12 (WALL·E en el celular: «Acceso gratuito en pausa» de Nuve+): el aviso viene en vez del video. Servidor de
// mentira (nunca Nuve+ de verdad: REGLA 4) que entrega la lista y después un aviso chico o una película.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NuvePausaTest {
    private lateinit var srv: ServerSocket
    @Volatile private var videoSize = 131_000L
    @Volatile private var streamName = "Nuve+ 1080p"
    private val dev = Nuve.Device(1080, true, true, false, false)

    @Before fun up() {
        Nuve.forget()
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!srv.isClosed) {
                val s = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use { sock ->
                        val head = sock.getInputStream().bufferedReader().let { r ->
                            generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        }
                        val path = head.firstOrNull()?.split(" ")?.getOrNull(1) ?: "/"
                        val out = sock.getOutputStream()
                        if (path.startsWith("/stream/")) {
                            val body = """{"streams":[{"name":"$streamName","url":"http://127.0.0.1:${srv.localPort}/v/peli.mp4"}]}""".toByteArray()
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(body)
                        } else {
                            out.write("HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp4\r\nContent-Range: bytes 0-0/$videoSize\r\nContent-Length: 1\r\nConnection: close\r\n\r\nx".toByteArray())
                        }
                        out.flush()
                    }
                }
            }
        }
    }

    @After fun down() { srv.close() }

    private fun info(id: String) = JSONObject().put("base", "http://127.0.0.1:${srv.localPort}").put("type", "movie").put("id", id)

    @Test fun avisoChicoNoSeReproduce() {
        videoSize = 131_000
        val e = runCatching { Nuve.video(info("tt0910970"), dev) }.exceptionOrNull()
        assertTrue("debía rechazarse: $e", e is Nuve.Rejected)
    }

    @Test fun avisoEnElNombreNoSeReproduce() {
        videoSize = 2_000_000_000
        streamName = "Acceso gratuito en pausa"
        val e = runCatching { Nuve.video(info("tt0910971"), dev) }.exceptionOrNull()
        assertTrue("debía rechazarse: $e", e is Nuve.Rejected)
    }

    @Test fun unaPeliculaSiSeReproduce() {
        videoSize = 2_000_000_000
        streamName = "Nuve+ 1080p"
        val v = Nuve.video(info("tt0910972"), dev)
        assertEquals("http://127.0.0.1:${srv.localPort}/v/peli.mp4", v.url)
    }
}
