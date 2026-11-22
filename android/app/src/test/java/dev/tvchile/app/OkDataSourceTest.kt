package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

// 22-11: el reproductor pide el video directo a OkHttp (OkDataSource). Debe portarse igual que DefaultHttpDataSource:
// rango, servidor que ignora el rango, 416 al final, errores con su código, saltos, cabeceras y POST (licencias DRM)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OkDataSourceTest {
    private lateinit var srv: ServerSocket
    private val body = ByteArray(200_000) { (it % 251).toByte() }
    private val seen = ConcurrentLinkedQueue<Map<String, String>>()
    private val base get() = "http://127.0.0.1:${srv.localPort}"

    @Before fun up() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.use { so ->
                            val inp = so.getInputStream()
                            fun line(): String { val b = StringBuilder(); while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.append(c.toChar()) }; return b.toString() }
                            val first = line()
                            val h = HashMap<String, String>()
                            while (true) { val l = line(); if (l.isEmpty()) break; h[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
                            val (method, path) = first.split(' ').let { it[0] to it[1] }
                            val sent = h["content-length"]?.toInt()?.let { n -> String(ByteArray(n).also { var o = 0; while (o < n) o += inp.read(it, o, n - o) }) }
                            seen += h + mapOf("_method" to method, "_path" to path) + (if (sent != null) mapOf("_body" to sent) else emptyMap())
                            val out = so.getOutputStream()
                            fun send(code: String, extra: String, data: ByteArray) {
                                out.write("HTTP/1.1 $code\r\n${extra}Content-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(data); out.flush()
                            }
                            when {
                                path == "/salto" -> send("302 Found", "Location: $base/video\r\n", ByteArray(0))
                                path == "/no" -> send("404 Not Found", "", "nada".toByteArray())
                                path == "/entero" -> send("200 OK", "", body) // ignora el rango
                                method == "POST" -> send("200 OK", "", ("ok:" + sent).toByteArray())
                                else -> {
                                    val range = h["range"]
                                    if (range == null) send("200 OK", "", body) else {
                                        val (a, b) = range.removePrefix("bytes=").split('-').let { it[0].toLong() to (it[1].toLongOrNull() ?: (body.size - 1L)) }
                                        if (a >= body.size) send("416 Range Not Satisfiable", "Content-Range: bytes */${body.size}\r\n", ByteArray(0))
                                        else { val e = minOf(b, body.size - 1L); send("206 Partial Content", "Content-Range: bytes $a-$e/${body.size}\r\n", body.copyOfRange(a.toInt(), e.toInt() + 1)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @After fun down() { srv.close() }

    private fun factory() = OkDataSource.Factory().setUserAgent("Prueba/1").setDefaultRequestProperties(mapOf("Referer" to "https://ref/"))

    private fun readAll(ds: HttpDataSource, spec: DataSpec): Pair<Long, ByteArray> {
        val len = ds.open(spec)
        val out = ByteArrayOutputStream(); val buf = ByteArray(8192)
        while (true) { val r = ds.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, r) }
        ds.close()
        return len to out.toByteArray()
    }

    @Test fun rangoYCabeceras() {
        val (len, got) = readAll(factory().createDataSource(), DataSpec.Builder().setUri("$base/video").setPosition(1000).setLength(5000).build())
        assertEquals(5000L, len)
        assertArrayEquals(body.copyOfRange(1000, 6000), got)
        val h = seen.last()
        assertEquals("bytes=1000-5999", h["range"])
        assertEquals("Prueba/1", h["user-agent"])
        assertEquals("https://ref/", h["referer"])
        assertEquals("identity", h["accept-encoding"])
    }

    @Test fun todoSinLargo() {
        val (len, got) = readAll(factory().createDataSource(), DataSpec(Uri.parse("$base/video")))
        assertEquals(body.size.toLong(), len)
        assertArrayEquals(body, got)
    }

    @Test fun servidorQueIgnoraElRango() {
        val (len, got) = readAll(factory().createDataSource(), DataSpec.Builder().setUri("$base/entero").setPosition(150_000).build())
        assertEquals(50_000L, len)
        assertArrayEquals(body.copyOfRange(150_000, 200_000), got)
    }

    @Test fun pedirDesdeElFinalNoEsError() {
        val (len, got) = readAll(factory().createDataSource(), DataSpec.Builder().setUri("$base/video").setPosition(body.size.toLong()).build())
        assertEquals(0L, len)
        assertEquals(0, got.size)
    }

    @Test fun errorConSuCodigo() {
        try {
            factory().createDataSource().open(DataSpec(Uri.parse("$base/no")))
            fail("debía fallar")
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            assertEquals(404, e.responseCode)
            assertEquals("nada", String(e.responseBody))
        }
    }

    @Test fun saltoDejaLaDireccionFinal() {
        val ds = factory().createDataSource()
        ds.open(DataSpec(Uri.parse("$base/salto")))
        assertTrue(ds.uri.toString().endsWith("/video"))
        ds.close()
    }

    @Test fun postConCuerpo() {
        val spec = DataSpec.Builder().setUri("$base/licencia").setHttpMethod(DataSpec.HTTP_METHOD_POST).setHttpBody("hola".toByteArray()).build()
        val (_, got) = readAll(factory().createDataSource(), spec)
        assertEquals("ok:hola", String(got))
        assertEquals("POST", seen.last()["_method"])
    }
}
