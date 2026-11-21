package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.247: un logo oscuro se aclara sin tocar los colores ni la transparencia
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogoToneTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun negroAblancoYColoresIguales() {
        assertEquals(argb(255, 255, 255, 255), LogoTone.light(argb(255, 0, 0, 0))) // negro → blanco
        assertEquals(argb(128, 255, 255, 255), LogoTone.light(argb(128, 0, 0, 0))) // borde suave: misma transparencia
        val gris = LogoTone.light(argb(255, 60, 60, 60)) and 0xFF
        assertTrue("gris oscuro → gris claro", gris > 180)
        assertEquals(argb(255, 220, 20, 30), LogoTone.light(argb(255, 220, 20, 30))) // el rojo de «CLUB» no cambia
        assertEquals(argb(255, 250, 250, 250), LogoTone.light(argb(255, 250, 250, 250))) // lo blanco no cambia
        assertEquals(0, LogoTone.light(0)) // transparente
        assertTrue("azul marino → más claro", (LogoTone.light(argb(255, 10, 20, 90)) and 0xFF) > 150)
    }
}
