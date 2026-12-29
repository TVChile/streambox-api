package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// 26-12 (el usuario: «siguen fuentes pegándose, yo quiero que ninguna se pegue»): servidor lejano como Vimeos visto desde
// Chile: 280 ms de ida y vuelta y ~150 KB/s por conexión. Un trozo de 10 s pesa 3 MB: con una conexión tarda 20 s
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModoAnchoTest {
    private lateinit var srv: ServerSocket
    private val active = AtomicInteger(); private val peak = AtomicInteger(); private val denied = AtomicInteger()
    @Volatile private var waitMs = 280L; @Volatile private var stepMs = 100L
    @Volatile private var denyAt = 0 // el n.º de pedido que responde 429
    private val asked = AtomicInteger()
    private fun seg(i: Int) = ByteArray(3_000_000 - i * 40_000) { ((it * 31 + i * 7 + it / 1000) % 251).toByte() }
    private val audio = ByteArray(126_000) { (it % 199).toByte() }

    @Before fun up() { HostGate.forget();
        ParallelHttpDataSource.forgetWholeOnly(); ParallelHttpDataSource.forgetWide()
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { so.use { serve(it) } } } } }
    }
    @After fun down() { srv.close(); ParallelHttpDataSource.forgetWholeOnly(); ParallelHttpDataSource.forgetWide() }

    private fun serve(so: java.net.Socket) {
        val rd = so.getInputStream().bufferedReader()
        val path = rd.readLine()?.split(' ')?.getOrNull(1) ?: return
        var range: String? = null
        while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter("bytes=").trim() }
        val body = if ("a1" in path) audio else seg(path.substringAfter("seg-").substringBefore('-').toInt())
        Thread.sleep(waitMs)
        val out = so.getOutputStream()
        if (asked.incrementAndGet() == denyAt) { denied.incrementAndGet(); out.write("HTTP/1.1 429 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
        val a = range!!.substringBefore('-').toInt(); val z = minOf(body.size - 1, range!!.substringAfter('-').toInt())
        if (a >= body.size) { out.write("HTTP/1.1 416 X\r\nContent-Range: bytes */${body.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
        peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
        try {
            out.write("HTTP/1.1 206 OK\r\nContent-Range: bytes $a-$z/${body.size}\r\nContent-Length: ${z - a + 1}\r\nConnection: close\r\n\r\n".toByteArray())
            var p = a
            while (p <= z) { val n = minOf(15_000, z - p + 1); out.write(body, p, n); out.flush(); p += n; Thread.sleep(stepMs) } // 150 KB/s
        } finally { active.decrementAndGet() }
    }

    private val pf = HlsPrefetcher()
    private val pool = Executors.newFixedThreadPool(6)
    private fun url(i: Int, k: String = "v1") = "http://127.0.0.1:${srv.localPort}/x/seg-$i-$k.ts"
    private fun readAll(u: String): ByteArray {
        val ds = ParallelHttpDataSource("UA", emptyMap(), pool, pf, DefaultHttpDataSource.Factory().createDataSource())
        ds.open(DataSpec(Uri.parse(u)))
        val out = ByteArrayOutputStream(); val buf = ByteArray(32 * 1024)
        while (true) { val r = ds.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, r) }
        ds.close(); return out.toByteArray()
    }

    @Test fun servidorLejanoVaHolgado() {
        pf.onPlaylist("http://127.0.0.1:${srv.localPort}/x/lista.m3u8", "#EXTM3U\n" + (1..5).joinToString("\n") { "#EXTINF:10,\nseg-$it-v1.ts" })
        readAll(url(1)) // aprende que cada conexión rinde poco
        assertTrue("no pasó a modo ancho", ParallelHttpDataSource.isWide("127.0.0.1", emptyMap()))
        val t0 = System.nanoTime()
        for (i in 2..5) assertArrayEquals("trozo $i", seg(i), readAll(url(i)))
        assertArrayEquals(audio, readAll(url(9, "a1"))) // chico: lo pedido más allá del final no molesta
        val s = (System.nanoTime() - t0) / 1e9
        println("ANCHO: 40 s de video en $s s, ${peak.get()} conexiones")
        assertTrue("40 s de video tardaron $s s", s < 16)
        assertTrue("hubo ${peak.get()} conexiones", peak.get() <= 20)
        pf.shutdown()
    }

    @Test fun siElServidorSeQuejaVaConCalmaYNoFalla() {
        repeat(1) { readAll(url(1)) }
        assertTrue(ParallelHttpDataSource.isWide("127.0.0.1", emptyMap()))
        denyAt = asked.get() + 3
        assertArrayEquals(seg(2), readAll(url(2)))
        assertEquals(1, denied.get())
        // 29-12: un rechazo suelto se pide otra vez y no cambia nada (con varios seguidos, HostGate pone un tope)
        assertTrue(ParallelHttpDataSource.isWide("127.0.0.1", emptyMap())); assertEquals(HostGate.FREE, HostGate.limit("127.0.0.1"))
        assertArrayEquals(seg(3), readAll(url(3)))
    }

    // 27-12 («Toy Story se pegó»): un servidor que tarda 2 s en empezar a mandar cada pedido (y después manda rápido). Cada
    // espera de más se nota: el trozo entero va en UNA espera y los siguientes parten sin aguardar la del primero
    @Test fun servidorQueDemoraEnEmpezar() {
        waitMs = 2_000; stepMs = 5
        val base = "http://127.0.0.1:${srv.localPort}"
        readAll(url(40)) // aprende que demora en empezar
        assertTrue("no pasó a modo ancho", ParallelHttpDataSource.isWide("127.0.0.1", emptyMap()))
        pf.onPlaylist("$base/y/lista.m3u8", "#EXTM3U\n" + (30..33).joinToString("\n") { "#EXTINF:10,\nseg-$it-v1.ts" })
        val t0 = System.nanoTime(); fun s() = (System.nanoTime() - t0) / 1e9
        assertArrayEquals(seg(30), readAll("$base/y/seg-30-v1.ts")); val first = s()
        assertArrayEquals(seg(31), readAll("$base/y/seg-31-v1.ts")); val second = s()
        assertArrayEquals(seg(32), readAll("$base/y/seg-32-v1.ts")); val third = s()
        println("DEMORA: trozos listos a los $first / $second / $third s")
        assertTrue("1.er trozo a los $first s", first < 3.6) // antes ~4 s: dos esperas
        assertTrue("3.er trozo a los $third s", third < 5.5)  // antes ~6–8 s
        pf.shutdown()
    }
}
