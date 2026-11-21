package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.242: piezas del buscador nuevo (recientes, resultados al instante, nombres para completar)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SearchKitTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun it(t: String, id: String = t) = Api.Item(id, "movie", t, 2020, null)

    @Test fun seParecePorElComienzoDeCadaPalabra() {
        assertTrue(SearchKit.matches("Breaking Bad", "brea"))
        assertTrue(SearchKit.matches("Breaking Bad", "bad bre"))
        assertTrue(SearchKit.matches("Élite", "eli"))
        assertTrue(SearchKit.matches("Spider-Man: Un nuevo día", "spiderman")) // pegado
        assertFalse(SearchKit.matches("The Office", "ice"))
        assertFalse(SearchKit.matches("Breaking Bad", "x"))
    }

    @Test fun recientesSinRepetirYLoUltimoPrimero() {
        SearchKit.clearRecent(ctx)
        SearchKit.remember(ctx, "élite")
        SearchKit.remember(ctx, "breaking bad")
        SearchKit.remember(ctx, "Elite  ")
        assertEquals(listOf("Elite", "breaking bad"), SearchKit.recent(ctx))
        repeat(12) { SearchKit.remember(ctx, "búsqueda $it") }
        assertEquals(8, SearchKit.recent(ctx).size)
        SearchKit.remember(ctx, "a") // una letra no se guarda
        assertEquals("búsqueda 11", SearchKit.recent(ctx).first())
        SearchKit.forget(ctx, "búsqueda 11")
        assertEquals("búsqueda 10", SearchKit.recent(ctx).first())
    }

    @Test fun nombresParaCompletar() {
        val items = listOf(it("Toy Story 2"), it("Toy Story"), it("El gran Toy"), it("Historia de juguetes", "x"), it("Toy Story", "y"))
        assertEquals(listOf("Toy Story", "Toy Story 2", "El gran Toy"), SearchKit.completions(items, "toy"))
        assertTrue(SearchKit.completions(items, "toy story").none { LiveSearch.norm(it) == "toy story" }) // lo ya escrito no se sugiere
    }

    // 1.9.243: lo que trajo una búsqueda anterior sale al instante la próxima vez (guardado en el equipo)
    @Test fun loBuscadoAntesSaleAlInstante() {
        SearchKit.learn(ctx, listOf(Api.Item("tt0001", "series", "Robotech", 1985, null), Api.Item("?robots-2005", "movie", "Robots", 2005, null)))
        val until = System.currentTimeMillis() + 3000
        var got: List<Api.Item> = emptyList()
        while (System.currentTimeMillis() < until && got.isEmpty()) { Thread.sleep(50); got = kotlinx.coroutines.runBlocking { SearchKit.local(ctx, "robo") } }
        assertEquals(listOf("tt0001"), got.map { it.id }) // lo sin identificar («?…») no se guarda
    }
}
