package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.random.Random

/** 25-12 («las de RetroTVE se adelantan solas»): ok.ru entrega la parte pedida pero responde 200 con Content-Range. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Rango200Test {
    private val file = Random(1).nextBytes(2_224_416) // como un trozo de Candy Candy
    private fun server(): Int {
        val ss = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) { val s = ss.accept(); thread(isDaemon = true) { runCatching { s.use {
                val r = s.getInputStream().bufferedReader()
                var range: String? = null
                while (true) { val l = r.readLine() ?: return@use; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter("bytes=").trim() }
                val a = range?.substringBefore('-')?.toInt() ?: 0
                val z = range?.substringAfter('-')?.toIntOrNull()?.coerceAtMost(file.size - 1) ?: (file.size - 1)
                val o = s.getOutputStream()
                o.write("HTTP/1.1 200 OK\r\nContent-Range: bytes $a-$z/${file.size}\r\nContent-Length: ${z - a + 1}\r\nConnection: close\r\n\r\n".toByteArray())
                o.write(file, a, z - a + 1); o.flush()
            } } } }
        }
        return ss.localPort
    }
    private fun all(ds: DataSource, url: String, from: Long): ByteArray {
        ds.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(from).build())
        val o = ByteArrayOutputStream(); val b = ByteArray(64 * 1024)
        while (true) { val n = ds.read(b, 0, b.size); if (n == C.RESULT_END_OF_INPUT) break; o.write(b, 0, n) }
        ds.close(); return o.toByteArray()
    }

    @Test fun elTrozoLlegaEntero() {
        val url = "http://127.0.0.1:${server()}/MEDIUM00001.ts"
        val pool = Executors.newFixedThreadPool(4)
        val http = OkDataSource.Factory().setUserAgent("t")
        assertArrayEquals(file, all(ParallelHttpDataSource("t", emptyMap(), pool, HlsPrefetcher().apply { skip = { true } }, http.createDataSource()), url, 0))
        assertArrayEquals(file, all(ParallelFileDataSource("t", emptyMap(), pool, http.createDataSource()), url, 0))
        // Desde la mitad (saltar en un archivo, retomar un trozo): sin saltarse nada
        val half = file.copyOfRange(1_000_000, file.size)
        assertArrayEquals(half, all(http.createDataSource(), url, 1_000_000))
        assertArrayEquals(half, all(ParallelFileDataSource("t", emptyMap(), pool, http.createDataSource()), url, 1_000_000))
    }
}
