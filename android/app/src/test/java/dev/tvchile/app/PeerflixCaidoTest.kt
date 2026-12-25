package dev.tvchile.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket

// 25-12 (reportes: «Los padrinos mágicos» esperó 2 veces 15 s a peerflix.mov, que ya no contesta): se espera poco y,
// si no contestó, no se le vuelve a preguntar por un rato
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PeerflixCaidoTest {
    @Test fun noHaceEsperarDosVeces() {
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")) // acepta la conexión y nunca responde
        try {
            Torrent.peerflixDownUntil = 0L
            val info = JSONObject().put("base", "http://127.0.0.1:${srv.localPort}").put("type", "movie").put("id", "tt1")
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            fun ask(): Long {
                val t = System.nanoTime()
                try { Torrent.candidates(ctx, info, Torrent.Device(1080, false, false)); fail("debía fallar") } catch (_: java.io.IOException) {}
                return (System.nanoTime() - t) / 1_000_000
            }
            val first = ask(); val second = ask()
            assertTrue("1.ª: $first ms", first < 8_000)
            assertTrue("2.ª: $second ms", second < 500)
        } finally { Torrent.peerflixDownUntil = 0L; srv.close() }
    }
}
