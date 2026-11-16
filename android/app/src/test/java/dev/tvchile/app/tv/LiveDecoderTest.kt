package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Decodificador por software de paso (1.9.173): se reconoce por el nombre y se reintenta el de hardware hasta 3 veces
@RunWith(RobolectricTestRunner::class)
class LiveDecoderTest {
    @Test fun reconoceLosDeSoftware() {
        assertTrue(LiveDecoder.isSoftware("c2.android.avc.decoder", "video/avc"))
        assertTrue(LiveDecoder.isSoftware("OMX.google.h264.decoder", "video/avc"))
        assertTrue(LiveDecoder.isSoftware("ffmpegLib-6.0", "video/avc"))
        assertTrue(LiveDecoder.isSoftware("libvpx", "video/x-vnd.on2.vp9"))
    }

    @Test fun losDeHardwareNoSonSoftware() {
        assertFalse(LiveDecoder.isSoftware("OMX.MTK.VIDEO.DECODER.AVC", "video/avc"))
        assertFalse(LiveDecoder.isSoftware("c2.amlogic.avc.decoder", "video/avc"))
        assertFalse(LiveDecoder.isSoftware("OMX.amlogic.avc.decoder.awesome.secure", null))
    }

    @Test fun esperasCrecientes() {
        assertEquals(700L, LiveDecoder.delayFor(1))
        assertEquals(1500L, LiveDecoder.delayFor(2))
        assertEquals(3000L, LiveDecoder.delayFor(3))
        assertEquals(3, LiveDecoder.MAX_TRIES)
    }
}
