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
    // 12-12 (el usuario con foto: «Spider-Man: Un nuevo universo» dos veces): sin repetidos aunque uno venga de una fuente
    // aún sin identificar o de lo guardado en el equipo; las secuelas y lo distinto se quedan
    @Test fun sinRepetidosDeFuentesNiGuardados() {
        fun it(id: String, t: String, y: Int?) = Api.Item(id, "movie", t, y, null)
        val real = it("tt4633694", "Spider-Man: Un nuevo universo", 2018)
        // provisional de GnulaHD sin identificar + el guardado en el equipo (otro id): uno solo
        assertEquals(listOf(real), LiveSearch.dedupe(listOf(it("?spider-man-un-nuevo-universo-2018", "Spider-Man: un nuevo universo", 2018), real)).filter { !it.id.startsWith("?") })
        assertEquals(1, LiveSearch.dedupe(listOf(it("?spider-man-un-nuevo-universo-2018", "Spider-Man: un nuevo universo", 2018), real)).size)
        // la fuente sin año también cuenta como el mismo
        assertEquals(1, LiveSearch.dedupe(listOf(real, it("?spider-man-un-nuevo-universo-0", "Spider-Man: un nuevo universo", null))).size)
        // dos provisionales iguales (GnulaHD y NetMirror con el mismo nombre): uno
        assertEquals(1, LiveSearch.dedupe(listOf(it("?a-2018", "Spider-Man: un nuevo universo", 2018), it("?b-2018", "Spider-Man: Un nuevo universo", 2019))).size)
        // lo que no es lo mismo se queda: secuelas, otro año, otra película
        val keep = listOf(real, it("tt9362722", "Spider-Man: A través del Spider-Verso", 2023), it("?scream-2-1997", "Scream 2", 1997),
            it("tt0117571", "Scream", 1996), it("?spider-man-2002", "Spider-Man", 2002), it("?rocky-ii-1979", "Rocky II", 1979), it("tt0075148", "Rocky", 1978))
        assertEquals(keep.size, LiveSearch.dedupe(keep).size)
        // el mismo id dos veces (búsqueda + guardado): uno
        assertEquals(1, LiveSearch.dedupe(listOf(real, real.copy(poster = "otro"))).size)
    }

    @Test fun loQueNoSePudoIdentificarNoSeMuestra() {
        // 16-12 (el usuario con foto: «esos títulos sin carátula no se abren»): un provisional que la API ya dijo que no
        // puede identificar sale de la lista; uno aún sin respuesta se queda
        fun it(id: String, t: String, y: Int?) = Api.Item(id, "movie", t, y, null)
        LiveSearch.unresolvable.add("?from-rock-star-to-killer-2025")
        val list = listOf(it("tt9813792", "From", 2022), it("?from-rock-star-to-killer-2025", "From Rock Star to Killer", 2025),
            it("?from-the-ashes-the-pit-2025", "From the Ashes: The Pit", 2025))
        assertEquals(listOf("tt9813792", "?from-the-ashes-the-pit-2025"), LiveSearch.dedupe(list).map { it.id })
    }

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

    // 1.9.449: «Películas recién llegadas» (antes «Películas nuevas»), después de la portada, el Top 10 y los estrenos
    @Test fun novedadesDespuesDelTop10() {
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val many = (1..14).map { Api.Item("tt$it", "movie", "T$it", year, null) }
        val home = listOf(Api.Row("", many, "", "destacados~hoy"), Api.Row("Top 10 de la semana en Chile", many.take(10), "", "top10~hoy"),
            Api.Row("Estrenos imperdibles", many, "", "nuevos~hoy"), Api.Row("Aclamadas por la crítica", many, "movie", "cinemeta~movie.imdbRating"))
        val nov = listOf(Api.Row("Películas nuevas", many, "movie", "novedades~movie")) // guardada con el nombre viejo
        val merged = Novedades.merge(home, nov)
        assertEquals(listOf("", "Top 10 de la semana en Chile", "Estrenos imperdibles", "Películas recién llegadas", "Aclamadas por la crítica"), merged.map { it.title })
        // Volver a mezclar no las repite
        assertEquals(merged.map { it.title }, Novedades.merge(merged, nov).map { it.title })
        assertEquals(listOf("Películas recién llegadas", "X"), Novedades.merge(listOf(Api.Row("X", many)), nov).map { it.title })
    }
}
