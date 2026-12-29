package dev.tvchile.app.tv

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// 11-12 (el usuario: «sigue pegándose»): el servidor de video de GTD que le toca a la TV box (tv-cdn02) deja de
// contestar ~30 s. Si un servidor de video no contesta, el mismo pedido va a un servidor hermano, sin que el
// reproductor vea otra dirección. Aquí: e1 no existe (conexión rechazada), e2 y e3 son servidores locales.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveEdgesTest {
    private val servers = ArrayList<ServerSocket>()
    private val lookups = ConcurrentHashMap<String, AtomicInteger>()
    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private var port = 0
    private lateinit var http: OkHttpClient

    /** Un servidor que responde la lista con su nombre; los caminos de [missing] dan 404. */
    private fun serve(ip: String, name: String, missing: Set<String>): ServerSocket {
        val srv = if (port == 0) ServerSocket(0, 50, InetAddress.getByName(ip)) else ServerSocket(port, 50, InetAddress.getByName(ip))
        port = srv.localPort
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.use { so ->
                            val inp = so.getInputStream()
                            fun line(): String { val b = StringBuilder(); while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.append(c.toChar()) }; return b.toString() }
                            val path = line().split(' ')[1]
                            while (line().isNotEmpty()) { }
                            hits.getOrPut(name) { AtomicInteger() }.incrementAndGet()
                            val (code, body) = if (path in missing) "404 Not Found" to "no" else "200 OK" to "#EXTM3U\n#$name $path\n"
                            so.getOutputStream().apply {
                                write("HTTP/1.1 $code\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); flush()
                            }
                        }
                    }
                }
            }
        }
        return srv
    }

    @Before fun up() {
        LiveEdges.resetForTests()
        LiveEdges.families = listOf(LiveEdges.Family(setOf("front.test"), listOf("e1.test", "e2.test", "e3.test")))
        servers += serve("127.0.0.1", "A", setOf("/ninguno.m3u8"))
        servers += serve("127.0.0.2", "B", setOf("/solo-a.m3u8", "/ninguno.m3u8"))
        val ips = mapOf("e1.test" to "127.0.0.3", "front.test" to "127.0.0.3", "e2.test" to "127.0.0.2", "e3.test" to "127.0.0.1", "otro.test" to "127.0.0.1")
        http = OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    lookups.getOrPut(hostname) { AtomicInteger() }.incrementAndGet()
                    return listOf(InetAddress.getByName(ips.getValue(hostname)))
                }
            })
            .connectTimeout(2, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS)
            .addInterceptor(LiveEdges.interceptor).build()
    }

    @After fun down() { servers.forEach { runCatching { it.close() } }; LiveEdges.resetForTests() }

    private fun get(host: String, path: String) = http.newCall(Request.Builder().url("http://$host:$port$path").build()).execute()

    @Test fun pideAOtroServidorSiNoConecta() {
        get("e1.test", "/live/index.m3u8").use { r ->
            assertEquals(200, r.code)
            assertTrue(r.body!!.string().contains("#B "))
            assertEquals("el reproductor ve la dirección de siempre", "e1.test", r.request.url.host)
            assertEquals("e2.test", r.header(LiveEdges.HEADER))
        }
        assertEquals(1, LiveEdges.switches)
        // El siguiente pedido va directo al que anduvo: no vuelve a probar el caído
        get("e1.test", "/live/seg2.ts").use { r -> assertEquals(200, r.code); assertTrue(r.body!!.string().contains("#B ")) }
        assertEquals("no se vuelve a probar el caído", 1, lookups["e1.test"]?.get())
        assertTrue(LiveEdges.summary(), LiveEdges.summary().contains("e1.test → e2.test"))
    }

    @Test fun hermanoSinElCanalSigueConOtro() {
        // e2 no tiene esa lista (404): se pide a otro (e1 caído, e3 la tiene)
        get("e2.test", "/solo-a.m3u8").use { r ->
            assertEquals(200, r.code)
            assertTrue(r.body!!.string().contains("#A "))
            assertEquals("e2.test", r.request.url.host)
        }
    }

    @Test fun siNingunoAndaQuedaElErrorDeSiempre() {
        get("e2.test", "/ninguno.m3u8").use { r ->
            assertEquals("el reproductor recibe el 404 de siempre", 404, r.code)
            assertEquals("e2.test", r.request.url.host)
        }
        // El pedido mismo con 404 no queda apartado (un trozo que aún no llega): el siguiente pedido vuelve a él
        assertTrue(LiveEdges.order(LiveEdges.families[0], "e2.test").first() == "e2.test")
        // Un hermano con 404 sí (no tiene el canal), y el caído también
        assertFalse("e3.test" in LiveEdges.order(LiveEdges.families[0], "e2.test"))
        assertFalse("e1.test" in LiveEdges.order(LiveEdges.families[0], "e2.test"))
    }

    // 1.9.426: el de siempre no conecta y los hermanos dicen «no lo tengo» (en la TV box de Entel, tv-cdn06/07/08 con
    // 403): el reproductor recibe el error de red del de siempre, no el 403 de un hermano
    @Test fun corteDeRedNoSeDisfrazaDe403() {
        val e = runCatching { get("e1.test", "/ninguno.m3u8").close() }.exceptionOrNull()
        assertTrue("debía llegar el error de conexión, llegó: $e", e is java.io.IOException)
        // Los hermanos que no lo tienen quedan apartados (3 h): el siguiente corte no les vuelve a preguntar
        assertFalse("e2.test" in LiveEdges.order(LiveEdges.families[0], "e1.test").drop(1))
    }

    @Test fun redirectorCaidoVaDirectoAUnServidor() {
        get("front.test", "/live/index.m3u8").use { r ->
            assertEquals(200, r.code)
            assertTrue(r.body!!.string().contains("#B "))
            // Como si el redirector hubiera mandado ahí: el reproductor ve esa dirección (las listas y trozos van ahí)
            assertEquals("e2.test", r.request.url.host)
        }
    }

    // 29-12 (TVN 66 s pegado con 404 mientras el redirector contestaba): si ningún servidor de video lo tiene, se le
    // pregunta al redirector por la misma ruta; el reproductor sigue viendo la dirección de siempre
    @Test fun siNingunoLoTieneSePreguntaAlRedirector() {
        LiveEdges.families = listOf(LiveEdges.Family(setOf("otro.test"), listOf("e2.test")))
        get("e2.test", "/solo-a.m3u8").use { r ->
            assertEquals(200, r.code)
            assertTrue(r.body!!.string().contains("#A "))
            assertEquals("e2.test", r.request.url.host)
        }
        // Como mucho 1 vez cada 2 s: el pedido siguiente recibe el 404 de siempre, sin otra vuelta
        val n = hits["A"]!!.get()
        get("e2.test", "/solo-a.m3u8").use { r -> assertEquals(404, r.code) }
        assertEquals(n, hits["A"]!!.get())
    }

    @Test fun otrosServidoresNoSeTocan() {
        get("otro.test", "/live/index.m3u8").use { r -> assertEquals(200, r.code); assertEquals(null, r.header(LiveEdges.HEADER)) }
        assertEquals(0, LiveEdges.switches)
    }

    @Test fun siTodosLosHermanosEstanMalSePruebaElPedido() {
        val f = LiveEdges.families[0]
        listOf("e1.test", "e2.test", "e3.test").forEach { LiveEdges.markDown(it, "prueba") }
        assertEquals(listOf("e2.test"), LiveEdges.order(f, "e2.test"))
    }
}
