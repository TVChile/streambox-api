package dev.tvchile.app

import org.json.JSONObject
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

// VidRift (11-11): un servidor local hace de VidRift (nunca se prueba contra el real). Se comprueba que se elige el
// maestro con audio latino + inglés, que sin latino se usa el doblaje latino de Orion o se pregunta a otro
// servidor, y que sin latino en ninguna parte se pasa a la siguiente fuente (NotFound).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VidRiftTest {
    private lateinit var server: ServerSocket
    @Volatile private var lento: String? = null
    private var port = 0
    private val routes = ConcurrentHashMap<String, String>() // ruta → cuerpo
    private val seen = ConcurrentHashMap<String, Map<String, String>>() // ruta → cabeceras

    private fun master(vararg audio: String, height: Int = 1080) = buildString {
        append("#EXTM3U\n")
        audio.forEach { append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",$it\n") }
        append("#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=${height * 16 / 9}x$height,AUDIO=\"a\"\nv.m3u8\n")
    }

    @Before fun up() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); port = server.localPort
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val rd = s.getInputStream().bufferedReader()
                        val first = rd.readLine() ?: return@use
                        val full = first.split(" ").getOrNull(1) ?: "/"
                        val path = full.substringBefore('?')
                        val h = HashMap<String, String>()
                        while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) h[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
                        val key = if (path.startsWith("/api/source/")) "$path?provider=" + full.substringAfter("provider=").substringBefore('&') else path
                        seen[key] = h
                        if (lento != null && full.contains(lento!!)) Thread.sleep(600)
                        val body = routes[key]
                        val bytes = (body ?: "no").toByteArray()
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 ${if (body != null) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(bytes); out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
    }
    @After fun down() { server.close() }

    private val base get() = "http://127.0.0.1:$port"
    private fun info(type: String = "movie") = JSONObject().put("embed", base).put("parent", "https://7movies.ac").put("type", type).put("tmdb", "157336")
        .apply { if (type == "series") put("season", 1).put("episode", 2) }

    @Test fun eligeElMaestroDual() {
        routes["/api/boot/movie/157336"] = JSONObject().put("meta", JSONObject()
            .put("bigbangUrl", "$base/bb.m3u8").put("vexonUrl", "$base/vx.m3u8").put("playbackToken", "t")).toString()
        routes["/bb.m3u8"] = master("""NAME="Latin American Spanish",LANGUAGE="es-MX"""", height = 720)
        routes["/vx.m3u8"] = master("""NAME="English",LANGUAGE="en"""", """NAME="Latin American Spanish",LANGUAGE="es-419"""", height = 1080)
        val v = VidRift.resolve(info())
        assertEquals("$base/vx.m3u8", v.url)
        assertTrue(v.dual)
        assertEquals(1080, v.height)
        // El boot lleva las cabeceras de la página de 7movies
        assertEquals("https://7movies.ac", seen["/api/boot/movie/157336"]?.get("x-embed-parent"))
        assertEquals(VidRift.UA, seen["/api/boot/movie/157336"]?.get("user-agent"))
    }

    @Test fun sinLatinoEnElMaestroUsaOrion() {
        routes["/api/boot/tv/157336/1/2"] = JSONObject().put("meta", JSONObject()
            .put("bigbangUrl", "$base/bb.m3u8").put("playbackToken", "t")
            .put("orionStreams", org.json.JSONArray()
                .put(JSONObject().put("url", "/api/orion/es").put("name", "Orion · Spanish"))
                .put(JSONObject().put("url", "/api/orion/lat").put("name", "Orion · Latin American Spanish")))).toString()
        routes["/bb.m3u8"] = master("""NAME="English",LANGUAGE="en"""", """NAME="Spanish",LANGUAGE="es"""")
        val v = VidRift.resolve(info("series"))
        assertEquals("$base/api/orion/lat", v.url)
        assertFalse(v.dual)
        assertEquals("$base/embed2/play", v.headers["Referer"]) // Orion pide el Referer de su reproductor
    }

    @Test fun preguntaAOtroServidor() {
        routes["/api/boot/movie/157336"] = JSONObject().put("meta", JSONObject().put("playbackToken", "t")).toString()
        routes["/api/source/movie/157336?provider=titan"] = JSONObject().put("streams", org.json.JSONArray()
            .put(JSONObject().put("url", "$base/titan.m3u8").put("name", "Titan · Latino"))).toString()
        assertEquals("$base/titan.m3u8", VidRift.resolve(info()).url)
        assertTrue(seen.containsKey("/api/source/movie/157336?provider=orion"))
    }

    // 25-12: de a 3 a la vez, pero gana el de más arriba aunque uno de abajo conteste antes
    @Test fun aLaVezPeroGanaElDeMasArriba() {
        routes["/api/boot/movie/157336"] = JSONObject().put("meta", JSONObject().put("playbackToken", "t")).toString()
        for (n in listOf("titan", "atlas")) routes["/api/source/movie/157336?provider=$n"] = JSONObject().put("streams", org.json.JSONArray()
            .put(JSONObject().put("url", "$base/$n.m3u8").put("name", "$n · Latino"))).toString()
        lento = "provider="
        val t = System.currentTimeMillis()
        assertEquals("$base/titan.m3u8", VidRift.resolve(info()).url)
        val ms = System.currentTimeMillis() - t
        assertTrue("tardó $ms ms (de a uno serían 1200)", ms < 1_100)
    }

    @Test(expected = VidRift.NotFound::class) fun sinLatinoPasaALaSiguiente() {
        routes["/api/boot/movie/157336"] = JSONObject().put("meta", JSONObject()
            .put("bigbangUrl", "$base/bb.m3u8").put("playbackToken", "t")).toString()
        routes["/bb.m3u8"] = master("""NAME="English",LANGUAGE="en"""", """NAME="Spanish",LANGUAGE="es"""")
        VidRift.resolve(info())
    }

    @Test(expected = VidRift.NotFound::class) fun noLoTiene() {
        VidRift.resolve(info()) // boot 404
    }

    @Test fun leeElMaestro() {
        val m = VidRift.parseMaster(master("""NAME="Original",LANGUAGE="en"""", """NAME="Español (Latinoamérica)",LANGUAGE="spa"""", height = 2160))
        assertTrue(m.latino); assertTrue(m.english); assertEquals(2160, m.height)
        assertFalse(VidRift.parseMaster(master("""NAME="Castellano",LANGUAGE="es-ES"""")).latino)
    }
}
