package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

// 26-12: la calidad sube y nunca baja (FastAbr); y la velocidad de cada servidor queda recordada para partir con la calidad que alcanza (HostSpeed)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FastAbrTest {

    private fun fmt(id: String, bps: Int, h: Int) = Format.Builder().setId(id).setSampleMimeType(MimeTypes.VIDEO_H264)
        .setPeakBitrate(bps).setWidth(h * 16 / 9).setHeight(h).build()

    private val f1080 = fmt("1080", 2_400_000, 1080)
    private val f720 = fmt("720", 1_200_000, 720)
    private val f480 = fmt("480", 600_000, 480)
    private val group = TrackGroup(f1080, f720, f480)

    private fun selection(state: FastAbr.State, meter: androidx.media3.exoplayer.upstream.BandwidthMeter): ExoTrackSelection {
        return FastAbr.Factory(state).createTrackSelections(arrayOf(ExoTrackSelection.Definition(group, 0, 1, 2)),
            meter, MediaPeriodId(Any()), Timeline.EMPTY)[0]!!
    }

    @Before fun limpio() { HostSpeed.init(ApplicationProvider.getApplicationContext()); HostSpeed.clear() }

    // 26-12 (el usuario: «que no cambie de fuente ni de calidad»): sube cuando alcanza y nunca baja, aunque llegue lento
    @Test fun subePeroNuncaBaja() {
        val state = FastAbr.State()
        val meter = Medidor(1_800_000) // × 0,7 = 1,26 Mb/s: alcanza para 720p
        val sel = selection(state, meter)
        fun elige(bufMs: Long) = sel.updateSelectedTrack(0, bufMs * 1000, C.TIME_UNSET, emptyList(), Array(3) { MediaChunkIterator.EMPTY })
        elige(0); assertEquals("parte con lo que alcanza", 1_200_000, sel.selectedFormat.bitrate)
        meter.bps = 9_000_000
        elige(20_000); assertEquals("sube a la mejor", 2_400_000, sel.selectedFormat.bitrate)
        meter.bps = 700_000
        elige(0); assertEquals("lento y sin colchón: no baja", 2_400_000, sel.selectedFormat.bitrate)
        // Media3 rehace la selección (cambio de audio, salto): sigue en la misma calidad
        val otra = selection(state, meter)
        otra.updateSelectedTrack(0, 0, C.TIME_UNSET, emptyList(), Array(3) { MediaChunkIterator.EMPTY })
        assertEquals(2_400_000, otra.selectedFormat.bitrate)
    }

    private class Medidor(var bps: Long) : androidx.media3.exoplayer.upstream.BandwidthMeter {
        override fun getBitrateEstimate() = bps
        override fun getTransferListener(): androidx.media3.datasource.TransferListener? = null
        override fun addEventListener(h: android.os.Handler, l: androidx.media3.exoplayer.upstream.BandwidthMeter.EventListener) {}
        override fun removeEventListener(l: androidx.media3.exoplayer.upstream.BandwidthMeter.EventListener) {}
    }

    // 26-12: Vidara siempre por conexiones separadas; los demás, solo si en esta casa vienen lentos
    @Test fun conexionesSeparadasParaServidoresLentos() {
        assertTrue(Net.splits("m1-s251300.s1q2105.com", mapOf("Referer" to "https://vidara.to/e/x")))
        assertFalse("uno que no se conoce", Net.splits("cdn.nuevo.ejemplo", emptyMap()))
        HostSpeed.record("https://cdn.rapido.ejemplo/a", 20_000_000); assertFalse(Net.splits("cdn.rapido.ejemplo", emptyMap()))
        HostSpeed.record("https://cdn.lento.ejemplo/a", 2_000_000); assertTrue(Net.splits("cdn.lento.ejemplo", emptyMap()))
        Net.split("cdn.trabado.ejemplo"); assertTrue("se acaba de trabar", Net.splits("cdn.trabado.ejemplo", emptyMap()))
    }

    @Test fun velocidadRecordadaPorServidor() {
        val u = "https://edge1-sk-sprintcdn.ejemplo/hls/master.m3u8"
        assertEquals(4_000_000L, HostSpeed.startBps(u, 4_000_000L)) // sin medir: lo de siempre
        HostSpeed.record(u, 1_700_000)
        assertEquals(1_700_000L, HostSpeed.startBps("https://edge1-sk-sprintcdn.ejemplo/otra/lista.m3u8", 4_000_000L))
        HostSpeed.record(u, 2_300_000) // mitad y mitad
        assertEquals(2_000_000L, HostSpeed.known(u))
        HostSpeed.record("https://rapido.ejemplo/v.m3u8", 40_000_000)
        assertEquals("nunca más de lo de siempre", 4_000_000L, HostSpeed.startBps("https://rapido.ejemplo/x", 4_000_000L))
        HostSpeed.record("https://lento.ejemplo/v.m3u8", 100_000)
        assertEquals("ni menos de 0,5 Mb/s", HostSpeed.MIN_BPS, HostSpeed.startBps("https://lento.ejemplo/x", 4_000_000L))
        // La lista arreglada parte con la misma calidad que el reproductor (la más alta ≤ lo recordado × 0,7)
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080\nhd.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720\nsd.m3u8\n"
        assertTrue(MasterTrim.plan(master, u, null, 1080).variant!!.endsWith("sd.m3u8"))
        assertTrue(MasterTrim.plan(master, "https://otro.ejemplo/m.m3u8", null, 1080).variant!!.endsWith("hd.m3u8"))
    }
}
