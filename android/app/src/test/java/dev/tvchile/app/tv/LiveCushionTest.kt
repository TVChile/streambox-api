package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.Collections

// Colchón de GTD medido desde el final de la lista (1.9.426): la lista reescrita y un reproductor de verdad que parte
// 45 s antes del final (no 3 trozos antes), así guarda ~45 s de video para tapar un corte de la red
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveCushionTest {
    private fun list(n: Int, dur: Int = 4, first: Int = 100, extra: String = ""): String {
        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n$extra#EXT-X-TARGETDURATION:$dur\n#EXT-X-MEDIA-SEQUENCE:$first\n")
        for (i in first until first + n) sb.append("#EXTINF:$dur.000,\nTVN-$i.ts\n")
        return sb.toString()
    }

    @Test fun listaLargaLleva45s() {
        val out = LiveCushion.rewrite(list(20))!! // 80 s
        assertTrue(out, out.startsWith("#EXTM3U\n#EXT-X-SERVER-CONTROL:HOLD-BACK=45.000\n"))
        assertEquals("los trozos no cambian", list(20).lines().filter { it.isNotEmpty() }.size + 1, out.lines().filter { it.isNotEmpty() }.size)
    }

    @Test fun listaCortaNoPasaDeLoQueTrae() {
        // 28 s con trozos de 4 s: hasta 2 trozos después del comienzo → 20 s
        assertTrue(LiveCushion.rewrite(list(7))!!.contains("HOLD-BACK=20.000"))
        assertTrue(LiveCushion.rewrite(list(15, dur = 2))!!.contains("HOLD-BACK=26.000"))
        // Tan corta que no se gana nada frente a lo de siempre (3 trozos): no se toca
        assertNull(LiveCushion.rewrite(list(5)))
    }

    @Test fun noTocaListasQueNoSonDeTrozosEnVivo() {
        assertNull(LiveCushion.rewrite("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3630400\nTVN-video=3630400.m3u8\n"))
        assertNull(LiveCushion.rewrite(list(20) + "#EXT-X-ENDLIST\n"))
        assertNull(LiveCushion.rewrite("<html>no</html>"))
    }

    @Test fun reemplazaLoQueTraigaElServidor() {
        val out = LiveCushion.rewrite(list(20, extra = "#EXT-X-START:TIME-OFFSET=-8\n#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,HOLD-BACK=12\n"))!!
        assertFalse(out, out.contains("#EXT-X-START"))
        assertTrue(out, out.contains("#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,HOLD-BACK=45.000\n"))
        assertEquals(1, Regex("SERVER-CONTROL").findAll(out).count())
    }

    @Test fun soloLasListasDeGtd() {
        val srv = java.net.ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val body = list(20).toByteArray()
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    s.getInputStream().bufferedReader().readLine()
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val http = OkHttpClient.Builder()
            .dns(object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1")) })
            .addInterceptor(LiveCushion.interceptor).build()
        fun get(host: String) = http.newCall(Request.Builder().url("http://$host:${srv.localPort}/bpk-tv/TVNCHILE/default/TVNCHILE-video=3630400.m3u8").build()).execute()
        get("tv-cdn02.gtd.cl").use { r ->
            val text = r.body!!.string()
            assertTrue(text, text.contains("HOLD-BACK=45.000"))
            assertEquals(text.toByteArray().size.toString(), r.header("Content-Length"))
        }
        get("otro.cl").use { r -> assertEquals(list(20), r.body!!.string()) }
        srv.close()
    }

    // El reproductor de verdad: con la lista de GTD reescrita parte 45 s antes del final (pide primero un trozo del
    // comienzo de la lista), no 6 s antes como haría sin el colchón
    @Test fun elReproductorParte45sAntesDelFinal() {
        LiveRewind.clearForTests()
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        fun head() = (((System.currentTimeMillis() - t0) / 2000).toInt() + 24).coerceAtMost(29) // el trozo más nuevo
        val asked = Collections.synchronizedList(ArrayList<Int>())
        val srv = java.net.ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val h = head()
                    val (type, body) = if (req.contains(".m3u8")) {
                        // La ventana del servidor: 25 trozos de 2 s (50 s), como la manda GTD y la deja LiveCushion
                        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${h - 24}\n")
                        for (i in h - 24..h) sb.append("#EXTINF:2.000,\ns$i.ts\n")
                        "application/vnd.apple.mpegurl" to LiveCushion.rewrite(sb.toString())!!.toByteArray()
                    } else {
                        val n = Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()
                        asked += n
                        "video/mp2t" to segs[n]
                    }
                    s.getOutputStream().write("HTTP/1.1 200 X\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val up = DefaultHttpDataSource.Factory()
        val p = ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(up))
            .build()
        var err: PlaybackException? = null
        p.addListener(object : Player.Listener { override fun onPlayerError(e: PlaybackException) { err = e } })
        p.setMediaItem(LiveDrm.mediaItem("http://127.0.0.1:${srv.localPort}/TVNCHILE-video=3630400.m3u8", null))
        p.prepare(); p.play()
        val loop = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < end && err == null && (asked.size < 3 || p.currentTimeline.isEmpty)) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100) }
        val w = Timeline.Window().also { if (!p.currentTimeline.isEmpty) p.currentTimeline.getWindow(0, it) }
        val behindEnd = w.durationMs - w.defaultPositionMs
        println("COLCHON ventana=${w.durationMs} partida=${w.defaultPositionMs} detrasDelFinal=$behindEnd pedidos=$asked")
        try {
            assertNull("error: ${err?.message}", err)
            assertTrue("no partió ~45 s antes del final ($behindEnd ms)", behindEnd in 44_000..47_000)
            // El primero que pide es del comienzo de la ventana (h-24 … h-22), no de los últimos 3
            assertTrue("pidió primero el trozo ${asked.firstOrNull()} (ventana hasta ${head()})", asked.isNotEmpty() && asked.first() <= head() - 20)
            // Velocidad fija 1x (no acelera para «alcanzar» el vivo)
            assertEquals(1f, p.playbackParameters.speed)
        } finally { p.release(); srv.close() }
    }
}
