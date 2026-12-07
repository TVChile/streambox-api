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

// 07-12 (el usuario: «El lobo de Wall Street de GnulaHD se pega y se demora en avanzar y retroceder»). Vidara rinde más
// con 1–2 conexiones que con muchas (con 8 a la vez, trozos de 25–74 s). Con su Referer, la app nunca abre más de 2
// conexiones a la vez a ese servidor, aunque se pidan 6 trozos juntos (reproductor + adelanto)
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
        val got = (1..6).map { i -> thread { assertEquals(body.size, readAll("http://127.0.0.1:${srv.localPort}/seg$i.ts", headers).size) } }
        got.forEach { it.join(20_000) }
        return peak.get()
    }

    @Test fun vidaraComoMuchoDosConexiones() {
        val p = seisALaVez(mapOf("Referer" to "https://vidara.to/e/abc"))
        assertTrue("con Vidara hubo $p conexiones a la vez", p in 1..2)
    }

    @Test fun otrosServidoresSiguenEnParalelo() {
        ParallelHttpDataSource.forgetWholeOnly()
        assertTrue(seisALaVez(emptyMap()) > 2)
    }
}
