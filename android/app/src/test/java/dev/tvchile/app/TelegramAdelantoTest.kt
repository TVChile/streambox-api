package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TelegramAdelantoTest {
    private val mb = 1024L * 1024
    @Test fun conWifiYEspacioLaPeliculaEntera() {
        assertEquals(2500 * mb to 500 * mb, Telegram.windowFor(5000 * mb, 2500 * mb, true))
        assertEquals(512 * mb, Telegram.windowFor(5000 * mb, 2500 * mb, false).first) // datos móviles: como antes
        assertEquals((3000 * mb - 150 * mb) / 4, Telegram.windowFor(3000 * mb, 2500 * mb, true).first) // no cabe holgada
        assertEquals(16 * mb, Telegram.windowFor(100 * mb, 2500 * mb, true).first)
    }
    @Test fun loBajadoDeCorrido() {
        val s = listOf(100L, 50L)
        fun r(pos: Long, vararg g: Pair<Long, Long>?) = Telegram.readyTo(s, pos) { g[it] }
        assertEquals(60L, r(10, 0L to 60L, null))
        assertEquals(0L, r(70, 0L to 60L, null)) // lo que se ve no está
        assertEquals(0L, r(10, 40L to 60L, 0L to 50L)) // hay un hueco adelante
        assertEquals(120L, r(10, 0L to 100L, 0L to 20L)) // sigue en la 2.ª parte
        assertEquals(100L, r(10, 5L to 95L, 30L to 20L)) // de la 2.ª solo el final (el índice)
        assertEquals(130L, r(110, null, 0L to 30L))
    }
}
