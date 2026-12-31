package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 31-12 (el usuario: «que cargue prácticamente instantáneo… sin que después se pegue»). Como ArranqueRapidoTest, pero con un
// ARCHIVO (MP4 con el índice al final, MKV con su tabla de saltos al final: Mi fuente, mp4upload, Pixeldrain…) en un servidor
// lejano: cada conexión nueva tarda en abrirse, cada pedido en contestar, y cada conexión entrega poco. El reporte que lo pidió:
// «Ana de las tejas verdes» (mp4upload), 14 s desde que el enlace estaba listo hasta la imagen.
// El video de prueba (90 s, 2,5 Mb/s, casi todo relleno) está hecho con ffmpeg.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ArranqueArchivoTest {
    private val CONNECT_MS = 300L
    private val RTT_MS = 400L // mp4upload tarda en empezar a mandar
    private val BYTES_PER_SEC = 600_000 // lo que entrega UNA conexión

    private fun res(n: String) = java.util.zip.GZIPInputStream(javaClass.classLoader!!.getResourceAsStream("archivo/$n.gz")!!).readBytes()

    private class Hit(val t: Long, val from: Int, val to: Int, val conn: Int) { @Volatile var sent = 0 }
    private inner class Lejos(val file: ByteArray, val api: (String) -> String?) {
        val server = java.net.ServerSocket(0, 100, java.net.InetAddress.getByName("127.0.0.1"))
        val t0 = System.currentTimeMillis()
        val hits: MutableList<Hit> = java.util.Collections.synchronizedList(mutableListOf())
        private val conns = java.util.concurrent.atomic.AtomicInteger()
        init { Thread { try { while (true) { val s = server.accept(); val id = conns.incrementAndGet(); Thread { try { serve(s, id) } catch (_: Exception) {} finally { runCatching { s.close() } } }.start() } } catch (_: Exception) {} }.start() }
        private fun serve(s: java.net.Socket, id: Int) {
            Thread.sleep(CONNECT_MS)
            val ins = java.io.BufferedInputStream(s.getInputStream()); val out = s.getOutputStream()
            while (true) {
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) { val c = ins.read(); if (c < 0) return; head.append(c.toChar()) }
                val lines = head.lines(); val path = lines.first().split(' ')[1]
                if (path.startsWith("/v1/")) { val b = (api(path) ?: "{}").toByteArray(); Thread.sleep(150); out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\n\r\n".toByteArray() + b); out.flush(); continue }
                var from = 0; var to = file.size - 1
                val m = lines.firstOrNull { it.startsWith("Range:", true) }?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) }
                if (m != null) { from = m.groupValues[1].toInt(); if (m.groupValues[2].isNotEmpty()) to = minOf(to, m.groupValues[2].toInt()) }
                val hit = Hit(System.currentTimeMillis() - t0, from, to, id).also { hits.add(it) }
                Thread.sleep(RTT_MS)
                out.write(((if (m != null) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-$to/${file.size}\r\n" else "HTTP/1.1 200 OK\r\n") + "Content-Type: video/mp4\r\nContent-Length: ${to - from + 1}\r\nAccept-Ranges: bytes\r\n\r\n").toByteArray())
                var p = from
                while (p <= to) { val n = minOf(16 * 1024, to - p + 1); out.write(file, p, n); out.flush(); p += n; hit.sent += n; Thread.sleep(n * 1000L / BYTES_PER_SEC) }
            }
        }
        fun timeline(tap: Long, until: Long) = synchronized(hits) { hits.filter { it.t <= until }.sortedBy { it.t }.joinToString("\n") { "  ${it.t - tap} c${it.conn} ${it.from / 1024}–${it.to / 1024} KB (${it.sent / 1024})" } }
    }

    private fun f(act: Any, n: String): Any? = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)

    private fun decoders() {
        for ((name, mime, video) in listOf(Triple("prueba.avc", "video/avc", true), Triple("prueba.aac", "audio/mp4a-latm", false))) {
            val fmt = if (video) android.media.MediaFormat.createVideoFormat(mime, 1920, 1080) else android.media.MediaFormat.createAudioFormat(mime, 48000, 2)
            val caps = org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(fmt).setIsEncoder(false)
                .apply { if (video) setProfileLevels(listOf(android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileMain, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh).map { pr -> android.media.MediaCodecInfo.CodecProfileLevel().apply { profile = pr; level = android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51 } }.toTypedArray())
                    .setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }.build()
            org.robolectric.shadows.ShadowMediaCodecList.addCodec(org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false).setCapabilities(caps).build())
            org.robolectric.shadows.ShadowMediaCodec.addDecoder(name, org.robolectric.shadows.ShadowMediaCodec.CodecConfig(256 * 1024, 256 * 1024) { i, o -> i.position(i.limit()); if (video) o.put(0) else o.put(ByteArray(4096)) })
        }
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
    }

    @org.junit.After fun limpia() {
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
        HostSpeed.clear(); FileParts.clearAll(); ParallelHttpDataSource.forgetWide(); ParallelFileDataSource.forget()
        VideoStart.testUnmetered = null
    }

    private class Run(val ms: Long, val afterTap: List<Hit>)

    /** [prepMs]: null = nada preparado; si no, cuánto se deja preparando antes de tocar Reproducir (la ficha a la vista). */
    private fun measure(name: String, ext: String, prepMs: Long?, startSec: Double = 0.0): Run {
        var port = 0
        val srv = Lejos(res("fin.$ext")) { p -> if (p.contains("/play")) JSONObject().put("url", "http://127.0.0.1:$port/v.$ext").put("contentType", "video/mp4").put("source", "Lejos").put("sourceId", "lejos").put("attempt", 0).put("remaining", 0).toString() else null }
        port = srv.server.localPort
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            VideoStart.testUnmetered = true
            decoders()
            val url = "http://127.0.0.1:$port/v.$ext"
            Prep.remember(ctx, "/movies/tt9", url, false, emptyMap(), "UA", "Lejos", "lejos", null)
            if (prepMs != null) {
                Thread { runCatching { VideoStart.precache(ctx, url, false, emptyMap(), "UA", startSec, null, 1080) } }.start()
                Thread.sleep(prepMs)
            }
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt9").put("title", "Prueba").put("start", startSec)
            val tap = System.currentTimeMillis() - srv.t0
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup()
            val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
            val until = System.currentTimeMillis() + 40_000
            while (f(act, "loaded") != true && f(act, "failed") != true && System.currentTimeMillis() < until) {
                f(act, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
                loop.idleFor(java.time.Duration.ofMillis(10)); Thread.sleep(10)
            }
            val ms = System.currentTimeMillis() - srv.t0 - tap
            val p = f(act, "player") as? androidx.media3.exoplayer.ExoPlayer
            println("=== $name: listo a los $ms ms (pos=${p?.currentPosition}, cargado=${p?.totalBufferedDuration}, falló=${f(act, "failed")}, via=${f(act, "tVia")})\n${srv.timeline(tap, tap + ms)}")
            val after = synchronized(srv.hits) { srv.hits.filter { it.t in tap..(tap + ms) } }
            assertTrue("$name: no partió", f(act, "loaded") == true)
            c.pause().stop().destroy(); loop.idle()
            return Run(ms, after)
        } finally { srv.server.close() }
    }

    @Test fun mp4Frio() { measure("mp4 frío", "mp4", null) }
    @Test fun mkvFrio() { measure("mkv frío", "mkv", null) }
    @Test fun mp4RecienAbierta() { measure("mp4, 1 s de ficha", "mp4", 1_000) }
    @Test fun mp4Preparado() { measure("mp4, 6 s de ficha", "mp4", 6_000) }
    @Test fun mkvPreparado() { measure("mkv, 6 s de ficha", "mkv", 6_000) }
    @Test fun mp4Continuar() { measure("mp4 continuar, 6 s de ficha", "mp4", 6_000, 60.0) }
    @Test fun mkvContinuar() { measure("mkv continuar, 6 s de ficha", "mkv", 6_000, 60.0) }
    @Test fun mp4ContinuarFrio() { measure("mp4 continuar frío", "mp4", null, 60.0) }
}
