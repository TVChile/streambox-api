package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// 01-01 (el usuario con Los Simpson T38:E1: «Gnula está ultramega pegado»): ese servidor de Vidara da muy poco a CADA conexión y
// no siempre lo mismo (medido: el mismo tamaño en 12 s o en 38)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VidaraLentoTest {
    private lateinit var srv: ServerSocket
    private val seg = ByteArray(1_000_000) { (it % 251).toByte() }
    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private val ranges = ConcurrentLinkedQueue<String>()
    private val headers = mapOf("Referer" to "https://vidara.to/e/abc")

    @Before fun up() {
        ParallelHttpDataSource.forgetWholeOnly(); WholeStream.forget(); HostGate.forget(); ParallelHttpDataSource.urgent = false; ParallelHttpDataSource.behind = true
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (true) { val s = runCatching { srv.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { s.use { so ->
            val rd = so.getInputStream().bufferedReader()
            val path = (rd.readLine() ?: return@use).split(' ')[1].trimStart('/')
            while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range", true)) ranges += "$path $l" }
            val n = hits.getOrPut(path) { AtomicInteger() }.incrementAndGet()
            val out = so.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${seg.size}\r\nConnection: close\r\n\r\n".toByteArray())
            var at = 0
            val rate = if (path.startsWith("lento") && n == 1) 50_000 else 250_000 // bytes por segundo: la 1.ª conexión de «lento», 20 s
            while (at < seg.size) { val k = minOf(rate / 20, seg.size - at); out.write(seg, at, k); out.flush(); at += k; Thread.sleep(50) }
        } } } } }
    }
    @After fun down() { srv.close(); ParallelHttpDataSource.forgetWholeOnly(); WholeStream.forget(); HostGate.forget(); ParallelHttpDataSource.behind = false }
    private fun url(p: String) = "http://127.0.0.1:${srv.localPort}/$p"

    @Test fun elTrozoQueEsperaElReproductorSeCorreConOtraConexion() {
        val pf = HlsPrefetcher()
        val ds = ParallelHttpDataSource("UA", headers, Executors.newFixedThreadPool(3), pf, DefaultHttpDataSource.Factory().createDataSource())
        val t0 = System.nanoTime(); val buf = ByteArray(32 * 1024); var n = 0
        ds.open(DataSpec(Uri.parse(url("lento.js"))))
        while (true) { val r = ds.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break; for (i in 0 until r step 997) assertEquals(((n + i) % 251).toByte(), buf[i]); n += r }
        ds.close(); pf.shutdown()
        val s = (System.nanoTime() - t0) / 1e9
        println("VIDARA LENTO $s s, pedidos ${hits["lento.js"]}")
        assertEquals(seg.size, n); assertTrue("tardó $s s", s < 10.0)
    }

    @Test fun seEsperaLoJustoParaQueNadaLlegueTarde() {
        val a = WholeStream.join(DataSpec(Uri.parse(url("lento2.js"))), "UA", headers, 1)
        val b = WholeStream.join(DataSpec(Uri.parse(url("bien.js"))), "UA", headers, 1)
        Thread.sleep(2_000)
        // «bien» termina en ~2 s y dura 5: nada que esperar. «lento2» termina en ~18 s: si empieza ya y dura 5, faltan ~13
        assertEquals(0L, WholeStream.holdMs(listOf(Triple(url("bien.js"), 0L, 5_000L))))
        val h = WholeStream.holdMs(listOf(Triple(url("bien.js"), 0L, 5_000L), Triple(url("lento2.js"), 0L, 5_000L)))
        assertTrue("espera $h", h in 10_000..16_000)
        assertEquals(0L, WholeStream.holdMs(listOf(Triple(url("lento2.js"), 15_000L, 5_000L)))) // si le toca más adelante, alcanza
        a.release(); b.release()
    }

    // Lo que escucha para calzar los subtítulos pedía «desde la mitad» y la caché de Vidara quedaba entregando solo esa mitad
    @Test fun nuncaSePideUnPedazoDeUnTrozo() {
        val ds = OkDataSource.Factory().setUserAgent("UA").setDefaultRequestProperties(headers).createDataSource()
        assertEquals(seg.size - 400_000L, ds.open(DataSpec.Builder().setUri(url("medio.js")).setPosition(400_000).build()))
        val buf = ByteArray(1000); val r = ds.read(buf, 0, 1000); ds.close()
        for (i in 0 until r) assertEquals(((400_000 + i) % 251).toByte(), buf[i])
        assertNull("pidió un pedazo", ranges.peek())
        // A los demás servidores, como siempre
        val otro = OkDataSource.Factory().setUserAgent("UA").createDataSource()
        otro.open(DataSpec.Builder().setUri(url("otro.ts")).setPosition(400_000).build()); otro.close()
        assertTrue(ranges.peek()!!.contains("bytes=400000-"))
    }
}
