package dev.tvchile.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.189: el último enlace que se vio bien queda guardado y se reusa al volver a entrar (sin API ni fuentes); se
// olvida si falla o vence; como mucho 30 títulos.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LastGoodTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun seGuardaYSeReusa() {
        Prep.remember(ctx, "/movie/tt1", "https://x.cl/v.m3u8", true, mapOf("Referer" to "https://x.cl/"), "UA", "GnulaHD", "gnula", null)
        val r = Prep.lastGood(ctx, "/movie/tt1")
        assertNotNull(r)
        assertEquals("https://x.cl/v.m3u8", r!!.url)
        assertEquals("https://x.cl/", r.headers["Referer"])
        assertEquals("gnula", r.sourceId)
        Prep.forget(ctx, "/movie/tt1")
        assertNull(Prep.lastGood(ctx, "/movie/tt1"))
    }

    @Test fun comoMuchoTreinta() {
        for (i in 0 until 35) Prep.remember(ctx, "/movie/tt$i", "https://x.cl/$i.m3u8", true, emptyMap(), "UA", null, null, null)
        assertEquals(30, ctx.getSharedPreferences("lastgood", Context.MODE_PRIVATE).all.size)
        assertNotNull(Prep.lastGood(ctx, "/movie/tt34"))
    }
}
