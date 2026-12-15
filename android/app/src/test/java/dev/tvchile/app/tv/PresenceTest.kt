package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

// 15-12 (panel /familias: conectado / desconectado, qué se ve, historial y «pedir actualizar»): la app avisa al abrirse
// con lo que se ve, lo visto 1 min o más va al historial y al quedar atrás avisa que se desconectó
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PresenceTest {
    class Mira : Activity(), Presence.Watching {
        var item: Presence.Item? = null
        override fun watching() = item
    }

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var srv: ServerSocket
    private val bodies = CopyOnWriteArrayList<JSONObject>()

    private fun server() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val ins = so.getInputStream()
                        fun line(): String { val sb = StringBuilder(); while (true) { val c = ins.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()) }; return sb.toString() }
                        line()
                        var len = 0
                        while (true) { val h = line(); if (h.isEmpty()) break; if (h.lowercase().startsWith("content-length:")) len = h.substringAfter(':').trim().toInt() }
                        if (len > 0) bodies += JSONObject(String(ins.readNBytes(len)))
                        val b = """{"ok":true,"cmd":null}""".toByteArray()
                        so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        for ((name, v) in listOf("base" to "http://127.0.0.1:${srv.localPort}", "key" to "prueba")) {
            Api::class.java.getDeclaredField(name).apply { isAccessible = true }.set(Api, v)
        }
        for (p in listOf("fam", "presence")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        Family.resetForTests()
    }

    @After fun fin() { runCatching { srv.close() } }

    private fun waitFor(n: Int) { var i = 0; while (bodies.size < n && i++ < 250) { Thread.sleep(20); shadowOf(android.os.Looper.getMainLooper()).idle() } }

    @Test fun avisaConectadoHistorialYDesconectado() {
        server()
        Presence.init(ctx)
        val a = Robolectric.buildActivity(Mira::class.java).create().get()
        a.item = Presence.Item("l", "canal:5", "TVN")
        Presence.screenStarted(a); Presence.appStarted()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        waitFor(1)
        val first = bodies.first()
        assertEquals("presence", first.getString("action"))
        assertTrue(first.getBoolean("on"))
        // 2 min en TVN y después una serie
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(120))
        a.item = Presence.Item("v", "series:tt1", "Dexter", "T1:E1 · Piloto")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(50)) // cambio: aviso a los 30 s
        waitFor(2)
        val second = bodies[1]
        assertEquals("series:tt1", second.getJSONObject("w").getString("k"))
        val done = second.getJSONArray("done")
        assertEquals(1, done.length())
        assertEquals("canal:5", done.getJSONObject(0).getString("k"))
        assertTrue(done.getJSONObject(0).getInt("m") >= 2)
        // 30 s de la serie (menos de 1 min: no va al historial) y la app queda atrás
        Presence.screenStopped(a); Presence.appStopped()
        waitFor(3)
        val last = bodies.last()
        assertEquals(false, last.getBoolean("on"))
        assertEquals(0, last.getJSONArray("done").length())
    }
}
