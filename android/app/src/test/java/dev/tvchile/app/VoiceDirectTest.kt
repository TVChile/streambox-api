package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.TransferListener
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Pedazos sacados directo de los trozos, sin reproductor escondido (29-12, Happy Feet). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceDirectTest {
    private val ts = File("src/test/resources/voz/trozo.ts").readBytes() // 10 s: H.264 + AAC 44,1 kHz (ffmpeg)
    private val asked = CopyOnWriteArrayList<String>()
    private fun source(files: (String) -> ByteArray) = DataSource.Factory {
        object : DataSource {
            var d: ByteArrayDataSource? = null
            override fun open(s: DataSpec): Long { asked += s.uri.toString(); return ByteArrayDataSource(files(s.uri.toString())).also { d = it }.open(s) }
            override fun read(b: ByteArray, o: Int, n: Int) = d!!.read(b, o, minOf(n, 1000)) // de a poco, sin calzar con los paquetes
            override fun getUri() = d?.uri; override fun close() { d?.close() }; override fun addTransferListener(t: TransferListener) {}
        }
    }
    private fun list(extra: String = "") = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n$extra" + (0 until 60).joinToString("") { "#EXTINF:10.0,\ns$it.ts\n" } + "#EXT-X-ENDLIST\n").toByteArray()
    private fun run(files: (String) -> ByteArray): Triple<List<SubSync.Win>, List<Int>, String> {
        val wins = CopyOnWriteArrayList<SubSync.Win>(); var miss = listOf<Int>(); val end = CountDownLatch(1)
        val v = VoiceDirect(Uri.parse("http://x/lista/a.m3u8"), source(files), VoiceScout.PLACES, 2)
        v.start({ wins += it }) { miss = it; end.countDown() }
        assertTrue(v.state(), end.await(30, TimeUnit.SECONDS)); return Triple(wins, miss, v.state())
    }

    @Test fun sacaElSonidoDelTrozo() {
        val s = VoiceDirect.Sound(); s.begin(); var i = 0
        while (i < ts.size) { val n = minOf(777, ts.size - i); s.feed(ts.copyOfRange(i, i + n), n); i += n }
        assertEquals(432, s.count); assertEquals(44100, s.hz); assertEquals(2, s.chans); assertEquals(2, s.aot)
        assertArrayEquals(byteArrayOf(0x12, 0x10), s.csd)
        // Uno de verdad, a mano: -Psubsync=<carpeta con real263.ts>
        System.getProperty("subsync")?.let { File(it, "real263.ts") }?.takeIf { it.exists() }?.let { f -> val b = f.readBytes(); val r = VoiceDirect.Sound(); r.begin(); r.feed(b, b.size); println("real ${r.count} cuadros ${r.sec} s ${r.hz} ${r.chans} parte +${r.lead}"); assertEquals(503, r.count) }
    }

    @Test fun pedazosEnSuLugar() {
        val was = VoiceDirect.decoder
        VoiceDirect.decoder = { s, pcm -> repeat(s.count) { pcm(ByteBuffer.allocate(1024 * 4).order(ByteOrder.nativeOrder()).asShortBuffer(), s.hz, 2) } }
        try {
            val (w, miss, st) = run { if (it.endsWith("m3u8")) list() else ts }; println(st)
            assertEquals(st, 16, w.size); assertTrue(miss.isEmpty())
            // Empieza justo donde empieza un trozo y trae ~16 s; nunca más de dos trozos por pedazo
            for (x in w) { assertEquals(0.0, x.t0 % 10, 0.15); assertEquals(16.0, x.sec, 0.4) }
            assertEquals(VoiceScout.PLACES.map { (it * 60).toInt() * 10 }.toSet(), w.map { Math.round(x(it) / 10).toInt() * 10 }.toSet())
            assertEquals(33, asked.size)
            // Un trozo que falla no bota a los demás: ese queda para el reproductor escondido
            asked.clear(); val lost = (VoiceScout.PLACES[5] * 60).toInt()
            val (a, m, _) = run { if (it.endsWith("m3u8")) list() else if (it.endsWith("/s$lost.ts")) throw java.io.IOException("404") else ts }
            assertTrue("$m", 5 in m && m.size <= 3); assertEquals(16 - m.size, a.size)
            // Cifrado: no se puede así → todos al otro
            val (z, all, _) = run { if (it.endsWith("m3u8")) list("#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n") else ts }
            assertTrue(z.isEmpty()); assertEquals(16, all.size)
        } finally { VoiceDirect.decoder = was }
    }
    private fun x(w: SubSync.Win) = w.t0

    // Cortarlo a mitad (lo que pasa al confirmar el calce o al salir del video) no puede cerrar la app
    @Test fun cortarloNoCierraLaApp() {
        val was = VoiceDirect.decoder; val old = Thread.getDefaultUncaughtExceptionHandler(); val seen = CopyOnWriteArrayList<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> seen += e }
        VoiceDirect.decoder = { s, pcm -> Thread.sleep(30); repeat(s.count) { pcm(ByteBuffer.allocate(4096).order(ByteOrder.nativeOrder()).asShortBuffer(), s.hz, 2) } }
        try {
            for (ms in longArrayOf(0, 5, 40, 120, 250)) {
                val v = VoiceDirect(Uri.parse("http://x/lista/a.m3u8"), source { Thread.sleep(10); if (it.endsWith("m3u8")) list() else ts }, VoiceScout.PLACES, 2)
                v.start({}) {}; Thread.sleep(ms); v.stop(); Thread.sleep(200)
            }
            assertTrue("$seen", seen.isEmpty())
        } finally { VoiceDirect.decoder = was; Thread.setDefaultUncaughtExceptionHandler(old) }
    }

    // Lo que suena lleva la hora exacta de la entrada del sonido, aunque la posición del reproductor vaya atrasada
    @Test fun laHoraDeLoQueSuenaEsExacta() {
        val tap = VoiceTap(); tap.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)); tap.flush()
        val inner = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(androidx.media3.exoplayer.audio.AudioSink::class.java)) { _, m, a ->
            if (m.name == "handleBuffer") { val b = a!![0] as ByteBuffer; val n = minOf(2000, b.remaining()); val c = b.duplicate().order(b.order()); c.limit(c.position() + n); tap.queueInput(c); tap.output; b.position(b.position() + n); !b.hasRemaining() } else null
        } as androidx.media3.exoplayer.audio.AudioSink
        val s = tap.sink(inner); s.configure(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null)
        s.setOutputStreamOffsetUs(1_000_000_000L)
        for (k in 0 until 44100 * 20 / 1024) {
            val b = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder()); val at = 1_000_000_000L + 60_000_000L + k * 1_024_000_000L / 44100
            while (!s.handleBuffer(b, at, 1)) {}
            if (k % 20 == 0) tap.mark(58_000L + k * 23) // la posición que ve la pantalla, corrida
        }
        val w = tap.windows(); assertEquals(1, w.size); assertEquals(60.0, w[0].t0, 0.005)
    }
}
