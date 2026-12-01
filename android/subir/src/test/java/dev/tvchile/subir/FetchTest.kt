package dev.tvchile.subir

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** Bajada de un enlace directo con varias conexiones: queda idéntica y sigue donde quedó si se corta. */
class FetchTest {
    private val data = Random(7).nextBytes(45_000_000 + 1234) // ~45 MB: 6 trozos de 8 MB
    private val served = AtomicInteger()
    private var failAfter = Int.MAX_VALUE

    // Servidor mínimo: entiende «Range: bytes=a-b» y responde 206 (o 500 pasado failAfter)
    private fun server(): ServerSocket {
        val ss = ServerSocket(0)
        Thread {
            while (!ss.isClosed) {
                val sock = runCatching { ss.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var range: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
                        }
                        val out = s.getOutputStream()
                        val n = served.incrementAndGet()
                        if (n > failAfter || range == null) { out.write("HTTP/1.1 500 X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                        val (a, b) = range.removePrefix("bytes=").split("-").let { it[0].toLong() to it[1].toLong() }
                        out.write("HTTP/1.1 206 Partial\r\nContent-Range: bytes $a-$b/${data.size}\r\nContent-Length: ${b - a + 1}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(data, a.toInt(), (b - a + 1).toInt())
                        out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
        return ss
    }

    @Test fun variasConexionesYSigueDondeQuedo() {
        val srv = server()
        try {
            val r = Fetch.Remote("http://127.0.0.1:${srv.localPort}/v.mkv", "v.mkv", data.size.toLong(), true)
            val from = 1_000_000L
            val len = data.size - from
            val out = File.createTempFile("parte", ".bin").apply { delete() }
            // 1.ª vez: el servidor falla después de 3 trozos (todos los reintentos también) → error, pero quedan trozos anotados
            failAfter = 3
            var failed = false
            try { Fetch.range(r, from, len, out, { false }) {} } catch (e: IOException) { failed = true }
            assertTrue(failed)
            assertTrue(File(out.path + ".ok").readLines().isNotEmpty())
            // 2.ª vez: sigue donde quedó y queda idéntico al original
            failAfter = Int.MAX_VALUE
            val before = served.get()
            Fetch.range(r, from, len, out, { false }) {}
            assertTrue("no repite los trozos ya bajados", served.get() - before < 6)
            assertArrayEquals(data.copyOfRange(from.toInt(), data.size), out.readBytes())
            assertFalse(File(out.path + ".ok").exists())
        } finally { srv.close() }
    }
}
