package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

// 1.9.234: la guía se renueva cada hora pidiendo cada archivo con su huella (If-None-Match). Si no cambió, Pages
// responde 304 sin cuerpo y se reusa lo que ya estaba; si cambió uno, solo ese se vuelve a bajar y armar.
// Un servidor local hace de Pages (index.json + un archivo por canal) y anota qué se pidió y con qué huella.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EpgEtagTest {
    private lateinit var server: ServerSocket
    private val log = CopyOnWriteArrayList<String>() // "ruta|huella"
    private val files = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>() // ruta → (huella, cuerpo)

    private fun grid(title: String) = """{"grid":{${(1..7).joinToString(",") { "\"$it\":[{\"start\":\"00:00\",\"stop\":\"12:00\",\"title\":\"$title\"},{\"start\":\"12:00\",\"stop\":\"00:00\",\"title\":\"$title\"}]" }}}}"""

    @Before fun up() {
        files["/epg/index.json"] = "" to """{"channels":[{"id":"uno","url":"uno.json","tvgId":["uno"]},{"id":"dos","url":"dos.json","tvgId":["dos"]}]}"""
        files["/epg/uno.json"] = "W/\"u1\"" to grid("Uno A")
        files["/epg/dos.json"] = "W/\"d1\"" to grid("Dos A")
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val rd = s.getInputStream().bufferedReader()
                    val path = rd.readLine()?.split(' ')?.getOrNull(1)?.substringBefore('?') ?: return@use
                    var inm: String? = null
                    while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break; if (l.lowercase().startsWith("if-none-match:")) inm = l.substringAfter(':').trim() }
                    log.add("$path|${inm ?: ""}")
                    val out = s.getOutputStream()
                    val f = files[path]
                    when {
                        f == null -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        f.first.isNotEmpty() && inm == f.first -> out.write("HTTP/1.1 304 Not Modified\r\nETag: ${f.first}\r\nConnection: close\r\n\r\n".toByteArray())
                        else -> {
                            val b = f.second.toByteArray()
                            val tag = if (f.first.isNotEmpty()) "ETag: ${f.first}\r\n" else ""
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n${tag}Content-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(b)
                        }
                    }
                    out.flush()
                }
            }
        }.apply { isDaemon = true }.start()
        Api.webOverride = "http://127.0.0.1:${server.localPort}/"
        for ((n, v) in listOf("chans" to emptyList<Any>(), "loadedAt" to 0L, "refreshing" to false, "forced" to false, "matchOf" to null))
            runCatching { Epg::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Epg, v) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        java.io.File(ctx.filesDir, "epg_cache.bin").delete(); java.io.File(ctx.filesDir, "epg_cache.json").delete()
        ctx.getSharedPreferences("epg_etags", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun down() { Api.webOverride = null; server.close() }

    // Corre ensure() en otro hilo mientras el principal atiende sus avisos; devuelve cuántas veces avisó «cambió»
    private fun ensure(ctx: Context): Int {
        var ready = 0
        Epg::class.java.getDeclaredField("loadedAt").apply { isAccessible = true }.set(Epg, 0L) // como si pasara la hora
        val t = Thread { kotlinx.coroutines.runBlocking { Epg.ensure(ctx) { ready++ } } }.apply { start() }
        val loop = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val until = System.currentTimeMillis() + 10_000
        while (t.isAlive && System.currentTimeMillis() < until) { loop.idle(); Thread.sleep(10) }
        loop.idle()
        return ready
    }

    private val uno = Api.Channel(1, "Uno", "General", "https://x.test/1.m3u8", null, tvgId = "uno")
    private val dos = Api.Channel(2, "Dos", "General", "https://x.test/2.m3u8", null, tvgId = "dos")

    @Test fun soloBajaLoQueCambio() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(1, ensure(ctx))
        assertEquals("Uno A", Epg.slotFor(uno)!!.now!!.title)
        // 1.ª vez: sin huellas
        assertTrue(log.contains("/epg/uno.json|") && log.contains("/epg/dos.json|"))

        // Nada cambió: se pide con huella, 304, no avisa cambios ni reescribe la guía guardada
        log.clear()
        val bin = java.io.File(ctx.filesDir, "epg_cache.bin"); val size = bin.length()
        assertEquals(0, ensure(ctx))
        assertTrue(log.toString(), log.contains("/epg/uno.json|W/\"u1\"") && log.contains("/epg/dos.json|W/\"d1\""))
        assertEquals("Uno A", Epg.slotFor(uno)!!.now!!.title)
        assertEquals(size, bin.length())

        // Cambió solo «dos»: se arma de nuevo con lo nuevo de «dos» y lo de siempre de «uno»
        files["/epg/dos.json"] = "W/\"d2\"" to grid("Dos B")
        log.clear()
        assertEquals(1, ensure(ctx))
        assertEquals("Uno A", Epg.slotFor(uno)!!.now!!.title)
        assertEquals("Dos B", Epg.slotFor(dos)!!.now!!.title)
        assertEquals("W/\"d2\"", ctx.getSharedPreferences("epg_etags", Context.MODE_PRIVATE).getString("dos", null))

        // Se cae un archivo: queda la guía que ya había de ese canal
        files.remove("/epg/uno.json")
        ensure(ctx)
        assertNotNull(Epg.slotFor(uno))
        assertEquals("Uno A", Epg.slotFor(uno)!!.now!!.title)
    }
}
