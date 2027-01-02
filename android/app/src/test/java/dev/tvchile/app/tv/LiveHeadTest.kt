package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.OkDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

// 02-01-2027: el comienzo de un canal de Mega listo en la memoria. Un servidor local que se porta como mdstrm.com: la lista
// principal redirige a otra dirección, la 1.ª calidad es la más alta y cada respuesta demora 300 ms
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveHeadTest {
    private val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
    private val asked = Collections.synchronizedList(ArrayList<String>())
    private val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val base = "http://127.0.0.1:${srv.localPort}"
    private val t0 = System.currentTimeMillis()
    @Volatile private var ranges = true

    init {
        kotlin.concurrent.thread(isDaemon = true) { while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
            kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                val r = s.getInputStream().bufferedReader()
                while (true) {
                    val path = (r.readLine() ?: break).split(' ')[1]
                    var range = ""
                    while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter("bytes=") }
                    asked += path + (if (range.isEmpty()) "" else " $range")
                    Thread.sleep(300)
                    val head = ((System.currentTimeMillis() - t0) / 2000).toInt() + 9
                    val o = s.getOutputStream()
                    fun send(code: String, b: ByteArray, extra: String = "") { o.write("HTTP/1.1 $code\r\nContent-Length: ${b.size}\r\n$extra\r\n".toByteArray() + b); o.flush() }
                    when {
                        path == "/canal.m3u8" -> send("302 Found", ByteArray(0), "Location: /sesion/master.m3u8\r\n")
                        path.endsWith("master.m3u8") -> send("200 OK", ("#EXTM3U\n#EXT-X-INDEPENDENT-SEGMENTS\n" +
                            "#EXT-X-STREAM-INF:BANDWIDTH=5778300,AVERAGE-BANDWIDTH=5640800,CODECS=\"avc1.42c00c,mp4a.40.2\",RESOLUTION=1920x1080,FRAME-RATE=30.000\nalta.m3u8\n" +
                            "#EXT-X-STREAM-INF:BANDWIDTH=1493800,AVERAGE-BANDWIDTH=1460800,CODECS=\"avc1.42c00c,mp4a.40.2\",RESOLUTION=854x480,FRAME-RATE=30.000\nmedia.m3u8\n" +
                            "#EXT-X-STREAM-INF:BANDWIDTH=700000,CODECS=\"avc1.42c00c,mp4a.40.2\",RESOLUTION=640x360,FRAME-RATE=30.000\nbaja.m3u8\n").toByteArray())
                        path.endsWith(".m3u8") -> send("200 OK", ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${head - 8}\n" +
                            (head - 8..head).joinToString("") { "#EXTINF:2.000,\ns$it.ts\n" }).toByteArray())
                        else -> {
                            val b = segs[Regex("s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt().coerceAtMost(29)]
                            if (range.isEmpty() || !ranges) send("200 OK", b)
                            else { val a = range.substringBefore('-').toInt(); val z = range.substringAfter('-').toIntOrNull()?.coerceAtMost(b.size - 1) ?: (b.size - 1)
                                send("206 Partial Content", b.copyOfRange(a, z + 1), "Content-Range: bytes $a-$z/${b.size}\r\n") }
                        }
                    }
                }
            } } } } }
    }

    /** Abre el canal y devuelve (ms hasta listo, lo que se le pidió al servidor hasta ese momento). */
    private fun open(wait: Long = 0): Pair<Long, List<String>> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val http = OkDataSource.Factory().setLive()
        val p = ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(LiveMaster.wrap(LiveHead.wrap(http))))
            .setTrackSelector(androidx.media3.exoplayer.trackselection.DefaultTrackSelector(ctx))
            .setBandwidthMeter(LiveBandwidth.get(ctx)).build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setMinVideoSize(854, 480).build()
        var err: PlaybackException? = null
        p.addListener(object : Player.Listener { override fun onPlayerError(e: PlaybackException) { err = e } })
        asked.clear()
        val at = System.currentTimeMillis()
        p.setMediaItem(LiveDrm.mediaItem("$base/canal.m3u8", null)); p.prepare()
        val loop = shadowOf(Looper.getMainLooper())
        while (p.totalBufferedDuration < 400 && err == null && System.currentTimeMillis() - at < 15_000) { loop.idleFor(java.time.Duration.ofMillis(10)); Thread.sleep(10) }
        val ms = System.currentTimeMillis() - at
        val before = synchronized(asked) { asked.toList() }
        val end = System.currentTimeMillis() + wait
        while (System.currentTimeMillis() < end && err == null) { loop.idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(20) }
        val got = p.totalBufferedDuration
        p.release()
        assertNull("error: ${err?.cause}", err)
        if (wait > 0) assertTrue("no siguió bajando: $got ms", got > 4_000)
        return ms to before
    }

    private fun preheat() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        LiveMaster.init(ctx); LiveHead.clear()
        LivePreheat.warm(listOf(LivePreheat.Spec("mega:x", "prueba", emptyMap(), link = { "$base/canal.m3u8" }, seg = true)))
        val until = System.currentTimeMillis() + 8_000
        while (LiveHead.segCount() == 0 || !LiveHead.hasList("$base/sesion/media.m3u8")) { if (System.currentTimeMillis() > until) error("no quedó listo: $asked"); Thread.sleep(20) }
        LivePreheat.stop()
    }

    @Test fun conSuComienzoListoParteSinEsperarAlServidor() {
        LiveMaster.init(ApplicationProvider.getApplicationContext()); LiveHead.clear(); LiveMaster.forget("$base/canal.m3u8")
        val cold = open()
        preheat()
        val hot = open(wait = 3_000)
        println("LIVEHEAD en frío ${cold.first} ms ${cold.second}\nLIVEHEAD listo ${hot.first} ms ${hot.second}")
        assertTrue("en frío debía pedir la lista de 2 calidades: ${cold.second}", cold.second.any { it.contains("alta") })
        assertTrue("listo: pidió una lista antes de partir: ${hot.second}", hot.second.none { it.contains("m3u8") })
        assertTrue("listo: ${hot.first} ms; en frío ${cold.first} ms", hot.first < 400 && hot.first < cold.first / 2)
    }

    // Servidor que no entrega por partes: el resto del trozo igual sale bien
    @Test fun servidorSinPartes() { ranges = false; preheat(); open(wait = 2_500) }

    @Test fun trozoYCalidadDePartida() {
        val m = LiveHead.media("#EXTM3U\n#EXT-X-TARGETDURATION:4\n" + (1..17).joinToString("") { "#EXTINF:4.00000,\ns$it.ts\n" }, "https://x.cl/a/l.m3u8")!!
        assertEquals("https://x.cl/a/s15.ts", m.segs[LiveHead.startSegment(m)].first)
        assertEquals(LiveHead.LIST_MS, LiveHead.ttl(m))
        val corta = LiveHead.media("#EXTM3U\n#EXT-X-TARGETDURATION:4\n" + (1..3).joinToString("") { "#EXTINF:4,\ns$it.ts\n" }, "https://x.cl/l.m3u8")!!
        assertEquals(0, LiveHead.startSegment(corta)); assertEquals(1_500L, LiveHead.ttl(corta))
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=5778300,RESOLUTION=1920x1080,FRAME-RATE=30.000\na\n#EXT-X-STREAM-INF:BANDWIDTH=2959550,RESOLUTION=1280x720,FRAME-RATE=30.000\nb\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1493800,RESOLUTION=854x480,FRAME-RATE=30.000\nc\n#EXT-X-STREAM-INF:BANDWIDTH=1120350,RESOLUTION=640x360,FRAME-RATE=30.000\nd\n"
        assertEquals("a", LiveHead.startVariant(master, 20_000_000, false)!!.uri)
        assertEquals("b", LiveHead.startVariant(master, 20_000_000, true)!!.uri) // TV lenta: 720p
        assertEquals("c", LiveHead.startVariant(master, 500_000, false)!!.uri) // nunca bajo 480p
        val r = LiveHead.startFirst(master, 4_000_000, false)
        assertEquals(listOf("b", "a", "c", "d"), LiveHead.variants(r).map { it.uri })
    }

    // La calidad que se adelanta es la que elige de verdad el reproductor (AdaptiveTrackSelection con los ajustes de En vivo)
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun mismaCalidadQueElReproductor() {
        val bws = listOf(5778300, 2959550, 1493800)
        val master = "#EXTM3U\n" + bws.joinToString("") { "#EXT-X-STREAM-INF:BANDWIDTH=$it,AVERAGE-BANDWIDTH=${it - 90000},RESOLUTION=1280x720,FRAME-RATE=30.000\n$it\n" }
        val group = androidx.media3.common.TrackGroup(*bws.map { androidx.media3.common.Format.Builder().setSampleMimeType("video/avc").setPeakBitrate(it).setAverageBitrate(it - 90000).build() }.toTypedArray())
        for (bps in listOf(500_000L, 1_900_000L, 2_100_000L, 3_900_000L, 4_000_000L, 7_600_000L, 7_800_000L, 30_000_000L)) {
            val meter = object : androidx.media3.exoplayer.upstream.BandwidthMeter {
                override fun getBitrateEstimate() = bps
                override fun getTransferListener(): androidx.media3.datasource.TransferListener? = null
                override fun addEventListener(h: android.os.Handler, l: androidx.media3.exoplayer.upstream.BandwidthMeter.EventListener) {}
                override fun removeEventListener(l: androidx.media3.exoplayer.upstream.BandwidthMeter.EventListener) {}
            }
            val sel = androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.Factory(10_000, 8_000, 25_000, 0.75f).createTrackSelections(
                arrayOf(androidx.media3.exoplayer.trackselection.ExoTrackSelection.Definition(group, 0, 1, 2)), meter,
                androidx.media3.exoplayer.source.MediaSource.MediaPeriodId(Any()), androidx.media3.common.Timeline.EMPTY)[0]!!
            sel.enable()
            sel.updateSelectedTrack(0, 0, androidx.media3.common.C.TIME_UNSET, emptyList(), emptyArray())
            assertEquals("con $bps", sel.selectedFormat.peakBitrate.toString(), LiveHead.startVariant(master, bps, false)!!.uri)
        }
    }
}
