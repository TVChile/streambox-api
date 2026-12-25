package dev.tvchile.app

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

// Video preparado al abrir la ficha (1.9.175): se deja listo el enlace ganador y NUNCA se pide Nuve+
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrepTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())

    // Servidor mínimo: /v1/... = la respuesta del play; /video.m3u8 = una lista m3u8
    private fun server(play: (Int) -> String): Int {
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val path = (rd.readLine() ?: return@use).split(" ")[1]
                        while ((rd.readLine() ?: "").isNotEmpty()) { }
                        asked += path
                        val (type, body) = if (path.startsWith("/v1/")) "application/json" to play(srv.localPort)
                            else "application/vnd.apple.mpegurl" to "#EXTM3U\n#EXTINF:4,\nseg0.ts\n"
                        val b = body.toByteArray()
                        so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        return srv.localPort
    }

    private fun req(port: Int, id: String) = JSONObject().put("api", "http://127.0.0.1:$port").put("key", "k")
        .put("path", "/movies/$id").put("title", "Prueba")

    private fun waitFor(item: String): Prep.Ready? {
        repeat(100) { Prep.take(item)?.let { return it }; Thread.sleep(50) }
        return null
    }

    @Test fun preparaElEnlaceSinNuve() {
        val port = server { p -> JSONObject().put("url", "http://127.0.0.1:$p/video.m3u8").put("source", "DeepFlix")
            .put("sourceId", "deepflix").put("contentType", "application/vnd.apple.mpegurl").toString() }
        Prep.prepare(ctx, req(port, "tt1"))
        val r = waitFor("/movies/tt1")
        assertNotNull(r)
        assertEquals("DeepFlix", r!!.source)
        assertTrue(r.hls)
        val play = asked.first { it.startsWith("/v1/") }
        assertFalse("no debe pedir Nuve+ (nv=1)", play.contains("nv=1"))
        assertTrue("Nuve+ va en disabled", java.net.URLDecoder.decode(play, "UTF-8").contains("app.nuvehub.plus"))
        assertFalse(play.contains("pf=1") || play.contains("lm=1")) // sin torrents
        assertNull(Prep.take("/movies/tt1")) // se entrega una sola vez
    }

    @Test fun descartaNuve() {
        val port = server { _ -> JSONObject().put("url", "https://plus.example/x").put("source", "Nuve+")
            .put("nuve", JSONObject().put("base", "https://plus.example/cuenta")).toString() }
        Prep.prepare(ctx, req(port, "tt2"))
        assertNull(waitFor("/movies/tt2"))
        assertTrue(asked.none { it.contains("plus.example") })
    }

    // 25-12: un título que solo está en Filemoon (anime) necesita la ventana: eso no es «nadie lo tiene» (antes quedaba
    // marcado así y al tocar Reproducir se le preguntaba primero a Nuve+)
    @Test fun loQueNecesitaLaVentanaNoVaANuve() {
        val port = server { _ -> JSONObject().put("hoster", JSONObject().put("host", "filemoon").put("code", "abc")).put("source", "AnimeNeon").put("sourceId", "animeneon").toString() }
        CineCalidad.fastHosts = listOf("http://127.0.0.1:1")
        try {
            Prep.prepare(ctx, req(port, "tt4"))
            val t = System.currentTimeMillis()
            Prep.await("/movies/tt4", 6_000L)
            assertTrue("tocar Reproducir no espera la ventana", System.currentTimeMillis() - t < 2_500)
            assertNull(Prep.take("/movies/tt4"))
            assertFalse(Prep.onlyNuve("/movies/tt4"))
        } finally { CineCalidad.fastHosts = null }
    }

    @Test fun ningunaFuenteLoTieneVaDirectoANuve() {
        // La única opción es un enlace que no responde con video: la carrera termina sin ganador
        val port = server { p -> JSONObject().put("url", "http://127.0.0.1:$p/v1/no-es-video").put("source", "DeepFlix").toString() }
        Prep.prepare(ctx, req(port, "tt3"))
        Prep.await("/movies/tt3", 5_000L)
        assertNull(Prep.take("/movies/tt3"))
        assertTrue(Prep.onlyNuve("/movies/tt3"))
        assertFalse(Prep.onlyNuve("/movies/tt1"))
    }
}
