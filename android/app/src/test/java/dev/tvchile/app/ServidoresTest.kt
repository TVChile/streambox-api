package dev.tvchile.app

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket

/** 26-12: los servidores que antes la app no sabía abrir, con sus páginas reales guardadas (resources/servidores). */
@RunWith(RobolectricTestRunner::class)
class ServidoresTest {
    private fun res(f: String) = javaClass.classLoader!!.getResource("servidores/$f")!!.readText()
    private var srv: ServerSocket? = null

    private fun serve(body: ByteArray, extra: String = "") {
        srv?.close()
        val s = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1")); srv = s
        Thread {
            while (!s.isClosed) runCatching {
                s.accept().use { c ->
                    val r = c.getInputStream().bufferedReader(); while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                    c.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n${extra}Connection: close\r\n\r\n".toByteArray()); write(body); flush() }
                }
            }
        }.apply { isDaemon = true; start() }
        EmbedHosts.pageOverride = { _, code -> "http://127.0.0.1:${s.localPort}/e/$code" }
    }
    private fun serve(f: String) = serve(res(f).toByteArray())

    @After fun fin() { EmbedHosts.pageOverride = null; srv?.close() }

    @Test fun rellenoDeSendvidNoSeReproduce() {
        lateinit var pagina: ByteArray
        val s = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1")); srv = s
        pagina = """<meta property="og:video" content="http://127.0.0.1:${s.localPort}/video.mp4"/>""".toByteArray()
        Thread {
            while (!s.isClosed) runCatching {
                s.accept().use { c ->
                    val r = c.getInputStream().bufferedReader(); val primera = r.readLine() ?: return@use; while (!r.readLine().isNullOrEmpty()) { }
                    val o = c.getOutputStream()
                    if (primera.contains("video.mp4")) o.write("HTTP/1.1 206 Partial\r\nContent-Range: bytes 0-0/36789\r\nContent-Length: 1\r\nConnection: close\r\n\r\nx".toByteArray())
                    else { o.write("HTTP/1.1 200 OK\r\nContent-Length: ${pagina.size}\r\nConnection: close\r\n\r\n".toByteArray()); o.write(pagina) }
                    o.flush()
                }
            }
        }.apply { isDaemon = true; start() }
        EmbedHosts.pageOverride = { _, code -> "http://127.0.0.1:${s.localPort}/e/$code" }
        try { EmbedHosts.page("sendvid", "abc", "UA"); fail("no debía aceptar el relleno") } catch (e: java.io.IOException) { assertTrue(e.message!!, e.message!!.contains("relleno")) }
    }

    // 01-01 (Los Simpson T38:E1): el primer servidor de lo nuevo de GnulaHD; el mismo archivo que Vidara, en MP4 directo
    @Test fun vidsStVaPrimeroYEsUnArchivo() {
        val html = """<script>const url = "https:\/\/vids.st\/storage\/uploads\/video226728\/VGhlIFNp-.38x01.LAT.mp4";
            const poster = "https:\/\/vids.st\/storage\/cdn\/video226728\/thumb226728.jpg"; const isHls = false;</script>"""
        serve(html.toByteArray())
        val v = EmbedHosts.page("vidsst", "226728", "UA")!!
        assertEquals("https://vids.st/storage/uploads/video226728/VGhlIFNp-.38x01.LAT.mp4", v.url); assertFalse(v.hls)
        serve("Not found".toByteArray())
        try { EmbedHosts.page("vidsst", "213433", "UA"); fail("ya no está") } catch (_: Gnula.NotFound) {}
        val data = JSONObject("""{"langs":[{"label":"Latino","servers":[{"src":"https://vidara.to/e/MvjJo672COCWE#gnraw"},{"src":"https://vids.st/e/226728"},{"src":"https://bysevepoin.com/e/zdd3a5244hue"}]}]}""")
        assertEquals(listOf("vidsst:226728", "vidara:MvjJo672COCWE", "filemoon:zdd3a5244hue"), Gnula.latinServers(data).map { it.host + ":" + it.code })
    }

    @Test fun cadaPaginaTraeSuVideo() {
        fun v(h: String) = EmbedHosts.pageVideo(h, res("$h.html"))
        assertEquals(true, v("uqload")!!.second); assertTrue(v("uqload")!!.first, v("uqload")!!.first.contains("/master.m3u8?t="))
        assertEquals(false, v("mp4upload")!!.second); assertTrue(v("mp4upload")!!.first.endsWith("/video.mp4"))
        assertTrue(v("sendvid")!!.first, v("sendvid")!!.first.startsWith("https://videos2.sendvid.com/") && !v("sendvid")!!.first.contains("&amp;"))
        assertTrue(v("yourupload")!!.first.startsWith("https://vidcache.net:8161/"))
        assertTrue(v("mixdrop")!!.first, v("mixdrop")!!.first.startsWith("https://a-delivery36.mxcontent.net/v2/"))
        assertEquals(true, v("vidsonic")!!.second); assertTrue(v("vidsonic")!!.first.startsWith("https://fr-cdn-0-vs."))
    }

    @Test fun borradoEsNoLoTiene() {
        for ((h, f) in listOf("uqload" to "uqload-ya-no.html", "mp4upload" to "mp4upload-ya-no.html", "yourupload" to "yourupload-ya-no.html")) {
            serve(f)
            try { EmbedHosts.page(h, "abc", "UA"); fail("$h: debía decir que ya no está") } catch (e: Gnula.NotFound) { }
        }
    }

    @Test fun elVideoSePideConElRefererDelServidor() {
        serve("uqload.html")
        val v = EmbedHosts.page("uqload", "abc", "UA")!!
        assertTrue(v.hls); assertEquals("http://127.0.0.1:${srv!!.localPort}/", v.headers["Referer"])
    }

    @Test fun gnulaUsaTambienOkru() {
        val p = JSONObject("""{"langs":[{"label":"Latino","servers":[{"src":"https://ok.ru/videoembed/11471608351347"},{"src":"https://voe.sx/e/swdnrkemodoo"},{"src":"https://vidsonic.net/e/0qaf3sh2i6h5"},{"src":"https://bysevepoin.com/e/os78yen4cmp0"}]},{"label":"Castellano","servers":[{"src":"https://ok.ru/videoembed/11471652653683"}]}]}""")
        assertEquals(listOf("filemoon:os78yen4cmp0", "okru:11471608351347", "vidsonic:0qaf3sh2i6h5"), Gnula.latinServers(p).map { "${it.host}:${it.code}" })
    }
}
