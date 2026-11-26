package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.293 (pedido del usuario: «paso del capítulo 3 al 4 de Dexter, salgo y no se muestra en Continuar viendo»)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContinuarViendoTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun req(s: Int, e: Int) = JSONObject().put("native", true).put("path", "/series/tt0773262").put("name", "Dexter")
        .put("show", "Dexter").put("season", s).put("episode", e).put("title", "Dexter · T$s:E$e")
        .put("episodes", JSONArray().put(JSONArray().put(1).put(3).put("C3")).put(JSONArray().put(1).put(4).put("C4")).put(JSONArray().put(1).put(5).put("C5")))

    private fun entry() = ContinueWatching.load(ctx).firstOrNull { it.optString("id") == "tt0773262" }

    @Test fun pocoDelCapituloNuevoNoBorraLaSerie() {
        ContinueWatching.save(ctx, req(1, 3), 1_500_000, 3_000_000) // a medio capítulo 3
        ContinueWatching.save(ctx, req(1, 4), 10_000, 3_000_000) // 10 s del 4 y sale
        val o = entry()!!
        assertEquals(4, o.optInt("episode"))
        assertEquals(10.0, o.optDouble("pos"), 0.01)
    }

    @Test fun capituloTerminadoDejaElSiguiente() {
        ContinueWatching.save(ctx, req(1, 3), 2_950_000, 3_000_000)
        val o = entry()!!
        assertEquals(4, o.optInt("episode"))
        assertEquals(0.0, o.optDouble("pos"), 0.01)
    }

    @Test fun serieNuevaConPocosSegundosNoEntra() {
        ContinueWatching.save(ctx, req(1, 3), 10_000, 3_000_000)
        assertNull(entry())
    }
}
