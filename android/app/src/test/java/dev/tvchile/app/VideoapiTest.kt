package dev.tvchile.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// videoapi.la en la carrera (1.9.203): se lee bien su página de embed y la de su reproductor (nunca se prueba contra el
// real), un video «que se está procesando» no tiene enlace, y un enlace libre que ya vino en la carrera se usa directo.
class VideoapiTest {
    @Test fun leeLaPaginaDelEmbed() {
        val html = """<html><iframe src="https://vimeos.net/embed-6icbjor1ksc0.html?cf=abc.def" allowfullscreen></iframe></html>"""
        assertEquals("https://vimeos.net/embed-6icbjor1ksc0.html?cf=abc.def", Videoapi.playerIn(html))
        assertNull(Videoapi.playerIn("<html>no hay</html>"))
    }

    @Test fun leeElM3u8DelReproductor() {
        val html = """sources:[{file:"https:\/\/s8.vimeos.net\/hls2\/02\/00003\/uog0l1cy08dd_,n,h,.urlset\/master.m3u8?t=rR1&s=1&e=43200&i=0.0"}]"""
        assertEquals("https://s8.vimeos.net/hls2/02/00003/uog0l1cy08dd_,n,h,.urlset/master.m3u8?t=rR1&s=1&e=43200&i=0.0", Videoapi.m3u8In(html))
    }

    @Test fun videoQueSeEstaProcesandoNoTieneEnlace() {
        val html = """<div id="over_player_msg">El video se está procesando.<br>Etapa de conversión: <span id='enc_pp'>...</span></div>"""
        assertNull(Videoapi.m3u8In(html))
    }

    @Test fun enlaceLibreDeLaCarreraSeUsaDirecto() {
        val got = Videoapi.resolve(JSONObject().put("url", "https://s10.vimeos.net/x/master.m3u8?i=0.0").put("player", "https://vimeos.net/embed-abc.html"))
        assertEquals("https://s10.vimeos.net/x/master.m3u8?i=0.0", got.url)
        assertEquals("https://vimeos.net/embed-abc.html", got.player)
    }

    @Test fun sinDatosEsQueNoLoTiene() {
        val e = runCatching { Videoapi.resolve(JSONObject()) }.exceptionOrNull()
        assertTrue(e is Videoapi.NotFound)
    }
}
