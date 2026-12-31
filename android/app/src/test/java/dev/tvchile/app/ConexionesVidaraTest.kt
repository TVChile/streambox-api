package dev.tvchile.app

import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import android.net.Uri
import org.junit.After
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

// 26-12: Vidara demora 3–6 s en empezar cada trozo: de a 2 a la vez no alcanzaba (se pegaba) y con 6 sí (medido: 104 Mb/s
// sostenidos, sin rechazos). 31-12: con 12, 87 Mb/s: los trozos pedidos juntos bajan todos a la vez
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConexionesVidaraTest {
    private lateinit var srv: ServerSocket
    private val body = ByteArray(200_000) { (it % 251).toByte() }
    private val active = AtomicInteger(); private val peak = AtomicInteger()

    @Before fun up() {
        ParallelHttpDataSource.forgetWholeOnly()
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.use { so ->
                            val rd = so.getInputStream().bufferedReader()
                            rd.readLine() ?: return@use
                            while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break }
                            val now = active.incrementAndGet(); peak.accumulateAndGet(now, ::maxOf)
                            try {
                                Thread.sleep(250)
                                val out = so.getOutputStream()
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(body); out.flush()
                            } finally { active.decrementAndGet() }
                        }
                    }
                }
            }
        }
    }

    @After fun down() { srv.close(); ParallelHttpDataSource.forgetWholeOnly() }

    private fun readAll(url: String, headers: Map<String, String>): ByteArray {
        val ds = ParallelHttpDataSource("UA", headers, Executors.newFixedThreadPool(3), HlsPrefetcher(), DefaultHttpDataSource.Factory().createDataSource())
        ds.open(DataSpec(Uri.parse(url)))
        val out = ByteArrayOutputStream(); val buf = ByteArray(32 * 1024)
        while (true) { val r = ds.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, r) }
        ds.close(); return out.toByteArray()
    }

    private fun seisALaVez(headers: Map<String, String>): Int {
        peak.set(0)
        val got = (1..9).map { i -> thread { assertEquals(body.size, readAll("http://127.0.0.1:${srv.localPort}/seg$i.ts", headers).size) } }
        got.forEach { it.join(20_000) }
        return peak.get()
    }

    // 31-12: medido con conexiones separadas, 12 a la vez rinden 87 Mb/s sin rechazos: ya no hay tope propio (si se queja, HostGate)
    @Test fun vidaraTodasALaVez() {
        val p = seisALaVez(mapOf("Referer" to "https://vidara.to/e/abc"))
        assertTrue("con Vidara hubo $p conexiones a la vez", p > 6)
    }

    @Test fun otrosServidoresSiguenEnParalelo() {
        ParallelHttpDataSource.forgetWholeOnly()
        assertTrue(seisALaVez(emptyMap()) > 2)
    }
}
