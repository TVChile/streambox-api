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
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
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
    // 1.9.349 (el usuario: «hay canales que abren lentos»): varios canales calientes a la vez (los dos vecinos y el que
    // se marca con números) y su lista principal queda lista para el reproductor (LiveMaster); con redirección, no
    @Test fun variosCalientesYListaParaElReproductor() {
        val seen = ConcurrentHashMap<String, Int>()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        Thread {
            try { while (true) { val s = server.accept(); Thread {
                try {
                    s.getInputStream().bufferedReader().let { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            val path = line.split(' ').getOrNull(1) ?: break
                            while (r.readLine()?.isNotEmpty() == true) {}
                            seen.merge(path, 1, Int::plus)
                            val out = s.getOutputStream()
                            if (path == "/r/master.m3u8") {
                                out.write("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/a/master.m3u8\r\nContent-Length: 0\r\n\r\n".toByteArray())
                            } else {
                                val body = if (path.endsWith("master.m3u8")) "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000\nalto.m3u8\n" else "#EXTM3U\n#EXTINF:6,\nseg.ts\n"
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
                            }
                            out.flush()
                        }
                    }
                } catch (_: Exception) {} }.start() } } catch (_: Exception) {}
        }.start()
        try {
            val a = "http://127.0.0.1:$port/a/master.m3u8"
            val b = "http://127.0.0.1:$port/b/master.m3u8"
            val r = "http://127.0.0.1:$port/r/master.m3u8"
            LivePreheat.warm(listOf(LivePreheat.Spec(a, "prueba", emptyMap()), LivePreheat.Spec(b, "prueba", emptyMap())))
            LivePreheat.add(LivePreheat.Spec(r, "prueba", emptyMap())) // el marcado con números no suelta a los vecinos
            assertTrue(LivePreheat.isWarm(a) && LivePreheat.isWarm(b) && LivePreheat.isWarm(r))
            val until = System.currentTimeMillis() + 5000
            while ((seen["/a/alto.m3u8"] == null || seen["/b/alto.m3u8"] == null || !LiveMaster.has(a) || !LiveMaster.has(b)) && System.currentTimeMillis() < until) Thread.sleep(50)
            assertTrue("la lista de A no quedó lista", LiveMaster.has(a))
            assertTrue("la lista de B no quedó lista", LiveMaster.has(b))
            assertTrue("con redirección no se debe entregar", !LiveMaster.has(r))
            // Ya no hacen falta: dejan de calentarse
            LivePreheat.warm(listOf(LivePreheat.Spec(b, "prueba", emptyMap())))
            assertTrue(!LivePreheat.isWarm(a) && LivePreheat.isWarm(b) && !LivePreheat.isWarm(r))
            LiveMaster.forget(a); assertTrue(!LiveMaster.has(a))
        } finally { LivePreheat.stop(); server.close() }
    }

    // 25-12 (el usuario: «marca Canales temporalmente sin señal siendo que se estaba reproduciendo bien»): un canal cuya
    // dirección ES el video y no termina nunca (Los Simpson, Futurama, El Chavo: .flv) no se baja a la memoria
    @Test fun videoSinFinNoSeBajaALaMemoria() {
        val sent = java.util.concurrent.atomic.AtomicLong(0)
        val conns = java.util.concurrent.atomic.AtomicInteger(0)
        val open = java.util.concurrent.atomic.AtomicInteger(0)
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread {
            try { while (true) { val s = server.accept(); Thread {
                conns.incrementAndGet(); open.incrementAndGet()
                try { s.use {
                    s.sendBufferSize = 64 * 1024
                    val r = s.getInputStream().bufferedReader(); while (r.readLine()?.isNotEmpty() == true) {}
                    val o = s.getOutputStream()
                    o.write("HTTP/1.1 200 OK\r\nContent-Type: video/x-flv\r\nConnection: close\r\n\r\nFLV".toByteArray())
                    val b = ByteArray(32 * 1024) { 7 }
                    while (true) { o.write(b); o.flush(); sent.addAndGet(b.size.toLong()); Thread.sleep(5) } // ~6 MB por segundo
                } } catch (_: Exception) {} finally { open.decrementAndGet() } }.start() } } catch (_: Exception) {}
        }.start()
        val base = "http://127.0.0.1:${server.localPort}"
        try {
            // Por el nombre ya se sabe que es un video: ni se conecta
            LivePreheat.warm(listOf(LivePreheat.Spec("$base/play/live_futurama_mania_.flv?", "prueba", emptyMap())))
            LivePreheat.add(LivePreheat.Spec("$base/play/chavo.flv", "prueba", emptyMap()))
            Thread.sleep(600)
            assertEquals("se conectó a un video sin fin", 0, conns.get())
            // Por el nombre no se sabe: se corta apenas llega y no se insiste
            val u = "$base/canal"
            LivePreheat.warm(listOf(LivePreheat.Spec(u, "prueba", emptyMap())))
            val until = System.currentTimeMillis() + 5000
            while ((conns.get() == 0 || open.get() > 0 || LivePreheat.isWarm(u)) && System.currentTimeMillis() < until) Thread.sleep(50)
            assertEquals(1, conns.get())
            assertEquals("sigue bajando el video", 0, open.get())
            assertTrue("bajó ${sent.get()} bytes", sent.get() < 8L * 1024 * 1024)
            assertTrue(!LivePreheat.isWarm(u))
        } finally { LivePreheat.stop(); server.close() }
    }
}
