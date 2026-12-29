package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// Salir de la app con un video a medias y volver: lo precargado no se pierde (ayudantes como en SinDatosAMitadTest)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SalirYVolverTest {
    private val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
    private val lista = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        .apply { for (i in 0 until 30) append("#EXTINF:2.000,\ns$i.ts\n"); append("#EXT-X-ENDLIST\n") }.toString().toByteArray()
    private val suelta = java.util.concurrent.CountDownLatch(1) // al terminar la prueba se sueltan los trozos colgados

    private class Srv(val handle: (path: String, out: java.io.OutputStream, s: java.net.Socket) -> Unit) {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val port get() = server.localPort
        val paths: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        init {
            Thread { try { while (true) { val s = server.accept(); Thread { try { serve(s) } catch (_: Exception) {} }.start() } } catch (_: Exception) {} }.start()
        }
        private fun serve(s: java.net.Socket) {
            val ins = s.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val c = ins.read(); if (c < 0) return; head.append(c.toChar()) }
            val path = head.lineSequence().first().split(' ')[1]
            paths.add(path)
            handle(path, s.getOutputStream(), s)
        }
        fun close() { server.close() }
    }

    private fun send(out: java.io.OutputStream, s: java.net.Socket, type: String, body: ByteArray) {
        out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body); out.flush(); s.close()
    }

    /** Como el servidor de Vimeos de Your Honor: responde, manda el comienzo del trozo y se queda callado (sin error). */
    private fun hang(out: java.io.OutputStream, s: java.net.Socket, body: ByteArray) {
        out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body, 0, 1000); out.flush()
        suelta.await(); s.close()
    }

    /** Lista y trozos; el trozo 6 queda colgado mientras `colgar()` diga que sí. */
    private fun video(path: String, out: java.io.OutputStream, s: java.net.Socket, colgar: () -> Boolean) {
        if (path.endsWith(".m3u8")) return send(out, s, "application/vnd.apple.mpegurl", lista)
        val n = Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()
        if (n == 6 && colgar()) hang(out, s, segs[n]) else send(out, s, "video/mp2t", segs[n])
    }

    private fun f(act: Any, n: String): Any? = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
    private fun url(act: Any): String? = f(act, "link")?.let { l -> l.javaClass.getDeclaredField("url").apply { isAccessible = true }.get(l) as String }
    private fun pos(act: Any): Long = (f(act, "player") as? androidx.media3.exoplayer.ExoPlayer)?.currentPosition ?: -1

    /** Decodificadores de mentira (pasan los datos tal cual), como en ReintentoSoloTest. */
    private fun decoders() {
        for ((name, mime, video) in listOf(Triple("prueba.avc", "video/avc", true), Triple("prueba.aac", "audio/mp4a-latm", false))) {
            val fmt = if (video) android.media.MediaFormat.createVideoFormat(mime, 1920, 1080) else android.media.MediaFormat.createAudioFormat(mime, 48000, 2)
            val caps = org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(fmt).setIsEncoder(false)
                .apply { if (video) setProfileLevels(listOf(android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileMain, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444).map { pr -> android.media.MediaCodecInfo.CodecProfileLevel().apply { profile = pr; level = android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51 } }.toTypedArray())
                    .setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }.build()
            org.robolectric.shadows.ShadowMediaCodecList.addCodec(org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false).setCapabilities(caps).build())
            org.robolectric.shadows.ShadowMediaCodec.addDecoder(name, org.robolectric.shadows.ShadowMediaCodec.CodecConfig(256 * 1024, 256 * 1024) { i, o -> i.position(i.limit()); if (video) o.put(0) else o.put(ByteArray(4096)) })
        }
        // Media3 recuerda qué decodificadores hay (para todas las pruebas de la misma tanda): sin esto, una prueba anterior
        // sin decodificadores dejaba «video no compatible» y una posterior heredaba los de mentira (fallas según el orden)
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
    }

    @org.junit.After fun limpiaDecodificadores() {
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
        HostSpeed.clear() // lo medido del servidor local no queda para otras pruebas (MasterTrimTest parte según eso)
    }

    private fun intent(ctx: Context, port: Int): Intent {
        val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/series/tt7440726").put("season", 1).put("episode", 1)
            .put("title", "Su Señoría · T1:E1")
        return Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())
    }

    private fun play(port: Int, host: String, dir: String, attempt: Int, remaining: Int) = JSONObject()
        .put("url", "http://$host:$port/$dir/lista.m3u8").put("contentType", "application/vnd.apple.mpegurl")
        .put("source", "Fuente $dir").put("sourceId", "fuente-$dir").put("attempt", attempt).put("remaining", remaining).toString().toByteArray()

    // 29-12 (el usuario con «X-Men»: «ya había precargado toda la película, pero al salirme de la app y volver se perdió esa
    // precarga»). El servidor pone una clave nueva en las direcciones cada vez que entrega la lista (el peor caso)
    @Test fun salirYVolverNoPierdeLaPrecarga() {
        var port = 0
        val n = java.util.concurrent.atomic.AtomicInteger()
        val srv = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt7440726/play") -> send(out, s, "application/json", play(port, "127.0.0.1", "pre", 0, 0))
                path.endsWith(".m3u8") -> send(out, s, "application/vnd.apple.mpegurl", String(lista).replace(".ts", ".ts?t=${n.incrementAndGet()}").toByteArray())
                path.startsWith("/pre/") -> video(path, out, s) { false }
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        VideoStart.testUnmetered = true
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            decoders()
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent(ctx, port)).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun ready() = (f(act, "readAhead") as? ReadAhead)?.readyMs ?: 0L
            fun run(ms: Long, ok: () -> Boolean) {
                val t = System.currentTimeMillis() + ms
                while (System.currentTimeMillis() < t && !ok() && f(act, "failed") != true) {
                    f(act, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
                    // sin pantalla de verdad no sale la primera imagen, que es la que le da permiso al adelanto
                    (f(act, "readAhead") as? ReadAhead)?.onFirstFrame()
                    loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(40)
                }
            }
            fun enDisco() = (0 until 30).count { i -> VideoStart.cache(ctx).keys.any { "/pre/s$i.ts" in it && ":$port/" in it } }
            run(40_000) { f(act, "loaded") == true && pos(act) > 2_000 && ready() >= 59_000 && enDisco() >= 28 }
            val diag = { "pos=${pos(act)} listo=${ready()} disco=${enDisco()} errores=${f(act, "playErrors")} pedidos=${srv.paths}" }
            assertTrue("no se bajó todo por adelantado, tampoco lo que tenía el reproductor en memoria · ${diag()}", enDisco() >= 28 && ready() >= 59_000)

            // 1) Menos de un minuto fuera: el mismo reproductor, con todo lo cargado, y 0 pedidos
            val player = f(act, "player")
            val pedidos = srv.paths.count { "/pre/" in it }
            val at = pos(act)
            c.pause().stop()
            // el reproductor se pausa en su propio hilo: se le da un momento real antes de adelantar el reloj de mentira
            repeat(20) { loop.idle(); Thread.sleep(25) }
            val quieto = pos(act)
            // (de a 1 s: de un solo salto de 40 s el reproductor de la prueba cree que siguió sonando)
            repeat(40) { loop.idleFor(java.time.Duration.ofSeconds(1)); Thread.sleep(20) }
            assertEquals("avanzó fuera de la app", quieto, pos(act))
            assertEquals("sigue sonando fuera de la app", false, (player as androidx.media3.exoplayer.ExoPlayer).playWhenReady)
            c.restart().resume()
            run(3_000) { pos(act) > at + 500 }
            org.junit.Assert.assertSame("se abrió de nuevo · ${diag()}", player, f(act, "player"))
            // (hacia adelante no se mide: el parlante de mentira de Robolectric «toca» al instante todo lo que recibe, y tras
            // cualquier pausa la posición salta, también sin salir de la app)
            assertTrue("volvió atrás (iba en ${at}) · ${diag()}", pos(act) > at)
            assertEquals("volvió a pedir video · ${diag()}", pedidos, srv.paths.count { "/pre/" in it })

            (f(act, "player") as androidx.media3.exoplayer.ExoPlayer).seekTo(at) // lejos del final
            run(500) { false }
            // 2) Mucho rato fuera (se suelta el reproductor): se abre de nuevo, pero desde lo que está en el disco
            c.pause().stop()
            repeat(20) { loop.idle(); Thread.sleep(25) }
            val antes = "guardado=${f(act, "bgKept")} estado=${(f(act, "player") as? androidx.media3.exoplayer.ExoPlayer)?.playbackState} pos=${pos(act)}"
            repeat(135) { if (f(act, "player") != null) { loop.idleFor(java.time.Duration.ofSeconds(5)); Thread.sleep(20) } }
            assertEquals("no soltó el reproductor · $antes · ${diag()}", null, f(act, "player"))
            c.restart().resume()
            run(15_000) { f(act, "player") != null && f(act, "loaded") == true && ready() >= 59_000 && pos(act) > at }
            assertTrue("la barra perdió lo precargado · ${diag()}", ready() >= 59_000)
            assertEquals("volvió a bajar trozos · ${diag()}", pedidos, srv.paths.count { "/pre/" in it })
            c.pause().stop().destroy(); loop.idle()
        } finally { VideoStart.testUnmetered = null; suelta.countDown(); srv.close() }
    }
}
