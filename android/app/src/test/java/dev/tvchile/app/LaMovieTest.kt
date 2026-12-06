package dev.tvchile.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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

// LaMovie (15-11): un servidor local hace de lamovie.org; nunca se prueba contra el real. Se comprueba:
//   - busca el postId por slug (nombre latino+año), llama player.php y devuelve el magnet de "Latino/Inglés Dual 1080p"
//   - sin dual en downloads → NotFound (la app pasa a la siguiente fuente)
//   - series: busca el episodio en la lista de episodios y usa su _id
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LaMovieTest {
    private lateinit var server: ServerSocket
    private var port = 0
    private val routes = HashMap<String, String>()
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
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
                        while (true) { val l = input.readLine() ?: break; if (l.isEmpty()) break }
                        asked.add(full)
                        val reply = routes[full]
                        val bytes = (reply ?: "{\"data\":null}").toByteArray()
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 ${if (reply != null) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(bytes); out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    @After fun down() { server.close() }

    private fun info(name: String, year: Int, type: String = "movie", original: String = "", season: Int = 0, episode: Int = 0) =
        JSONObject().put("base", base).put("type", type).put("name", name).put("original", original).put("year", year)
            .also { if (type == "series") { it.put("season", season); it.put("episode", episode) } }

    // 06-12: LaMovie se busca con su buscador (antes se adivinaba la dirección y /single/series no existe)
    private fun post(query: String, title: String, postType: String, id: Int, year: Int, original: String = title) {
        val posts = JSONArray().put(JSONObject().put("_id", id + 1).put("title", "$title: la otra ($year)").put("type", postType).put("release_date", "$year-01-01"))
            .put(JSONObject().put("_id", id).put("title", "$title ($year)").put("original_title", original).put("type", postType).put("release_date", "$year-05-01"))
        routes["/wp-api/v1/search?postType=any&q=" + java.net.URLEncoder.encode(query, "UTF-8") + "&postsPerPage=12"] =
            JSONObject().put("data", JSONObject().put("posts", posts)).toString()
    }

    private fun player(id: Int, downloads: List<Triple<String, String, String>>) {
        val arr = JSONArray()
        for ((lang, provider, url) in downloads) {
            arr.put(JSONObject().put("language", lang).put("provider", provider).put("url", url).put("quality", "Full HD"))
        }
        routes["/wp-api/v1/player?postId=$id&demo=0"] =
            JSONObject().put("data", JSONObject().put("downloads", arr)).toString()
    }

    @Test fun peliculaDualLatinoVeinteMagnet() {
        post("Interestelar", "Interestelar", "movies", 16439, 2014, "Interstellar")
        player(16439, listOf(
            Triple("Latino", "online", "https://vimeos.net/embed-x.html"),
            Triple("Latino/Inglés Dual 1080p", "utorrent", "magnet:?xt=urn:btih:6ee09a4f522a1915be6d1a50361aa7ebeb5bcad3&dn=Interestelar.2014"),
            Triple("Latino/Inglés Dual 1080p", "voe", "https://www.mediafire.com/file/xxx.rar"),
        ))
        val m = LaMovie.resolve(info("Interestelar", 2014, original = "Interstellar"))
        assertTrue("debe ser magnet: ${m.uri}", m.uri.startsWith("magnet:?xt=urn:btih:6ee09a4f52"))
        assertTrue("título debe tener dual: ${m.title}", m.title.contains("Dual", true))
    }

    @Test fun sinDualFallaYPasaASiguiente() {
        post("Joker", "Joker", "movies", 1000, 2019)
        player(1000, listOf(
            Triple("Latino", "online", "https://vimeos.net/x.html"),
            Triple("Spanish", "utorrent", "magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
        ))
        try {
            LaMovie.resolve(info("Joker", 2019)); fail("debía ser NotFound (sin dual)")
        } catch (e: LaMovie.NotFound) {
            assertTrue(e.message!!.contains("dual", true) || e.message!!.contains("latino", true))
        }
    }

    @Test fun serieEpisodioPorNumero() {
        post("The Boys", "The Boys", "tvshows", 500, 2019)
        routes["/wp-api/v1/single/episodes/list?_id=500&season=1&page=1&postsPerPage=200"] = JSONObject().put("data",
            JSONObject().put("posts", JSONArray()
                .put(JSONObject().put("_id", 701).put("season_number", 1).put("episode_number", 1))
                .put(JSONObject().put("_id", 702).put("season_number", 1).put("episode_number", 2)))).toString()
        player(702, listOf(Triple("Latino/Inglés Dual 1080p", "utorrent", "magnet:?xt=urn:btih:1234567890abcdef1234567890abcdef12345678")))
        val m = LaMovie.resolve(info("The Boys", 2019, type = "series", season = 1, episode = 2))
        assertTrue(m.uri.contains("1234567890abcdef"))
    }

    // 06-12: el anime está como «animes» y con otro nombre que el original (One Piece)
    @Test fun animePorElBuscador() {
        post("One Piece", "One Piece", "animes", 101141, 1999, "ワンピース")
        routes["/wp-api/v1/single/episodes/list?_id=101141&season=2&page=1&postsPerPage=200"] = JSONObject().put("data",
            JSONObject().put("posts", JSONArray().put(JSONObject().put("_id", 4900).put("season_number", 2).put("episode_number", 3)))).toString()
        player(4900, listOf(Triple("Latino/Inglés Dual 1080p", "utorrent", "magnet:?xt=urn:btih:abcdefabcdefabcdefabcdefabcdefabcdefabcd")))
        val m = LaMovie.resolve(info("One Piece", 1999, type = "series", original = "ワンピース", season = 2, episode = 3))
        assertTrue(m.uri.contains("abcdefabcdef"))
    }

    @Test fun slugifyQuitaAcentosYEspacios() {
        assertEquals("el-nino-y-la-garza", LaMovie.slugify("El niño y la garza"))
        assertEquals("avengers-endgame", LaMovie.slugify("Avengers: Endgame"))
    }
}
