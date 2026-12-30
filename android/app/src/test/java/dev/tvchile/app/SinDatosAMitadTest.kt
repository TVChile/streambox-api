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

// 17-12 (el usuario con «Your Honor»: «al ratito de haber empezado se pausa de inmediato y quedó cargando
// infinitamente»). El reporte: AllCalidad (servidor de Vimeos) partió bien y a los 14 s el servidor dejó de mandar video
// SIN dar error: 2 minutos sin llegar nada y la app esperando (solo hacía algo a los 30 s y únicamente si la carrera había
// dejado otra fuente lista; con el enlace preparado al abrir la ficha no había ninguna). Aquí, un servidor que a mitad
// del video deja un trozo colgado (manda el comienzo y nada más, sin cerrar): 1) se reabre solo el MISMO enlace en el
// mismo punto en pocos segundos, sin volver a la API; 2) si ese servidor sigue sin mandar nada, pasa a otra fuente en
// el mismo punto (no desde el comienzo)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SinDatosAMitadTest {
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

    private fun play(port: Int, host: String, dir: String, attempt: Int, remaining: Int, id: String? = null) = JSONObject()
        .put("url", "http://$host:$port/$dir/lista.m3u8").put("contentType", "application/vnd.apple.mpegurl")
        .put("source", "Fuente $dir").put("sourceId", id ?: "fuente-$dir").put("attempt", attempt).put("remaining", remaining).toString().toByteArray()

    @Test fun sinDatosAMitadSeReabreSolo() {
        var act: PlayerActivity? = null
        var port = 0
        val srv = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt7440726/play") -> send(out, s, "application/json", play(port, "127.0.0.1", "a", 0, 0))
                path.startsWith("/a/") -> video(path, out, s) { (act?.let { f(it, "stallReopens") } as? Int ?: 0) == 0 }
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            decoders()
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent(ctx, port)).setup()
            act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            var stallFrom = 0L
            var stallMs = -1L
            val t = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < t && pos(act) < 20_000 && f(act, "failed") != true) {
                // sin pantalla de verdad no salen imágenes: que el vigilante de «sin imagen» no deje el enlace (MemoriaLargaTest)
                f(act!!, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
                loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(5)
                val at = f(act, "stallAt") as Long
                if (at > 0 && stallFrom == 0L) stallFrom = at
                // Cuánto pasó desde que se trabó hasta que el video siguió más allá del trozo colgado (2 s más)
                if (stallFrom > 0 && stallMs < 0 && pos(act) >= 16_000) stallMs = SystemClock.elapsedRealtime() - stallFrom
            }
            val diag = "pos=${pos(act)} errores=${f(act, "playErrors")} pedidos=${srv.paths.filter { "/s" in it || "play" in it }}"
            assertTrue("no siguió después del trozo colgado · $diag", pos(act) >= 20_000)
            assertTrue("no hubo trabada (la prueba no armó el caso) · $diag", stallFrom > 0)
            assertTrue("tardó demasiado en seguir (${stallMs} ms; 6 s sin datos + 4 s de video) · $diag", stallMs in 0..14_000)
            assertEquals("no reabrió una sola vez · $diag", 1, f(act, "stallReopens"))
            assertEquals("cambió de enlace (era el mismo servidor el que servía) · $diag", "http://127.0.0.1:$port/a/lista.m3u8", url(act))
            assertEquals("volvió a la API · $diag", 1, srv.paths.count { it.startsWith("/v1/series/tt7440726/play") })
            assertFalse("volvió a empezar desde el comienzo · $diag", srv.paths.indexOfLast { it.startsWith("/a/s0.ts") } > srv.paths.indexOfFirst { it.startsWith("/a/s5.ts") })
            assertEquals("mostró la pantalla de error · $diag", false, f(act, "failed"))
            c.pause().stop().destroy(); loop.idle()
        } finally { suelta.countDown(); srv.close() }
    }

    // 20-12 (el usuario: «en Continuar viendo se queda atrasado, debería guardar de inmediato lo que se está viendo,
    // aunque se vea poco»): apenas el video se ve queda en «Continuar viendo» (sin salir del reproductor) y se sigue
    // guardando mientras suena
    @Test fun continuarViendoSeGuardaApenasParte() {
        var port = 0
        val srv = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt7440726/play") -> send(out, s, "application/json", play(port, "127.0.0.1", "a", 0, 0))
                path.startsWith("/a/") -> video(path, out, s) { false }
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            decoders()
            val req = JSONObject(intent(ctx, port).getStringExtra(PlayerActivity.EXTRA_REQUEST)!!).put("native", true).put("name", "Su Señoría").put("show", "Su Señoría")
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun entry() = dev.tvchile.app.tv.ContinueWatching.load(ctx).firstOrNull { it.optString("id") == "tt7440726" }
            var firstSeenAt = -1L
            var firstClock = 0L
            val t = System.currentTimeMillis() + 60_000
            // hasta 22 s (del reloj de la app) después del primer guardado: el siguiente es a los 20 s
            while (System.currentTimeMillis() < t && pos(act) < 56_000 && f(act, "failed") != true && (firstSeenAt < 0 || SystemClock.elapsedRealtime() - firstClock < 22_000)) {
                f(act, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
                loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(5)
                if (firstSeenAt < 0 && entry() != null) { firstSeenAt = pos(act); firstClock = SystemClock.elapsedRealtime() }
            }
            assertTrue("no se guardó apenas partió (a los ${firstSeenAt} ms del video)", firstSeenAt in 0..3_000)
            assertEquals(1, entry()!!.optInt("episode"))
            assertTrue("no se siguió guardando mientras sonaba (${entry()!!.optDouble("pos")} s)", entry()!!.optDouble("pos") * 1000 > firstSeenAt + 5_000)
            c.pause().stop().destroy(); loop.idle()
        } finally { suelta.countDown(); srv.close() }
    }

    @Test fun servidorQueNoVuelvePasaAOtraFuenteEnElMismoPunto() = noVuelve(null, 50_000)

    // 29-12: Mi fuente se reabría para siempre aunque el bucket ya no entregara nada
    @Test fun miFuenteMuertaTambienPasaAOtra() = noVuelve("mifuente", 65_000)

    private fun noVuelve(id: String?, tope: Long) {
        var port = 0
        val srv = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt7440726/play") ->
                    // La 2.ª opción en otro servidor (otra dirección): la del mismo servidor no se vuelve a probar
                    if ("attempt=1" in path) send(out, s, "application/json", play(port, "localhost", "b", 1, 0))
                    else send(out, s, "application/json", play(port, "127.0.0.1", "a", 0, 1, id))
                path.startsWith("/a/") -> video(path, out, s) { true } // este servidor no vuelve
                path.startsWith("/b/") -> video(path, out, s) { false }
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            SlowHosts.init(ctx); SlowHosts.reset()
            decoders()
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent(ctx, port)).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            var stallFrom = 0L
            var stallMs = -1L
            val t = System.currentTimeMillis() + 90_000
            while (System.currentTimeMillis() < t && !(url(act)?.contains("/b/") == true && pos(act) >= 20_000) && f(act, "failed") != true) {
                // sin pantalla de verdad no salen imágenes: que el vigilante de «sin imagen» no deje el enlace (MemoriaLargaTest)
                f(act!!, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
                loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(5)
                val at = f(act, "stallAt") as Long
                if (at > 0 && stallFrom == 0L) stallFrom = at
                if (stallFrom > 0 && stallMs < 0 && url(act)?.contains("/b/") == true && pos(act) >= 16_000) stallMs = SystemClock.elapsedRealtime() - stallFrom
            }
            val diag = "pos=${pos(act)} url=${url(act)} errores=${f(act, "playErrors")} pedidos=${srv.paths.filter { "/s" in it || "play" in it }}"
            assertTrue("no pasó a la otra fuente · $diag", url(act)?.contains("/b/") == true)
            assertTrue("la otra fuente no siguió · $diag", pos(act) >= 20_000)
            // 6 s + 2 reaperturas (10–12 s cada una: el servidor manda migajas en cada intento) + la API + 4 s de video:
            // menos de 50 s (antes, para siempre)
            assertTrue("tardó demasiado (${stallMs} ms) · $diag", stallMs in 0..tope)
            val b = srv.paths.filter { it.startsWith("/b/s") }
            assertFalse("la otra fuente empezó desde el comienzo, no en el mismo punto · $diag", b.firstOrNull() == "/b/s0.ts")
            assertEquals("mostró la pantalla de error · $diag", false, f(act, "failed"))
            assertFalse("avisó /dead de un título que se veía · $diag", srv.paths.any { it.contains("/dead") })
            c.pause().stop().destroy(); loop.idle()
        } finally { suelta.countDown(); srv.close(); SlowHosts.reset() }
    }
}
