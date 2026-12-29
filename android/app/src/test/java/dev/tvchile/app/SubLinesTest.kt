package dev.tvchile.app

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.webvtt.WebvttParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SubLinesTest {
    private fun at(vtt: String): List<Cue> {
        var out = emptyList<Cue>()
        val b = vtt.toByteArray()
        WebvttParser().parse(b, 0, b.size, SubtitleParser.OutputOptions.allCues()) { if (it.cues.size > out.size) out = it.cues }
        return out
    }
    private fun text(vtt: String) = SubLines.join(at(vtt)).map { it.text.toString() }

    @Test fun dosLineasConAlturaSalenJuntasYEnOrden() {
        val a = "00:01.000 --> 00:03.000 position:50%,middle align:middle size:80% line:84.66%\nKings came from all"
        val b = "00:01.000 --> 00:03.000 position:50%,middle align:middle size:80% line:90%\naround to offer gifts."
        val want = listOf("Kings came from all\naround to offer gifts.")
        assertEquals(want, text("WEBVTT\n\n$a\n\n$b\n"))
        assertEquals(want, text("WEBVTT\n\n$b\n\n$a\n")) // aunque el archivo traiga primero la de abajo
    }
    @Test fun sinAlturaQuedanEnElOrdenDelArchivo() =
        assertEquals(listOf("Uno\nDos"), text("WEBVTT\n\n00:01.000 --> 00:03.000\nUno\n\n00:01.000 --> 00:03.000\nDos\n"))
    @Test fun unaSolaYRepetida() {
        assertEquals(listOf("Hola\nmundo"), text("WEBVTT\n\n00:01.000 --> 00:03.000 line:80%\nHola\nmundo\n"))
        assertEquals(listOf("Hola"), text("WEBVTT\n\n00:01.000 --> 00:03.000 line:80%\nHola\n\n00:01.000 --> 00:03.000 line:90%\nHola\n"))
        assertEquals(0, SubLines.join(emptyList()).size)
    }
}
