package dev.tvchile.app.tv

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

// 1.9.118: un 403 solo hace rendirse al instante a los canales de Mega (failFast). Los demás se reintentan como siempre
// (en la 1.9.112–117 varios canales mostraban «No se pudo reproducir» al instante por un 403 pasajero).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveErrorPolicyTest {
    private fun info(code: Int): LoadErrorHandlingPolicy.LoadErrorInfo {
        val spec = DataSpec(Uri.parse("http://ejemplo/canal.m3u8"))
        val e = HttpDataSource.InvalidResponseCodeException(code, "x", IOException(), emptyMap(), spec, ByteArray(0))
        return LoadErrorHandlingPolicy.LoadErrorInfo(LoadEventInfo(0, spec, 0), MediaLoadData(C.DATA_TYPE_MANIFEST), e, 1)
    }

    @Test fun canalNormalReintenta403() {
        assertNotEquals(C.TIME_UNSET, LiveErrorPolicy().getRetryDelayMsFor(info(403)))
    }

    @Test fun megaSeRindeAlInstante() {
        val p = LiveErrorPolicy().apply { failFast = true }
        assertEquals(C.TIME_UNSET, p.getRetryDelayMsFor(info(403)))
        assertNotEquals(C.TIME_UNSET, p.getRetryDelayMsFor(info(503))) // otros errores sí se reintentan
    }

    private fun info(code: Int, count: Int) = info(code).let {
        LoadErrorHandlingPolicy.LoadErrorInfo(it.loadEventInfo, it.mediaLoadData, it.exception, count)
    }

    // 1.9.181 + 11-12 (sin reconexiones de la pantalla): mientras el canal no se ha visto, una lista con 404 se reintenta
    // 2 veces con el mismo reproductor (antes ninguna y la pantalla reabría el canal entero) y a la 3.ª se rinde; un 503 se
    // reintenta como siempre. Ya visto, el reproductor insiste mucho más solo (PLAYING_RETRIES), sin rearmar nada
    @Test fun alArrancarNoInsisteConUnCanalMuerto() {
        val p = LiveErrorPolicy().apply { startup = true }
        assertEquals(1000L, p.getRetryDelayMsFor(info(404, 1)))
        assertEquals(1000L, p.getRetryDelayMsFor(info(404, 2)))
        assertEquals(C.TIME_UNSET, p.getRetryDelayMsFor(info(404, 3)))
        assertNotEquals(C.TIME_UNSET, p.getRetryDelayMsFor(info(503)))
        assertEquals(2, p.getMinimumLoadableRetryCount(C.DATA_TYPE_MANIFEST))
        org.junit.Assert.assertTrue(LiveErrorPolicy.definitive(IOException(java.net.UnknownHostException("x"))))
        p.startup = false
        assertNotEquals(C.TIME_UNSET, p.getRetryDelayMsFor(info(404)))
        assertEquals(LiveErrorPolicy.PLAYING_RETRIES, p.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
        assertEquals(LiveErrorPolicy.PLAYING_RETRIES, p.getMinimumLoadableRetryCount(C.DATA_TYPE_MANIFEST))
    }

    // 29-12 (TVN 66 s pegado pidiendo un trozo que el servidor ya había botado): ya visto el canal, un TROZO con 404 se
    // pide 10 veces y se deja; la lista y los demás errores, como siempre
    @Test fun trozoQueElServidorYaBotoNoSeInsisteParaSiempre() {
        val spec = DataSpec(Uri.parse("http://ejemplo/s7.ts"))
        val e = HttpDataSource.InvalidResponseCodeException(404, "x", IOException(), emptyMap(), spec, ByteArray(0))
        fun seg(n: Int) = LoadErrorHandlingPolicy.LoadErrorInfo(LoadEventInfo(0, spec, 0), MediaLoadData(C.DATA_TYPE_MEDIA), e, n)
        val p = LiveErrorPolicy()
        assertEquals(1000L, p.getRetryDelayMsFor(seg(1)))
        assertEquals(1000L, p.getRetryDelayMsFor(seg(10)))
        assertEquals(C.TIME_UNSET, p.getRetryDelayMsFor(seg(11)))
        assertNotEquals(C.TIME_UNSET, p.getRetryDelayMsFor(info(404, 11))) // la lista
        org.junit.Assert.assertTrue(LiveErrorPolicy.goneSegment(IOException(e)))
        org.junit.Assert.assertFalse(LiveErrorPolicy.goneSegment(info(404).exception))
        val b = LiveErrorPolicy.Budget(2, 60_000L)
        org.junit.Assert.assertTrue(b.take() && b.take())
        org.junit.Assert.assertFalse(b.take())
    }
}
