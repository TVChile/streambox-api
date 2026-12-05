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

    // Regla 18-11: si Mi fuente tiene el título, lo guardado de otra fuente no se usa (se pregunta a la API, que pone
    // Mi fuente primera); lo guardado de Mi fuente sí
    @Test fun miFuentePrimero() {
        dev.tvchile.app.tv.Api.mineIds = setOf("movie:tt7", "series:tt8")
        try {
            Prep.remember(ctx, "/movie/tt7", "https://x.cl/a.m3u8", true, emptyMap(), "UA", "GnulaHD", "gnula", null)
            assertNull(Prep.lastGood(ctx, "/movie/tt7"))
            Prep.remember(ctx, "/series/tt8:1:2", "https://x.cl/b.mp4", false, emptyMap(), "UA", "GnulaHD", "gnula", null)
            assertNull(Prep.lastGood(ctx, "/series/tt8:1:2"))
            Prep.remember(ctx, "/movie/tt7", "https://b.cl/a.mp4", false, emptyMap(), "UA", "Mi fuente", "mifuente", null)
            assertEquals("mifuente", Prep.lastGood(ctx, "/movie/tt7")?.sourceId)
            Prep.remember(ctx, "/movie/tt9", "https://x.cl/c.m3u8", true, emptyMap(), "UA", "GnulaHD", "gnula", null)
            assertNotNull(Prep.lastGood(ctx, "/movie/tt9")) // no es de Mi fuente: como siempre
        } finally { dev.tvchile.app.tv.Api.mineIds = null }
    }

    // 05-12: Mi fuente en Telegram: dónde está el video queda guardado (la próxima vez, directo a Telegram, sin la API)
    @Test fun telegramGuardado() {
        val t = org.json.JSONObject().put("channel", "123").put("chat", "-100123").put("msg", 45)
        assertNull(Prep.telegramFor(ctx, "/movie/tt55"))
        Prep.rememberTelegram(ctx, "/movie/tt55", t, "Mi fuente", "mifuente")
        val g = Prep.telegramFor(ctx, "/movie/tt55")
        assertNotNull(g)
        assertEquals(45, g!!.first.optInt("msg"))
        assertEquals("mifuente", g.third)
        Prep.forgetTelegram(ctx, "/movie/tt55")
        assertNull(Prep.telegramFor(ctx, "/movie/tt55"))
        // Vencido (más de 12 h): no se usa
        ctx.getSharedPreferences("tgwhere", Context.MODE_PRIVATE).edit().putString("/movie/tt56",
            org.json.JSONObject().put("t", System.currentTimeMillis() - 13 * 3600_000L).put("tg", t).toString()).commit()
        assertNull(Prep.telegramFor(ctx, "/movie/tt56"))
    }
}
