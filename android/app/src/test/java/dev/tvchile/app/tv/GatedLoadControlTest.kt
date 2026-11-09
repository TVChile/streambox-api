package dev.tvchile.app.tv

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// El reproductor con el control de carga de la reserva prepara y reproduce sin cerrarse (la 1.9.114 se cerraba al
// abrir porque el control no reenviaba los métodos `default` de LoadControl). Con y sin el freno de la reserva.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GatedLoadControlTest {
    private fun run(limited: Boolean) {
        val gate = GatedLoadControl(50000, 50000, 1000, 2000).apply { this.limited = limited }
        val p = androidx.media3.test.utils.TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).setLoadControl(gate).build()
        p.setMediaSource(FakeMediaSource(FakeTimeline(), androidx.media3.test.utils.ExoPlayerTestRunner.VIDEO_FORMAT))
        p.prepare()
        TestPlayerRunHelper.run(p).untilState(Player.STATE_READY)
        gate.limited = false // pasa a principal
        p.play()
        TestPlayerRunHelper.run(p).untilState(Player.STATE_ENDED)
        assertEquals(Player.STATE_ENDED, p.playbackState)
        p.release()
    }

    // Reserva sin imagen ni sonido (1.9.117): prepara sin elegir pistas; al pasar a principal vuelven las dos y reproduce
    @Test fun reservaSinPistasRecuperaImagenYSonido() {
        val gate = GatedLoadControl(50000, 50000, 1000, 2000).apply { limited = true }
        val p = androidx.media3.test.utils.TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).setLoadControl(gate).build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build()
        p.setMediaSource(FakeMediaSource(FakeTimeline(), androidx.media3.test.utils.ExoPlayerTestRunner.VIDEO_FORMAT, androidx.media3.test.utils.ExoPlayerTestRunner.AUDIO_FORMAT))
        p.prepare()
        TestPlayerRunHelper.run(p).untilState(Player.STATE_READY)
        org.junit.Assert.assertFalse(p.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO))
        org.junit.Assert.assertFalse(p.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO))
        // pasa a principal
        gate.limited = false
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, false).setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, false).build()
        p.play()
        TestPlayerRunHelper.run(p).untilState(Player.STATE_ENDED)
        org.junit.Assert.assertTrue(p.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO))
        org.junit.Assert.assertTrue(p.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO))
        p.release()
    }

    @Test fun principal() = run(false)
    @Test fun reserva() = run(true)
}
