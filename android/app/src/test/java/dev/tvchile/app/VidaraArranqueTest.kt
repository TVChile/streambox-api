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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// 31-12 (el usuario: «Gnula podría abrir un poco más rápido… además se pega»): un servidor local como Vidara visto desde Chile:
// cada trozo tarda 3 s en empezar a llegar y después baja a 250 KB/s por conexión (trozos de 5 s y 1 MB)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VidaraArranqueTest {
    private lateinit var srv: ServerSocket
    private val seg = ByteArray(1_000_000) { (it % 251).toByte() }
    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile private var hangFirst: String? = null // la 1.ª conexión de este trozo se queda muda a mitad
    private val headers = mapOf("Referer" to "https://vidara.to/e/abc")

    @Before fun up() {
        ParallelHttpDataSource.forgetWholeOnly(); HostGate.forget(); ParallelHttpDataSource.urgent = false
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (true) { val s = runCatching { srv.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { s.use { so ->
            val rd = so.getInputStream().bufferedReader()
            val path = (rd.readLine() ?: return@use).split(' ')[1].trimStart('/')
            while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break }
            val n = hits.getOrPut(path) { AtomicInteger() }.incrementAndGet()
            val out = so.getOutputStream()
            if (path.endsWith(".m3u8")) {
                val m = "#EXTM3U\n#EXT-X-TARGETDURATION:5\n" + (0..11).joinToString("") { "#EXTINF:5.0,\nseg$it.ts\n" } + "#EXT-X-ENDLIST\n"
                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${m.length}\r\nConnection: close\r\n\r\n$m".toByteArray()); return@use
            }
            Thread.sleep(3_000)
            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${seg.size}\r\nConnection: close\r\n\r\n".toByteArray())
            var at = 0
            while (at < seg.size) {
                if (path == hangFirst && n == 1 && at >= 300_000) Thread.sleep(60_000)
                val k = minOf(25_000, seg.size - at); out.write(seg, at, k); out.flush(); at += k; Thread.sleep(100)
            }
        } } } } }
    }
    @After fun down() { srv.close(); ParallelHttpDataSource.forgetWholeOnly(); HostGate.forget() }

    private fun source(pf: HlsPrefetcher) = ParallelHttpDataSource("UA", headers, Executors.newFixedThreadPool(3), pf, DefaultHttpDataSource.Factory().createDataSource())
    private fun url(p: String) = "http://127.0.0.1:${srv.localPort}/$p"

    /** Lee como el reproductor (un trozo tras otro): [s hasta los primeros 200 KB, segundos detenido viendo 6 trozos]. */
    private fun ver(): Pair<Double, Double> {
        val pf = HlsPrefetcher(); val ds = source(pf); val buf = ByteArray(32 * 1024)
        fun lee(u: String, first: (() -> Unit)? = null): Int {
            ds.open(DataSpec(Uri.parse(u))); var n = 0; var told = false
            while (true) { val r = ds.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break
                if (u.endsWith(".ts")) for (i in 0 until r step 997) assertEquals(((n + i) % 251).toByte(), buf[i])
                n += r; if (!told && n >= 200_000) { told = true; first?.invoke() } }
            ds.close(); return n
        }
        lee(url("lista.m3u8"))
        val t0 = System.nanoTime(); fun s() = (System.nanoTime() - t0) / 1e9
        var first = 0.0; var play = 0.0; var stalled = 0.0
        for (i in 0..5) {
            assertEquals(seg.size, lee(url("seg$i.ts")) { if (i == 0) first = s() })
            if (i == 0) play = first // parte con la primera imagen
            else { val due = play + 5.0 * i + stalled; if (s() > due) stalled += s() - due }
        }
        pf.shutdown()
        println("VIDARA primera imagen ${"%.1f".format(first)} s, detenido ${"%.1f".format(stalled)} s, pedidos ${hits.filterKeys { it.endsWith("ts") }.values.sumOf { it.get() }}")
        return first to stalled
    }

    @Test fun parteRapidoYNoSePega() {
        val (first, stalled) = ver()
        assertTrue("primera imagen a los $first s", first < 5.0)
        assertTrue("detenido $stalled s", stalled < 1.0)
        assertTrue("pidió un trozo dos veces", hits.values.all { it.get() == 1 })
    }

    @Test fun unTrozoColgadoSePideDeNuevoSinPerderLoQueLlego() {
        hangFirst = "seg1.ts"
        val (_, stalled) = ver()
        assertTrue("detenido $stalled s", stalled < 6.0)
        assertEquals(2, hits["seg1.ts"]!!.get())
    }
}
