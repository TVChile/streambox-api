package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Retroceder lo ya visto en cualquier canal (1.9.305): a la lista del servidor se le agregan delante los trozos que ya
// salieron de ella, mientras estén en el disco y hasta 1,5 min (+ el margen del vivo)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveRewindTest {
    private val base = "https://cdn.x/live/chunks.m3u8"

    private fun list(from: Long, n: Int, dseq: Long = 0, discAt: Long = -1, key: String? = null): String {
        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:$from\n#EXT-X-DISCONTINUITY-SEQUENCE:$dseq\n")
        if (key != null) sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"$key\"\n")
        for (i in 0 until n) {
            val s = from + i
            if (s == discAt) sb.append("#EXT-X-DISCONTINUITY\n")
            sb.append("#EXTINF:6.000,\nseg$s.ts\n")
        }
        return sb.toString()
    }

    @Before fun limpiar() = LiveRewind.clearForTests()

    @Test fun juntaLoYaVisto() {
        assertNull(LiveRewind.rewrite(list(10, 5), base, base) { true }) // la primera vez no hay nada guardado
        val out = LiveRewind.rewrite(list(15, 5), base, base) { true }!!
        assertTrue(out, out.contains("#EXT-X-MEDIA-SEQUENCE:10\n"))
        assertTrue(out.contains("https://cdn.x/live/seg10.ts") && out.contains("https://cdn.x/live/seg19.ts"))
        assertEquals(10, Regex("#EXTINF").findAll(out).count())
    }

    @Test fun hastaUnMinutoYMedio() {
        // 6 s por trozo: se avanza de a 5 trozos muchas veces; nunca más de 90 s + 10 s + 5 × 6 s = 130 s
        var out: String? = null
        for (k in 0 until 20) out = LiveRewind.rewrite(list(100L + k * 5, 5), base, base) { true } ?: out
        val n = Regex("#EXTINF").findAll(out!!).count()
        assertEquals(21, n) // 21 × 6 s = 126 s ≤ 130 s (con 22 serían 132)
    }

    @Test fun sinHuecosNiTrozosQueNoEstanEnElDisco() {
        LiveRewind.rewrite(list(10, 5), base, base) { true }
        // Hueco (se volvió al canal después de un rato): no se junta
        assertNull(LiveRewind.rewrite(list(40, 5), base, base) { true })
        LiveRewind.rewrite(list(45, 5), base, base) { true }
        // El trozo 44 no está en el disco: se corta ahí (no se pone nada más viejo)
        val out = LiveRewind.rewrite(list(50, 5), base, base) { !it.endsWith("seg44.ts") }!!
        assertTrue(out, out.contains("#EXT-X-MEDIA-SEQUENCE:45\n"))
    }

    // 1.9.336 (TVN por Claro se reabría cada ~1,5 min): la hora del 1.er trozo (#EXT-X-PROGRAM-DATE-TIME antes del
    // 1.er #EXTINF, como la manda Claro) tiene que seguir en SU trozo al juntar, no pasar al trozo guardado más viejo
    @Test fun laHoraSigueEnSuTrozo() {
        fun pdtList(from: Long): String {
            val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:$from\n")
            val secs = 1_000_000L + from * 4 // trozo n = segundo 1.000.000 + 4n
            sb.append("#EXT-X-PROGRAM-DATE-TIME:").append(java.time.Instant.ofEpochSecond(secs)).append('\n')
            for (i in 0 until 5) sb.append("#EXTINF:4.000,\nseg${from + i}.ts\n")
            return sb.toString()
        }
        LiveRewind.rewrite(pdtList(10), base, base) { true }
        val out = LiveRewind.rewrite(pdtList(15), base, base) { true }!!
        val pl = androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser()
            .parse(android.net.Uri.parse(base), out.byteInputStream()) as androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
        assertEquals(10L, pl.mediaSequence)
        // La lista empieza en el trozo 10: su hora tiene que ser la del trozo 10 (antes quedaba la del 15: 20 s después)
        assertEquals((1_000_000L + 40) * 1_000_000L, pl.startTimeUs)
    }

    @Test fun discontinuidadesYClaves() {
        LiveRewind.rewrite(list(10, 5, dseq = 3, discAt = 12, key = "k1.key"), base, base) { true }
        val out = LiveRewind.rewrite(list(15, 5, dseq = 4, key = "k1.key"), base, base) { true }!!
        // El primero (10) va antes de la discontinuidad del 12: su número es 3; la marca del 12 se mantiene
        assertTrue(out, out.contains("#EXT-X-DISCONTINUITY-SEQUENCE:3\n"))
        assertEquals(1, Regex("#EXT-X-DISCONTINUITY\n").findAll(out).count())
        assertTrue(out, out.contains("URI=\"https://cdn.x/live/k1.key\""))
    }

    @Test fun listasQueNoSeTocan() {
        val vod = list(0, 5) + "#EXT-X-ENDLIST\n"
        assertNull(LiveRewind.rewrite(vod, base, base) { true })
        assertNull(LiveRewind.rewrite(vod, base, base) { true })
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n"
        assertNull(LiveRewind.rewrite(master, "https://cdn.x/m.m3u8", "https://cdn.x/m.m3u8") { true })
    }
}
