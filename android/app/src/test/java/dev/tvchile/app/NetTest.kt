package dev.tvchile.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 1.9.196: GnulaHD (bloqueado por el proveedor en la casa del usuario) va siempre por DNS cifrado; los demás sitios,
// por el DNS de siempre hasta que fallen como bloqueados.
class NetTest {
    @Test fun gnulaVaPorDnsCifrado() {
        assertTrue(Net.isBlocked("ww3.gnulahd.nu"))
        assertTrue(Net.isBlocked("GNULAHD.NU"))
        assertFalse(Net.isBlocked("streambox-api.multi-source-api.workers.dev"))
        assertFalse(Net.isBlocked("notgnulahd.nu"))
    }

    // 14-12: el proveedor bloquea con una dirección vacía («Failed to connect to s22.makhi23.top/[::]:443»)
    @Test fun direccionVaciaEsBloqueo() {
        val any6 = java.net.InetAddress.getByName("::"); val any4 = java.net.InetAddress.getByName("0.0.0.0")
        val loop = java.net.InetAddress.getByName("127.0.0.1"); val real = java.net.InetAddress.getByName("104.26.11.242")
        assertTrue(Net.sinkhole("s22.makhi23.top", any6))
        assertTrue(Net.sinkhole("s22.makhi23.top", any4))
        assertTrue(Net.sinkhole("s22.makhi23.top", loop))
        assertFalse(Net.sinkhole("s22.makhi23.top", real))
        assertFalse(Net.sinkhole("localhost", loop))
        assertFalse(Net.sinkhole("127.0.0.1", loop))
    }
}
