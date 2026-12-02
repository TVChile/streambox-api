package dev.tvchile.app

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Memoria de fuentes (1.9.172): la que funcionó va primera 30 días; la que no lo tiene se salta 7 días
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SourceMemoryTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val day = 24 * 3600_000L

    @Test fun recuerdaLaQueFunciono() {
        val now = 1_000_000_000_000L
        SourceMemory.worked(ctx, "/movies/tt1", "/movies/tt1", "deepflix", now)
        assertEquals("deepflix", SourceMemory.preferred(ctx, "/movies/tt1", now + day))
        assertNull(SourceMemory.preferred(ctx, "/movies/tt1", now + 31 * day)) // vencida
        assertNull(SourceMemory.preferred(ctx, "/movies/tt2", now))
    }

    @Test fun saltaLaQueNoLoTiene() {
        val now = 1_000_000_000_000L
        val ep = "/series/tt9:1:2"
        SourceMemory.notHave(ctx, ep, "netmirror", now)
        SourceMemory.notHave(ctx, ep, "app.nuvehub.plus", now) // Nuve+ nunca se salta por memoria
        assertEquals(listOf("netmirror"), SourceMemory.skipped(ctx, ep, now + day))
        assertTrue(SourceMemory.skipped(ctx, "/series/tt9:1:3", now).isEmpty()) // otro episodio: sí se pregunta
        assertTrue(SourceMemory.skipped(ctx, ep, now + 8 * day).isEmpty()) // pasados 7 días se vuelve a preguntar
        // Si después funciona, se olvida el «no lo tiene»
        SourceMemory.worked(ctx, "/series/tt9", ep, "netmirror", now + day)
        assertTrue(SourceMemory.skipped(ctx, ep, now + day).isEmpty())
        assertEquals("netmirror", SourceMemory.preferred(ctx, "/series/tt9", now + day))
    }

    // 02-12 (el usuario: «cambié de fuente en una película y siguió recordando la anterior»): la elegida a mano queda
    // fijada y manda sobre lo que funcionó solo; si esa fuente dice que no lo tiene, se suelta
    @Test fun laElegidaAManoQuedaFijada() {
        val now = 1_000_000_000_000L
        val show = "/movies/tt77"
        SourceMemory.worked(ctx, show, show, "netmirror", now)
        SourceMemory.pin(ctx, show, "gnula", now + 1000)
        assertEquals("gnula", SourceMemory.preferred(ctx, show, now + day))
        assertEquals("gnula", SourceMemory.pinned(ctx, show, now + day))
        // Otra fuente que funcione sola después no le quita el lugar a la elegida
        SourceMemory.worked(ctx, show, show, "netmirror", now + 2000)
        assertEquals("gnula", SourceMemory.preferred(ctx, show, now + day))
        // La elegida dijo que no lo tiene: se suelta
        SourceMemory.notHave(ctx, show, "gnula", now + 3000)
        assertNull(SourceMemory.pinned(ctx, show, now + day))
    }
}
