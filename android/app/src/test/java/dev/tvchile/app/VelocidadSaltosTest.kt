package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// REGLA 8 (15-12): velocidad general de todas las fuentes. Trozos HLS independientes (HlsVodFix), salto al comienzo de
// trozo más cercano (SeekSnap) y archivos directos por varias conexiones en una ventana (ParallelFileDataSource)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VelocidadSaltosTest {

    // ---------- HlsVodFix ----------

    private val vod = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n#EXTINF:10.0,\nhttps://cdn.ejemplo/s0.ts\n#EXTINF:10.0,\ns1.ts\n#EXT-X-ENDLIST\n"

    @Before fun limpio() { HostGate.forget(); HlsVodFix.forget(); ParallelFileDataSource.forget() }

    @Test fun marcaEnListasDePeliculas() {
        val out = HlsVodFix.fix(vod, "https://cdn.ejemplo/lista.m3u8")
        assertTrue(out.startsWith("#EXTM3U\n#EXT-X-INDEPENDENT-SEGMENTS\n"))
        assertEquals(1, Regex("INDEPENDENT-SEGMENTS").findAll(HlsVodFix.fix(out, "https://cdn.ejemplo/lista.m3u8")).count()) // no dos veces
        // En vivo (sin final), baja latencia y lista principal: sin cambios
        val live = vod.replace("#EXT-X-ENDLIST\n", "")
        assertEquals(live, HlsVodFix.fix(live, "https://cdn.ejemplo/lista.m3u8"))
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nv.m3u8\n"
        assertEquals(master, HlsVodFix.fix(master, "https://cdn.ejemplo/m.m3u8"))
        val ll = vod.replace("#EXT-X-VERSION:3\n", "#EXT-X-VERSION:3\n#EXT-X-PART-INF:PART-TARGET=1\n")
        assertEquals(ll, HlsVodFix.fix(ll, "https://cdn.ejemplo/lista.m3u8"))
    }

    // Un MPEG-TS mínimo: PAT, PMT (video H.264 en el PID 0x100) y un PES con [AUD, SPS, una imagen de tipo nal]
    private fun ts(nal: ByteArray): ByteArray {
        fun packet(pid: Int, pusi: Boolean, payload: ByteArray): ByteArray {
            val p = ByteArray(188) { 0xFF.toByte() }
            p[0] = 0x47; p[1] = (((if (pusi) 0x40 else 0) or (pid shr 8)) and 0xFF).toByte(); p[2] = (pid and 0xFF).toByte(); p[3] = 0x10
            System.arraycopy(payload, 0, p, 4, minOf(payload.size, 184))
            return p
        }
        val pat = byteArrayOf(0, 0x00, 0xB0.toByte(), 13, 0, 1, 0xC1.toByte(), 0, 0, 0, 1, 0xF0.toByte(), 0x00, 0, 0, 0, 0)
        val pmt = byteArrayOf(0, 0x02, 0xB0.toByte(), 18, 0, 1, 0xC1.toByte(), 0, 0, 0xE1.toByte(), 0x00, 0xF0.toByte(), 0,
            0x1B, 0xE1.toByte(), 0x00, 0xF0.toByte(), 0, 0, 0, 0, 0)
        val es = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte(), 0, 0, 0, 1, 0x67, 0x64, 0, 0x28) + nal
        val pes = byteArrayOf(0, 0, 1, 0xE0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5, 0x21, 0, 1, 0, 1) + es
        return packet(0, true, pat) + packet(0x1000 and 0x1FFF, true, pmt).also { it[1] = 0x50; it[2] = 0x00 } + packet(0x100, true, pes) + ByteArray(188 * 2) { if (it % 188 == 0) 0x47 else 0 }
    }

    @Test fun revisaSiElTrozoEmpiezaConImagenCompleta() {
        // PMT en el PID 0x1000 (el PAT apunta ahí)
        val idr = ts(byteArrayOf(0, 0, 1, 0x65, 0x88.toByte(), 0x80.toByte()))
        assertEquals(true, HlsVodFix.tsStartsWithKeyframe(idr, idr.size))
        // Imagen P (nal 1, first_mb 0 = «1», slice_type 0 = «1» → bits 11…): no es completa
        val p = ts(byteArrayOf(0, 0, 1, 0x41, 0xC0.toByte(), 0))
        assertEquals(false, HlsVodFix.tsStartsWithKeyframe(p, p.size))
        // Imagen I sin ser IDR (nal 1, slice_type 7 = «0001000») cuenta como completa (Media3 en HLS también)
        val i = ts(byteArrayOf(0, 0, 1, 0x41, 0x88.toByte(), 0x80.toByte()))
        assertEquals(true, HlsVodFix.tsStartsWithKeyframe(i, i.size))
        // Algo que no es MPEG-TS (cifrado, fMP4): no se sabe
        assertNull(HlsVodFix.tsStartsWithKeyframe(ByteArray(4000) { 7 }, 4000))
    }

    @Test fun trozoDeVerdadDeFfmpeg() {
        val b = javaClass.classLoader!!.getResourceAsStream("rewind/s0.ts")!!.readBytes()
        assertEquals(true, HlsVodFix.tsStartsWithKeyframe(b, minOf(b.size, 96 * 1024)))
    }

    // ---------- SeekSnap ----------

    @Test fun saltoAlComienzoDeTrozoMasCercano() {
        val starts = longArrayOf(0, 10_000, 20_000, 30_000, 40_000)
        // +10 s desde 13 s → 23 s: el más cercano es 20 s (a 3 s, dentro de 5 s)
        assertEquals(20_000L, SeekSnap.boundary(starts, 23_000, SeekSnap.tolerance(13_000, 23_000)))
        // 27 s → 30 s (adelante: antes Media3 solo podía ir al de atrás)
        assertEquals(30_000L, SeekSnap.boundary(starts, 27_000, 5_000))
        // Salto chico (+4 s): tolerancia 2 s; a 25 s no hay comienzo a menos de 2 s → exacto (null), nunca 2 s antes
        assertNull(SeekSnap.boundary(starts, 25_000, SeekSnap.tolerance(21_000, 25_000)))
        assertEquals(40_000L, SeekSnap.boundary(starts, 99_000, 60_000))
        assertNull(SeekSnap.boundary(LongArray(0), 5_000, 5_000))
        assertEquals(0L, SeekSnap.boundary(starts, 1_000, 5_000))
    }

    // Con un reproductor de verdad: la lista de una película (30 trozos reales de 2 s) llega con la marca y un salto lejos
    // cae justo al comienzo de un trozo (el más cercano, también hacia ADELANTE) y pide desde ese trozo
    @Test fun reproductorDeVerdadSaltaAlComienzoDeTrozo() {
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val asked = java.util.Collections.synchronizedList(ArrayList<Int>())
        val vs = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) { val so = runCatching { vs.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { so.use { sk ->
                    val req = sk.getInputStream().bufferedReader().readLine().orEmpty()
                    val (type, b) = if (req.contains(".m3u8")) {
                        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-PLAYLIST-TYPE:VOD\n")
                        for (i in 0 until 30) sb.append("#EXTINF:2.000,\ns$i.ts\n")
                        sb.append("#EXT-X-ENDLIST\n")
                        "application/vnd.apple.mpegurl" to sb.toString().toByteArray()
                    } else { val n = Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt(); asked += n; "video/mp2t" to segs[n] }
                    sk.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b) } } }
            }
        }
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        HlsVodFix.init(ctx)
        val p = androidx.media3.exoplayer.ExoPlayer.Builder(ctx).setMediaSourceFactory(
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ctx).setDataSourceFactory(HlsVodFix.wrap(DefaultHttpDataSource.Factory()))).build()
        var err: androidx.media3.common.PlaybackException? = null
        p.addListener(object : androidx.media3.common.Player.Listener { override fun onPlayerError(e: androidx.media3.common.PlaybackException) { err = e } })
        p.setMediaItem(androidx.media3.common.MediaItem.fromUri("http://127.0.0.1:${vs.localPort}/peli.m3u8"))
        p.prepare()
        val loop = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun until(ms: Long, ok: () -> Boolean): Boolean { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end && err == null) { loop.idleFor(java.time.Duration.ofMillis(50)); if (ok()) return true; Thread.sleep(50) }; return ok() }
        try {
            assertTrue("listo: ${err?.message}", until(15_000) { p.playbackState == androidx.media3.common.Player.STATE_READY })
            val m = p.currentManifest as androidx.media3.exoplayer.hls.HlsManifest
            assertTrue("la lista llegó con la marca de trozos independientes", m.mediaPlaylist.hasIndependentSegments)
            val starts = SeekSnap.hlsStarts(p)!!
            assertEquals(30, starts.size)
            // Salto lejos a 55,3 s (en medio de un trozo y más allá de lo que carga el reproductor por delante, 50 s): va
            // a 56 s (el de ADELANTE, el más cercano)
            val target = SeekSnap.boundary(starts, 55_300, SeekSnap.tolerance(p.currentPosition, 55_300))!!
            assertEquals(56_000L, target)
            asked.clear()
            p.seekTo(target)
            assertTrue("volvió a estar listo: ${err?.message}", until(15_000) { p.playbackState == androidx.media3.common.Player.STATE_READY })
            assertTrue("posición ${p.currentPosition}", kotlin.math.abs(p.currentPosition - 56_000) < 300)
            // Pidió desde el trozo del salto (28) y NO el de antes (27): un salto exacto a 55,3 s habría bajado el 27
            // entero y decodificado de más (puede quedar un pedido del cargador viejo, de antes del salto)
            assertTrue("trozos pedidos tras el salto: $asked", asked.contains(28) && !asked.contains(27))
        } finally { p.release(); vs.close() }
    }

    // ---------- ParallelFileDataSource ----------

    private lateinit var srv: ServerSocket
    private val body = ByteArray(5 * 1024 * 1024 + 12345) { ((it * 31) % 251).toByte() }
    @Volatile private var ranges = true
    private val conns = AtomicInteger()
    private val maxConns = AtomicInteger()
    private val requests = AtomicInteger()

    private fun serve() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    val now = conns.incrementAndGet(); maxConns.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                    requests.incrementAndGet()
                    runCatching {
                        sock.use { so ->
                            val rd = so.getInputStream().bufferedReader()
                            rd.readLine() ?: return@use
                            var range = ""
                            while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim() }
                            val out = so.getOutputStream()
                            Thread.sleep(60) // un poco de latencia, como un servidor de verdad
                            if (!ranges || range.isEmpty()) {
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(body)
                            } else {
                                val (a, b0) = range.removePrefix("bytes=").split('-')
                                val s = a.toLong(); val e = if (b0.isEmpty()) body.size - 1L else minOf(b0.toLong(), body.size - 1L)
                                val part = body.copyOfRange(s.toInt(), e.toInt() + 1)
                                out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${part.size}\r\nContent-Range: bytes $s-$e/${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(part)
                            }
                            out.flush()
                        }
                    }
                    conns.decrementAndGet()
                }
            }
        }
    }

    @After fun down() { if (::srv.isInitialized) srv.close() }

    private fun readAll(from: Long): ByteArray {
        val pool = Executors.newFixedThreadPool(6)
        val ds = ParallelFileDataSource("prueba", emptyMap(), pool, DefaultHttpDataSource.Factory().createDataSource())
        val url = "http://127.0.0.1:${srv.localPort}/video.mkv"
        val len = ds.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(from).build())
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) { val n = ds.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
        ds.close(); pool.shutdownNow()
        if (len != C.LENGTH_UNSET.toLong()) assertEquals(len, out.size().toLong())
        return out.toByteArray()
    }

    @Test fun archivoPorVariasConexionesEnOrden() {
        serve()
        val got = readAll(0)
        assertArrayEquals(body, got)
        assertTrue("se usaron varias conexiones a la vez (${maxConns.get()})", maxConns.get() >= 2)
        // Un salto lejos: desde ahí, igual de bien
        val far = readAll(4_000_000)
        assertArrayEquals(body.copyOfRange(4_000_000, body.size), far)
    }

    @Test fun adelantoDeArchivoPorVariasConexiones() {
        serve()
        VideoStart.testUnmetered = true
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val url = "http://127.0.0.1:${srv.localPort}/adelanto.mkv"
        val ra = ReadAhead(ctx, url, false, emptyMap(), "prueba")
        // El reproductor ya tiene 30 s: el adelanto abre varias conexiones (con poco cargado y una conexión que rinde
        // más que el video, va de a una: lo de siempre)
        ra.progress(0, 30_000, 600_000L)
        ra.start(); ra.onFirstFrame()
        try {
            val end = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < end && VideoStart.cache(ctx).getCachedBytes(url, 0, body.size.toLong()) < body.size) Thread.sleep(100)
            assertEquals(body.size.toLong(), VideoStart.cache(ctx).getCachedBytes(url, 0, body.size.toLong()))
            assertTrue("pedazos a la vez (${maxConns.get()})", maxConns.get() >= 2)
        } finally { ra.stop(); VideoStart.testUnmetered = null }
    }

    @Test fun servidorSinPartesVuelveAUnaConexion() {
        ranges = false
        serve()
        val got = readAll(0)
        assertArrayEquals(body, got)
        assertTrue(ParallelFileDataSource.isSerial("127.0.0.1"))
        assertFalse("no se bajó el archivo entero de más (${requests.get()} pedidos)", requests.get() > 7) // 31-12: el arranque pide varias partes a la vez; sin rangos se cortan en la cabecera, sin leerlas
    }
}
