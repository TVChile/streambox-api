package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// 31-12 (el usuario: «CineCalidad y otras fuentes igual haz que carguen ultrarrápido sin pegarse»): un servidor que entrega por
// partes, visto desde Chile: cada pedido tarda en empezar y da poco por conexión, con trozos de 10 s (Vimeos, dropcdn)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FuentesArranqueTest {
    private lateinit var srv: ServerSocket
    private val seg = ByteArray(2_200_000) { (it % 251).toByte() }
    private val now = AtomicInteger(); private val sent = java.util.concurrent.atomic.AtomicLong(); private val denied = AtomicInteger()
    @Volatile private var wait = 1_500L; @Volatile private var perTick = 12_000 // por conexión cada 100 ms

    @Before fun up() {
        ParallelHttpDataSource.forgetWholeOnly(); ParallelHttpDataSource.forgetWide(); HostGate.forget(); ParallelHttpDataSource.urgent = false
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (true) { val s = runCatching { srv.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { s.use { so ->
            val rd = so.getInputStream().bufferedReader(); val path = (rd.readLine() ?: return@use).split(' ')[1].trimStart('/')
            var rg = ""; while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) rg = l.substringAfter("bytes=").trim() }
            val out = so.getOutputStream()
            if (path.endsWith(".m3u8")) {
                val m = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n" + (0..11).joinToString("") { "#EXTINF:10.0,\nseg$it.ts\n" } + "#EXT-X-ENDLIST\n"
                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${m.length}\r\nConnection: close\r\n\r\n$m".toByteArray()); return@use
            }
            now.incrementAndGet()
            try {
                Thread.sleep(wait)
                var at = rg.substringBefore('-').toIntOrNull() ?: 0; val end = minOf(rg.substringAfter('-', "").toIntOrNull() ?: Int.MAX_VALUE, seg.size - 1)
                if (at > end) { out.write("HTTP/1.1 416 No\r\nContent-Range: bytes */${seg.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                out.write("HTTP/1.1 206 P\r\nContent-Length: ${end - at + 1}\r\nContent-Range: bytes $at-$end/${seg.size}\r\nConnection: close\r\n\r\n".toByteArray())
                while (at <= end) { val k = minOf(perTick, end - at + 1); out.write(seg, at, k); out.flush(); sent.addAndGet(k.toLong()); at += k; Thread.sleep(100) }
            } finally { now.decrementAndGet() }
        } } } } }
    }
    @After fun down() { srv.close(); ParallelHttpDataSource.forgetWide(); HostGate.forget() }
    private fun url(p: String) = "http://127.0.0.1:${srv.localPort}/$p"

    private fun ver(name: String): Pair<Double, Double> {
        val pf = HlsPrefetcher(); val ds = ParallelHttpDataSource("UA", emptyMap(), Executors.newFixedThreadPool(3), pf, DefaultHttpDataSource.Factory().createDataSource()); val buf = ByteArray(32 * 1024)
        val t0 = System.nanoTime(); fun s() = (System.nanoTime() - t0) / 1e9
        var first = 0.0; var stalled = 0.0
        // Lee como el reproductor: el video se detiene si a esa altura del trozo todavía no llegó lo que toca
        fun lee(i: Int) { ds.open(DataSpec(Uri.parse(url("seg$i.ts")))); var n = 0
            while (true) { val r = ds.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break
                for (k in 0 until r step 997) assertEquals(((n + k) % 251).toByte(), buf[k])
                n += r
                if (i == 0 && first == 0.0 && n >= 200_000) first = s()
                if (first > 0) { val due = first + 10.0 * i + 10.0 * (n - r) / seg.size + stalled; if (s() > due) stalled += s() - due } }
            ds.close(); assertEquals(seg.size, n) }
        ds.open(DataSpec(Uri.parse(url("lista.m3u8")))); while (ds.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) { }; ds.close()
        for (i in 0..3) lee(i)
        pf.shutdown()
        println("FUENTE $name: primera imagen ${"%.1f".format(first)} s, detenido ${"%.1f".format(stalled)} s, bajado ${sent.get() / 1024} KB")
        return first to stalled
    }

    @Test fun servidorDesconocidoLento() { val (_, st) = ver("desconocido"); assertTrue("detenido $st s", st < 1.5) }
    @Test fun servidorYaConocidoLento() { ParallelHttpDataSource.forceWide("127.0.0.1"); val (_, st) = ver("ancho"); assertTrue("detenido $st s", st < 0.5) }

    // Ya venía en camino (el siguiente, el adelanto o la ficha): el reproductor lee lo que ya llegó, no espera el trozo entero
    @Test fun loQueVieneEnCaminoSeLeeDeInmediato() {
        perTick = 25_000
        val otro = thread { ParallelHttpDataSource.downloadWhole(url("seg3.ts"), "UA", emptyMap(), Executors.newFixedThreadPool(3)) }
        Thread.sleep(2_600)
        val ds = ParallelHttpDataSource("UA", emptyMap(), Executors.newFixedThreadPool(3), HlsPrefetcher(), DefaultHttpDataSource.Factory().createDataSource())
        val t0 = System.nanoTime(); ds.open(DataSpec(Uri.parse(url("seg3.ts")))); val b = ByteArray(1000); ds.read(b, 0, 1000)
        val ms = (System.nanoTime() - t0) / 1_000_000
        otro.join(1); assertTrue("ya había terminado", otro.isAlive)
        otro.interrupt() // el que lo empezó se va: el reproductor sigue
        var n = 1000; val buf = ByteArray(32 * 1024); while (true) { val r = ds.read(buf, 0, buf.size); if (r < 0) break; n += r }
        ds.close()
        assertEquals(seg.size, n); assertTrue("esperó $ms ms", ms < 500)
        Thread.sleep(300); assertTrue("quedó bajando", !SegShare.active(url("seg3.ts")))
        assertTrue("bajó dos veces ${sent.get()}", sent.get() < seg.size * 1.2)
    }
}
