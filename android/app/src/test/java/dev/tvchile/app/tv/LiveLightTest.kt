package dev.tvchile.app.tv

import android.content.Context
import androidx.media3.common.TrackSelectionParameters
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Modo liviano para TV lentas (1.9.170)
@RunWith(RobolectricTestRunner::class)
class LiveLightTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun limpiar() { ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().clear().commit() }

    private fun capped() = LiveLight.cap(ctx, TrackSelectionParameters.Builder(ctx)).build()

    @Test fun apagadoEnUnEquipoNormal() {
        assertFalse(LiveLight.isOn(ctx))
        assertEquals(Int.MAX_VALUE, capped().maxVideoHeight)
    }

    @Test fun seEnciendeSoloSiBotaMuchasImagenes() {
        assertFalse(LiveLight.onDropped(ctx, 50)) // 50 sueltas: todavía no
        assertTrue(LiveLight.onDropped(ctx, 50)) // 100 en un minuto: se enciende
        assertTrue(LiveLight.isOn(ctx))
        assertEquals(720, capped().maxVideoHeight)
        assertEquals(30, capped().maxVideoFrameRate)
        assertFalse(LiveLight.onDropped(ctx, 500)) // ya estaba encendido
    }

    @Test fun nuncaYSiempre() {
        LiveLight.setMode(ctx, "off")
        assertFalse(LiveLight.onDropped(ctx, 1000))
        assertFalse(LiveLight.isOn(ctx))
        LiveLight.setMode(ctx, "on")
        assertTrue(LiveLight.isOn(ctx))
        assertEquals(1280, capped().maxVideoWidth)
    }
}
