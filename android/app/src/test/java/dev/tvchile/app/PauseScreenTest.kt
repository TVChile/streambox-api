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
        assertNull(PauseScreen.firstSentence("a".repeat(200) + "."))
        assertNull(PauseScreen.firstSentence(""))
        assertNull(PauseScreen.firstSentence(null))
    }
}
