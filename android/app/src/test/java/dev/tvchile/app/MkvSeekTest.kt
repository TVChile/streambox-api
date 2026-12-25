package dev.tvchile.app

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** 25-12: MKV sin índice (o cortado): adelantar y atrasar cae cerca del minuto pedido (antes, al comienzo). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MkvSeekTest {
    private fun el(id: Long, data: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        var started = false
        for (k in 3 downTo 0) { val b = (id shr (8 * k)).toInt() and 0xFF; if (b != 0 || started) { o.write(b); started = true } }
        o.write(0x08); for (k in 3 downTo 0) o.write(0) // 0x08 + 4 bytes = tamaño de 5 bytes
        val out = o.toByteArray()
        for (k in 0 until 4) out[out.size - 1 - k] = (data.size shr (8 * k)).toByte()
        return out + data
    }
    private fun num(v: Long, n: Int) = ByteArray(n) { (v shr (8 * (n - 1 - it))).toByte() }

    /** 40 min, un bloque cada 5 s de peso muy desparejo; `everyKey`: solo 1 de cada N bloques empieza con imagen completa. */
    private fun movie(duration: Boolean = true, everyKey: Int = 1): ByteArray {
        val r = Random(7)
        val o = ByteArrayOutputStream()
        o.write(el(0x1A45DFA3, el(0x4282, "matroska".toByteArray())))
        o.write(byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67, 0x01) + ByteArray(7) { -1 }) // Segment sin tamaño
        var info = el(0x2AD7B1, num(1_000_000, 3))
        if (duration) info += el(0x4489, num(java.lang.Double.doubleToLongBits(2_400_000.0), 8))
        // (el tamaño de 0x2AD7B1 en 1 byte, como lo escriben ffmpeg y mkvmerge)
        o.write(el(0x1549A966, info))
        o.write(el(0x1654AE6B, el(0xAE, el(0xD7, num(1, 1)) + el(0x73C5, num(1, 1)) + el(0x83, num(1, 1)) + el(0x86, "V_VP8".toByteArray()) +
            el(0xE0, el(0xB0, num(640, 2)) + el(0xBA, num(360, 2))))))
        for (c in 0 until 480) {
            val key = c % everyKey == 0
            var body = el(0xE7, num(c * 5000L, 4))
            // Los primeros 10 min pesan 6 veces más que el resto: la proporción simple se equivoca por mucho
            val per = if (c < 120) 12_000 else 2_000
            for (i in 0 until 5) body += el(0xA3, byteArrayOf(0x81.toByte()) + num(i * 1000L, 2) + byteArrayOf(if (key && i == 0) 0x80.toByte() else 0) + r.nextBytes(per + r.nextInt(per)))
            o.write(el(0x1F43B675, body))
        }
        return o.toByteArray()
    }

    private class Player(val file: ByteArray, val ex: Extractor) {
        val times = ArrayList<LongArray>()
        var map: SeekMap? = null
        var pos = 0L
        var opens = 0
        private var input: DefaultExtractorInput
        init {
            ex.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int) = object : TrackOutput {
                    override fun format(format: Format) {}
                    override fun sampleData(i: DataReader, length: Int, eof: Boolean, part: Int) = i.read(ByteArray(length), 0, length)
                    override fun sampleData(d: ParsableByteArray, length: Int, part: Int) { d.skipBytes(length) }
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, c: TrackOutput.CryptoData?) { times.add(longArrayOf(timeUs, flags.toLong())) }
                }
                override fun endTracks() {}
                override fun seekMap(seekMap: SeekMap) { map = seekMap }
            })
            input = open(0)
        }
        private fun open(p: Long): DefaultExtractorInput {
            opens++; var at = p.toInt()
            return DefaultExtractorInput({ b, o, l -> if (at >= file.size) C.RESULT_END_OF_INPUT else minOf(l, file.size - at, 16_000).also { System.arraycopy(file, at, b, o, it); at += it } }, p, file.size.toLong())
        }
        /** Lee hasta tener [n] imágenes nuevas o que se acabe. */
        fun run(n: Int) {
            times.clear()
            val ph = PositionHolder()
            var guard = 0
            while (times.size < n) {
                check(++guard < 200_000) { "no termina" }
                when (ex.read(input, ph)) {
                    Extractor.RESULT_END_OF_INPUT -> return
                    Extractor.RESULT_SEEK -> input = open(ph.position)
                }
            }
        }
        /** Como el reproductor: pregunta el punto del mapa, abre ahí y avisa al lector. */
        fun seekTo(ms: Long): Long {
            val p = map!!.getSeekPoints(ms * 1000).first
            opens = 0
            input = open(p.position); ex.seek(p.position, ms * 1000)
            run(3)
            return times.firstOrNull()?.get(0)?.div(1000) ?: -1
        }
    }

    @Test fun sinElArregloNoSePuedeSaltar() {
        val p = Player(movie(), MatroskaExtractor()); p.run(3)
        assertFalse(p.map!!.isSeekable)
    }

    private fun checkSeeks(p: Player, minutes: List<Int>, maxBack: Long) {
        p.run(3)
        assertTrue(p.map!!.isSeekable)
        for (m in minutes) {
            val want = m * 60_000L + 3_300
            val got = p.seekTo(want)
            assertTrue("pedí ${want / 1000} s y partió en ${got / 1000} s", got in (want - maxBack)..want)
            assertEquals("parte con imagen completa", C.BUFFER_FLAG_KEY_FRAME.toLong(), p.times[0][1] and C.BUFFER_FLAG_KEY_FRAME.toLong())
            assertTrue("muchos pedidos: ${p.opens}", p.opens <= 12)
        }
        assertEquals(0L, p.seekTo(0)) // al comienzo, el comienzo
    }

    private val some = listOf(1, 5, 9, 10, 11, 20, 39, 30, 2, 25)
    @Test fun saltaCercaAunqueElPesoSeaDisparejo() = checkSeeks(Player(movie(), MkvSeek(MatroskaExtractor())), some, 6_000)
    @Test fun sinDuracionTambien() = checkSeeks(Player(movie(duration = false), MkvSeek(MatroskaExtractor())), some, 6_000)
    @Test fun parteEnUnaImagenCompleta() = checkSeeks(Player(movie(everyKey = 3), MkvSeek(MatroskaExtractor())), some, 21_000)

    @Test fun cortadoSaltaHastaDondeHay() {
        val full = movie()
        val p = Player(full.copyOf(full.size * 8 / 10), MkvSeek(MatroskaExtractor())); p.run(3)
        assertTrue(p.seekTo(600_000 + 2_000) in 596_000..602_000)
        assertTrue("más allá de lo que hay: lo último, no el comienzo", p.seekTo(2_390_000) > 1_000_000)
    }

    /** Con un archivo de verdad sin índice: -DmkvReal=<archivo> (no corre sin eso). */
    @Test fun archivoDeVerdad() {
        val f = System.getenv("MKV_REAL") ?: return
        val p = Player(java.io.File(f).readBytes(), MkvSeek(MatroskaExtractor())); p.run(3)
        println("REAL seekable=${p.map!!.isSeekable} dur=${p.map!!.durationUs / 1000}")
        for (s in listOf(30L, 100, 200, 10, 290, 150)) println("REAL pedí $s s → ${p.seekTo(s * 1000)} ms con ${p.opens} pedidos, imagen completa=${p.times[0][1]}")
    }
}
