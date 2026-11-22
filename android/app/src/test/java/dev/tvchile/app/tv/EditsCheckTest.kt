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
}
