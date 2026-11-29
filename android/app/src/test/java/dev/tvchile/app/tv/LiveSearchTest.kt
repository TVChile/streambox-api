package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.192: la búsqueda en vivo y las novedades leen las tarjetas de GnulaHD (solo las que tienen LAT) y las novedades
// van después de «Destacados» sin repetirse.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveSearchTest {
    private fun card(title: String, year: Int, langs: String) = """<a class="gnrd-card" href="https://g.test/ver/${title.lowercase()}/" title="$title">
            <div class="gnrd-card-art">
                <img loading="lazy" src="https://g.test/wp-content/uploads/2026/10/WGyAyBPncfuu8MZhLY9RtfZPM0-200x300.webp" alt="$title">
                <div class="gnrd-langs">$langs</div>
                <div class="gnrd-card-hover"><div class="gnrd-card-hinfo">
                        <div class="gnrd-card-metaline"><span class="gnrd-cm-rating">★ 9.2</span><span>$year</span></div>
                </div></div>
            </div>
            <span class="gnrd-card-title">$title</span>
        </a>"""

    // 1.9.239 (pedido del usuario con foto: el Grinch salía 2 veces): mismo título con otro nombre
    @Test fun mismoTituloConOtroNombre() {
        fun it(t: String, y: Int?) = Api.Item("x", "movie", t, y, null)
        org.junit.Assert.assertTrue(LiveSearch.sameTitle(it("The Grinch", 2018), it("Dr. Seuss' The Grinch", 2018)))
        org.junit.Assert.assertFalse(LiveSearch.sameTitle(it("El Grinch", 2000), it("Dr. Seuss' The Grinch", 2018)))
        org.junit.Assert.assertFalse(LiveSearch.sameTitle(it("Dune", 2021), it("Dune: Part Two", 2024)))
        org.junit.Assert.assertFalse(LiveSearch.sameTitle(it("Up", 2009), it("Up in the Air", 2009))) // muy corto: no
        org.junit.Assert.assertFalse(LiveSearch.sameTitle(it("The Grinch", null), it("Dr. Seuss' The Grinch", 2018)))
    }

    // 1.9.241: «robot» también pregunta por «robots» (y al revés)
    // 29-11 (pedido del usuario con foto de «Home Alone»): la saga queda en orden de estreno, en los lugares que ocupaba
    @Test fun sagaEnOrden() {
        fun it(t: String, y: Int?, type: String = "movie") = Api.Item(t, type, t, y, null)
        val got = LiveSearch.sagaOrder(listOf(it("Toy Story 3", 2010), it("Toy Story", 1995), it("Toy Story (serie)", 2000, "series"),
            it("Toy Story 2", 1999), it("Lightyear", 2022)), "toy story")
        assertEquals(listOf("Toy Story", "Toy Story 2", "Toy Story (serie)", "Toy Story 3", "Lightyear"), got.map { it.title })
    }

    @Test fun singularYPlural() {
        assertEquals("robots", LiveSearch.variant("robot"))
        assertEquals("robot", LiveSearch.variant("Robots")?.lowercase())
        assertEquals("el robot salvaje", LiveSearch.variant("el robot salvajes"))
        assertEquals(null, LiveSearch.variant("up"))
        assertEquals("Elite", LiveSearch.stripAccents("Élite")) // 1.9.241: a las fuentes, sin tildes
        assertEquals(LiveSearch.norm("élite"), LiveSearch.norm("Elite"))
    }

    @Test fun soloLasQueTienenLatino() {
        val html = card("VisionQuest", 2026, """<span class="gnrd-lang">LAT</span><span class="gnrd-lang">SUB</span>""") +
            card("Otra", 2020, """<span class="gnrd-lang">CAST</span>""") + card("Tom &amp; Jerry", 1999, """<span class="gnrd-lang">LAT</span>""")
        val found = LiveSearch.cards(html, type = "series")
        assertEquals(listOf("VisionQuest", "Tom & Jerry"), found.map { it.name })
        assertEquals(2026, found[0].year)
        assertEquals("series", found[0].type)
        assertEquals("https://g.test/wp-content/uploads/2026/10/WGyAyBPncfuu8MZhLY9RtfZPM0-200x300.webp", found[0].img)
    }

    @Test fun novedadesDespuesDeDestacados() {
        val i = Api.Item("tt1", "movie", "A", 2020, null)
        val home = listOf(Api.Row("Destacados", listOf(i)), Api.Row("Películas populares", listOf(i)))
        val nov = listOf(Api.Row("Películas nuevas", listOf(i), "movie", "novedades~movie"))
        val merged = Novedades.merge(home, nov)
        assertEquals(listOf("Destacados", "Películas nuevas", "Películas populares"), merged.map { it.title })
        // Volver a mezclar no las repite
        assertEquals(merged.map { it.title }, Novedades.merge(merged, nov).map { it.title })
        assertEquals(listOf("Películas nuevas", "X"), Novedades.merge(listOf(Api.Row("X", listOf(i))), nov).map { it.title })
    }
}
