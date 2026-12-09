package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking

// Canales page:<url>: el m3u8 se busca en el HTML de la página (camino rápido, sin abrir la ventana escondida)
class LiveResolveTest {
    // diferencia.cl (09-11): Playerjs deja la dirección dentro de JSON con las barras escapadas; antes no se encontraba
    @Test fun barrasEscapadasDePlayerjs() {
        val html = """<script>var p = new Playerjs({"file":"https:\/\/video.radiofm.cl\/memfs\/674b2d4f.m3u8","id":"x"});</script>"""
        assertEquals("https://video.radiofm.cl/memfs/674b2d4f.m3u8", LiveResolve.findM3u8(html))
    }

    @Test fun direccionNormalConParametros() {
        val html = """<video src="https://cdn.ejemplo.cl/live/canal.m3u8?token=abc&amp;t=1"></video>"""
        assertEquals("https://cdn.ejemplo.cl/live/canal.m3u8?token=abc&t=1", LiveResolve.findM3u8(html))
    }

    @Test fun sinM3u8() {
        assertEquals(null, LiveResolve.findM3u8("""<a href="https://ejemplo.cl/pagina.html">x</a>"""))
    }

    // TV+ (09-12): la página del reproductor (rudo.video) trae primero un m3u8 de adorno que responde vacío y después
    // el de verdad; antes la app tomaba el primero, el reproductor fallaba («no empieza con #EXTM3U») y el canal se
    // iba siempre al respaldo sin guardar nunca el enlace. Ahora gana el primero que de verdad es una lista.
    @Test fun saltaElM3u8DeAdornoVacio() {
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${srv.localPort}"
        val pages = mapOf(
            "/pagina" to ("text/html" to """<iframe src="$base/player"></iframe>"""),
            "/player" to ("text/html" to """<video><source src="$base/adorno.m3u8"></video><script>var u='$base/real/playlist.m3u8?did=';</script>"""),
            "/adorno.m3u8" to ("application/vnd.apple.mpegurl" to ""),
            "/real/playlist.m3u8" to ("application/vnd.apple.mpegurl" to "#EXTM3U\n#EXT-X-VERSION:3\n"),
        )
        thread(isDaemon = true) {
            while (!srv.isClosed) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { sock.use { s ->
                    val line = s.getInputStream().bufferedReader().readLine() ?: return@use
                    val path = line.split(" ")[1].substringBefore('?')
                    val (type, body) = pages[path] ?: ("text/plain" to "")
                    val b = body.toByteArray()
                    s.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(b); flush()
                    }
                } }
            }
        }
        try {
            assertEquals("$base/real/playlist.m3u8?did=", runBlocking { LiveResolve.resolveHttpOnly("$base/pagina") })
        } finally { srv.close() }
    }
}
