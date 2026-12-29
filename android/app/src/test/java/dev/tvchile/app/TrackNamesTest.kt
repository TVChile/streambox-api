package dev.tvchile.app

import androidx.media3.common.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrackNamesTest {
    private fun f(lang: String, label: String) = Format.Builder().setLanguage(lang).setLabel(label).build()

    @Test fun pistaVaciaDeMedia3NoSeLista() {
        fun g(f: Format) = androidx.media3.common.Tracks.Group(androidx.media3.common.TrackGroup(f), false, intArrayOf(4), booleanArrayOf(false))
        assertFalse(TrackNames.isText(g(Format.Builder().setSampleMimeType("application/cea-608").build())))
        assertTrue(TrackNames.isText(g(Format.Builder().setSampleMimeType("application/cea-608").setLanguage("en").build())))
        assertTrue(TrackNames.isText(g(Format.Builder().setSampleMimeType("text/vtt").build())))
    }

    @Test fun codigos() {
        assertEquals("en", TrackNames.code("en.[cc]"))
        assertEquals("en-gb", TrackNames.code("en-gb.[cc]"))
        assertEquals("id", TrackNames.code("ms-ind"))
        assertEquals("es", TrackNames.code("es"))
    }

    @Test fun elSpanishASecasDeNetmirrorEsElLatino() {
        assertTrue(TrackNames.isEuropean(f("es-ES", "European Spanish")))
        assertFalse(TrackNames.isEuropean(f("es", "Spanish")))
        assertEquals("Latinoamérica", TrackNames.subRegion("es", "es spanish", true))
        assertEquals("España", TrackNames.subRegion("es", "es-es european spanish", true))
        assertEquals(null, TrackNames.subRegion("es", "es spanish", false))
        assertEquals("tradicional", TrackNames.subRegion("zh", "zh-hant chinese (traditional)", false))
    }

    @Test fun espanolPrimero() {
        val l = listOf("Árabe", "Inglés · CC", "Español (España)", "Checo", null, "Español (Latinoamérica)")
        assertEquals(listOf("Español (Latinoamérica)", "Español (España)", "Inglés · CC", "Árabe", "Checo", null),
            l.sortedWith(compareBy({ TrackNames.order(it) }, { TrackNames.sortKey(it) })))
    }
}
