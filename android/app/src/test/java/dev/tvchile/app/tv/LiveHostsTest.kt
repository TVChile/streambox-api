package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 1.9.401: servidores de una transmisión a la vez (GTD). Sin Android: solo la lista en memoria
class LiveHostsTest {
    @Test fun gtdDeFabrica() {
        assertTrue(LiveHosts.solo("https://tv-mgmt.gtd.cl/bpk-tv/GOURMET/default/index.m3u8"))
        assertFalse(LiveHosts.solo("https://cdn-live.mundogo.cl/nickhd/nickhd.mpd"))
        assertFalse(LiveHosts.solo(null))
    }

    @Test fun mismoServidor() {
        assertEquals("tv-mgmt.gtd.cl", LiveHosts.hostOf("https://user@TV-MGMT.gtd.cl:443/a?b"))
        assertTrue(LiveHosts.sameHost("https://tv-mgmt.gtd.cl/bpk-tv/NICK/default/index.m3u8", "https://tv-mgmt.gtd.cl/bpk-tv/AXN/default/index.m3u8"))
        assertFalse(LiveHosts.sameHost("https://tv-mgmt.gtd.cl/x", "https://otro.gtd.cl/x"))
        assertFalse(LiveHosts.sameHost(null, null))
    }

    @Test fun aprende() {
        val u = "https://solo-prueba.example/canal/index.m3u8"
        assertFalse(LiveHosts.solo(u))
        assertTrue(LiveHosts.learn(u))
        assertTrue(LiveHosts.solo("https://solo-prueba.example/otro.m3u8"))
        assertFalse(LiveHosts.learn(u)) // ya estaba
        assertFalse(LiveHosts.learn("https://tv-mgmt.gtd.cl/x")) // de fábrica
    }
}
