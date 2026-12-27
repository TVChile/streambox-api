package dev.tvchile.app.tv

import dev.tvchile.app.phone.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.514: qué carátulas se dejan listas y en qué orden. */
class PosterAheadTest {
    private fun c(r: Int, i: Int, wide: Boolean = false) = Card("r$r-$i", "movie", "t", null, "http://x/$r/$i", wide)
    private val rows = (0 until 12).map { r -> (0 until 30).map { c(r, it, wide = r == 0) } }

    @Test fun primeroLaFilaDeAbajo() {
        val ids = PosterAhead.plan(rows, 2, 7, 8).map { it.id }
        assertEquals("r3-0", ids[0]); assertEquals("r3-7", ids[7])
        assertEquals("r2-8", ids[8]) // después, lo que viene a la derecha
        assertTrue("r5-0" in ids && "r1-0" in ids && "r6-0" !in ids)
    }

    @Test fun elComienzoDeTodasLasFilas() {
        val far = PosterAhead.farPlan(rows, 2, 8).map { it.id }
        assertEquals("r6-0", far[0])
        val all = far + PosterAhead.plan(rows, 2, 7, 8).map { it.id }
        for (r in 1..11) if (r != 2) assertTrue("falta la fila $r", "r$r-7" in all)
        assertTrue("«Continuar viendo» no lleva póster", all.none { it.startsWith("r0-") })
    }
}
