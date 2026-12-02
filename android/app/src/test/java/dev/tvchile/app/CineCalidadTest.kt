package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// CineCalidad (02-12): con páginas reales guardadas del sitio (resources/cinecalidad, sin salir a internet) se comprueba
// que se leen las tarjetas del buscador, que se elige la película por nombre y año, que se saca el código de Filemoon de
// su ficha y que del master se elige el audio en español (el inglés viene marcado por defecto)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CineCalidadTest {
    private fun res(n: String) = javaClass.classLoader!!.getResource("cinecalidad/$n")!!.readText()

    @Test fun tarjetasYEleccion() {
        val cards = CineCalidad.parseCards(res("busqueda.html"))
        assertTrue(cards.size >= 2)
        val camino = cards.first { it.url.contains("el-camino") }
        assertEquals("El Camino: Una película de Breaking Bad", camino.title)
        assertEquals(2019, camino.year)
        // Mismo nombre (sin tildes ni signos) y año ±1
        assertEquals(camino.url, CineCalidad.pick(cards, listOf("El camino: una pelicula de Breaking Bad"), 2019))
        assertNull(CineCalidad.pick(cards, listOf("El Camino: Una película de Breaking Bad"), 2015)) // otro año
        assertNull(CineCalidad.pick(cards, listOf("Breaking Bad"), 2019)) // otro nombre
    }

    @Test fun codigoDeFilemoon() {
        assertEquals("ju2kvzqh6f5g", CineCalidad.codeIn(res("ficha.html")))
    }

    @Test fun audioEnEspanol() {
        assertEquals("Español", CineCalidad.latinoAudio(res("master.m3u8")))
        assertNull(CineCalidad.latinoAudio("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n")) // una sola pista
        val soloIngles = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",URI=\"a.m3u8\"\n"
        assertTrue(runCatching { CineCalidad.latinoAudio(soloIngles) }.exceptionOrNull() is CineCalidad.NotFound)
    }
}
