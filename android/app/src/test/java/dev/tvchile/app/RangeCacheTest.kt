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
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

// 1.9.252 (pedido del usuario 21-11: «las fuentes se pegan mucho, además se repiten los frames»). El servidor de Vidara
// (GnulaHD) guarda en su caché la PRIMERA respuesta de cada trozo sin mirar el rango (separa solo por Accept-Encoding):
// si la primera fue «el 1.er MB», después entrega ese MB para cualquier parte que se pida. La app lo pegaba dos veces
// (trozos de 2048 KB con medio trozo repetido). Este servidor local se porta igual
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RangeCacheTest {
    private lateinit var srv: ServerSocket
    private val body = ByteArray(2_600_000) { ((it * 7) % 253).toByte() }
    private class Cached(val from: Long, val to: Long)
    private val cache = ConcurrentHashMap<String, Cached>() // ruta|Accept-Encoding → lo que quedó guardado
    private val ranges = Collections.synchronizedList(mutableListOf<String>()) // rangos pedidos (vacío = sin rango)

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
                            val path = rd.readLine()?.split(' ')?.get(1)?.substringBefore('?') ?: return@use
                            var range = ""
                            var ae = ""
                            while (true) {
                                val l = rd.readLine() ?: ""; if (l.isEmpty()) break
                                if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim()
                                if (l.startsWith("Accept-Encoding:", true)) ae = l.substringAfter(':').trim()
                            }
                            ranges.add(range)
                            val n = body.size.toLong()
                            val asked = if (range.isEmpty()) null else range.removePrefix("bytes=").split('-').let { (a, b) ->
                                a.toLong() to (b.toLongOrNull() ?: (n - 1)).coerceAtMost(n - 1)
                            }
                            val key = if (path.startsWith("/noae/")) path else "$path|$ae" // /noae/: su caché no separa por Accept-Encoding (como el servidor de «Hamlet»)
                            val hit = if (path.startsWith("/ok/")) null else cache[key] // /ok/: servidor sin esa caché
                            // Como nginx: si lo guardado es el trozo entero, respeta el rango; si es una parte, entrega esa parte
                            val (a, z, full) = when {
                                hit != null && (hit.from > 0 || hit.to < n - 1) -> Triple(hit.from, hit.to, false)
                                asked != null -> Triple(asked.first, asked.second, false)
                                else -> Triple(0L, n - 1, true)
                            }
                            if (hit == null && !path.startsWith("/ok/")) cache[key] = Cached(a, z)
                            val part = body.copyOfRange(a.toInt(), z.toInt() + 1)
                            val out = so.getOutputStream()
                            if (full) out.write("HTTP/1.1 200 OK\r\nContent-Length: ${part.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            else out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${part.size}\r\nContent-Range: bytes $a-$z/$n\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(part)
                            out.flush()
                        }
                    }
                }
            }
        }
    }

    @After fun down() { srv.close(); ParallelHttpDataSource.forgetWholeOnly() }

    private fun readAll(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        val ds = ParallelHttpDataSource("UA", headers, Executors.newFixedThreadPool(3), HlsPrefetcher(), DefaultHttpDataSource.Factory().createDataSource())
        ds.open(DataSpec(Uri.parse(url)))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) { val r = ds.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, r) }
        ds.close()
        return out.toByteArray()
    }

    @Test fun cacheConSoloLaPrimeraParteNoRepiteVideo() {
        // Otro (o una versión vieja de la app) dejó en su caché solo el 1.er MB del trozo
        cache["/seg_001.js|"] = Cached(0, ParallelHttpDataSource.CHUNK - 1)
        val got = readAll("http://127.0.0.1:${srv.localPort}/seg_001.js")
        assertEquals(body.size, got.size)
        assertArrayEquals(body, got)
        // Y el siguiente trozo del mismo servidor ya va entero, sin partes
        ranges.clear()
        assertArrayEquals(body, readAll("http://127.0.0.1:${srv.localPort}/seg_002.js"))
        assertTrue("sin rangos: $ranges", ranges.all { it.isEmpty() })
    }

    @Test fun cacheConElFinalDelTrozo() {
        cache["/seg_003.js|"] = Cached(ParallelHttpDataSource.CHUNK, body.size - 1L)
        assertArrayEquals(body, readAll("http://127.0.0.1:${srv.localPort}/seg_003.js"))
    }

    @Test fun cacheConUnaParteTambienConIdentity() {
        // Hasta la entrada «identity» quedó con una parte: se pide con otro Accept-Encoding
        cache["/seg_004.js|"] = Cached(0, ParallelHttpDataSource.CHUNK - 1)
        cache["/seg_004.js|identity"] = Cached(0, ParallelHttpDataSource.CHUNK - 1)
        assertArrayEquals(body, readAll("http://127.0.0.1:${srv.localPort}/seg_004.js"))
    }

    @Test fun vidaraVaEnteroDesdeElPrincipio() {
        val got = readAll("http://127.0.0.1:${srv.localPort}/seg_005.js", mapOf("Referer" to "https://vidara.to/e/abc"))
        assertArrayEquals(body, got)
        assertTrue("sin rangos: $ranges", ranges.all { it.isEmpty() })
        // Su caché quedó con el trozo entero (sirve también para los demás)
        assertEquals(0L, cache["/seg_005.js|identity"]!!.from)
        assertEquals(body.size - 1L, cache["/seg_005.js|identity"]!!.to)
    }

    @Test fun servidorNormalSigueConPartes() {
        assertArrayEquals(body, readAll("http://127.0.0.1:${srv.localPort}/ok/seg_006.js"))
        assertTrue("por partes: $ranges", ranges.all { it.isNotEmpty() } && ranges.size >= 3)
    }

    // 1.9.254 («Hamlet» quedó 116 s parado): si el servidor solo tiene el comienzo del trozo y no hay otra entrada de
    // su caché, se sigue con lo que hay (no se queda reintentando para siempre)
    @Test fun sinFormaDeConseguirElRestoSigueConLoQueHay() {
        cache["/noae/seg_007.js"] = Cached(0, ParallelHttpDataSource.CHUNK - 1)
        val got = readAll("http://127.0.0.1:${srv.localPort}/noae/seg_007.js", mapOf("Referer" to "https://vidara.to/e/x"))
        assertEquals(ParallelHttpDataSource.CHUNK.toInt(), got.size)
        assertArrayEquals(body.copyOf(got.size), got)
    }
}
