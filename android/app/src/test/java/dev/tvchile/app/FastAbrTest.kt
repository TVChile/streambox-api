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

// 16-12 (como YouTube): un trozo de calidad alta que no llega a tiempo se deja y se sigue con una calidad que alcanza
// (FastAbr); y la velocidad de cada servidor queda recordada para partir con la calidad que alcanza (HostSpeed)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FastAbrTest {

    private fun fmt(id: String, bps: Int, h: Int) = Format.Builder().setId(id).setSampleMimeType(MimeTypes.VIDEO_H264)
        .setPeakBitrate(bps).setWidth(h * 16 / 9).setHeight(h).build()

    private val f1080 = fmt("1080", 2_400_000, 1080)
    private val f720 = fmt("720", 1_200_000, 720)
    private val f480 = fmt("480", 600_000, 480)
    private val group = TrackGroup(f1080, f720, f480)

    // Un trozo de 10 s que «baja» lo que se le da con feed()
    private class Trozo(fmt: Format, start: Long, end: Long) : MediaChunk(ByteArrayDataSource(ByteArray(8 * 1024 * 1024)),
        DataSpec(Uri.parse("http://cdn.ejemplo/s.ts")), fmt, C.SELECTION_REASON_UNKNOWN, null, start, end, 0) {
        private var open = false
        private val buf = ByteArray(64 * 1024)
        fun feed(n: Int) {
            if (!open) { dataSource.open(dataSpec); open = true }
            var left = n
            while (left > 0) { val r = dataSource.read(buf, 0, minOf(left, buf.size)); if (r <= 0) break; left -= r }
        }
        override fun isLoadCompleted() = false
        override fun cancelLoad() {}
        override fun load() {}
    }

    private fun selection(state: FastAbr.State): ExoTrackSelection {
        val meter = DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext()).setInitialBitrateEstimate(4_000_000).build()
        return FastAbr.Factory(state).createTrackSelections(arrayOf(ExoTrackSelection.Definition(group, 0, 1, 2)),
            meter, MediaPeriodId(Any()), Timeline.EMPTY)[0]!!
    }

    private fun pasa(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))

    @Before fun limpio() { HostSpeed.init(ApplicationProvider.getApplicationContext()); HostSpeed.clear() }

    @Test fun trozoLentoAlPartirSeDejaYBajaLaCalidad() {
        val state = FastAbr.State()
        val sel = selection(state)
        sel.updateSelectedTrack(0, 0, C.TIME_UNSET, emptyList(), Array(3) { MediaChunkIterator.EMPTY })
        assertEquals("parte en 1080p (supone 4 Mb/s)", 2_400_000, sel.selectedFormat.bitrate)
        val t = Trozo(f1080, 0, 10_000_000)
        assertFalse(sel.shouldCancelChunkLoad(0, t, listOf(t))) // primera vez: empieza a medir
        // 1,7 Mb/s durante 2 s (≈ 425 KB): de los ~2,4 MB del trozo falta mucho y por delante hay < 1 s
        pasa(2_000); t.feed(425_000)
        assertTrue("debe dejar el trozo", sel.shouldCancelChunkLoad(500_000, t, listOf(t)))
        assertEquals(1, state.abandoned)
        // El trozo siguiente ya no puede ser 1080p (por 45 s), aunque el medidor siga creyendo 4 Mb/s
        sel.updateSelectedTrack(500_000, 0, C.TIME_UNSET, listOf(t), Array(3) { MediaChunkIterator.EMPTY })
        assertTrue("calidad menor", sel.selectedFormat.bitrate <= 1_200_000)
    }

    @Test fun trozoQueLlegaATiempoNoSeToca() {
        val state = FastAbr.State()
        val sel = selection(state)
        val t = Trozo(f1080, 0, 10_000_000)
        sel.shouldCancelChunkLoad(0, t, listOf(t))
        pasa(2_000); t.feed(2_000_000) // 8 Mb/s
        assertFalse(sel.shouldCancelChunkLoad(500_000, t, listOf(t)))
        assertEquals(0, state.abandoned)
    }

    @Test fun conColchonNoSeDeja() {
        val state = FastAbr.State()
        val sel = selection(state)
        // El trozo de los segundos 10–20 con el video en el 2: hay 8 s por delante
        val t = Trozo(f1080, 10_000_000, 20_000_000)
        sel.shouldCancelChunkLoad(2_000_000, t, listOf(t))
        pasa(2_000); t.feed(425_000)
        assertFalse(sel.shouldCancelChunkLoad(2_000_000, t, listOf(t)))
    }

    @Test fun laMenorCalidadNuncaSeDejaYNoQuedaSaltando() {
        val state = FastAbr.State()
        val sel = selection(state)
        val low = Trozo(f480, 0, 10_000_000)
        sel.shouldCancelChunkLoad(0, low, listOf(low))
        pasa(2_000); low.feed(10_000)
        assertFalse(sel.shouldCancelChunkLoad(0, low, listOf(low)))
        // Dos abandonos seguidos: el 2.º tiene que esperar 6 s
        val a = Trozo(f1080, 0, 10_000_000)
        sel.shouldCancelChunkLoad(0, a, listOf(a)); pasa(2_000); a.feed(100_000)
        assertTrue(sel.shouldCancelChunkLoad(0, a, listOf(a)))
        val b = Trozo(f720, 0, 10_000_000)
        sel.shouldCancelChunkLoad(0, b, listOf(b)); pasa(2_000); b.feed(50_000)
        assertFalse("muy seguido", sel.shouldCancelChunkLoad(0, b, listOf(b)))
        pasa(5_000)
        assertTrue(sel.shouldCancelChunkLoad(0, b, listOf(b)))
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
