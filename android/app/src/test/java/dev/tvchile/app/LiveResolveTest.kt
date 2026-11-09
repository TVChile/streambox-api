package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Test

// Canales page:<url>: el m3u8 se busca en el HTML de la página (camino rápido, sin abrir la ventana escondida)
class LiveResolveTest {
    // diferencia.cl (09-11): Playerjs deja la dirección dentro de JSON con las barras escapadas; antes no se encontraba
    @Test fun barrasEscapadasDePlayerjs() {
        val html = """<script>var p = new Playerjs({"file":"https:\/\/video.radiofm.cl\/memfs\/674b2d4f.m3u8","id":"x"});</script>"""
        assertEquals("https://video.radiofm.cl/memfs/674b2d4f.m3u8", LiveResolve.findM3u8(html))
    }

    @Test fun direccionNormalConParametros() {
        val html = """<video src="https://cdn.ejemplo.cl/live/canal.m3u8?token=abc&amp;t=1"></video>"""
        assertEquals("https://cdn.ejemplo.cl/live/canal.m3u8?token=abc&t=1", LiveResolve.findM3u8(html))
    }

    @Test fun sinM3u8() {
        assertEquals(null, LiveResolve.findM3u8("""<a href="https://ejemplo.cl/pagina.html">x</a>"""))
    }
}
