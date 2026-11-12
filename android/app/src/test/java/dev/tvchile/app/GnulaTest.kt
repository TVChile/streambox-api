package dev.tvchile.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

// GnulaHD (12-11): un servidor local hace de Vidara y de Savefiles (nunca se prueba contra los reales). Se comprueba
// que Vidara va primero, que si falla se usa Savefiles, que se mandan las cabeceras de su página y que sin enlace en
// ninguno se pasa a la siguiente fuente (NotFound).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GnulaTest {
    private lateinit var server: ServerSocket
    private var port = 0
    private val routes = ConcurrentHashMap<String, String>() // ruta → cuerpo
    private val seen = ConcurrentHashMap<String, Pair<Map<String, String>, String>>() // ruta → cabeceras, cuerpo

    @Before fun up() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); port = server.localPort
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val input = s.getInputStream().bufferedReader()
                        val first = input.readLine() ?: return@use
                        val path = (first.split(" ").getOrNull(1) ?: "/").substringBefore('?')
                        val h = HashMap<String, String>()
                        while (true) { val l = input.readLine() ?: break; if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) h[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
                        val len = h["content-length"]?.toIntOrNull() ?: 0
                        val body = CharArray(len).also { var n = 0; while (n < len) { val r = input.read(it, n, len - n); if (r < 0) break; n += r } }
                        seen[path] = h to String(body)
                        val reply = routes[path]
                        val bytes = (reply ?: "no").toByteArray()
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 ${if (reply != null) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(bytes); out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
        Gnula.vidaraBase = "http://127.0.0.1:$port/vd"
        Gnula.savefilesBase = "http://127.0.0.1:$port/sf"
    }

    @After fun down() { server.close() }

    private fun info(vararg s: Pair<String, String>) = JSONObject().put("servers",
        JSONArray().apply { s.forEach { (host, code) -> put(JSONObject().put("host", host).put("code", code)) } })

    @Test fun vidaraPrimero() {
        routes["/vd/api/stream"] = """{"streaming_url":"https://cdn.example/hls/abc/master.m3u8?token=1"}"""
        routes["/sf/dl"] = """<script>file:"https://s4.example/hls2/x/master.m3u8?t=2"</script>"""
        val v = Gnula.resolve(info("vidara" to "AAA", "savefiles" to "BBB"))
        assertEquals("https://cdn.example/hls/abc/master.m3u8?token=1", v.url)
        assertEquals("http://127.0.0.1:$port/vd/e/AAA", v.headers["Referer"])
        val (h, body) = seen["/vd/api/stream"]!!
        assertEquals("http://127.0.0.1:$port/vd/e/AAA", h["referer"])
        assertEquals("AAA", JSONObject(body).getString("filecode"))
        assertTrue("no debe pedir Savefiles si Vidara sirvió", seen["/sf/dl"] == null)
    }

    @Test fun siVidaraFallaUsaSavefiles() {
        routes["/sf/dl"] = """<script>sources:[{file:"https://s4.example/hls2/x/master.m3u8?t=2&i=0.0"}]</script>"""
        val v = Gnula.resolve(info("vidara" to "AAA", "savefiles" to "BBB"))
        assertEquals("https://s4.example/hls2/x/master.m3u8?t=2&i=0.0", v.url)
        assertTrue(seen["/sf/dl"]!!.second.contains("file_code=BBB"))
    }

    @Test(expected = Gnula.NotFound::class) fun sinEnlaceEsNotFound() {
        routes["/vd/api/stream"] = """{"streaming_url":null}"""
        routes["/sf/dl"] = "<html>archivo borrado</html>"
        Gnula.resolve(info("vidara" to "AAA", "savefiles" to "BBB"))
    }
}
