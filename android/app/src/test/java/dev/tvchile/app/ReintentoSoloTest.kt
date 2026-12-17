package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 17-12 (el usuario: «entré a ver un capítulo de One Piece y me dio error, puse Reintentar y funcionó, pésimo eso, no debe
// marcar error si funciona»). El video partió (3,4 s), falló al poco y, como iba en los primeros 3 s, la app no reabría
// ese enlace: saltaba a otra fuente y, sin otra, al error. Aquí: 1) un video que ya se veía y falla se reabre solo, sin
// pantalla de error; 2) una falla que no es definitiva hace UNA vez lo mismo que el botón Reintentar, sin mostrar nada; el
// 2.º intento, si falla, muestra el error (no da vueltas); 3) si todas dijeron que no lo tienen, el error sale de una
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ReintentoSoloTest {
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

    private fun send(out: java.io.OutputStream, s: java.net.Socket, type: String, body: ByteArray, code: String = "200 OK") {
        out.write("HTTP/1.1 $code\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body); out.flush(); s.close()
    }

    private fun f(act: Any, n: String): Any? = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
    private fun url(act: Any): String? = f(act, "link")?.let { l -> l.javaClass.getDeclaredField("url").apply { isAccessible = true }.get(l) as String }

    /** Decodificadores de mentira (pasan los datos tal cual): sin ellos, en las pruebas «video no compatible» (MemoriaLargaTest). */
    private fun decoders() {
        for ((name, mime, video) in listOf(Triple("prueba.avc", "video/avc", true), Triple("prueba.aac", "audio/mp4a-latm", false))) {
            val fmt = if (video) android.media.MediaFormat.createVideoFormat(mime, 1920, 1080) else android.media.MediaFormat.createAudioFormat(mime, 48000, 2)
            val caps = org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(fmt).setIsEncoder(false)
                .apply { if (video) setProfileLevels(listOf(android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileMain, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh).map { pr -> android.media.MediaCodecInfo.CodecProfileLevel().apply { profile = pr; level = android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51 } }.toTypedArray())
                    .setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }.build()
            org.robolectric.shadows.ShadowMediaCodecList.addCodec(org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false).setCapabilities(caps).build())
            org.robolectric.shadows.ShadowMediaCodec.addDecoder(name, org.robolectric.shadows.ShadowMediaCodec.CodecConfig(256 * 1024, 256 * 1024) { i, o -> i.position(i.limit()); if (video) o.put(0) else o.put(ByteArray(4096)) })
        }
        // Media3 recuerda qué decodificadores hay (para todas las pruebas de la misma tanda): sin esto, una prueba anterior
        // sin decodificadores dejaba «video no compatible» y una posterior heredaba los de mentira (fallas según el orden)
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
    }

    @org.junit.After fun limpiaDecodificadores() { androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache() }

    /** Arma el pedido de un capítulo de One Piece contra la API de mentira. */
    private fun intent(ctx: Context, port: Int): Intent {
        val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/series/tt0388629").put("season", 22).put("episode", 47)
            .put("title", "One Piece · T22:E47")
        return Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())
    }

    @Test fun yaSeVeiaYFallaSeReabreSolo() {
        val video = javaClass.classLoader!!.getResourceAsStream("sim/video.mp4")!!.readBytes()
        var port = 0
        val srv = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt0388629/play") -> send(out, s, "application/json", JSONObject()
                    .put("url", "http://127.0.0.1:$port/op.mp4").put("contentType", "video/mp4").put("source", "AnimeNeon (japonés)")
                    .put("sourceId", "animeneon").put("attempt", 0).put("remaining", 0).toString().toByteArray())
                path.startsWith("/op.mp4") -> send(out, s, "video/mp4", video)
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            decoders()
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent(ctx, port)).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            var t = System.currentTimeMillis() + 20_000
            while (f(act, "playedUrl") == null && System.currentTimeMillis() < t) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10) }
            assertNotNull("el video no llegó a verse · ${f(act, "playErrors")}", f(act, "playedUrl"))
            val pedidos = srv.paths.count { it.startsWith("/op.mp4") }
            // Falla a poco de partir (posición < 3 s), como el 404 pasajero del servidor de Filemoon
            val err = PlaybackException("404", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            PlayerActivity::class.java.getDeclaredMethod("onError", PlaybackException::class.java).apply { isAccessible = true }.invoke(act, err)
            t = System.currentTimeMillis() + 10_000
            while (srv.paths.count { it.startsWith("/op.mp4") } <= pedidos && System.currentTimeMillis() < t) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10) }
            loop.idleFor(java.time.Duration.ofMillis(500))
            val diag = "errores=${f(act, "playErrors")} pedidos=${srv.paths}"
            assertTrue("no volvió a abrir el mismo enlace · $diag", srv.paths.count { it.startsWith("/op.mp4") } > pedidos)
            assertEquals("cambió de enlace · $diag", "http://127.0.0.1:$port/op.mp4", url(act))
            assertEquals("mostró la pantalla de error · $diag", false, f(act, "failed"))
            assertNull("abrió otro reproductor (no hacía falta) · $diag", shadowOf(act).nextStartedActivity)
            assertEquals("volvió a la API · $diag", 1, srv.paths.count { it.startsWith("/v1/series/tt0388629/play") })
            assertFalse("avisó /dead de un título que se veía · $diag", srv.paths.any { it.contains("/dead") })
            c.pause().stop().destroy(); loop.idle()
        } finally { srv.close() }
    }

    @Test fun fallaNoDefinitivaReintentaSoloUnaVez() {
        // El servidor del video rechaza la conexión (con internet en la casa: es la fuente, no se sabe si lo tiene)
        val cerrado = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).let { val p = it.localPort; it.close(); p }
        val srv = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt0388629/play") -> send(out, s, "application/json", JSONObject()
                    .put("url", "http://127.0.0.1:$cerrado/op.mp4").put("contentType", "video/mp4").put("source", "AnimeNeon (japonés)")
                    .put("sourceId", "animeneon").put("attempt", 0).put("remaining", 0).toString().toByteArray())
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            SlowHosts.init(ctx); SlowHosts.reset()
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent(ctx, srv.port)).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            var next: Intent? = null
            var t = System.currentTimeMillis() + 30_000
            while (next == null && f(act, "failed") != true && System.currentTimeMillis() < t) {
                loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10)
                next = shadowOf(act).nextStartedActivity
            }
            val diag = "errores=${f(act, "playErrors")} pedidos=${srv.paths}"
            assertNotNull("no hizo el Reintentar solo · $diag", next)
            assertTrue("el 1.er reproductor no se cerró · $diag", act.isFinishing)
            assertTrue("el 2.º intento no lleva la marca · $diag", next!!.hasExtra(PlayerActivity.EXTRA_AUTO_RETRY))
            assertEquals("cambió de capítulo · $diag", 47, JSONObject(next.getStringExtra(PlayerActivity.EXTRA_REQUEST)!!).optInt("episode"))
            assertFalse("avisó /dead (no es definitivo) · $diag", srv.paths.any { it.contains("/dead") })
            c.pause().stop().destroy(); loop.idle()
            // El 2.º intento también falla: ahora sí la pantalla de error, sin otro reintento solo
            val c2 = Robolectric.buildActivity(PlayerActivity::class.java, next).setup()
            val act2 = c2.get()
            t = System.currentTimeMillis() + 30_000
            while (f(act2, "failed") != true && System.currentTimeMillis() < t) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10) }
            assertEquals("el 2.º intento no mostró el error · ${f(act2, "playErrors")}", true, f(act2, "failed"))
            assertNull("dio otra vuelta sola", shadowOf(act2).nextStartedActivity)
            c2.pause().stop().destroy(); loop.idle()
        } finally { srv.close(); SlowHosts.reset() }
    }

    @Test fun nadieLoTieneMuestraElErrorDeUna() {
        val srv = Srv { path, out, s ->
            // Lo mismo que responde la API cuando ninguna fuente lo tiene (index.js: 503 «unavailable»)
            if (path.startsWith("/v1/series/tt0388629/play")) send(out, s, "application/json", JSONObject().put("error", JSONObject()
                .put("code", "unavailable").put("message", "No hay ningún enlace funcionando ahora mismo")).toString().toByteArray(), "503 Service Unavailable")
            else send(out, s, "application/json", "{}".toByteArray())
        }
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent(ctx, srv.port)).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            val t = System.currentTimeMillis() + 20_000
            while (f(act, "failed") != true && shadowOf(act).nextStartedActivity == null && System.currentTimeMillis() < t) {
                loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10)
            }
            val diag = "errores=${f(act, "playErrors")} pedidos=${srv.paths}"
            assertEquals("no mostró el error · $diag", true, f(act, "failed"))
            assertNull("hizo un Reintentar solo sin motivo (nadie lo tiene) · $diag", shadowOf(act).nextStartedActivity)
            c.pause().stop().destroy(); loop.idle()
        } finally { srv.close() }
    }
}
