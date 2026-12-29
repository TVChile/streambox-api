package dev.tvchile.app

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
// NotFound (la app pasa a la siguiente fuente). Y, desde la 1.9.166, se saca y usa el pase OTP antes del video; si
// NetMirror devuelve el placeholder /files/220884/ (sin pase), se reintenta refrescando una vez y, si sigue mal,
// NotFound (nunca se reproduce el video falso «STOP Abuse»).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetMirrorTest {
    private lateinit var server: ServerSocket
    private var port = 0
    private val routes = HashMap<String, String>() // "ott ruta" → cuerpo
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf()) // "ott ruta"
    @Volatile private var otpOk = true // si true, otp.php responde con usertoken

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
                        var otpCode = ""
                        var userTok = ""
                        while (true) {
                            val l = input.readLine() ?: break; if (l.isEmpty()) break
                            if (l.startsWith("Ott:", true)) ott = l.substring(4).trim()
                            if (l.startsWith("otp:", true)) otpCode = l.substring(4).trim()
                            if (l.startsWith("Usertoken:", true)) userTok = l.substring(10).trim()
                        }
                        val key = "$ott $full"
                        asked.add(if (otpCode.isNotEmpty()) "otp $full" else if (userTok.isNotEmpty()) "$key tok=$userTok" else key)
                        // otp.php: devuelve pase si el código es 111111 y el servidor está "bien"
                        val reply = if (full.startsWith("/newtv/otp.php") && otpCode == "111111") {
                            if (otpOk) JSONObject().put("status", "ok").put("usertoken", "MITOKEN_$ott").put("otp", "111111").toString()
                            else JSONObject().put("status", "error").put("error_msg", "Invalid OTP").toString()
                        } else routes[key] ?: routes[" $full"]
                        val bytes = (reply ?: "no").toByteArray()
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 ${if (reply != null) "200 OK" else "404 Not Found"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(bytes); out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()
        NetMirror.resetForTests(ApplicationProvider.getApplicationContext())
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
        routes["$ott /newtv/player.php?id=$id"] = JSONObject().put("status", "ok").put("video_link", "$base/hls/$ott/$id.m3u8?in=real").put("referer", "https://net52.cc").toString()
        routes[" /hls/$ott/$id.m3u8?in=real"] = "#EXTM3U\n" + audios.joinToString("") { (lang, name) ->
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"$lang\",NAME=\"$name\",URI=\"a.m3u8\"\n"
        } + "#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1920x1080,AUDIO=\"aac\"\nv.m3u8\n"
    }

    // Respuesta de NetMirror "invitado" (sin pase): status=otp y video_link al placeholder /files/220884/
    private fun playerPlaceholder(ott: String, id: String) {
        routes["$ott /newtv/player.php?id=$id"] = JSONObject().put("status", "otp").put("usertoken", "none")
            .put("video_link", "https://s0022.freecdn4.top/s21.freecdn4.top/files/220884/1080p/1080p.m3u8?in=unknown::su::t")
            .put("referer", "https://net52.cc").toString()
    }

    // 29-12 (1.9.548): la API adelanta los datos de NetMirror; queda listo sin esperar la respuesta entera (que aquí tarda 4 s)
    @Test fun listoSinEsperarTodaLaRespuesta() {
        search("nf", "82", "Gladiator"); post("nf", "82", "Gladiator", 2000, listOf("English", "Spanish"))
        player("nf", "82", listOf("eng" to "English", "spa" to "Spanish"))
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val api = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); var query = ""; var mode = "bien"
        Thread { while (true) { val so = runCatching { api.accept() }.getOrNull() ?: break; Thread { runCatching { so.use { x ->
            val r = x.getInputStream().bufferedReader(); val l = r.readLine() ?: return@use; if (l.contains("/play")) query = l; while (!r.readLine().isNullOrEmpty()) { }
            val o = x.getOutputStream(); o.write("HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nConnection: close\r\n\r\n".toByteArray())
            if (!l.contains("/play")) return@use
            val nm = JSONObject().put("sourceId", "netmirror").put("source", "NetMirror").put("netmirror", if (mode == "bien") info("Gladiator", 2000) else info("No Existe", 1999))
            o.write("${JSONObject().put("early", nm)}\n".toByteArray()); o.flush(); Thread.sleep(4000)
            o.write("${if (mode == "bien") JSONObject(nm.toString()).put("race", org.json.JSONArray()) else JSONObject().put("error", JSONObject().put("code", "unavailable"))}\n".toByteArray()); o.flush()
        } } }.start() } }.apply { isDaemon = true }.start()
        fun req(id: String) = JSONObject().put("api", "http://127.0.0.1:${api.localPort}").put("key", "k").put("path", "/movies/$id").put("precache", false)
        try {
            val t = System.currentTimeMillis(); Prep.prepare(ctx, req("tt900001")); var got: Prep.Ready? = null
            while (got == null && System.currentTimeMillis() - t < 3500) { got = Prep.take("/movies/tt900001"); Thread.sleep(30) }
            assertNotNull("no quedó listo antes de la respuesta entera", got); assertEquals("netmirror", got!!.sourceId)
            assertTrue(query, query.contains("prep=1") && query.contains("stream=1") && !query.contains("nv=1"))
            // y el plan de siempre queda guardado cuando llega el resto
            while (!Prep.hasPlan(ctx, "/movies/tt900001") && System.currentTimeMillis() - t < 9000) Thread.sleep(50)
            assertTrue(Prep.hasPlan(ctx, "/movies/tt900001"))
            // Si no lo tiene y la API dice que no hay nada, no queda nada listo (ni se cae)
            mode = "mal"; Prep.prepare(ctx, req("tt900002")); Prep.await("/movies/tt900002", 9000)
            assertEquals(null, Prep.take("/movies/tt900002"))
        } finally { api.close() }
    }

    @Test fun busquedaEnVivoConIdiomasEnLista() {
        // post.php manda "lang" como lista: antes no se leía y la búsqueda no traía nada
        search("nf", "81", "Di Maria"); post("nf", "81", "Di Maria", 2025, listOf("English", "Spanish"))
        search("pv", "0P", "Di Maria"); post("pv", "0P", "Di Maria", 2025, listOf("English", "European Spanish"))
        // dirección de la API guardada = el servidor local (sin salir a internet)
        ApplicationProvider.getApplicationContext<android.content.Context>().getSharedPreferences("netmirror", 0).edit()
            .putString("newTvBase", base).putLong("newTvBaseAt", System.currentTimeMillis()).commit()
        val f = NetMirror.searchLatino("Di Maria")
        assertEquals(listOf("Di Maria"), f.map { it.name })
        assertTrue(NetMirror.hasLatino(JSONObject().put("lang", "[{'l':'Spanish','s':'spa'}]")))
        assertFalse(NetMirror.hasLatino(JSONObject().put("lang", org.json.JSONArray().put(JSONObject().put("l", "European Spanish").put("s", "eu_spa")))))
    }

    @Test fun primeSiNetflixNoTraeLatino() {
        // Netflix lo tiene solo con castellano ("European Spanish"); Prime con las dos "Spanish"
        search("nf", "81", "Gladiator"); post("nf", "81", "Gladiator", 2000, listOf("English", "European Spanish"))
        player("nf", "81", listOf("eng" to "English", "spa" to "European Spanish"))
        search("pv", "0P", "Gladiator"); post("pv", "0P", "Gladiator", 2000, listOf("English", "Spanish", "Spanish"))
        player("pv", "0P", listOf("eng" to "[3] English", "spa" to "[4] Spanish", "spa" to "[5] Spanish"))
        val v = NetMirror.video(info("Gladiator", 2000))
        assertTrue("url: ${v.url}", v.url.startsWith("$base/hls/pv/0P.m3u8"))
        assertEquals("[4] Spanish", v.latinoName)
    }

    @Test fun netflixPrimeroSiTraeLatino() {
        search("nf", "81", "Dune"); post("nf", "81", "Dune", 2021, listOf("English", "Spanish"))
        player("nf", "81", listOf("eng" to "English", "spa" to "Spanish"))
        search("pv", "0P", "Dune"); post("pv", "0P", "Dune", 2021, listOf("Spanish"))
        player("pv", "0P", listOf("spa" to "[4] Spanish"))
        val v = NetMirror.video(info("Dune", 2021))
        assertTrue("url: ${v.url}", v.url.startsWith("$base/hls/nf/81.m3u8"))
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

    @Test fun pideElPaseYLoManda() {
        // Comprobamos que la app saca el usertoken con otp.php y lo manda a player.php
        search("nf", "81", "Dune"); post("nf", "81", "Dune", 2021, listOf("English", "Spanish"))
        player("nf", "81", listOf("eng" to "English", "spa" to "Spanish"))
        NetMirror.video(info("Dune", 2021))
        assertTrue("no pidió otp.php: $asked", asked.any { it == "otp /newtv/otp.php" })
        assertTrue("no mandó usertoken a player.php: $asked", asked.any { it.contains("player.php") && it.contains("tok=MITOKEN_nf") })
    }

    @Test fun placeholderRefrescaPaseYReintenta() {
        // El player de Netflix siempre devuelve el placeholder; Prime no lo tiene en latino: NotFound
        search("nf", "81", "Fallout"); post("nf", "81", "Fallout", 2024, listOf("English", "Spanish"))
        playerPlaceholder("nf", "81")
        search("pv", "0P", "Fallout"); post("pv", "0P", "Fallout", 2024, listOf("English"))
        try {
            NetMirror.video(info("Fallout", 2024)); fail("debía ser NotFound (solo placeholder)")
        } catch (e: NetMirror.NotFound) {
            assertTrue(e.message!!.contains("STOP") || e.message!!.contains("latino"))
        }
        // Debió pedir el pase y refrescarlo una vez (la app vio el placeholder y pidió pase nuevo)
        assertTrue("debió refrescar el pase: $asked", asked.count { it == "otp /newtv/otp.php" } >= 2)
    }

    @Test fun nuncaReproduceElAvisoStop() {
        // Caso extremo: aunque el servidor devolviera un m3u8 con el placeholder adentro, se rechaza
        search("nf", "81", "Barbie"); post("nf", "81", "Barbie", 2023, listOf("English", "Spanish"))
        routes["nf /newtv/player.php?id=81"] = JSONObject().put("status", "ok")
            .put("video_link", "$base/hls/nf/81.m3u8?in=real").put("referer", "https://net52.cc").toString()
        routes[" /hls/nf/81.m3u8?in=real"] = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1920x1080\nhttps://s.top/files/220884/1080p/1080p.m3u8?in=unknown\n"
        // Mantén Prime sin latino para no desviar: ni se le debe pedir el video (sin español en la ficha)
        search("pv", "0P", "Barbie"); post("pv", "0P", "Barbie", 2023, listOf("English"))
        player("pv", "0P", listOf("eng" to "English"))
        try {
            NetMirror.video(info("Barbie", 2023)); fail("debía ser NotFound (m3u8 con placeholder). asked=$asked")
        } catch (e: NetMirror.NotFound) {
            assertTrue(e.message!!.contains("placeholder") || e.message!!.contains("latino") || e.message!!.contains("STOP"))
        } catch (e: Exception) {
            fail("Exception inesperada: ${e.message}. asked=$asked")
        }
    }
}
