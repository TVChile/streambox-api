package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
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

    // 22-11 (el usuario: «la ficha tarda mucho en abrir»): si la ficha ya se está pidiendo (foco quieto, clic) y se pide
    // otra vez, se espera ESA respuesta: un solo pedido a la API
    @Test fun unSoloPedidoAunqueSePidaDosVeces() {
        val api = ApiDeMentira(true).also { it.start(); it.demoraMs = 600 }
        (Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
        java.io.File(ctx.filesDir, "fichas").deleteRecursively()
        val (a, b) = runBlocking {
            Api.ensureConfig(ctx)
            val x = async(kotlinx.coroutines.Dispatchers.IO) { Api.details("series", "pp0096697") }
            kotlinx.coroutines.delay(150)
            val y = async(kotlinx.coroutines.Dispatchers.IO) { Api.details("series", "pp0096697") }
            x.await() to y.await()
        }
        api.stop()
        assertEquals(a.title, b.title)
        val n = api.pedidos.filterKeys { it.contains("pp0096697") }.values.sumOf { it.get() }
        assertEquals("se pidió la misma ficha $n veces", 1, n)
    }

    // 22-11 (el usuario: «en fichas no visitadas sigue siendo lentito»): las fichas de una fila se piden juntas antes de
    // abrirlas; al abrir una, sale de lo guardado sin pedir nada
    @Test fun fichasPorAdelantado() {
        val api = ApiDeMentira(true).also { it.start() }
        (Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
        java.io.File(ctx.filesDir, "fichas").deleteRecursively()
        (Api::class.java.getDeclaredField("prefetched").apply { isAccessible = true }.get(Api) as MutableSet<*>).clear()
        runBlocking { Api.ensureConfig(ctx) }
        Api.prefetchDetails(listOf("series" to "pp0096697", "series" to "pp0096657"))
        val hasta = System.currentTimeMillis() + 5000
        while (Api.detailsCached("series", "pp0096697") == null && System.currentTimeMillis() < hasta) Thread.sleep(50)
        api.stop()
        assertEquals(1, api.pedidos["/v1/details"]?.get())
        val d = Api.detailsCached("series", "pp0096657")
        org.junit.Assert.assertNotNull("no quedó guardada", d)
        // Abrirla no pide nada a la API
        val again = runBlocking { Api.details("series", "pp0096697") }
        assertEquals(0, api.pedidos.filterKeys { it.contains("pp0096697") }.values.sumOf { it.get() })
        org.junit.Assert.assertTrue(again.title.isNotEmpty())
    }

    // 09-12: abrir una ficha justo después de pedirla por adelantado (resultados de búsqueda, sugerencias) espera ese
    // mismo pedido: no hace otro aparte
    @Test fun abrirMientrasVaElPedidoPorAdelantado() {
        val api = ApiDeMentira(true).also { it.start() }
        (Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
        java.io.File(ctx.filesDir, "fichas").deleteRecursively()
        (Api::class.java.getDeclaredField("prefetched").apply { isAccessible = true }.get(Api) as MutableSet<*>).clear()
        runBlocking { Api.ensureConfig(ctx) }
        Api.prefetchDetails(listOf("series" to "pp0096697", "series" to "pp0096657"))
        val d = runBlocking { Api.details("series", "pp0096657") } // sin esperar a que llegue el lote
        api.stop()
        org.junit.Assert.assertTrue(d.title.isNotEmpty())
        assertEquals(1, api.pedidos["/v1/details"]?.get())
        assertEquals(0, api.pedidos.filterKeys { it.contains("pp0096657") }.values.sumOf { it.get() })
    }
}
