package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections

// Inicio y fichas con huella (22-11, optimización extrema): la segunda vez la app manda la huella, la API responde 304
// sin cuerpo y la app devuelve LO MISMO que ya tenía (mismo objeto: las pantallas no repintan). Tras cerrar la app, lo
// guardado en el equipo (binario) se lee con su huella y también recibe 304
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HuellaTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val seen = Collections.synchronizedList(ArrayList<String>()) // "ruta If-None-Match"

    private val home = """{"rows":[{"title":"Películas populares","id":"cinemeta~movie.top","type":"movie","items":[{"id":"tt1","type":"movie","title":"Uno","year":2020,"poster":null}]}]}"""
    private val ficha = """{"id":"tt1","type":"movie","title":"Uno","year":2020,"genres":["Drama"],"related":[{"id":"tt2","type":"movie","title":"Dos"}]}"""

    @Before fun preparar() {
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    sock.use { k ->
                        val r = k.getInputStream().bufferedReader()
                        val path = (r.readLine() ?: return@use).split(" ")[1].substringBefore('?')
                        var inm = ""
                        while (true) { val h = r.readLine() ?: break; if (h.isEmpty()) break; if (h.startsWith("If-None-Match:", true)) inm = h.substringAfter(':').trim() }
                        seen.add("$path $inm")
                        val (body, etag) = if (path == "/v1/home") home to "W/\"h1\"" else ficha to "W/\"f1\""
                        val o = k.getOutputStream()
                        if (inm == etag) o.write("HTTP/1.1 304 Not Modified\r\nETag: $etag\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        else { val b = body.toByteArray(); o.write("HTTP/1.1 200 OK\r\nETag: $etag\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); o.write(b) }
                        o.flush()
                    }
                }
            }
        }.start()
        java.io.File(ctx.filesDir, "home3_cache.bin").delete()
        java.io.File(ctx.filesDir, "fichas").deleteRecursively()
        Api.useDir(ctx)
        olvidar()
    }

    private fun olvidar() {
        for ((name, v) in listOf("base" to "http://127.0.0.1:${server.localPort}", "key" to "prueba", "homeMem" to null, "homeAt" to 0L, "homeEtag" to null)) {
            Api::class.java.getDeclaredField(name).apply { isAccessible = true }.set(Api, v)
        }
        (Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
        (Api::class.java.getDeclaredField("detailsEtag").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
    }

    @After fun cerrar() { server.close() }

    @Test fun inicioSinCambiosNoSeVuelveALeer() = runBlocking {
        val a = Api.home(20, ctx)
        assertEquals("Películas populares", a.single().title)
        val b = Api.home(20, ctx)
        assertSame(a, b) // 304: el mismo inicio, sin leer nada
        assertEquals(listOf("/v1/home ", "/v1/home W/\"h1\""), seen.toList())
        // «Se cierra la app»: lo guardado en el equipo (binario) sale al instante y se renueva con su huella
        olvidar(); seen.clear()
        val c = Api.homeCached(ctx)!!
        assertEquals(a, c)
        assertSame(c, Api.home(20, ctx))
        assertEquals(listOf("/v1/home W/\"h1\""), seen.toList())
    }

    @Test fun fichaSinCambiosUsaLaGuardada() = runBlocking {
        val a = Api.details("movie", "tt1")
        assertEquals("Uno", a.title)
        assertTrue(a.hasRelated)
        // «Se cierra la app» y la guardada es vieja (> 30 min): sale al instante y se renueva de fondo con su huella
        olvidar(); seen.clear()
        java.io.File(ctx.filesDir, "fichas/m_tt1.bin").setLastModified(System.currentTimeMillis() - 3600_000L)
        assertEquals(a, Api.details("movie", "tt1"))
        val t0 = System.currentTimeMillis()
        while (seen.isEmpty() && System.currentTimeMillis() - t0 < 5000) Thread.sleep(20)
        Thread.sleep(200)
        assertEquals(listOf("/v1/movies/tt1 W/\"f1\""), seen.toList())
        assertTrue(System.currentTimeMillis() - java.io.File(ctx.filesDir, "fichas/m_tt1.bin").lastModified() < 60_000) // renovada: queda fresca
    }
}
