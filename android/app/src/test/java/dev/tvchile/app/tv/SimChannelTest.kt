package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Canal simulado 24/7 (29-11): con el reloj se sabe qué capítulo va y en qué segundo; la vuelta se repite; cualquier
// equipo calcula lo mismo
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SimChannelTest {
    private val json = """{"epoch":1000000,"items":[
        {"s":1,"e":1,"t":"Uno","dur":60000,"url":"https://x/1.m3u8"},
        {"s":1,"e":2,"t":"Dos","dur":30000,"play":"/v1/series/tt1/play/1/2"},
        {"s":1,"e":3,"t":"Tres","dur":90000,"url":"https://x/3.m3u8"}]}"""

    @Test fun capituloYSegundoSegunElReloj() {
        val s = assertNotNullAndGet(SimChannel.parse(json))
        assertEquals(180000L, s.total)
        assertEquals(0 to 0L, SimChannel.locate(s, 1000000))
        assertEquals(0 to 59999L, SimChannel.locate(s, 1000000 + 59999))
        assertEquals(1 to 0L, SimChannel.locate(s, 1000000 + 60000))
        assertEquals(2 to 5000L, SimChannel.locate(s, 1000000 + 95000))
        // da la vuelta y también funciona antes del comienzo
        assertEquals(0 to 10000L, SimChannel.locate(s, 1000000 + 180000 + 10000))
        assertEquals(2 to 80000L, SimChannel.locate(s, 1000000 - 10000))
    }

    @Test fun direcciones() {
        assert(SimChannel.isSim("sim:heidi")); assert(SimChannel.isSim("SIM:Heidi"))
        assert(!SimChannel.isSim("https://x/sim:heidi.m3u8"))
        assertEquals("heidi", SimChannel.nameOf("sim:Heidi"))
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }
}
