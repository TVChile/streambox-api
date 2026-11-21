package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.246 (pedido del usuario: «que abra rápido las fichas» y «que no cambien de fondo»)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FichaRapidaTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    // Una ficha ya bajada queda en el equipo: se abre sin internet y sin pedirla otra vez
    @Test fun fichaGuardadaEnElEquipo() {
        val api = ApiDeMentira(true).also { it.start() }
        val d = runBlocking { Api.ensureConfig(ctx); Api.details("series", "pp0903747") }
        api.stop()
        (Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
        val again = runBlocking { Api.details("series", "pp0903747") } // sin API: del equipo
        assertEquals(d.title, again.title)
        assertEquals(d.seasons.size, again.seasons.size)
        assertEquals(d.title, runBlocking { Api.detailsLocal("series", "pp0903747") }?.title)
    }

    // El fondo definitivo: el compartido por la API manda sobre el guardado en el equipo; sin candidatos para elegir,
    // el único que hay; con varios y nada elegido, todavía no se sabe (no se adelanta ninguno)
    @Test fun fondoDefinitivoSinCambios() {
        fun d(id: String, pick: String? = null, backs: List<String> = emptyList()) =
            Api.Details(id, "movie", "X", 2020, null, null, null, null, emptyList(), null, null, emptyList(), null, emptyList(), emptyList(), backdrops = backs, backPick = pick)
        ctx.getSharedPreferences("backpick", Context.MODE_PRIVATE).edit().putString("tt1", "1|https://local/1.jpg").commit()
        assertEquals("https://api/1.jpg", BackPick.known(ctx, d("tt1", "https://api/1.jpg")))
        assertEquals("https://local/1.jpg", BackPick.known(ctx, d("tt1")))
        assertEquals(CatalogUi.backdropOf("tt2"), BackPick.known(ctx, d("tt2")))
        assertNull(BackPick.known(ctx, d("tt3", backs = listOf("/a.jpg", "/b.jpg"))))
    }
}
