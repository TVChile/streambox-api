package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

// Lista de canales guardada en el equipo (1.9.176): se guarda con su huella, un 304 usa la guardada y, si la API
// no responde, también. Un servidor local hace de API y anota la huella que llega en cada pedido.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveCacheTest {
    private lateinit var server: ServerSocket
    private var port = 0
    private val sent = CopyOnWriteArrayList<String?>() // If-None-Match de cada pedido
    @Volatile private var etag = "W/\"uno\""
    @Volatile private var body = lista("Canal Uno")

    private fun lista(name: String) = """{"categories":["Nacionales"],"channels":[{"id":1,"name":"$name","category":"Nacionales","url":"https://x.test/1.m3u8"}]}"""

    @Before fun up() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); port = server.localPort
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val rd = s.getInputStream().bufferedReader()
                    rd.readLine() ?: return@use
                    var inm: String? = null
                    while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break; if (l.lowercase().startsWith("if-none-match:")) inm = l.substringAfter(':').trim() }
                    sent.add(inm)
                    val out = s.getOutputStream()
                    if (inm == etag) out.write("HTTP/1.1 304 Not Modified\r\nETag: $etag\r\nConnection: close\r\n\r\n".toByteArray())
                    else {
                        val b = body.toByteArray()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nETag: $etag\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(b)
                    }
                    out.flush()
                }
            }
        }.apply { isDaemon = true }.start()
        apunta("http://127.0.0.1:$port")
    }
    @After fun down() { server.close() }

    private fun apunta(base: String) {
        for ((name, v) in listOf("base" to base, "key" to "prueba")) Api::class.java.getDeclaredField(name).apply { isAccessible = true }.set(Api, v)
    }

    @Test fun guardaUsaHuellaYSigueSinApi() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        File(ctx.filesDir, "live_cache.json").delete(); File(ctx.filesDir, "live_cache.bin").delete(); Api::class.java.getDeclaredField("liveMem").apply { isAccessible = true }.set(Api, null)
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().clear().commit()

        // 1) Primera vez: sin huella, llega la lista y se guarda
        assertEquals("Canal Uno", Api.live(ctx).single().name)
        assertNull(sent[0])
        // 2) Sin cambios: manda la huella, la API dice 304 y sale la guardada
        assertEquals("Canal Uno", Api.live(ctx).single().name)
        assertEquals("W/\"uno\"", sent[1])
        // 3) Cambió la lista: nueva huella, se guarda la nueva
        etag = "W/\"dos\""; body = lista("Canal Dos")
        assertEquals("Canal Dos", Api.live(ctx).single().name)
        assertEquals("Canal Dos", Api.live(ctx).single().name)
        assertEquals("W/\"dos\"", sent[3])
        // 4) API caída: sale la guardada
        apunta("http://127.0.0.1:9")
        assertEquals("Canal Dos", Api.live(ctx).single().name)
    }
}
