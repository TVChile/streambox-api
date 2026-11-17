package dev.tvchile.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

// 1.9.190: el plan de cada título (las opciones de la API) queda guardado y la carrera parte con él sin esperar a la
// API; nunca guarda Nuve+ ni torrents; si ninguna opción sirve, se olvida.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlanTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var srv: ServerSocket
    private val base get() = "http://127.0.0.1:${srv.localPort}"

    @Before fun up() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val path = (rd.readLine() ?: return@use).split(" ")[1]
                        while ((rd.readLine() ?: "").isNotEmpty()) { }
                        val out = so.getOutputStream()
                        if (path == "/v.m3u8") { val b = "#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray(); out.write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b) }
                        else out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                }
            }
        }
    }

    @After fun down() { srv.close() }

    @Test fun conPlanParteSinApi() {
        val r = JSONObject().put("url", "$base/v.m3u8").put("contentType", "application/vnd.apple.mpegurl").put("source", "Directo").put("sourceId", "directo")
            .put("race", JSONArray().put(JSONObject().put("url", "$base/muerto.m3u8").put("sourceId", "otro")))
        Prep.savePlan(ctx, "/movies/tt1", r)
        assertTrue(Prep.hasPlan(ctx, "/movies/tt1"))
        val win = Prep.fromPlan(ctx, "/movies/tt1", "/movies/tt1")
        assertNotNull(win)
        assertEquals("$base/v.m3u8", win!!.url)
        assertEquals("directo", win.sourceId)
    }

    @Test fun nuncaNuveNiTorrents() {
        Prep.savePlan(ctx, "/movies/tt2", JSONObject().put("url", "https://nuve/").put("nuve", JSONObject().put("id", 1)))
        Prep.savePlan(ctx, "/movies/tt3", JSONObject().put("url", "magnet:x").put("peerflix", JSONObject()))
        assertFalse(Prep.hasPlan(ctx, "/movies/tt2"))
        assertFalse(Prep.hasPlan(ctx, "/movies/tt3"))
    }

    @Test fun planQueNoSirveSeOlvida() {
        Prep.savePlan(ctx, "/movies/tt4", JSONObject().put("url", "$base/muerto.m3u8").put("sourceId", "x"))
        assertNull(Prep.fromPlan(ctx, "/movies/tt4", "/movies/tt4"))
        assertFalse(Prep.hasPlan(ctx, "/movies/tt4"))
    }
}
