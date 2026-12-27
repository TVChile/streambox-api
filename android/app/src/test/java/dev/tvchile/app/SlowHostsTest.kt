package dev.tvchile.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 27-12: una película de NetMirror a gotas no deja NetMirror para el final en todos los títulos
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SlowHostsTest {
    @Test fun elServidorDeListasDeNetMirrorNuncaSeAnota() {
        try {
            SlowHosts.mark("tv.imgcdn.kim"); SlowHosts.mark("s14.ejemplo.com")
            assertFalse(SlowHosts.isSlowUrl("https://tv.imgcdn.kim/newtv/hls/nf/1.m3u8"))
            assertTrue(SlowHosts.isSlowUrl("https://s14.ejemplo.com/a.m3u8"))
        } finally { SlowHosts.reset() }
    }
}
