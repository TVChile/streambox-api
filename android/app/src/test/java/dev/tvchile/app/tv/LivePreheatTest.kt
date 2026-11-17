package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

// 1.9.183: precarga liviana del zapping (prueba). Elige la lista de mejor calidad y mantiene caliente el canal
// siguiente pidiendo la lista principal y esa lista; al parar, deja de pedir.
class LivePreheatTest {
    @Test fun eligeLaVarianteDeMasCalidad() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nbajo/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080\nalto/index.m3u8\n"
        assertEquals("https://x.cl/canal/alto/index.m3u8", LivePreheat.variant("https://x.cl/canal/master.m3u8", master))
        assertNull(LivePreheat.variant("https://x.cl/a.m3u8", "#EXTM3U\n#EXTINF:6,\nseg1.ts\n"))
    }

    @Test fun mantieneCalienteYPara() {
        val seen = ConcurrentHashMap<String, Int>()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread {
            try { while (true) { val s = server.accept(); Thread {
                try {
                    s.getInputStream().bufferedReader().let { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            val path = line.split(' ').getOrNull(1) ?: break
                            while (r.readLine()?.isNotEmpty() == true) {}
                            seen.merge(path, 1, Int::plus)
                            val body = if (path.endsWith("master.m3u8")) "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000\nalto.m3u8\n" else "#EXTM3U\n#EXTINF:6,\nseg.ts\n"
                            s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray()); s.getOutputStream().flush()
                        }
                    }
                } catch (_: Exception) {} }.start() } } catch (_: Exception) {}
        }.start()
        try {
            val url = "http://127.0.0.1:${server.localPort}/master.m3u8"
            LivePreheat.warm(url, "prueba", emptyMap())
            assertTrue(LivePreheat.isWarm(url))
            val until = System.currentTimeMillis() + 5000
            while (seen["/alto.m3u8"] == null && System.currentTimeMillis() < until) Thread.sleep(50)
            assertEquals(1, seen["/master.m3u8"]); assertEquals(1, seen["/alto.m3u8"])
            LivePreheat.stop()
            assertTrue(!LivePreheat.isWarm(url))
        } finally { LivePreheat.stop(); server.close() }
    }
}
