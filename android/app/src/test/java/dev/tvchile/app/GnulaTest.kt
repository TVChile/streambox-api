package dev.tvchile.app

import android.util.Base64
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

// GnulaHD (12-11): un servidor local hace de GnulaHD, Vidara y Savefiles (nunca se prueba contra los reales). Se
// comprueba: buscar y confirmar la ficha por sus imágenes, que solo cuenta el latino, Vidara antes que Savefiles,
// el episodio pedido de una serie, y que sin latino se pasa a la siguiente fuente (NotFound).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GnulaTest {
    private lateinit var server: ServerSocket
    private var port = 0
    private val routes = ConcurrentHashMap<String, String>() // ruta (con ?…) → cuerpo
    private val seen = ConcurrentHashMap<String, String>() // ruta → cuerpo enviado
    private val delays = ConcurrentHashMap<String, Long>() // ruta → espera antes de responder (ms)

    private val base get() = "http://127.0.0.1:$port/g"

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
                        val h = HashMap<String, String>()
                        while (true) { val l = input.readLine() ?: break; if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) h[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
                        val len = h["content-length"]?.toIntOrNull() ?: 0
                        val body = CharArray(len).also { var n = 0; while (n < len) { val r = input.read(it, n, len - n); if (r < 0) break; n += r } }
                        seen[full.substringBefore('?')] = String(body)
                        delays[full.substringBefore('?')]?.let { Thread.sleep(it) }
                        val reply = routes[full] ?: routes[full.substringBefore('?')]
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

    private fun pack(json: JSONObject): String {
        val b = json.toString().toByteArray()
        val k = intArrayOf(103, 78, 55, 100)
        for (i in b.indices) b[i] = (b[i].toInt() xor k[i and 3]).toByte()
        return JSONObject().put("p", Base64.encodeToString(b, Base64.NO_WRAP)).toString()
    }

    private fun card(slug: String, title: String, year: Int) =
        """<a class="gnrd-card" href="$base/ver/$slug/" title="$title"><div class="gnrd-card-metaline"><span class="gnrd-cm-rating">★ 8</span><span>$year</span></div></a>"""

    private fun langs(vararg l: Pair<String, List<String>>) = JSONObject().put("langs", JSONArray().apply {
        l.forEach { (label, srcs) -> put(JSONObject().put("label", label).put("servers", JSONArray().apply { srcs.forEach { put(JSONObject().put("src", it)) } })) }
    })

    private fun info(type: String = "movie") = JSONObject().put("base", base).put("type", type).put("name", "Interestelar")
        .put("original", "Interstellar").put("year", 2014).put("images", JSONArray().put("8sNiAPPYU14PUepFNeSNGUTiHW"))

    private fun peliculaConServidores(vararg l: Pair<String, List<String>>) {
        routes["/g/"] = card("la-ciencia-de-interstellar", "La ciencia de Interstellar", 2014) + card("interestelar", "Interestelar", 2014)
        routes["/g/ver/la-ciencia-de-interstellar/"] = """<script>_gnrdPid = 1; _gnrdTok = "x";</script><img src="otra.jpg">"""
        routes["/g/ver/interestelar/"] = """<div style="background:url('https://image.tmdb.org/t/p/w1280/8sNiAPPYU14PUepFNeSNGUTiHW.jpg')"></div><script>var _gnrdPid = 206802; var _gnrdTok = "tok1";</script>"""
        routes["/g/wp-json/gnrd/v1/player?id=206802&t=tok1"] = pack(langs(*l))
    }

    // 1.9.205: GnulaHD cambió la clase de las tarjetas («gnrd-card gnrd-ta», 18-11): se siguen leyendo
    @Test fun tarjetasConElDisenoNuevo() {
        val html = """<a class="gnrd-card gnrd-ta" href="https://x/ver/el-deshielo/" title="El deshielo">
            <span class="gnrd-card-title">El deshielo</span><div class="gnrd-langs"><span class="gnrd-lang">LAT</span></div>
            <div class="gnrd-card-metaline"><span class="gnrd-cm-rating">★ 6.4</span><span>2026</span></div></a>"""
        val c = Gnula.parseCards(html)
        assertEquals(1, c.size)
        assertEquals("https://x/ver/el-deshielo/", c[0].url)
        assertEquals(2026, c[0].year)
        assertEquals(1, dev.tvchile.app.tv.LiveSearch.cards(html).size)
    }

    @Test fun buscadorJsonDeRespaldo() {
        val c = Gnula.parseJsonCards("""{"q":"deshielo","results":[{"title":"El deshielo","url":"https:\/\/x\/ver\/el-deshielo\/","type":"Pelicula","year":"2026"}]}""")
        assertEquals("https://x/ver/el-deshielo/", c.single().url)
        assertEquals(2026, c.single().year)
    }

    @Test fun peliculaLatinoPorVidara() {
        peliculaConServidores("Subtitulado" to listOf("https://vidara.to/e/SUBXX"), "Latino" to listOf("https://vidaraa.cc/e/LAT11", "https://savefiles.com/e/SF22"))
        routes["/vd/api/stream"] = """{"streaming_url":"https://cdn.example/hls/abc/master.m3u8?token=1"}"""
        val v = Gnula.resolve(info())
        assertEquals("https://cdn.example/hls/abc/master.m3u8?token=1", v.url)
        assertEquals("LAT11", JSONObject(seen["/vd/api/stream"]!!).getString("filecode")) // el latino, no el subtitulado
        // 19-12: Savefiles se pide a la vez, pero gana Vidara (más arriba)
    }

    @Test fun siVidaraFallaUsaSavefiles() {
        peliculaConServidores("Latino" to listOf("https://vidaraa.cc/e/LAT11", "https://savefiles.com/e/SF22"))
        routes["/sf/dl"] = """<script>sources:[{file:"https://s4.example/hls2/x/master.m3u8?t=2&i=0.0"}]</script>"""
        val v = Gnula.resolve(info())
        assertEquals("https://s4.example/hls2/x/master.m3u8?t=2&i=0.0", v.url)
        assertTrue(seen["/sf/dl"]!!.contains("file_code=SF22"))
    }

    // 06-12 (pedido del usuario: «agrega Filemoon como respaldo de GnulaHD»): si Vidara no da el video, Filemoon (byse.sx)
    // por el camino rápido (dirección cifrada en /api/videos/<código>), antes que Savefiles (720p)
    @Test fun siVidaraFallaUsaFilemoonAntesQueSavefiles() {
        peliculaConServidores("Latino" to listOf("https://vidaraa.cc/e/LAT11", "https://savefiles.com/e/SF22", "https://byse.sx/e/fm33abc"))
        routes["/sf/dl"] = """<script>sources:[{file:"https://s4.example/hls2/x/master.m3u8"}]</script>"""
        val fm = "http://127.0.0.1:$port/fm"
        routes["/fm/api/videos/fm33abc"] = JSONObject().put("playback", filemoonPlayback("$fm/hls/master.m3u8")).toString()
        routes["/fm/hls/master.m3u8"] = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=5000000\nv.m3u8\n"
        CineCalidad.fastHosts = listOf(fm)
        try {
            val v = Gnula.resolve(info())
            assertEquals("$fm/hls/master.m3u8", v.url)
            assertEquals("$fm/", v.headers["Referer"])
            // 19-12: los servidores se piden a la vez (Savefiles también), pero gana el de más arriba que sirve
            // los tres códigos se avisan a la API (REGLA 6), también el de Filemoon
            assertTrue(v.servers.any { it.host == "filemoon" && it.code == "fm33abc" })
            assertEquals(listOf("vidara", "filemoon", "savefiles"), v.servers.map { it.host })
        } finally { CineCalidad.fastHosts = null }
    }

    // 11-12 (Amenaza explosiva: 45 s esperando un Vidara en un servidor lentísimo): si el video de Vidara cae en un servidor
    // que hace poco no arrancó (SlowHosts), se usa antes Filemoon; y si no hay otro, el lento igual sirve
    @Test fun vidaraEnServidorLentoUsaFilemoon() {
        peliculaConServidores("Latino" to listOf("https://vidaraa.cc/e/LAT11", "https://byse.sx/e/fm33abc"))
        routes["/vd/api/stream"] = """{"streaming_url":"https://s14-lento.example/hls/master.m3u8"}"""
        val fm = "http://127.0.0.1:$port/fm"
        routes["/fm/api/videos/fm33abc"] = JSONObject().put("playback", filemoonPlayback("$fm/hls/master.m3u8")).toString()
        routes["/fm/hls/master.m3u8"] = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=5000000\nv.m3u8\n"
        CineCalidad.fastHosts = listOf(fm)
        SlowHosts.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        SlowHosts.reset()
        try {
            assertEquals("sin anotar, Vidara primero", "https://s14-lento.example/hls/master.m3u8", Gnula.resolve(info()).url)
            SlowHosts.mark("s14-lento.example")
            assertEquals("anotado, Filemoon antes", "$fm/hls/master.m3u8", Gnula.resolve(info()).url)
            routes.remove("/fm/api/videos/fm33abc")
            assertEquals("sin otro servidor, el lento igual", "https://s14-lento.example/hls/master.m3u8", Gnula.resolve(info()).url)
        } finally { CineCalidad.fastHosts = null; SlowHosts.reset() }
    }

    // 13-12 («El asesinato de JonBenét Ramsey»: no reprodujo la 1.ª vez y sí la 2.ª con «Filemoon guardado»): el Vidara
    // que entrega GnulaHD no responde → se prueba el siguiente servidor; y si ninguno sirve, la ventana de Filemoon
    @Test fun siElVideoDeVidaraNoRespondePruebaElSiguiente() {
        peliculaConServidores("Latino" to listOf("https://vidaraa.cc/e/LAT11", "https://byse.sx/e/fm33abc", "https://savefiles.com/e/SF22"))
        routes["/vd/api/stream"] = """{"streaming_url":"https://muerto.example/hls/master.m3u8"}"""
        routes["/sf/dl"] = """<script>sources:[{file:"https://s4.example/hls2/x/master.m3u8"}]</script>"""
        CineCalidad.fastHosts = listOf("http://127.0.0.1:$port/nada") // el camino rápido de Filemoon no sirve
        val avisados = ArrayList<String>()
        val check = { v: Gnula.Video -> if (v.url.contains("muerto")) null else v.url }
        try {
            val v = Gnula.resolve(info(), onServers = { l -> l.forEach { avisados.add(it.host) } }, check = check)
            assertEquals("https://s4.example/hls2/x/master.m3u8", v.url)
            assertEquals("los códigos se avisan aunque Vidara no sirva", listOf("vidara", "filemoon", "savefiles"), avisados)
            // sin Savefiles: la ventana de Filemoon como último recurso
            routes.remove("/sf/dl")
            var ventana: String? = null
            val v2 = Gnula.resolve(info(), check = check, lastResort = { s -> ventana = s.code; Gnula.Video("https://edge.example/fm.m3u8", emptyMap(), "ua") })
            assertEquals("fm33abc", ventana)
            assertEquals("https://edge.example/fm.m3u8", v2.url)
        } finally { CineCalidad.fastHosts = null }
    }

    // 19-12 (el usuario: «obtener el video reproducible lo antes posible de cada fuente»): los servidores se sacan A LA
    // VEZ. Si Vidara tarda 1,5 s y no lo tiene, Savefiles (que también tarda 1,5 s) ya está listo: ~1,5 s, no 3 s
    @Test fun losServidoresSePruebanALaVez() {
        peliculaConServidores("Latino" to listOf("https://vidaraa.cc/e/LAT11", "https://savefiles.com/e/SF22"))
        delays["/vd/api/stream"] = 1500 // sin ruta: 404 = Vidara ya no lo tiene
        routes["/sf/dl"] = """<script>sources:[{file:"https://s4.example/hls2/x/master.m3u8"}]</script>"""
        delays["/sf/dl"] = 1500
        val t = System.nanoTime()
        assertEquals("https://s4.example/hls2/x/master.m3u8", Gnula.resolve(info()).url)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("tardó $ms ms (de a uno serían ≥ 3000)", ms < 2700)
    }

    // …pero gana el de más prioridad: Savefiles listo al instante no le gana a un Vidara que tarda un poco
    @Test fun aLaVezPeroGanaElDeMasArriba() {
        peliculaConServidores("Latino" to listOf("https://vidaraa.cc/e/LAT11", "https://savefiles.com/e/SF22"))
        routes["/vd/api/stream"] = """{"streaming_url":"https://cdn.example/hls/vd/master.m3u8"}"""
        delays["/vd/api/stream"] = 1200
        routes["/sf/dl"] = """<script>sources:[{file:"https://s4.example/hls2/x/master.m3u8"}]</script>"""
        assertEquals("https://cdn.example/hls/vd/master.m3u8", Gnula.resolve(info()).url)
    }

    // 19-12: la página del título se recuerda; la próxima vez no se busca en el sitio
    @Test fun recuerdaLaPaginaDelTitulo() {
        Gnula.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        try {
            peliculaConServidores("Latino" to listOf("https://vidaraa.cc/e/LAT11"))
            routes["/vd/api/stream"] = """{"streaming_url":"https://cdn.example/hls/vd/master.m3u8"}"""
            Gnula.resolve(info())
            seen.clear()
            routes.remove("/g/") // la búsqueda ya no respondería
            assertEquals("https://cdn.example/hls/vd/master.m3u8", Gnula.resolve(info()).url)
            assertTrue("no debe buscar en el sitio", seen["/g/"] == null)
            assertTrue("con el token recordado no abre ni la página", seen["/g/ver/interestelar/"] == null)
            // si el token y la página ya no sirven, se olvidan y se busca de nuevo
            routes["/g/wp-json/gnrd/v1/player?id=206802&t=tok2"] = routes.remove("/g/wp-json/gnrd/v1/player?id=206802&t=tok1")!!
            routes.remove("/g/ver/interestelar/")
            routes["/g/"] = card("interestelar-2", "Interestelar", 2014)
            routes["/g/ver/interestelar-2/"] = """<div style="background:url('https://image.tmdb.org/t/p/w1280/8sNiAPPYU14PUepFNeSNGUTiHW.jpg')"></div><script>var _gnrdPid = 206802; var _gnrdTok = "tok2";</script>"""
            assertEquals("https://cdn.example/hls/vd/master.m3u8", Gnula.resolve(info()).url)
            assertTrue("volvió a buscar", seen["/g/"] != null)
        } finally { Gnula.resetPages() }
    }

    // 31-12: primero el buscador liviano (JSON); la página de resultados solo si ahí no está. Y al pasar al capítulo siguiente ya no
    // se abre la página de la serie (su token quedó recordado)
    @Test fun buscadorLivianoYCapituloSiguienteDirecto() {
        Gnula.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        try {
            fun serie(e: Int) = info("series").put("season", 1).put("episode", e)
            routes["/g/wp-json/gnrd/v1/search"] = JSONObject().put("results", JSONArray().put(JSONObject().put("title", "Interestelar").put("url", "$base/ver/interestelar/").put("year", "2014"))).toString()
            routes["/g/ver/interestelar/"] = "8sNiAPPYU14PUepFNeSNGUTiHW" + (1..3).joinToString("") { "<a class=\"gnrd-epc\" data-s=\"1\" data-e=\"$it\" data-id=\"90$it\" data-t=\"tk$it\">" }
            for (e in 1..3) routes["/g/wp-json/gnrd/v1/player?id=90$e&t=tk$e"] = pack(langs("Latino" to listOf("https://vidara.to/e/CAP$e")))
            routes["/vd/api/stream"] = """{"streaming_url":"https://cdn.example/hls/vd/master.m3u8"}"""
            Gnula.resolve(serie(1))
            assertTrue("bajó la página de resultados", seen["/g/"] == null)
            seen.clear()
            Gnula.resolve(serie(2))
            assertEquals("CAP2", JSONObject(seen["/vd/api/stream"]!!).getString("filecode"))
            assertTrue(seen["/g/ver/interestelar/"] == null && seen["/g/wp-json/gnrd/v1/search"] == null)
        } finally { Gnula.resetPages() }
    }

    private fun filemoonPlayback(url: String): JSONObject {
        fun b64u(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val rnd = java.security.SecureRandom()
        val key = ByteArray(32).also(rnd::nextBytes); val iv = ByteArray(12).also(rnd::nextBytes)
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
        val blob = c.doFinal("{\"sources\":[{\"url\":\"$url\"}]}".toByteArray())
        return JSONObject().put("iv", b64u(iv)).put("payload", b64u(blob))
            .put("key_parts", JSONArray().put(b64u(key.copyOfRange(0, 16))).put(b64u(key.copyOfRange(16, 32))))
    }

    @Test(expected = Gnula.NotFound::class) fun sinLatinoEsNotFound() {
        peliculaConServidores("Subtitulado" to listOf("https://vidara.to/e/SUBXX"), "Castellano" to listOf("https://savefiles.com/e/ES33"))
        Gnula.resolve(info())
    }

    @Test fun serieElEpisodioPedido() {
        routes["/g/"] = card("breaking-bad", "Breaking Bad", 2008)
        routes["/g/ver/breaking-bad/"] = """<a class="gnrd-epc" href="x" data-id="501" data-t="t11" data-s="1" data-e="1"></a>
            <a class="gnrd-epc" href="y" data-id="535" data-t="t35" data-s="3" data-e="5"></a>"""
        routes["/g/wp-json/gnrd/v1/player?id=535&t=t35"] = pack(langs("Latino" to listOf("https://vidara.to/e/EP35")))
        routes["/vd/api/stream"] = """{"streaming_url":"https://cdn.example/ep35.m3u8"}"""
        val i = JSONObject().put("base", base).put("type", "series").put("name", "Breaking Bad").put("original", "Breaking Bad")
            .put("year", 2008).put("images", JSONArray()).put("season", 3).put("episode", 5)
        assertEquals("https://cdn.example/ep35.m3u8", Gnula.resolve(i).url)
    }

    @Test(expected = Gnula.NotFound::class) fun noLoTiene() {
        routes["/g/"] = "<html>sin resultados</html>"
        Gnula.resolve(info())
    }
}
