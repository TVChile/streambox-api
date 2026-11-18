package dev.tvchile.app

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

// 1.9.206: la lista que ya bajó la carrera se le entrega al reproductor sin volver a pedirla (una sola vez)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MasterMemoTest {
    private var opened = 0
    private val server = DataSource.Factory { object : DataSource {
        private val body = "#EXTM3U\n#DEL-SERVIDOR\n".toByteArray()
        private var pos = 0
        override fun open(dataSpec: DataSpec): Long { opened++; pos = 0; return body.size.toLong() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= body.size) return androidx.media3.common.C.RESULT_END_OF_INPUT
            val n = minOf(length, body.size - pos); System.arraycopy(body, pos, buffer, offset, n); pos += n; return n
        }
        override fun getUri(): Uri? = null
        override fun close() {}
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
    } }

    private fun read(url: String) = DataSourceInputStream(MasterMemo.wrap(server).createDataSource(), DataSpec(Uri.parse(url)))
        .use { it.readBytes() }.toString(Charsets.UTF_8)

    @Test fun laPrimeraVezSaleDeMemoria() {
        val u = "https://cdn.ejemplo/a/master.m3u8"
        MasterMemo.put(u, "#EXTM3U\n#DE-LA-CARRERA\n")
        assertEquals("#EXTM3U\n#DE-LA-CARRERA\n", read(u))
        assertEquals(0, opened)
        // La segunda vez (recargar la lista) va al servidor como siempre
        assertEquals("#EXTM3U\n#DEL-SERVIDOR\n", read(u))
        assertEquals(1, opened)
    }

    @Test fun loQueNoEsListaNoSeGuarda() {
        val u = "https://cdn.ejemplo/b/master.m3u8"
        MasterMemo.put(u, "<html>error</html>")
        assertEquals("#EXTM3U\n#DEL-SERVIDOR\n", read(u))
        assertEquals(1, opened)
    }
}
