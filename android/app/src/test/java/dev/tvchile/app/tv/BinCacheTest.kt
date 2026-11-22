package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

// Inicio y fichas en binario (22-11): lo que se guarda se lee EXACTAMENTE igual, con su huella; un archivo dañado o de
// otro formato se lee como «no hay» (y la app lo vuelve a pedir)
class BinCacheTest {
    private fun tmp() = File.createTempFile("bincache", ".bin").apply { deleteOnExit() }

    private val items = listOf(
        Api.Item("tt0903747", "series", "Breaking Bad", 2008, "https://img/p.jpg", false),
        Api.Item("tt0111161", "movie", "Sueño de fuga · «Ñandú» 🎬", null, null, true),
    )

    @Test fun inicioIgualAlLeer() {
        val f = tmp()
        val rows = listOf(Api.Row("Películas populares", items, "movie", "cinemeta~movie.top"), Api.Row("", emptyList(), "", ""))
        BinCache.writeHome(f, rows, "W/\"abc\"")
        val (etag, back) = BinCache.readHome(f)!!
        assertEquals("W/\"abc\"", etag)
        assertEquals(rows, back)
        BinCache.writeHome(f, rows, null)
        assertNull(BinCache.readHome(f)!!.first)
    }

    @Test fun fichaIgualAlLeer() {
        val f = tmp()
        val d = Api.Details("tt0903747", "series", "Breaking Bad", 2008, "p", "b", null, "Un profesor…", listOf("Drama", "Crimen"), 9.5, 47,
            listOf("Bryan Cranston"), "https://yt", listOf(Api.Season(1, listOf(Api.Episode(1, 1, "Piloto", null, "t1"), Api.Episode(1, 2, "El gato", "x", null)))),
            directors = listOf("Vince"), age = "+16", studio = listOf("AMC"), countries = listOf("US"), language = "en", originalTitle = "Breaking Bad",
            released = "2008-01-20", creators = listOf("Vince Gilligan"), status = "Ended", episodeCount = 62, backdrops = listOf("/a.jpg", "/b.jpg"),
            backPick = "/b.jpg", edited = true, logoDark = true, related = items, hasRelated = true)
        BinCache.writeDetails(f, d, "W/\"1\"")
        val (etag, back) = BinCache.readDetails(f)!!
        assertEquals("W/\"1\"", etag)
        assertEquals(d, back)
    }

    @Test fun danadoEsNoHay() {
        val f = tmp()
        f.writeText("{\"rows\":[]}") // el formato viejo (JSON) no se confunde con el binario
        assertNull(BinCache.readHome(f))
        assertNull(BinCache.readDetails(f))
        val g = tmp()
        BinCache.writeDetails(g, Api.Details("x", "movie", "X", null, null, null, null, null, emptyList(), null, null, emptyList(), null, emptyList()), null)
        g.writeBytes(g.readBytes().copyOf(20)) // cortado a la mitad
        assertNull(BinCache.readDetails(g))
        assertNull(BinCache.readHome(File(f.path + ".no")))
    }
}
