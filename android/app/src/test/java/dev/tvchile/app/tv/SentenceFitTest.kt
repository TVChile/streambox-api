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
}
