package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 07-12: el audio de los .ts de NetMirror se saca tal cual (AAC con cabeceras ADTS) para mandarlo a escuchar
class SpaPickTest {
    @Test fun sacaElAudioDelTs() {
        val ts = javaClass.classLoader!!.getResourceAsStream("trim/a0.ts")!!.readBytes()
        val aac = SpaPick.tsToAdts(ts)
        assertTrue("muy poco: ${aac.size} de ${ts.size}", aac.size > ts.size / 3)
        // Cada cuadro ADTS empieza con 0xFFF
        assertEquals(0xFF, aac[0].toInt() and 0xFF)
        assertEquals(0xF0, aac[1].toInt() and 0xF0)
    }

    @Test fun numeroDeLaPistaYDelTitulo() {
        assertEquals("23", SpaPick.Cand("24. Spanish", "https://s20.freecdn1.top/files/70047102/a/23/23.m3u8").num)
        assertEquals("70047102", SpaPick.idOf("https://s20.freecdn1.top/files/70047102/a/23/23.m3u8"))
    }
}
