package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Descripción que no cabe: se corta en el último punto que se alcanza a ver (10-11)
class SentenceFitTest {
    private val txt = "Microgeração · Desde 2012, gracias a una resolución de la ANEEL, cada brasileño puede ser un microproductor de energía. " +
        "Es posible inyectar el excedente de energía a la red, recibir créditos a cambio y utilizarlos para deducir el importe de la factura energética. " +
        "La generación de esta energía puede provenir de diferentes fuentes."

    @Test fun cortaEnElUltimoPuntoVisible() {
        val visible = txt.indexOf("fuentes") // se ve hasta «…diferentes fuente»
        assertEquals(txt.substring(0, txt.indexOf("energética.") + "energética.".length), SentenceFit.cut(txt, visible))
    }
    @Test fun siCabeEnteroNoCambia() = assertNull(SentenceFit.cut(txt, txt.length))
    @Test fun sinPuntoQueQuepaQuedaComoAntes() = assertNull(SentenceFit.cut(txt, 40))
    @Test fun noCortaEnNumerosNiDirecciones() = assertNull(SentenceFit.cut("Versión 2.5 del programa en www.ejemplo.cl con muchas cosas más que contar", 60))

    // 1.9.240 (pedido del usuario con foto: «la descripción termina en Sra.»)
    @Test fun noCortaEnAbreviaturasNiPuntosSuspensivos() {
        val t = "Las vacaciones comienzan el 1° de noviembre... y Santa comienza la búsqueda de la perfecta Sra. Claus. Pero el tiempo se acaba y nada sale como esperaba."
        // Antes cortaba en «…perfecta Sra.»; ahora en el punto de verdad (después de «Claus»)
        assertEquals("Las vacaciones comienzan el 1° de noviembre... y Santa comienza la búsqueda de la perfecta Sra. Claus.", SentenceFit.cut(t, 120))
        // Si solo caben «noviembre...» o «Sra.», no hay corte (nada de frases colgando)
        assertNull(SentenceFit.cut(t, 100))
        assertNull(SentenceFit.cut("Viaja a EE.UU. para buscar a su hermano y vuelve con una sorpresa que nadie esperaba.", 40))
        assertEquals(listOf(4), SentenceFit.ends("Hola. Chao"))
        assertEquals(emptyList<Int>(), SentenceFit.ends("J. R. R. Tolkien escribió esto"))
    }
}
