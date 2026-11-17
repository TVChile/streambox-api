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
}
