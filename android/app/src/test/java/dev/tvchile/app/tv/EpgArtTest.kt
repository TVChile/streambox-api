package dev.tvchile.app.tv

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

// Imágenes del recuadro de arriba (11-11): se bajan una vez, quedan recortadas al tamaño del recuadro y después salen
// al instante (sin red); las que fallan se marcan; las redirecciones de http se siguen.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class EpgArtTest {
    private lateinit var server: ServerSocket
    private var port = 0
    private val hits = AtomicInteger()
    private lateinit var jpg: ByteArray

    @Before fun up() {
        val b = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        jpg = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); port = server.localPort
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val rd = s.getInputStream().bufferedReader()
                        val path = rd.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break }
                        val out = s.getOutputStream()
                        when {
                            path.startsWith("/img") -> { hits.incrementAndGet(); out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpg.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(jpg) }
                            path.startsWith("/r") -> out.write("HTTP/1.1 302 Found\r\nLocation: /img-redir\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            else -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
    }
    @After fun down() { server.close() }

    private fun until(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10000
        while (!what() && System.currentTimeMillis() < end) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
    }

    @Test fun seBajaUnaVezYSaleAlInstante() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>()
        val u = "http://127.0.0.1:$port/img1.jpg"; val r = "http://127.0.0.1:$port/r1"; val bad = "http://127.0.0.1:$port/nada.jpg"
        EpgArt.prefetch(c, listOf(u, r, bad))
        until { EpgArt.has(u) && EpgArt.has(r) && EpgArt.failed(bad) }
        val b = EpgArt.get(u)
        assertNotNull(b)
        val d = c.resources.displayMetrics.density
        assertEquals((300 * d).toInt(), b!!.width) // ya al tamaño del recuadro (recortada al centro)
        assertEquals((169 * d).toInt(), b.height)
        assertTrue("redirección", EpgArt.has(r))
        assertTrue("404 marcada", EpgArt.failed(bad))
        val n = hits.get()
        EpgArt.prefetch(c, listOf(u, r)) // ya guardadas: no se vuelven a pedir
        var called = false
        EpgArt.fetchNow(u) { called = true }
        until { called }
        Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(called)
        assertEquals(n, hits.get())
    }
}
