package dev.tvchile.app

import org.junit.After
import org.junit.Assert.assertArrayEquals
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

// 1.9.201: como videoapi.la, el primer pedido de cada parte se queda goteando (no se corta). Con el pedido de
// respaldo, el trozo llega igual en pocos segundos (sin él tardaría más de 30 s) y con los bytes correctos.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HedgeTest {
    private lateinit var srv: ServerSocket
    private val body = ByteArray(2_500_000) { (it * 31 % 251).toByte() }
    private val seen = ConcurrentHashMap<String, AtomicInteger>()
    private val requests = AtomicInteger()

    @Before fun up() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.use { so ->
                            val rd = so.getInputStream().bufferedReader()
                            rd.readLine() ?: return@use
                            var range = ""
                            while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim() }
                            requests.incrementAndGet()
                            val (a, b) = range.removePrefix("bytes=").split('-').map { it.toLong() }
                            val end = minOf(b, body.size - 1L)
                            val part = body.copyOfRange(a.toInt(), end.toInt() + 1)
                            val out = so.getOutputStream()
                            out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${part.size}\r\nContent-Range: bytes $a-$end/${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            val first = seen.computeIfAbsent(range) { AtomicInteger() }.incrementAndGet() == 1
                            if (first) { // goteo: un poco y después nada por 30 s (sin cortar)
                                out.write(part, 0, 1000); out.flush(); Thread.sleep(30_000)
                                out.write(part, 1000, part.size - 1000)
                            } else out.write(part)
                            out.flush()
                        }
                    }
                }
            }
        }
    }

    @After fun down() { srv.close() }

    @Test fun parteColgadaSePideOtraVez() {
        val pool = Executors.newFixedThreadPool(4)
        val t0 = System.currentTimeMillis()
        val got = ParallelHttpDataSource.downloadWhole("http://127.0.0.1:${srv.localPort}/seg.ts", "UA", emptyMap(), pool)
        val dt = System.currentTimeMillis() - t0
        assertArrayEquals(body, got)
        assertTrue("tardó $dt ms", dt < 15_000)
        assertTrue("pedidos: ${requests.get()}", requests.get() <= 3 * 3) // 3 partes, como mucho 3 pedidos cada una
        pool.shutdownNow()
    }
}
