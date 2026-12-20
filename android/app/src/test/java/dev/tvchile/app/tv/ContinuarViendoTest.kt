package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    // 20-12 (el usuario: «debería guardar de inmediato lo que se está viendo, aunque se vea poco»): ya no hay mínimo
    @Test fun serieNuevaConPocosSegundosEntraAlTiro() {
        ContinueWatching.save(ctx, req(1, 3), 10_000, 3_000_000, push = false)
        val o = entry()!!
        assertEquals(3, o.optInt("episode"))
        assertEquals(10.0, o.optDouble("pos"), 0.01)
        // y el progreso se sigue guardando mientras se ve
        ContinueWatching.save(ctx, req(1, 3), 70_000, 3_000_000, push = false)
        assertEquals(70.0, entry()!!.optDouble("pos"), 0.01)
    }

    @Test fun peliculaConPocosSegundosEntra() {
        ContinueWatching.save(ctx, peli("ttP"), 5_000, 6_000_000)
        assertEquals("ttP", ids().first())
    }

    // 13-12 (pedido del usuario): un título anclado se queda en su lugar aunque se vean otros; al terminarlo sale
    private fun peli(id: String) = JSONObject().put("native", true).put("path", "/movies/$id").put("name", id)
    private fun ids() = ContinueWatching.load(ctx).map { it.optString("id") }

    @Test fun ancladoSeQuedaEnSuLugar() {
        for (id in listOf("ttC", "ttB", "ttA")) ContinueWatching.save(ctx, peli(id), 600_000, 6_000_000) // A, B, C
        assertEquals(listOf("ttA", "ttB", "ttC"), ids())
        ContinueWatching.setPinned(ctx, "ttB", true) // B anclado en el 2.º lugar
        ContinueWatching.save(ctx, peli("ttC"), 700_000, 6_000_000) // se ve C: pasa adelante, B sigue 2.º
        assertEquals(listOf("ttC", "ttB", "ttA"), ids())
        ContinueWatching.save(ctx, peli("ttD"), 700_000, 6_000_000) // uno nuevo: B sigue 2.º
        assertEquals(listOf("ttD", "ttB", "ttC", "ttA"), ids())
        ContinueWatching.save(ctx, peli("ttB"), 800_000, 6_000_000) // se ve el anclado: no se mueve
        assertEquals(listOf("ttD", "ttB", "ttC", "ttA"), ids())
        ContinueWatching.move(ctx, "ttB", 3) // movido a mano: queda anclado en el nuevo lugar
        ContinueWatching.save(ctx, peli("ttA"), 900_000, 6_000_000)
        assertEquals(listOf("ttA", "ttD", "ttC", "ttB"), ids())
        ContinueWatching.save(ctx, peli("ttB"), 5_900_000, 6_000_000) // terminado: sale aunque esté anclado
        assertEquals(listOf("ttA", "ttD", "ttC"), ids())
    }

    // 14-12 (pedido del usuario: Dexter sacado de la API un rato): no se ve en Continuar viendo, sobrevive a lo que se
    // guarde o mueva entretanto y vuelve a su lugar al dejar de estar oculto
    @Test fun ocultoNoSeVeYVuelveASuLugar() {
        for (id in listOf("ttC", "ttB", "ttA")) ContinueWatching.save(ctx, peli(id), 600_000, 6_000_000) // A, B, C
        HiddenTitles.update(ctx, setOf("ttB"))
        try {
            assertEquals(listOf("ttA", "ttC"), ids())
            ContinueWatching.save(ctx, peli("ttD"), 700_000, 6_000_000) // uno nuevo
            ContinueWatching.move(ctx, "ttC", 0) // C al principio (entre los que se ven)
            ContinueWatching.remove(ctx, "ttA")
            assertEquals(listOf("ttC", "ttD"), ids())
        } finally { HiddenTitles.update(ctx, emptySet()) }
        assertEquals(listOf("ttC", "ttD", "ttB"), ids())
        assertEquals(600.0, ContinueWatching.resumeOf(ctx, "ttB"), 0.01) // recuerda dónde quedó
    }
}
