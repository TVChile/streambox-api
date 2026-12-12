package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

// 21-11 (pedido del usuario: «he cambiado los metadatos y no se ve reflejado en la app; que se vea de inmediato, incluso
// sin cerrar la app»): la app pregunta qué títulos cambiaron en /mifuente y borra lo que tenga guardado de esos
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditsCheckTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    @Volatile private var edits = """{"v":"1","items":{}}"""
    @Volatile private var title = "Original"
    private lateinit var srv: ServerSocket

    private fun server() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val path = (rd.readLine() ?: return@use).split(" ")[1]
                        while ((rd.readLine() ?: "").isNotEmpty()) { }
                        val body = if (path.startsWith("/v1/edits")) edits
                            else """{"id":"tt1","type":"movie","title":"$title","year":2020,"related":[]}"""
                        val b = body.toByteArray()
                        so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        for ((name, v) in listOf("base" to "http://127.0.0.1:${srv.localPort}", "key" to "prueba")) {
            Api::class.java.getDeclaredField(name).apply { isAccessible = true }.set(Api, v)
        }
        Api.useDir(ctx)
        ctx.getSharedPreferences("edits", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun fin() { runCatching { srv.close() } }

    @Test fun unCambioBorraLaFichaGuardada() = runBlocking {
        server()
        assertTrue(Api.editsCheck(ctx, force = true).isEmpty())
        assertEquals("Original", Api.details("movie", "tt1").title)
        assertNotNull(Api.detailsCached("movie", "tt1"))
        // Se cambia el nombre en /mifuente
        title = "Cambiado"
        edits = """{"v":"2","items":{"tt1":1700000000000}}"""
        assertEquals(setOf("tt1"), Api.editsCheck(ctx, force = true))
        assertNull(Api.detailsCached("movie", "tt1"))
        assertEquals("Cambiado", Api.details("movie", "tt1").title)
        // Sin cambios nuevos: nada que borrar
        assertTrue(Api.editsCheck(ctx, force = true).isEmpty())
        assertNotNull(Api.detailsCached("movie", "tt1"))
        // «Volver a lo original» también cuenta
        title = "Original"
        edits = """{"v":"3","items":{}}"""
        assertEquals(setOf("tt1"), Api.editsCheck(ctx, force = true))
        assertEquals("Original", Api.details("movie", "tt1").title)
    }

    // 12-12 (Futurama: «Robots y abejas» mostraba la película de Bender): una serie a la que la API le corrigió la
    // numeración llega en /v1/edits y se olvida lo guardado para reproducirla (podía ser de otro capítulo); lo de otros
    // títulos queda. La 1.ª vez con esta versión, de todos los de la lista aunque ya se hubieran visto
    @Test fun serieRenumeradaOlvidaLoGuardadoParaReproducir() = runBlocking {
        server()
        val good = ctx.getSharedPreferences("lastgood", Context.MODE_PRIVATE)
        val plan = ctx.getSharedPreferences("plan", Context.MODE_PRIVATE)
        val mem = ctx.getSharedPreferences("srcmem", Context.MODE_PRIVATE)
        fun guardar() {
            good.edit().putString("/series/tt0149460:9:1", "{}").putString("/series/tt7:1:1", "{}").commit()
            plan.edit().putString("/series/tt0149460:7:1", "{}").putString("/series/tt7:1:1", "{}").commit()
            mem.edit().putString("ok:/series/tt0149460", "allcalidad|1").putString("pin:/series/tt0149460", "allcalidad|1")
                .putString("no:/series/tt0149460:9:1|gnula", "1|1").putString("ok:/series/tt7", "gnula|1").commit()
        }
        // Una versión anterior ya había anotado Futurama (sin borrar esto): la 1.ª vez con esta versión se borra igual
        ctx.getSharedPreferences("edits", Context.MODE_PRIVATE).edit().putString("items", """{"tt0149460":5}""").commit()
        edits = """{"v":"5","items":{"tt0149460":5}}"""
        guardar()
        Api.editsCheck(ctx, force = true)
        assertNull(good.getString("/series/tt0149460:9:1", null))
        assertNull(plan.getString("/series/tt0149460:7:1", null))
        assertNull(mem.getString("ok:/series/tt0149460", null))
        assertNull(mem.getString("pin:/series/tt0149460", null))
        assertNull(mem.getString("no:/series/tt0149460:9:1|gnula", null))
        assertNotNull(good.getString("/series/tt7:1:1", null))
        assertNotNull(plan.getString("/series/tt7:1:1", null))
        assertNotNull(mem.getString("ok:/series/tt7", null))
        // Sin cambios: lo nuevo que se guarde queda
        guardar()
        Api.editsCheck(ctx, force = true)
        assertNotNull(good.getString("/series/tt0149460:9:1", null))
        // Vuelve a cambiar (otro mapa): se borra de nuevo
        edits = """{"v":"6","items":{"tt0149460":6}}"""
        Api.editsCheck(ctx, force = true)
        assertNull(good.getString("/series/tt0149460:9:1", null))
        assertNotNull(good.getString("/series/tt7:1:1", null))
    }
}
