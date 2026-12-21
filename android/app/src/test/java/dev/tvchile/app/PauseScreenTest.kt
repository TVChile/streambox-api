package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// 1.9.211: la pantalla de pausa muestra solo la primera frase del resumen
class PauseScreenTest {
    @Test fun primeraFrase() {
        assertEquals("Walt y Jesse intentan atar cabos sueltos.",
            PauseScreen.firstSentence("Walt y Jesse intentan atar cabos sueltos. La situación se complica."))
        assertEquals("El Sr. Burns compra la planta de 2.5 millones.",
            PauseScreen.firstSentence("El Sr. Burns compra la planta de 2.5 millones. Homero se preocupa."))
        assertEquals("¿Quién mató a Laura Palmer?", PauseScreen.firstSentence("¿Quién mató a Laura Palmer? Nadie lo sabe."))
        assertNull(PauseScreen.firstSentence("a".repeat(300) + "."))
        assertNull(PauseScreen.firstSentence(""))
        assertNull(PauseScreen.firstSentence(null))
    }

    @Test fun acortarEnUnPuntoNatural() {
        val f = "Dos hermanos luchan con sus deudas fiscales con Roma mientras una mujer atormentada por demonios busca liberarse."
        assertEquals("Dos hermanos luchan con sus deudas fiscales con Roma.", PauseScreen.shorten(f, 80))
        assertEquals("Walt y Jesse intentan atar cabos sueltos.", PauseScreen.shorten("Walt y Jesse intentan atar cabos sueltos, pero todo sale mal.", 50))
        assertNull(PauseScreen.shorten("Unapalabramuylargasinespacios", 10))
    }

    // 1.9.218: no deja «de», «la», «que»… al final
    @Test fun noTerminaEnPalabraSuelta() {
        val f = "Una banda de ladrones expertos en redes sociales transmite en vivo sus audaces robos bancarios, sin darse cuenta de que los vigilan."
        assertEquals("Una banda de ladrones expertos en redes sociales transmite en vivo sus audaces robos bancarios.", PauseScreen.shorten(f, 120))
    }

    // 21-12: «Walt y Jesse» no se separa (salía «…de drogas, Walt.»)
    @Test fun noSeparaDosNombres() {
        val f = "Luego del fracaso de su primer negocio de drogas, Walt y Jesse deben deshacerse de dos cadáveres."
        assertEquals("Luego del fracaso de su primer negocio de drogas.", PauseScreen.shorten(f, 70))
    }
}
