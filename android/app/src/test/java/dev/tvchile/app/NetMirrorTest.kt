package dev.tvchile.app

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections

// NetMirror (15-11): un servidor local hace de los espejos de Netflix ("Ott: nf") y de Prime ("Ott: pv"); nunca se
// prueba contra el real. Se comprueba: si Netflix no lo tiene en latino se pasa a Prime; de las dos "Spanish" de Prime
// se elige la 1.ª (la latina); si la ficha dice que no hay español, no se pide el video; y sin latino en ninguno,
// NotFound (la app pasa a la siguiente fuente).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetMirrorTest {
    private lateinit var server: ServerSocket
    private var port = 0
    private val routes = HashMap<String, String>() // "ott ruta" → cuerpo
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf()) // "ott ruta"

    private val base get() = "http://127.0.0.1:$port"

    @Before fun up() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); port = server.localPort
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val input = s.getInputStream().bufferedReader()
                        val first = input.readLine() ?: return@use
                        val full = first.split(" ").getOrNull(1) ?: "/"
                        var ott = ""
                        while (true) { val l = input.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("Ott:", true)) ott = l.substring(4).trim() }
                        val key = "$ott $full"
                        asked.add(key)
                        val reply = routes[key] ?: routes[" $full"]
                        val bytes = (reply ?: "no").toByteArray()
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 ${if (reply != null) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(bytes); out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
        NetMirror.init(ApplicationProvider.getApplicationContext())
        ApplicationProvider.getApplicationContext<android.content.Context>().getSharedPreferences("netmirror", 0).edit().clear().commit()
    }

    @After fun down() { server.close() }

    private fun info(name: String, year: Int) = JSONObject().put("base", "https://net52.cc").put("newTvBase", base)
        .put("type", "movie").put("imdb", "tt" + name.hashCode().toUInt()).put("name", name).put("year", year)

    private fun search(ott: String, id: String, t: String) {
        routes["$ott /newtv/search.php?s=${t.replace(" ", "%20")}"] = JSONObject().put("searchResult", org.json.JSONArray().put(JSONObject().put("id", id).put("t", t))).toString()
    }

    private fun post(ott: String, id: String, t: String, year: Int, langs: List<String>) {
        val l = org.json.JSONArray(); langs.forEach { l.put(JSONObject().put("l", it).put("s", if (it.contains("Spanish")) "spa" else it.take(3).lowercase())) }
        routes["$ott /newtv/post.php?id=$id"] = JSONObject().put("title", t).put("year", "$year").put("type", "m").put("main_id", id).put("lang", l).toString()
    }

    private fun player(ott: String, id: String, audios: List<Pair<String, String>>) {
        routes["$ott /newtv/player.php?id=$id"] = JSONObject().put("video_link", "$base/hls/$ott/$id.m3u8").put("referer", "https://net52.cc").toString()
        routes[" /hls/$ott/$id.m3u8"] = "#EXTM3U\n" + audios.joinToString("") { (lang, name) ->
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"$lang\",NAME=\"$name\",URI=\"a.m3u8\"\n"
        } + "#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1920x1080,AUDIO=\"aac\"\nv.m3u8\n"
    }

    @Test fun primeSiNetflixNoTraeLatino() {
        // Netflix lo tiene solo con castellano ("European Spanish"); Prime con las dos "Spanish"
        search("nf", "81", "Gladiator"); post("nf", "81", "Gladiator", 2000, listOf("English", "European Spanish"))
        player("nf", "81", listOf("eng" to "English", "spa" to "European Spanish"))
        search("pv", "0P", "Gladiator"); post("pv", "0P", "Gladiator", 2000, listOf("English", "Spanish", "Spanish"))
        player("pv", "0P", listOf("eng" to "[3] English", "spa" to "[4] Spanish", "spa" to "[5] Spanish"))
        val v = NetMirror.video(info("Gladiator", 2000))
        assertEquals("$base/hls/pv/0P.m3u8", v.url)
        assertEquals("[4] Spanish", v.latinoName)
    }

    @Test fun netflixPrimeroSiTraeLatino() {
        search("nf", "81", "Dune"); post("nf", "81", "Dune", 2021, listOf("English", "Spanish"))
        player("nf", "81", listOf("eng" to "English", "spa" to "Spanish"))
        search("pv", "0P", "Dune"); post("pv", "0P", "Dune", 2021, listOf("Spanish"))
        player("pv", "0P", listOf("spa" to "[4] Spanish"))
        val v = NetMirror.video(info("Dune", 2021))
        assertEquals("$base/hls/nf/81.m3u8", v.url)
        assertFalse("no debe preguntarle a Prime", asked.any { it.startsWith("pv ") })
    }

    @Test fun sinEspanolEnLaFichaNoPideElVideo() {
        search("nf", "81", "Joker"); post("nf", "81", "Joker", 2019, listOf("English", "Hindi"))
        player("nf", "81", listOf("eng" to "English"))
        search("pv", "0P", "Joker"); post("pv", "0P", "Joker", 2019, listOf("English"))
        player("pv", "0P", listOf("eng" to "English"))
        try {
            NetMirror.video(info("Joker", 2019)); fail("debía ser NotFound")
        } catch (e: NetMirror.NotFound) {
            assertTrue(e.message!!.contains("latino"))
        }
        assertFalse("no debe pedir el video: $asked", asked.any { it.contains("player.php") || it.contains("/hls/") })
    }
}
