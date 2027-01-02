package dev.tvchile.app.tv

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 22-11 (canales lentos): la lista principal de Mega (mdstrm.com) se recuerda 20 min; las demás direcciones, no
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveMasterTest {
    private val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nmid.m3u8\n"
    private var calls = 0
    private val up = DataSource.Factory { object : DataSource {
        private var b = ByteArray(0); private var p = 0
        override fun open(dataSpec: DataSpec): Long { calls++; b = master.toByteArray(); p = 0; return b.size.toLong() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int { if (p >= b.size) return -1; val n = minOf(length, b.size - p); System.arraycopy(b, p, buffer, offset, n); p += n; return n }
        override fun getUri(): Uri? = null
        override fun close() {}
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
    } }
    private fun read(f: DataSource.Factory, url: String) = DataSourceInputStream(f.createDataSource(), DataSpec(Uri.parse(url))).use { String(it.readBytes()) }

    @Test fun recuerdaLaPrincipalDeMega() {
        LiveMaster.init(ApplicationProvider.getApplicationContext<Context>())
        val f = LiveMaster.wrap(up)
        val url = "https://mdstrm.com/live-stream-playlist/abc.m3u8?access_token=x"
        LiveMaster.forget(url)
        assertEquals(master, read(f, url)); assertEquals(1, calls)
        assertEquals(master.replace("mid.", "https://mdstrm.com/live-stream-playlist/mid."), read(f, url)); assertEquals("la 2.ª vez no debía pedirla", 1, calls)
        assertTrue(LiveMaster.has(url))
        LiveMaster.forget(url)
        read(f, url); assertEquals(2, calls)
        // 02-01-2027: bajada aparte y con redirección (Meganoticias): las direcciones quedan completas y las calidades enteras
        LiveMaster.store(url, master, "https://otro.mdstrm.com/sesion/master.m3u8")
        assertTrue(read(f, url).contains("https://otro.mdstrm.com/sesion/mid.m3u8")); assertEquals(2, calls)
        // Otro servidor: nunca se recuerda
        val other = "https://otro.cl/live/master.m3u8"
        read(f, other); read(f, other); assertEquals(4, calls)
        assertFalse(LiveMaster.has(other))
    }

    // El permiso de Mega vence a los 8–17 min, pero la sesión de su lista principal sigue: el enlace vale si es recién
    // sacado o si esa lista está guardada; uno que falló no se vuelve a usar
    @Test fun enlaceDeMegaListoSoloSiSirve() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val p = ctx.getSharedPreferences("mega", Context.MODE_PRIVATE)
        fun saved(id: String, min: Int): String {
            val u = "https://mdstrm.com/live-stream-playlist/$id.m3u8?access_token=$id$min"
            p.edit().putString("u_$id", u).putLong("t_$id", System.currentTimeMillis() - min * 60_000L).commit()
            return u
        }
        val recien = saved("a", 2); assertEquals(recien, dev.tvchile.app.Mega.instant(ctx, "a"))
        saved("b", 20); assertEquals(null, dev.tvchile.app.Mega.instant(ctx, "b"))
        val conLista = saved("c", 20); LiveMaster.store(conLista, master, conLista)
        assertEquals(conLista, dev.tvchile.app.Mega.instant(ctx, "c"))
        val viejo = saved("d", 90); LiveMaster.store(viejo, master, viejo)
        assertEquals("pasada 1 h se prueba antes", null, dev.tvchile.app.Mega.instant(ctx, "d"))
        // Otro enlace del mismo canal: la lista del anterior no queda en el equipo
        val otro = "https://mdstrm.com/live-stream-playlist/c.m3u8?access_token=otro"; LiveMaster.store(otro, master, otro)
        val keys = ctx.getSharedPreferences("livemaster", Context.MODE_PRIVATE).all.keys
        assertTrue(otro in keys && conLista !in keys)
    }
}
