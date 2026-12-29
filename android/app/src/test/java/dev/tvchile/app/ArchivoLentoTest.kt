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
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

// 27-12 («se pega Mr. Bean»): un archivo en un servidor que da poco por conexión (archive.org: 1,2 Mb/s medidos) va por
// partes compartidas (FileParts), que no se pierden al abrir de nuevo, y por el servidor gemelo si rinde más
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArchivoLentoTest {
    private val body = ByteArray(6 * 1024 * 1024 + 777) { ((it * 31L + it / 251) % 251).toByte() }

    private inner class Srv(val bytesPerSec: Int, val status: Int = 206, val content: ByteArray = body) {
        val requests = AtomicInteger()
        val sent = AtomicLong()
        val s = ServerSocket(0, 100, InetAddress.getByName("127.0.0.1"))
        val url get() = "http://127.0.0.1:${s.localPort}/bean.mp4"
        init {
            thread(isDaemon = true) {
                while (true) { val so = runCatching { s.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { so.use {
                        val rd = it.getInputStream().bufferedReader(); rd.readLine() ?: return@use
                        var range = ""
                        while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter("bytes=").trim() }
                        requests.incrementAndGet()
                        Thread.sleep(100)
                        val out = it.getOutputStream()
                        if (status != 206) { out.write("HTTP/1.1 $status X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                        val a = range.substringBefore('-').toInt(); val b = minOf(range.substringAfter('-').toIntOrNull() ?: Int.MAX_VALUE, content.size - 1)
                        if (a > b) { out.write("HTTP/1.1 416 X\r\nContent-Range: bytes */${content.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                        out.write("HTTP/1.1 206 P\r\nContent-Length: ${b - a + 1}\r\nContent-Range: bytes $a-$b/${content.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        var p = a
                        val step = maxOf(1024, bytesPerSec / 20)
                        while (p <= b) { val n = minOf(step, b - p + 1); out.write(content, p, n); out.flush(); sent.addAndGet(n.toLong()); p += n; Thread.sleep(50) }
                    } } }
                }
            }
        }
    }
    private val open = ArrayList<Srv>()
    private fun srv(rate: Int, status: Int = 206, content: ByteArray = body) = Srv(rate, status, content).also { open += it }

    @Before fun limpio() { HostGate.forget(); ParallelFileDataSource.forget(); ParallelHttpDataSource.forgetWide(); FileParts.clearAll(); ParallelHttpDataSource.forceWide("127.0.0.1") }
    @After fun fin() { FileParts.testTwin = null; FileParts.clearAll(); ParallelHttpDataSource.forgetWide(); open.forEach { it.s.close() } }

    private fun ds() = ParallelFileDataSource("prueba", emptyMap(), Executors.newFixedThreadPool(2), DefaultHttpDataSource.Factory().createDataSource())
    private fun read(d: ParallelFileDataSource, url: String, from: Long, max: Int = Int.MAX_VALUE, len: Long = C.LENGTH_UNSET.toLong()): ByteArray {
        d.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(from).setLength(len).build())
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(32 * 1024)
        while (out.size() < max) { val n = d.read(buf, 0, minOf(buf.size, max - out.size())); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
        d.close()
        return out.toByteArray()
    }

    @Test fun servidorLentoSinGemeloAlcanza() {
        FileParts.testTwin = { null }
        val s = srv(150_000) // 1,2 Mb/s por conexión, como archive.org
        val t0 = System.currentTimeMillis()
        assertArrayEquals(body, read(ds(), s.url, 0))
        val ms = System.currentTimeMillis() - t0
        println("lento sin gemelo: $ms ms (${body.size * 8L / ms} kb/s)")
        assertTrue("tardó $ms ms; de a una conexión serían ~42 s", ms < 9_000) // ≥ 5,7 Mb/s, lo que pide el video
    }

    @Test fun abrirDeNuevoNoPierdeLoQueVieneEnCamino() {
        FileParts.testTwin = { null }
        val s = srv(300_000)
        val out = java.io.ByteArrayOutputStream()
        // El reproductor cierra y abre a cada rato (huecos del caché): 24 veces seguidas
        var pos = 0
        val step = body.size / 24 + 1
        while (pos < body.size) { val b = read(ds(), s.url, pos.toLong(), step); out.write(b); pos += b.size }
        assertArrayEquals(body, out.toByteArray())
        assertTrue("bajó ${s.sent.get()} de ${body.size}", s.sent.get() < body.size * 1.15)
        // Un pedido chico (el índice del final) también va por partes
        assertArrayEquals(body.copyOfRange(5_000_000, 5_900_000), read(ds(), s.url, 5_000_000, len = 900_000))
    }

    @Test fun elGemeloRapidoLlevaCasiTodo() {
        val slow = srv(60_000); val fast = srv(4_000_000)
        FileParts.testTwin = { if (it == slow.url) fast.url else null }
        val t0 = System.currentTimeMillis()
        assertArrayEquals(body, read(ds(), slow.url, 0))
        val ms = System.currentTimeMillis() - t0
        println("con gemelo: $ms ms, lento ${slow.sent.get()} rápido ${fast.sent.get()}")
        assertTrue("tardó $ms", ms < 9_000)
        assertTrue(fast.sent.get() > slow.sent.get() * 3)
    }

    @Test fun gemeloMaloNoMolesta() {
        val good = srv(1_000_000); val bad = srv(1_000_000, 404)
        FileParts.testTwin = { if (it == good.url) bad.url else null }
        assertArrayEquals(body, read(ds(), good.url, 0))
        assertTrue("al gemelo malo no se le insiste (${bad.requests.get()})", bad.requests.get() <= 18)
        FileParts.clearAll()
        val other = srv(4_000_000, content = ByteArray(3_000_000)) // otro archivo: no se mezcla
        FileParts.testTwin = { if (it == good.url) other.url else null }
        FileParts.clearAll()
        assertArrayEquals(body, read(ds(), good.url, 0))
    }

    @Test fun losGemelosDeArchiveOrg() {
        assertEquals("https://ia801508.us.archive.org/3/items/x/7.mp4", FileParts.twinOf("https://ia601508.us.archive.org/3/items/x/7.mp4"))
        assertEquals("https://ia601508.us.archive.org/3/items/x/7.mp4", FileParts.twinOf("https://ia801508.us.archive.org/3/items/x/7.mp4"))
        assertEquals(null, FileParts.twinOf("https://dn720404.ca.archive.org/0/items/x/7.mp4"))
    }
}
