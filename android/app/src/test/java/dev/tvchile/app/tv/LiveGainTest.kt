package dev.tvchile.app.tv

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Volumen por canal (09-11): baja, amplifica y, al pasarse del máximo, recorta suave (sin dar la vuelta)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveGainTest {
    private fun run(gain: Float, vararg s: Short): ShortArray {
        val g = LiveGain().apply { this.gain = gain }
        g.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        g.flush()
        val inp = ByteBuffer.allocateDirect(s.size * 2).order(ByteOrder.nativeOrder())
        s.forEach { inp.putShort(it) }; inp.flip()
        g.queueInput(inp)
        val out = g.getOutput().order(ByteOrder.nativeOrder())
        return ShortArray(out.remaining() / 2) { out.short }
    }

    @Test fun normalNoCambiaNada() { assertEquals(listOf<Short>(1000, -2000, 32767), run(1f, 1000, -2000, 32767).toList()) }
    @Test fun bajaALaMitad() { assertEquals(listOf<Short>(500, -1000), run(0.5f, 1000, -2000).toList()) }
    @Test fun amplifica() { assertEquals(listOf<Short>(3000, -6000), run(3f, 1000, -2000).toList()) }
    @Test fun recortaSuaveSinDarLaVuelta() {
        val o = run(3f, 20000, -20000)
        assertTrue(o[0] in 26215..32767); assertTrue(o[1] in -32767..-26215)
    }
    @Test fun rango() { assertEquals(0.25f, LiveGain.factor(5)); assertEquals(3f, LiveGain.factor(900)); assertEquals(1f, LiveGain.factor(100)) }
    @Test fun dolbyNoSeToca() {
        val g = LiveGain()
        g.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_AC3))
        assertTrue(!g.isActive)
    }
}
