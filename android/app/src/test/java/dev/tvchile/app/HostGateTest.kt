package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// 29-12 (One Piece en mp4upload: 22 rechazos 403, «disco 0» y trabadas de hasta 32 s): un servidor que rechaza cuando le
// abren demasiadas conexiones. El reproductor y el adelanto se ponen de acuerdo (HostGate) y ninguno se queda sin video
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HostGateTest {
    private val body = ByteArray(12 * 1024 * 1024 + 321) { ((it * 31L + it / 251) % 251).toByte() }
    private val now = AtomicInteger(); private val max = AtomicInteger(); private val denied = AtomicInteger(); private val served = AtomicInteger()
    @Volatile private var allow = 3
    @Volatile private var expired = false
    private val rate = 700_000 // bytes/s por conexión (5,6 Mb/s, como el reporte)
    private val s = ServerSocket(0, 100, InetAddress.getByName("127.0.0.1"))
    private val url get() = "http://127.0.0.1:${s.localPort}/video.mp4"

    @Before fun up() {
        HostGate.forget(); ParallelFileDataSource.forget(); ParallelHttpDataSource.forgetWide(); FileParts.clearAll()
        thread(isDaemon = true) { while (true) { val so = runCatching { s.accept() }.getOrNull() ?: break
            thread(isDaemon = true) { runCatching { so.use {
                val rd = it.getInputStream().bufferedReader(); rd.readLine() ?: return@use
                var range = "0-"
                while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter("bytes=").trim() }
                val out = it.getOutputStream()
                val n = now.incrementAndGet()
                try {
                    if (expired || n > allow) { denied.incrementAndGet(); out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                    max.accumulateAndGet(n) { a, b -> maxOf(a, b) }; served.incrementAndGet()
                    Thread.sleep(80)
                    val a = range.substringBefore('-').toInt(); val b = minOf(range.substringAfter('-').toIntOrNull() ?: Int.MAX_VALUE, body.size - 1)
                    out.write("HTTP/1.1 206 P\r\nContent-Length: ${b - a + 1}\r\nContent-Range: bytes $a-$b/${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    var p = a; val step = rate / 20
                    while (p <= b) { val k = minOf(step, b - p + 1); out.write(body, p, k); out.flush(); p += k; Thread.sleep(50) }
                } finally { now.decrementAndGet() }
            } } } } }
    }
    @After fun down() { s.close(); HostGate.forget(); FileParts.clearAll(); VideoStart.testUnmetered = null }

    private fun ds() = ParallelFileDataSource("t", emptyMap(), Executors.newFixedThreadPool(2), OkDataSource.Factory().setGate(0).createDataSource())
    private fun all(d: ParallelFileDataSource, from: Long = 0): ByteArray {
        d.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(from).build())
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(32 * 1024)
        while (true) { val n = d.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
        d.close(); return out.toByteArray()
    }

    @Test fun demasiadasConexionesNoLlegaAlReproductor() {
        val t0 = System.currentTimeMillis()
        assertArrayEquals(body, all(ds())) // sin ningún error aunque el servidor rechazó
        val ms = System.currentTimeMillis() - t0
        println("con tope: $ms ms, rechazos ${denied.get()}, a la vez ${max.get()}, tope ${HostGate.limit("127.0.0.1")}")
        assertTrue(denied.get() > 0)
        assertTrue("aprendió el tope (${HostGate.limit("127.0.0.1")})", HostGate.limit("127.0.0.1") in 1..4)
        assertTrue("$ms", ms < 20_000) // por una sola conexión, 17 s
    }

    @Test fun reproductorYAdelantoALaVez() {
        VideoStart.testUnmetered = true
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ra = ReadAhead(ctx, url, false, emptyMap(), "t")
        ra.progress(0, 30_000, 600_000L); ra.start(); ra.onFirstFrame()
        try {
            assertArrayEquals(body, all(ds()))
            val end = System.currentTimeMillis() + 40_000
            while (System.currentTimeMillis() < end && VideoStart.cache(ctx).getCachedBytes(url, 0, body.size.toLong()) < body.size - 4 * 1024 * 1024) Thread.sleep(100)
            val got = VideoStart.cache(ctx).getCachedBytes(url, 0, body.size.toLong())
            println("adelanto en el disco: ${got / 1024} KB, rechazos ${denied.get()}, servidos ${served.get()}, tope ${HostGate.limit("127.0.0.1")}")
            assertTrue("el adelanto no se rinde ($got)", got >= body.size - 4 * 1024 * 1024)
        } finally { ra.stop() }
    }

    // 01-01-2027: equipo lento con la película andando: pocas a la vez aunque el servidor acepte muchas, y llega todo igual
    @Test fun conElVideoAndandoAbrePocas() {
        allow = 20; HostGate.ease = 3; HostGate.easeTtl = 60_000
        val d = ds()
        assertArrayEquals(body, all(d)); d.close(); assertEquals(0, denied.get())
        // El reproductor, hasta 3; el adelanto, solo si van menos de 2; al soltarse el ritmo entran todos
        val h = "v.example.com"; val mine = List(3) { HostGate.acquire(h, 0) }
        val more = AtomicInteger(); val t = listOf(0, 1).map { p -> thread(isDaemon = true) { HostGate.acquire(h, p); more.incrementAndGet() } }
        Thread.sleep(700); assertEquals("entró uno de más", 0, more.get())
        HostGate.release(mine[0]); Thread.sleep(700); assertEquals("el del reproductor entra; el adelanto espera", 1, more.get())
        HostGate.ease = HostGate.FREE; t.forEach { it.join(2_000) }; assertEquals(2, more.get())
    }

    @Test fun enlaceVencidoSeAvisaPronto() {
        ds().let { d -> d.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(0).build()); d.read(ByteArray(1000), 0, 1000); d.close() }
        FileParts.clearAll(); Thread.sleep(1500)
        val before = HostGate.limit("127.0.0.1")
        expired = true
        val t0 = System.currentTimeMillis()
        val e = runCatching { all(ds(), 1_000_000) }.exceptionOrNull()
        val ms = System.currentTimeMillis() - t0
        println("vencido: $ms ms · $e")
        assertTrue(e is java.io.IOException)
        assertTrue("$ms ms", ms < 9_000)
        assertEquals("un enlace vencido no baja el tope", before, HostGate.limit("127.0.0.1"))
    }

    @Test fun loUrgentePrimero() {
        val h = "x.mp4upload.com" // conocido: 3 a la vez
        val a = (0 until 3).map { HostGate.acquire(h, 1) }
        var cut = 0; a.forEach { s -> s.onCut { cut++; HostGate.release(s) } }
        val t0 = System.currentTimeMillis()
        val p = HostGate.acquire(h, 0) // el reproductor le quita el lugar a UNO del adelanto
        assertTrue(System.currentTimeMillis() - t0 < 1_000)
        assertEquals(1, cut)
        assertEquals(null, HostGate.tryAcquire(h, 1))
        HostGate.release(p); a.forEach { HostGate.release(it) }
        assertEquals(2, HostGate.room(h, true))
        assertEquals(HostGate.FREE, HostGate.limit("otro.com"))
    }
}
