package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// 23-12 (RetroTVE): ok.ru. La página de video (guardada de una de verdad) trae la lista HLS en data-options
@RunWith(RobolectricTestRunner::class)
class OkruTest {
    @Test fun leeLaListaHlsDeLaPagina() {
        val html = javaClass.getResource("/okru/videoembed.html")!!.readText()
        val (url, hls) = EmbedHosts.okruIn(html)!!
        assertTrue(hls)
        assertTrue(url, url.startsWith("https://") && url.contains("okcdn.ru"))
    }

    @Test fun sinListaUsaElMp4DeMasCalidad() {
        val md = """{"videos":[{"name":"sd","url":"https://x.okcdn.ru/sd"},{"name":"hd","url":"https://x.okcdn.ru/hd"},{"name":"mobile","url":"https://x.okcdn.ru/m"}]}"""
        val opts = """{"flashvars":{"metadata":${org.json.JSONObject.quote(md)}}}""".replace("\"", "&quot;")
        assertEquals("https://x.okcdn.ru/hd" to false, EmbedHosts.okruIn("""<div data-options="$opts"></div>"""))
    }

    @Test fun paginaSinVideo() = assertNull(EmbedHosts.okruIn("<html>Видео заблокировано</html>"))
}
