package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Test

/** El efecto de profundidad de la ficha se suaviza al abrir varias seguidas y vuelve con el tiempo. */
class ProfundidadTest {
    @Test
    fun cadaFichaSeguidaMasSuaveYVuelveConElTiempo() {
        DetailDepth.reset()
        assertEquals(1f, DetailDepth.strength(1_000), 0.001f)
        assertEquals(0.5f, DetailDepth.strength(3_000), 0.04f)
        assertEquals(0.25f, DetailDepth.strength(5_000), 0.04f)
        // 2 minutos sin abrir fichas: vuelve completo
        assertEquals(1f, DetailDepth.strength(125_000), 0.001f)
        DetailDepth.reset()
    }
}
