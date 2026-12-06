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

    // 06-12: la página del reproductor ahora es un formulario que se reenvía por POST con un token de desafío.
    @Test fun leeElFormularioDeDesafio() {
        val html = """<form id="playback" action="/embed-abc.html?cf=xyz" method="post">""" +
            """<input type="hidden" name="op" value="embed">""" +
            """<input type="hidden" name="file_code" value="abc">""" +
            """<input type="hidden" name="pg_challenge" value="pg1.a/b=c">""" +
            """<noscript><button type="submit">Continue</button></noscript>""" +
            """<input type="hidden" name="pg_retry_ticket" value="r1.0"></form>"""
        assertEquals("/embed-abc.html?cf=xyz", Videoapi.formActionIn(html))
        val body = Videoapi.formBodyIn(html)
        assertTrue(body.contains("op=embed"))
        assertTrue(body.contains("file_code=abc"))
        assertTrue(body.contains("pg_retry_ticket=r1.0"))
        // los valores con caracteres especiales van url-encoded (/ → %2F, = → %3D)
        assertTrue(body.contains("pg_challenge=pg1.a%2Fb%3Dc"))
    }

    @Test fun paginaSinFormularioNiM3u8() {
        assertNull(Videoapi.formActionIn("<html><body>cargando…</body></html>"))
        assertNull(Videoapi.m3u8In("<html><body>cargando…</body></html>"))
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

    // 06-12 (2.º cambio de Vimeos): la lista y los trozos llevan la cabecera X-XVS-Playback con la credencial del POST
    @Test fun credencialDelVideoParaListaYTrozos() {
        val pg = "5b78ec387faa190d7291f98e68e3fb96"
        val cred = "f87e5adede0534472900273398c57135a40475f85d0df544edb15cf343227d30"
        val q = "?pg=$pg&s=1796573863&e=10800&po=vimeos.net&ps=/hls2/pg/02/00007/abc_h/&pt=xyz"
        val master = "https://s12.vimeos.net/hls2/pg/02/00007/abc_h/master.m3u8$q"
        val html = """<script>window.xvsPlayback = XVSPlaybackGuard.create({"url":"${master.replace("/", "\\/")}","credential":"$cred"});</script>"""
        assertEquals(master, Videoapi.m3u8In(html))
        assertNull(Videoapi.credentialFor(master)) // antes de anotarla
        Videoapi.rememberGrant(master, html)
        assertEquals(cred, Videoapi.credentialFor(master))
        assertEquals(cred, Videoapi.credentialFor("https://s12.vimeos.net/hls2/pg/02/00007/abc_h/seg-1-v1-a1.ts$q"))
        // otro video u otra dirección: sin cabecera
        assertNull(Videoapi.credentialFor(master.replace(pg, "0".repeat(32))))
        assertNull(Videoapi.credentialFor("https://otro.cdn/hls/master.m3u8$q"))
    }
}
