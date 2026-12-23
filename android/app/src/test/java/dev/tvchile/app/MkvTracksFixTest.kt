package dev.tvchile.app

import android.net.Uri
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 02-12 («Mi pobre angelito» de Telegram no partía): el MKV traía la lista de pistas (Tracks) AL FINAL y el lector de
// MKV del reproductor la busca solo antes del video. resources/mkv/pistas-al-final.mkv se armó con romper.py a partir
// de normal.mkv (ffmpeg): la lista va al final y el SeekHead apunta ahí, como en el archivo de verdad.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MkvTracksFixTest {
    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream("mkv/$name")!!.readBytes()

    // Lee el archivo con el lector de MKV de Media3 (con lo que muestra MkvTracksFix encima, si hay) y dice en qué
    // posición del archivo terminó la lista de pistas (-1 si nunca). En una película de 3 GB, terminarla recién al
    // final del archivo es lo mismo que no tenerla: el reproductor nunca se prepara
    private fun tracksEndAt(file: ByteArray, patches: List<MkvTracksFix.Patch> = emptyList()): Long {
        val bytes = file.copyOf().also { MkvTracksFix.apply(patches, 0, it, 0, it.size) }
        var at = -1L
        var input: DefaultExtractorInput? = null
        val output = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
            override fun endTracks() { if (at < 0) at = input!!.position }
            override fun seekMap(seekMap: SeekMap) {}
        }
        val ex = MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, 0)
        ex.init(output)
        val holder = PositionHolder()
        fun open(pos: Long) = DefaultExtractorInput(
            ByteArrayDataSource(bytes).also { it.open(DataSpec.Builder().setUri(Uri.EMPTY).setPosition(pos).build()) },
            pos, bytes.size.toLong())
        input = open(0)
        repeat(100_000) {
            when (ex.read(input!!, holder)) {
                Extractor.RESULT_SEEK -> input = open(holder.position)
                Extractor.RESULT_END_OF_INPUT -> return at
            }
        }
        return at
    }

    // Dónde empieza el video (primer Cluster)
    private fun firstCluster(file: ByteArray): Int {
        for (i in 0 until file.size - 4) if (file[i] == 0x1F.toByte() && file[i + 1] == 0x43.toByte() && file[i + 2] == 0xB6.toByte() && file[i + 3] == 0x75.toByte()) return i
        return -1
    }

    private fun plan(file: ByteArray) =
        MkvTracksFix.plan(file.copyOf(minOf(65_536, file.size)), file.size.toLong()) { at, n -> file.copyOfRange(at.toInt(), at.toInt() + n) }

    @Test fun conLasPistasAlFinalElReproductorNoLasEncuentra() {
        val file = res("pistas-al-final.mkv")
        assertTrue(tracksEndAt(file) > firstCluster(file)) // recién después de todo el video
    }

    @Test fun conElArregloEncuentraLasDosPistas() {
        val file = res("pistas-al-final.mkv")
        val patches = plan(file)
        assertNotNull(patches)
        val at = tracksEndAt(file, patches!!)
        assertTrue("terminó en $at", at in 0..firstCluster(file).toLong()) // antes del video
        // Lo de afuera de los parches no cambia (ninguna posición se corre)
        assertEquals(file.size, file.copyOf().also { MkvTracksFix.apply(patches, 0, it, 0, it.size) }.size)
    }

    @Test fun lasPartesLeidasDeAPocoDanLoMismoQueEntero() {
        val file = res("pistas-al-final.mkv")
        val patches = plan(file)!!
        val whole = file.copyOf().also { MkvTracksFix.apply(patches, 0, it, 0, it.size) }
        val pieces = ByteArray(file.size)
        var pos = 0
        while (pos < file.size) {
            val n = minOf(777, file.size - pos)
            val chunk = file.copyOfRange(pos, pos + n)
            MkvTracksFix.apply(patches, pos.toLong(), chunk, 0, n)
            System.arraycopy(chunk, 0, pieces, pos, n)
            pos += n
        }
        assertArrayEquals(whole, pieces)
    }

    // El índice y la lista de pistas se bajan de UNA vez desde el índice (el primero de los dos al final)
    @Test fun elFinalSeBajaDeUnaVez() {
        val file = res("pistas-al-final.mkv")
        val at = MkvTracksFix.tailStart(file.copyOf(65_536.coerceAtMost(file.size)))
        assertNotNull(at)
        val cues = (0 until file.size - 4).last { file[it] == 0x1C.toByte() && file[it + 1] == 0x53.toByte() && file[it + 2] == 0xBB.toByte() && file[it + 3] == 0x6B.toByte() }
        assertEquals(cues.toLong(), at)
    }

    @Test fun unMkvNormalNoSeToca() {
        val file = res("normal.mkv")
        assertNull(plan(file))
        assertTrue(tracksEndAt(file) in 0..firstCluster(file).toLong())
    }

    // 05-12 (Xiaomi TV: «Santa Cláusula» de Telegram nunca partía): el lector de MKV pide de a pocos bytes; lo guardado
    // en memoria al abrir (comienzo / índice del final) sale de ahí, de a 64 KB, con los parches encima, sin pedirle nada
    // a Telegram (aquí TDLib no está encendido: si el lector fuera a Telegram, fallaría)
    @Test fun telegramLeeLoGuardadoEnMemoria() {
        val file = res("pistas-al-final.mkv")
        val patches = plan(file)!!
        val f = Telegram.FileInfo(1, 1, listOf(Telegram.Part(7, file.size.toLong())), "video/x-matroska", "prueba.mkv")
        f.fixTried = true; f.patches = patches; f.tail = file; f.tailAt = 0
        var at = -1L
        var input: DefaultExtractorInput? = null
        val output = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
            override fun endTracks() { if (at < 0) at = input!!.position }
            override fun seekMap(seekMap: SeekMap) {}
        }
        val ex = MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, 0)
        ex.init(output)
        val holder = PositionHolder()
        fun open(pos: Long): DefaultExtractorInput {
            val ds = Telegram.DataSource(f)
            val len = ds.open(DataSpec.Builder().setUri(Uri.parse("tg://1/1")).setPosition(pos).build())
            return DefaultExtractorInput(ds, pos, pos + len)
        }
        input = open(0)
        var ended = false
        for (i in 0 until 100_000) {
            when (ex.read(input!!, holder)) {
                Extractor.RESULT_SEEK -> input = open(holder.position)
                Extractor.RESULT_END_OF_INPUT -> { ended = true; break }
            }
        }
        assertTrue(ended)
        assertTrue("terminó en $at", at in 0..firstCluster(file).toLong())
        // Y lo leído es lo mismo que el archivo con los parches
        val ds = Telegram.DataSource(f)
        ds.open(DataSpec.Builder().setUri(Uri.parse("tg://1/1")).setPosition(0).build())
        val got = ByteArray(file.size); var p = 0
        while (p < file.size) { val n = ds.read(got, p, minOf(3, file.size - p)); assertTrue(n > 0); p += n }
        assertArrayEquals(file.copyOf().also { MkvTracksFix.apply(patches, 0, it, 0, it.size) }, got)
    }

    @Test fun algoQueNoEsMkvNoSeToca() {
        val notMkv = ByteArray(5000) { (it % 7).toByte() }
        assertNull(MkvTracksFix.plan(notMkv, 5000) { _, _ -> null })
    }

    /** 23-12: comienzo real de «Los padrinos mágicos» (subido cortado: dice 683 MB y en Telegram hay 569): la entrada del
     *  índice (Cues, en 683 MB) se ve como relleno; la del resto (Info, Tracks, Tags) sigue igual */
    @org.junit.Test
    fun archivoCortadoNoBuscaElIndice() {
        val head = res("cortado-inicio.bin")
        val cut = MkvTracksFix.beyondEnd(head, 569_638_912L)!!
        org.junit.Assert.assertEquals(1, cut.size)
        val buf = head.copyOf()
        MkvTracksFix.apply(cut, 0, buf, 0, buf.size)
        org.junit.Assert.assertEquals(0xEC.toByte(), buf[cut[0].at.toInt()]) // ahora es relleno
        org.junit.Assert.assertFalse(buf.copyOfRange(52, 123).toList().windowed(4).any { it == listOf(0x1C, 0x53, 0xBB, 0x6B).map(Int::toByte) })
        // completo no se toca
        org.junit.Assert.assertNull(MkvTracksFix.beyondEnd(head, 690_000_000L))
    }
}
