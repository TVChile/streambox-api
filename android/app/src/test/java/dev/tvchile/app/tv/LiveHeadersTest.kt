package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

// Cabeceras del video por canal (09-11): la app pide la lista del canal con el Referer y el User-Agent puestos en /tv,
// en el reproductor principal y en la reserva. Un servidor local hace de canal y anota lo que llega.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class LiveHeadersTest {
    private lateinit var server: ServerSocket
    private val seen = ConcurrentHashMap<String, Pair<String?, String?>>() // ruta → (Referer, User-Agent)
    private var port = 0

    // Servidor HTTP mínimo: anota la ruta y las cabeceras de cada pedido y responde una lista m3u8 corta
    @Before fun up() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); port = server.localPort
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val rd = s.getInputStream().bufferedReader()
                        val first = rd.readLine() ?: return@use
                        val path = first.split(" ").getOrNull(1)?.substringBefore('?') ?: "/"
                        val h = HashMap<String, String>()
                        while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) h[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
                        seen[path] = h["referer"] to h["user-agent"]
                        val body = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:2.0,\nseg1.ts\n".toByteArray()
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(body); out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
    }
    @After fun down() { server.close() }

    private fun ch(id: Int, path: String) = Api.Channel(id, "Canal $id", "Nacionales", "http://127.0.0.1:$port/$path", null,
        headers = JSONObject().put("Referer", "https://sitio-del-canal.cl/").put("User-Agent", "MiUA/1.0"))

    private fun waitFor(path: String) {
        val loop = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + 8000
        while (!seen.containsKey(path) && System.currentTimeMillis() < end) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(50) }
    }

    @Test fun principalYReservaMandanLasCabeceras() {
        val main = ch(1, "principal.m3u8"); val next = ch(2, "reserva.m3u8")
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(main)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get()
        waitFor("/principal.m3u8")
        assertTrue("el canal principal no pidió la lista", seen.containsKey("/principal.m3u8"))
        assertEquals("https://sitio-del-canal.cl/", seen["/principal.m3u8"]?.first)
        assertEquals("MiUA/1.0", seen["/principal.m3u8"]?.second)
        // reserva
        LiveActivity::class.java.getDeclaredField("preloadPending").apply { isAccessible = true }.set(act, next)
        LiveActivity::class.java.declaredMethods.first { it.name == "startStandby" && it.parameterCount == 2 }.apply { isAccessible = true }.invoke(act, next, true)
        waitFor("/reserva.m3u8")
        assertEquals("https://sitio-del-canal.cl/", seen["/reserva.m3u8"]?.first)
        assertEquals("MiUA/1.0", seen["/reserva.m3u8"]?.second)
        c.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun guardarYLeerElCanalConservaLasCabeceras() {
        val back = Api.channelFrom(Api.channelJson(ch(5, "x.m3u8")))!!
        assertEquals("MiUA/1.0", back.userAgent())
        assertEquals(mapOf("Referer" to "https://sitio-del-canal.cl/"), back.extraHeaders())
    }
}
