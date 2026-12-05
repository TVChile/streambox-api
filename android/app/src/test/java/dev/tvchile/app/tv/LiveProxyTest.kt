package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 05-12: proxies de respaldo para canales geo-bloqueados (DGO/dish). La URL se expande en una variante por proxy; un
// canal normal no cambia; una URL ya proxificada se le saca el proxy viejo y se le ponen los de la lista.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveProxyTest {
    private val dish = "https://dish.akamaized.net/Content/DASH/Live/channel(discovery_arg)/variant.mpd"

    @Test fun carga() {
        assertTrue(LiveProxy.load("""{"proxies":["https://p1.dev/","https://p2.dev/"],"hosts":["dish.akamaized.net"]}"""))
        assertEquals(listOf("https://p1.dev/", "https://p2.dev/"), LiveProxy.proxies)
        assertTrue(LiveProxy.hosts.contains("dish.akamaized.net"))
    }

    @Test fun jsonVacioNoRompe() {
        LiveProxy.load("""{"proxies":["https://p1.dev/"],"hosts":["dish.akamaized.net"]}""")
        val antes = LiveProxy.proxies
        assertFalse(LiveProxy.load("""{"proxies":[]}"""))   // sin proxies: no cambia
        assertFalse(LiveProxy.load(null))
        assertFalse(LiveProxy.load("basura"))
        assertEquals(antes, LiveProxy.proxies)
    }

    @Test fun expandeCanalGeoBloqueado() {
        LiveProxy.load("""{"proxies":["https://p1.dev/","https://p2.dev/"],"hosts":["dish.akamaized.net"]}""")
        val ex = LiveProxy.expand(dish)
        assertEquals(listOf("https://p1.dev/$dish", "https://p2.dev/$dish"), ex)
    }

    @Test fun canalNormalNoCambia() {
        LiveProxy.load("""{"proxies":["https://p1.dev/"],"hosts":["dish.akamaized.net"]}""")
        val u = "https://example.com/canal.m3u8"
        assertEquals(listOf(u), LiveProxy.expand(u))
    }

    @Test fun sacaElProxyViejoYPoneLosDeLaLista() {
        LiveProxy.load("""{"proxies":["https://nuevo.dev/"],"hosts":["dish.akamaized.net"]}""")
        val viejo = "https://broad-pond-27fe.kartinadaren.workers.dev/$dish"
        assertEquals(dish, LiveProxy.strip(viejo))
        assertEquals(listOf("https://nuevo.dev/$dish"), LiveProxy.expand(viejo))
    }

    @Test fun variantsExpandeConLosProxies() {
        LiveProxy.load("""{"proxies":["https://p1.dev/","https://p2.dev/"],"hosts":["dish.akamaized.net"]}""")
        val ch = Api.Channel(92, "Discovery", "Documentales", dish, null)
        val vs = ch.variants()
        assertEquals(2, vs.size)
        assertEquals("https://p1.dev/$dish", vs[0].url)
        assertEquals("https://p2.dev/$dish", vs[1].url)
    }

    @Test fun variantsCanalNormalIgualQueAntes() {
        LiveProxy.load("""{"proxies":["https://p1.dev/"],"hosts":["dish.akamaized.net"]}""")
        val ch = Api.Channel(7, "Siete", "Nacionales", "https://example.com/7.m3u8", null)
        val vs = ch.variants()
        assertEquals(1, vs.size)
        assertEquals("https://example.com/7.m3u8", vs[0].url)
    }
}
