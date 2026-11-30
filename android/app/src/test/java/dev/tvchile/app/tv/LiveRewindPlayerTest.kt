package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

// Retroceder lo ya visto (1.9.305) con un reproductor de verdad: un canal en vivo de mentira cuyo servidor guarda solo
// 3 trozos (6 s) y responde 404 a los que ya sacó. Tras ~16 s viendo, la ventana del reproductor es mucho más larga que
// la del servidor y se puede volver 10 s atrás: esos trozos salen del disco (el servidor ya no los tiene)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveRewindPlayerTest {
    @Test fun retrocedeMasAllaDeLoQueGuardaElServidor() {
        LiveRewind.clearForTests()
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        fun head() = ((System.currentTimeMillis() - t0) / 2000).toInt() + 3 // el trozo más nuevo que ya existe
        val served404 = Collections.synchronizedList(ArrayList<Int>())
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val h = head().coerceAtMost(29)
                    val (code, type, body) = if (req.contains(".m3u8")) {
                        val first = h - 2
                        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:$first\n")
                        for (i in first..h) sb.append("#EXTINF:2.000,\ns$i.ts\n")
                        Triple(200, "application/vnd.apple.mpegurl", sb.toString().toByteArray())
                    } else {
                        val n = Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()
                        if (n < h - 2 || n > h) { served404 += n; Triple(404, "text/plain", ByteArray(0)) }
                        else Triple(200, "video/mp2t", segs[n])
                    }
                    s.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val up = DefaultHttpDataSource.Factory()
        val p = ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(LiveRewind.SourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(up), LiveRewind.hlsFactory(ctx, up)))
            .build()
        var err: PlaybackException? = null
        p.addListener(object : Player.Listener { override fun onPlayerError(e: PlaybackException) { err = e } })
        p.setMediaItem(MediaItem.fromUri("http://127.0.0.1:${srv.localPort}/live.m3u8"))
        p.prepare(); p.play()
        val loop = shadowOf(Looper.getMainLooper())
        fun win(): Timeline.Window? { val w = Timeline.Window(); if (p.currentTimeline.isEmpty) return null; p.currentTimeline.getWindow(0, w); return w }
        fun window(): Long = win()?.durationMs ?: 0
        // Atraso respecto del vivo, igual que la barra de la app (LiveActivity.tsState)
        fun behind(): Long = (win()?.defaultPositionMs ?: 0) - p.currentPosition
        val end = System.currentTimeMillis() + 18_000
        while (System.currentTimeMillis() < end && err == null) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100) }
        assertNull("error: ${err?.message}", err)
        val w = window()
        assertTrue("la ventana no creció (${w} ms; el servidor guarda 6 s)", w >= 12_000)
        // 10 s atrás: el servidor ya no tiene esos trozos (404), salen del disco
        val target = (p.currentPosition - 10_000).coerceAtLeast(0)
        val before = p.currentPosition; val wBefore = window(); val offBefore = behind()
        p.seekTo(target)
        loop.idleFor(java.time.Duration.ofMillis(50))
        val after = p.currentPosition
        println("REWIND antes=$before ventana=$wBefore objetivo=$target despues=$after 404=$served404 behind=${behind()} defpos=${win()?.defaultPositionMs}")
        val end2 = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < end2 && err == null) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100) }
        println("REWIND final pos=${p.currentPosition} ventana=${window()} estado=${p.playbackState} 404=$served404 behind=${behind()} defpos=${win()?.defaultPositionMs}")
        assertNull("error al retroceder: ${err?.message}", err)
        // Atrasado ~10 s más que antes respecto del vivo, reproduciendo, y sin pedirle al servidor trozos que ya no tiene
        assertTrue("no quedó atrasado: antes ${offBefore} ms, ahora ${behind()} ms", p.playbackState != Player.STATE_IDLE && behind() - offBefore > 8_000)
        assertTrue("pidió al servidor trozos que ya no tiene: $served404", served404.isEmpty())
        p.release(); srv.close()
    }

    // 1.9.310: pausa larga. En pausa 25 s (el servidor guarda 6 s y el reproductor deja de bajar): al seguir, sigue
    // atrasado desde donde quedó, sin saltar al vivo ni pedirle al servidor trozos que ya sacó
    @Test fun pausaLargaSigueEnDiferido() {
        LiveRewind.clearForTests()
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        fun head() = ((System.currentTimeMillis() - t0) / 2000).toInt() + 3
        val served404 = Collections.synchronizedList(ArrayList<Int>())
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val h = head().coerceAtMost(29)
                    val (code, type, body) = if (req.contains(".m3u8")) {
                        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${h - 2}\n")
                        for (i in h - 2..h) sb.append("#EXTINF:2.000,\ns$i.ts\n")
                        Triple(200, "application/vnd.apple.mpegurl", sb.toString().toByteArray())
                    } else {
                        val n = Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()
                        if (n < h - 2 || n > h) { served404 += n; Triple(404, "text/plain", ByteArray(0)) } else Triple(200, "video/mp2t", segs[n])
                    }
                    s.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val up = DefaultHttpDataSource.Factory()
        val p = ExoPlayer.Builder(ctx)
            .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(2000, 4000, 1000, 1000).build())
            .setMediaSourceFactory(LiveRewind.SourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(up), LiveRewind.hlsFactory(ctx, up)))
            .build()
        var err: PlaybackException? = null
        p.addListener(object : Player.Listener { override fun onPlayerError(e: PlaybackException) { err = e } })
        p.setMediaItem(MediaItem.fromUri("http://127.0.0.1:${srv.localPort}/live.m3u8"))
        p.prepare(); p.play()
        val loop = shadowOf(Looper.getMainLooper())
        fun behind(): Long { if (p.currentTimeline.isEmpty) return 0; val w = Timeline.Window(); p.currentTimeline.getWindow(0, w); return w.defaultPositionMs - p.currentPosition }
        fun run(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end && err == null) {
            // Lo mismo que hace LiveActivity cada segundo
            LiveRewind.holdMs = behind().coerceAtLeast(0); LiveRewind.holding = !p.playWhenReady || behind() > 8_000
            loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100) } }
        run(4_000)
        p.pause()
        run(25_000)
        val atPause = behind()
        p.play()
        run(4_000)
        println("PAUSA atraso al seguir=$atPause ahora=${behind()} estado=${p.playbackState} 404=$served404 err=${err?.message}")
        try {
            assertNull("error al seguir: ${err?.message}", err)
            assertTrue("saltó al vivo (atraso ${behind()} ms)", behind() > 18_000)
            assertTrue("pidió trozos que el servidor ya no tiene: $served404", served404.isEmpty())
        } finally { LiveRewind.holding = false; p.release(); srv.close() }
    }
}
