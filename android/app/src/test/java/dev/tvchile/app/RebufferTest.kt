package dev.tvchile.app

import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.249: tras trabarse seguido, se junta más video antes de seguir (en vez de trabarse cada 4–5 s)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RebufferTest {
    private fun params(bufferedMs: Long, rebuffering: Boolean) = LoadControl.Parameters(PlayerId.UNSET, Timeline.EMPTY,
        MediaSource.MediaPeriodId(Any()), 0, bufferedMs * 1000, 1f, true, rebuffering, androidx.media3.common.C.TIME_UNSET, 0)

    @Test fun juntaMasSiSeTrabaSeguido() {
        val lc = RebufferLoadControl(50_000, 120_000, 1_500, 6_000, 48 * 1024 * 1024, 20_000)
        assertTrue(lc.shouldStartPlayback(params(7_000, true))) // normal: con 6 s sigue
        lc.rebufferGoalUs = 30_000_000
        assertFalse(lc.shouldStartPlayback(params(7_000, true))) // se trabó seguido: espera más
        assertTrue(lc.shouldStartPlayback(params(31_000, true)))
        assertTrue(lc.shouldStartPlayback(params(2_000, false))) // al abrir o tras un salto, como siempre
    }

    // 12-12 (el usuario: «Nuve+ se pega mucho»): al partir con Nuve+ llegando lento, se junta 8 s antes de empezar
    @Test fun nuveLentoParteConColchon() {
        val lc = RebufferLoadControl(50_000, 120_000, 1_500, 6_000, 48 * 1024 * 1024, 20_000)
        assertTrue(lc.shouldStartPlayback(params(2_000, false))) // lo normal: parte con 1,5 s
        lc.startGoalUs = 8_000_000
        assertFalse(lc.shouldStartPlayback(params(2_000, false))) // llega lento: espera más
        assertTrue(lc.shouldStartPlayback(params(8_500, false)))
        assertTrue(lc.shouldStartPlayback(params(7_000, true))) // tras una trabada, la regla de siempre
    }

    // 26-12 (reporte de «Cars»: 120 trabadas de 15 ms seguidas): con la memoria llena de una sola pista y la otra casi vacía
    // no se parte para volver a parar en el acto, salvo que ya no se pueda seguir bajando
    @Test fun topeLlenoConUnaPistaVaciaNoParte() {
        val mb = 1024 * 1024
        val lc = RebufferLoadControl(50_000, 120_000, 1_500, 6_000, 4 * mb, 20_000, 8 * mb)
        lc.onPrepared(PlayerId.UNSET)
        lc.rebufferGoalUs = 30_000_000
        val used = ArrayList<androidx.media3.exoplayer.upstream.Allocation>()
        while (lc.allocator.totalBytesAllocated < 5 * mb) used.add(lc.allocator.allocate())
        assertFalse(lc.shouldStartPlayback(params(22, true)))
        assertTrue(lc.shouldStartPlayback(params(3_000, true))) // las dos pistas con algo: sigue aunque no llegue a 30 s
        while (lc.allocator.totalBytesAllocated < 8 * mb) used.add(lc.allocator.allocate())
        assertTrue("sin más espacio hay que seguir igual", lc.shouldStartPlayback(params(22, true)))
    }
}
