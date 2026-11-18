package dev.tvchile.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

// 1.9.207 (pedido del usuario: «como YouTube… incluso puede cargar todo el video»): con wifi baja el video entero,
// con datos móviles 5 min; la 2.ª barra (readyMs) dice hasta dónde está bajado; lo visto hace más de 2 min se borra
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAheadTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val asked: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val segs = 120 // 120 trozos de 4 s = 8 min

    private fun server(): Int {
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val path = (rd.readLine() ?: return@use).split(" ")[1].trimStart('/')
                        while ((rd.readLine() ?: "").isNotEmpty()) { }
                        asked += path
                        val b = ByteArray(2000) { it.toByte() }
                        so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        return srv.localPort
    }

    private fun list(base: String) = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n" + (0 until segs).joinToString("") { "#EXTINF:4.0,\n${base}s$it.ts\n" } + "#EXT-X-ENDLIST\n"

    private fun waitFor(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ok()) return true; Thread.sleep(100) }
        return ok()
    }

    @After fun fin() { VideoStart.testUnmetered = null }

    @Test fun conWifiBajaElVideoEntero() {
        VideoStart.testUnmetered = true
        val base = "http://127.0.0.1:${server()}/w/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua")
        ra.onPlaylist(base + "v.m3u8", list(base))
        ra.progress(0, 0, segs * 4_000L)
        ra.start()
        try {
            assertTrue("bajó ${asked.size}", waitFor(40_000) { asked.size >= segs })
            assertTrue("lista ${ra.readyMs}", waitFor(5_000) { ra.readyMs >= segs * 4_000L })
            // Se ve el minuto 5: lo de antes del minuto 3 se borra del caché
            ra.progress(300_000, 300_000, segs * 4_000L)
            assertTrue(waitFor(20_000) { VideoStart.cache(ctx).getCachedBytes(base + "s0.ts", 0, Long.MAX_VALUE) <= 0 })
            assertTrue(VideoStart.cache(ctx).getCachedBytes(base + "s${segs - 1}.ts", 0, Long.MAX_VALUE) > 0)
        } finally { ra.stop() }
    }

    @Test fun conDatosMovilesSolo5Minutos() {
        VideoStart.testUnmetered = false
        val base = "http://127.0.0.1:${server()}/m/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua")
        ra.onPlaylist(base + "v.m3u8", list(base))
        ra.progress(0, 0, segs * 4_000L)
        ra.start()
        try {
            assertTrue(waitFor(40_000) { asked.size >= 75 }) // 5 min = 75 trozos de 4 s
            Thread.sleep(3_000)
            assertEquals(75, asked.size)
            assertFalse(asked.contains("m/s75.ts"))
        } finally { ra.stop() }
    }
}
