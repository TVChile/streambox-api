package dev.tvchile.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// 27-12: si el proveedor corta la forma recordada de llegar a GnulaHD, se prueba con las otras y queda la que anduvo
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GnulaNetTest {
    private val antes = GnulaNet.opener
    private fun modo(m: String?) = GnulaNet::class.java.getDeclaredField("mode").apply { isAccessible = true }.set(GnulaNet, m)
    @After fun cerrar() { GnulaNet.opener = antes; modo(null) }

    private class Con(val m: String) : HttpURLConnection(URL("https://ww3.gnulahd.nu/")) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode(): Int = if (m == "map") 200 else throw IOException("ERR_ECH_FALLBACK_CERTIFICATE_INVALID")
    }

    @Test fun cambiaDeFormaSiLaRecordadaFalla() {
        val pedidas = ArrayList<String>()
        GnulaNet.opener = { _, m -> pedidas += m; Con(m) }
        modo("ech")
        assertEquals(200, GnulaNet.run("https://ww3.gnulahd.nu/x") { it.responseCode })
        assertEquals(listOf("ech", "map"), pedidas)
        pedidas.clear()
        assertEquals(200, GnulaNet.run("https://ww3.gnulahd.nu/y") { it.responseCode }) // ya va directo por la que anduvo
        assertEquals(listOf("map"), pedidas)
    }

    @Test fun siNingunaAndaElErrorEsElPrimero() {
        GnulaNet.opener = { _, m -> if (m == "map") null else Con(m) }
        modo("ech")
        val e = runCatching { GnulaNet.run("https://ww3.gnulahd.nu/x") { it.responseCode } }.exceptionOrNull()
        assertTrue(e?.message.orEmpty().contains("ECH"))
    }
}
