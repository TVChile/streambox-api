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
        ra.start(); ra.onFirstFrame() // 1.9.272: el adelanto parte con la primera imagen
        try {
            assertTrue("bajó ${asked.size}", waitFor(40_000) { asked.size >= segs })
            assertTrue("lista ${ra.readyMs}", waitFor(5_000) { ra.readyMs >= segs * 4_000L })
            // Se ve el minuto 5. 15-12 (REGLA 8): con espacio, lo visto QUEDA en el disco (atrasar lejos sale del equipo)
            ra.progress(300_000, 300_000, segs * 4_000L)
            Thread.sleep(16_000) // pasa una revisión de lo de atrás (cada 15 s)
            assertTrue("lo visto sigue", VideoStart.cache(ctx).getCachedBytes(base + "s0.ts", 0, Long.MAX_VALUE) > 0)
            // Si falta espacio, lo de antes del minuto 3 se borra
            ReadAhead.testTight = true
            ra.progress(300_001, 300_001, segs * 4_000L)
            assertTrue(waitFor(20_000) { VideoStart.cache(ctx).getCachedBytes(base + "s0.ts", 0, Long.MAX_VALUE) <= 0 })
            assertTrue(VideoStart.cache(ctx).getCachedBytes(base + "s${segs - 1}.ts", 0, Long.MAX_VALUE) > 0)
        } finally { ra.stop(); ReadAhead.testTight = null }
    }

    // 29-12 (el usuario con «Zootopia 2»: «no se ve la precarga»): el reproductor leyó la lista de otra calidad antes de la que muestra
    @Test fun otraCalidadLeidaAntesNoFrenaLaBarra() {
        VideoStart.testUnmetered = true
        val base = "http://127.0.0.1:${server()}/"
        val ra = ReadAhead(ctx, base + "master.m3u8", true, emptyMap(), "ua")
        ra.onPlaylist(base + "720/v.m3u8", list(base + "720/")); ra.onPlaylist(base + "1080/v.m3u8", list(base + "1080/")); ra.onPlaylist(base + "aud/v.m3u8", list(base + "aud/"))
        ra.onPlaylist(base + "1080/v.m3u8", list(base + "1080/"))
        assertTrue(ra.onVariant(base + "1080/v.m3u8", listOf(base + "720/v.m3u8", base + "1080/v.m3u8")))
        ra.progress(0, 0, segs * 4_000L); ra.start(); ra.onFirstFrame()
        try {
            assertTrue("lista ${ra.readyMs}", waitFor(40_000) { ra.readyMs >= segs * 4_000L })
            assertTrue("no se baja la otra calidad", asked.none { it.startsWith("720/s") })
        } finally { ra.stop() }
    }

    // Con poco espacio se borra lo de otras películas y sigue bajando (antes se detenía del todo)
    @Test fun conPocoEspacioBorraLoDeOtrasYSigue() {
        VideoStart.testUnmetered = true; ReadAhead.testFree = 700L * 1024 * 1024
        val otra = "http://x/otra.ts"; val c = VideoStart.cache(ctx)
        val hole = c.startReadWrite(otra, 0, 100_000); val f = c.startFile(otra, 0, 100_000); f.writeBytes(ByteArray(100_000)); c.commitFile(f, 100_000); c.releaseHoleSpan(hole!!)
        val base = "http://127.0.0.1:${server()}/p/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua")
        ra.onPlaylist(base + "v.m3u8", list(base)); ra.progress(0, 0, segs * 4_000L); ra.start(); ra.onFirstFrame()
        try {
            assertTrue("bajó ${asked.size}", waitFor(40_000) { asked.size >= 75 })
            assertEquals(0L, c.getCachedBytes(otra, 0, Long.MAX_VALUE))
        } finally { ra.stop(); ReadAhead.testFree = null }
    }

    // 30-12 (TV box de Entel congelada): en un equipo débil, con 2 min listos, de a un trozo y descansando; igual baja todo
    @Test fun equipoDebilVaTranquiloPeroBajaTodo() {
        VideoStart.testUnmetered = true
        val base = "http://127.0.0.1:${server()}/d/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua").apply { testWeak = true; testMem = 10; testPace = 40.0 }
        ra.onPlaylist(base + "v.m3u8", list(base)); ra.progress(0, 20_000, segs * 4_000L); ra.start(); ra.onFirstFrame()
        try {
            assertTrue("listo ${ra.readyMs}", waitFor(40_000) { ra.readyMs >= 140_000L })
            var top = 0
            assertTrue("bajó ${asked.size}", waitFor(60_000) { if (ra.readyMs >= 180_000L) top = maxOf(top, ra.inflightCount); ra.readyMs >= segs * 4_000L })
            assertTrue("a la vez $top", top <= 1)
        } finally { ra.stop() }
    }

    // 01-01-2027 (TV box de Entel: «puse una película y comenzó con tirones, no por internet… sino por procesador»): en un equipo débil,
    // con 30 s por delante baja al doble de lo que se ve (no lo más rápido que dé el internet); si al video le falta, a toda marcha
    @Test fun equipoDebilNoBajaTodoDeGolpeAlPartir() {
        VideoStart.testUnmetered = true
        val base = "http://127.0.0.1:${server()}/g/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua").apply { testWeak = true; testMem = 10 }
        ra.onPlaylist(base + "v.m3u8", list(base)); ra.progress(0, 20_000, segs * 4_000L); ra.start(); ra.onFirstFrame()
        try {
            assertTrue("listo ${ra.readyMs}", waitFor(20_000) { ra.readyMs >= 32_000L })
            val antes = asked.size; Thread.sleep(6_000); val n = asked.size - antes
            assertTrue("en 6 s bajó $n trozos de 4 s", n in 1..7) // al doble: 12 s de video = 3 trozos
            ra.progress(20_000, 22_000, segs * 4_000L) // se quedó con poco: todo el internet
            val m = asked.size; assertTrue("no aceleró", waitFor(6_000) { asked.size - m >= 12 })
        } finally { ra.stop() }
    }

    // Con la memoria casi llena va de a poco, salvo que al video le falte
    @Test fun memoriaLlenaVaDeAPoco() {
        VideoStart.testUnmetered = true
        val base = "http://127.0.0.1:${server()}/l/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua").apply { testMem = 90 }
        ra.onPlaylist(base + "v.m3u8", list(base)); ra.progress(0, 20_000, segs * 4_000L); ra.onFirstFrame(); ra.start()
        try {
            Thread.sleep(5_000); assertTrue("${asked.size}", asked.size in 1..3)
            ra.progress(15_000, 20_000, segs * 4_000L)
            assertTrue("sigue", waitFor(15_000) { asked.size > 20 })
        } finally { ra.stop() }
    }

    @Test fun leeEnSuLugar() {
        val b = ByteArray(300_000) { (it * 7).toByte() }
        val r = { n: Long -> ParallelHttpDataSource.readCounted(b.inputStream(), n) }
        for (n in listOf(-1L, 300_000L, 200_000L, 400_000L)) assertTrue("$n", b.contentEquals(r(n)))
    }

    @Test fun conDatosMovilesSolo5Minutos() {
        VideoStart.testUnmetered = false
        val base = "http://127.0.0.1:${server()}/m/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua")
        ra.onPlaylist(base + "v.m3u8", list(base))
        ra.progress(0, 0, segs * 4_000L)
        ra.start(); ra.onFirstFrame() // 1.9.272: el adelanto parte con la primera imagen
        try {
            assertTrue(waitFor(40_000) { asked.size >= 75 }) // 5 min = 75 trozos de 4 s
            Thread.sleep(3_000)
            assertEquals(75, asked.size)
            assertFalse(asked.contains("m/s75.ts"))
        } finally { ra.stop() }
    }

    // 1.9.208: Nuve+ en modo tranquilo: nada mientras el reproductor baja; después, como mucho 3 min por delante
    // (nunca el video entero aunque haya wifi) y con el mismo agente. 12-12: de a 4 MB y solo con 30 s guardados en el
    // reproductor (antes 16 MB y desde el principio: le peleaba la conexión al reproductor al partir)
    @Test fun nuveTranquilo() {
        VideoStart.testUnmetered = true
        val total = 64L shl 20 // 64 MB = 10 min
        val ranges = Collections.synchronizedList(mutableListOf<String>())
        val agents = Collections.synchronizedSet(mutableSetOf<String>())
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val first = rd.readLine() ?: return@use
                        var range: String? = null
                        while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break
                            if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim()
                            if (l.startsWith("User-Agent:", true)) agents += l.substringAfter(':').trim() }
                        val out = so.getOutputStream()
                        if (first.startsWith("HEAD")) { out.write("HTTP/1.1 200 OK\r\nContent-Length: $total\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                        ranges += range ?: "todo"
                        val (a, b) = range!!.removePrefix("bytes=").split('-').let { it[0].toLong() to (it.getOrNull(1)?.toLongOrNull() ?: (total - 1)) }
                        out.write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $a-$b/$total\r\nContent-Length: ${b - a + 1}\r\nConnection: close\r\n\r\n".toByteArray())
                        val buf = ByteArray(64 * 1024); var n = b - a + 1
                        while (n > 0) { val k = minOf(n, buf.size.toLong()).toInt(); out.write(buf, 0, k); n -= k }
                    }
                }
            }
        }
        val url = "http://127.0.0.1:${srv.localPort}/nuve.mkv"
        val ra = ReadAhead(ctx, url, false, emptyMap(), "AgenteNuve", gentle = true)
        ra.progress(0, 0, 600_000L, loading = true)
        ra.start(); ra.onFirstFrame() // 1.9.272: el adelanto parte con la primera imagen
        try {
            Thread.sleep(5_000)
            assertTrue("bajó mientras el reproductor bajaba: $ranges", ranges.isEmpty())
            ra.progress(0, 10_000L, 600_000L, loading = false)
            Thread.sleep(4_000)
            assertTrue("bajó con solo 10 s guardados en el reproductor: $ranges", ranges.isEmpty())
            ra.progress(0, 40_000L, 600_000L, loading = false)
            assertTrue(waitFor(30_000) { ranges.size >= 4 })
            Thread.sleep(4_000)
            // Desde lo que ya tiene el reproductor (40 s ≈ 4,3 MB) hasta 3 min (≈ 19,2 MB), de a 4 MB; nunca más allá
            assertEquals(listOf("bytes=4194304-8388607", "bytes=8388608-12582911", "bytes=12582912-16777215", "bytes=16777216-20971519"), ranges.toList())
            assertEquals(setOf("AgenteNuve"), agents.toSet())
        } finally { ra.stop() }
    }

    // 12-12 (el usuario: «Nuve+ se pega mucho»): si el reproductor vuelve a necesitar video, el pedazo que bajaba el
    // adelanto se suelta YA (una sola conexión a la vez: REGLA 4)
    @Test fun nuveSueltaAlVolverABajar() {
        VideoStart.testUnmetered = true
        val total = 64L shl 20
        val started = java.util.concurrent.CountDownLatch(1)
        val cutAt = java.util.concurrent.atomic.AtomicLong(0)
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val first = rd.readLine() ?: return@use
                        var range: String? = null
                        while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim() }
                        val out = so.getOutputStream()
                        if (first.startsWith("HEAD")) { out.write("HTTP/1.1 200 OK\r\nContent-Length: $total\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                        val (a, b) = range!!.removePrefix("bytes=").split('-').let { it[0].toLong() to it[1].toLong() }
                        out.write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $a-$b/$total\r\nContent-Length: ${b - a + 1}\r\nConnection: close\r\n\r\n".toByteArray())
                        started.countDown()
                        // Lento: 32 KB cada 100 ms (4 MB en ~13 s)
                        val buf = ByteArray(32 * 1024); var n = b - a + 1
                        try { while (n > 0) { val k = minOf(n, buf.size.toLong()).toInt(); out.write(buf, 0, k); out.flush(); n -= k; Thread.sleep(100) } }
                        catch (_: java.io.IOException) { cutAt.compareAndSet(0, System.currentTimeMillis()) }
                    }
                }
            }
        }
        val ra = ReadAhead(ctx, "http://127.0.0.1:${srv.localPort}/nuve2.mkv", false, emptyMap(), "AgenteNuve", gentle = true)
        ra.progress(0, 40_000L, 600_000L, loading = false)
        ra.start(); ra.onFirstFrame()
        try {
            assertTrue("no empezó a bajar con 40 s guardados", started.await(20, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(500)
            val t = System.currentTimeMillis()
            ra.progress(0, 30_000L, 600_000L, loading = true) // el reproductor vuelve a bajar
            assertTrue("el adelanto no soltó la conexión", waitFor(5_000) { cutAt.get() > 0 })
            assertTrue("tardó ${cutAt.get() - t} ms en soltarla", cutAt.get() - t < 3_000)
        } finally { ra.stop() }
    }

    // 1.9.254 (el usuario: «se sigue pegando caleta»): con un servidor lento por conexión (Vidara), el adelanto baja
    // varios trozos a la vez
    @Test fun variosTrozosALaVez() {
        VideoStart.testUnmetered = true
        val now = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        rd.readLine() ?: return@use
                        while ((rd.readLine() ?: "").isNotEmpty()) { }
                        val n = now.incrementAndGet(); peak.accumulateAndGet(n) { a, b -> maxOf(a, b) }
                        Thread.sleep(400) // lento por conexión
                        val b = ByteArray(2000) { it.toByte() }
                        so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                        now.decrementAndGet()
                    }
                }
            }
        }
        val base = "http://127.0.0.1:${srv.localPort}/p/"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua")
        ra.onPlaylist(base + "v.m3u8", list(base))
        // 1.9.279: con POCO cargado en el reproductor (5 s), de a UN trozo: el internet queda para el que se necesita ya
        ra.progress(0, 5_000, segs * 4_000L)
        ra.start(); ra.onFirstFrame() // 1.9.272: el adelanto parte con la primera imagen
        try {
            Thread.sleep(3_000)
            assertEquals("con poco cargado, a la vez: ${peak.get()}", 1, peak.get())
            // Con margen (30 s cargados): varios a la vez, como siempre
            ra.progress(0, 30_000, segs * 4_000L)
            assertTrue("a la vez: ${peak.get()}", waitFor(15_000) { peak.get() >= 3 })
        } finally { ra.stop(); srv.close() }
    }

    // 1.9.282 (el usuario: «Gnula se pega»): servidor que limita cada conexión (como Vidara: ~1,5 Mb/s por conexión con
    // un video de 5 Mb/s). Con poco cargado igual se bajan varios trozos cercanos a la vez (de a uno no alcanzaba)
    @Test fun servidorLentoPorConexionBajaVariosCercanos() {
        VideoStart.testUnmetered = true
        val now = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.use { so ->
                            val rd = so.getInputStream().bufferedReader()
                            rd.readLine() ?: return@use
                            var range: String? = null
                            while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim() }
                            val n = now.incrementAndGet(); peak.accumulateAndGet(n) { a, b -> maxOf(a, b) }
                            val full = 100_000
                            val (a0, b0) = range?.removePrefix("bytes=")?.split('-')?.let { (it[0].toIntOrNull() ?: 0) to minOf(full - 1, it.getOrNull(1)?.toIntOrNull() ?: (full - 1)) } ?: (0 to full - 1)
                            val len = b0 - a0 + 1
                            val out = so.getOutputStream()
                            out.write((if (range != null) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $a0-$b0/$full\r\n" else "HTTP/1.1 200 OK\r\n").toByteArray())
                            out.write("Content-Length: $len\r\nConnection: close\r\n\r\n".toByteArray())
                            val chunk = ByteArray(len / 10 + 1)
                            var left = len
                            while (left > 0) { Thread.sleep(80); val k = minOf(left, chunk.size); out.write(chunk, 0, k); out.flush(); left -= k } // ~0,8 s por trozo
                            now.decrementAndGet()
                        }
                    }
                }
            }
        }
        val base = "http://127.0.0.1:${srv.localPort}/g/"
        // Trozos de 0,2 s de 100 KB: el video pide ~500 KB/s y una conexión da ~125 KB/s
        val m3u = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n" + (0 until 400).joinToString("") { "#EXTINF:0.2,\n${base}s$it.ts\n" } + "#EXT-X-ENDLIST\n"
        val ra = ReadAhead(ctx, base + "v.m3u8", true, emptyMap(), "ua")
        ra.onPlaylist(base + "v.m3u8", m3u)
        ra.progress(0, 5_000, 80_000)
        ra.start(); ra.onFirstFrame()
        try {
            assertTrue("con poco cargado y conexiones lentas, a la vez: ${peak.get()}", waitFor(10_000) { peak.get() >= 3 })
        } finally { ra.stop(); srv.close() }
    }
}
