package dev.tvchile.app

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import dev.tvchile.app.tv.Api
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 07-12: logos en SVG (Breaking Bad). La app los reconoce y los dibuja; los de TMDB además se piden como PNG
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SvgDecoderTest {
    private val svg = """<?xml version="1.0"?><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 100"><rect x="0" y="0" width="200" height="100" fill="#ffffff"/></svg>"""

    @Test fun reconoceUnSvg() {
        val b = svg.toByteArray()
        assertTrue(SvgDecoder.isSvg(b, b.size))
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        assertFalse(SvgDecoder.isSvg(png, png.size))
    }

    @Test fun loDibujaConSuForma() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val d = SvgDecoder(Glide.get(ctx).bitmapPool)
        val r = d.decode(svg.byteInputStream(), 600, com.bumptech.glide.request.target.Target.SIZE_ORIGINAL, com.bumptech.glide.load.Options())
        assertNotNull(r)
        val bmp: Bitmap = r!!.get()
        assertEquals(600, bmp.width)
        assertEquals(150, bmp.height)
    }

    @Test fun losDeTmdbComoPng() {
        assertEquals("https://image.tmdb.org/t/p/w500/a.png", Api.pngLogo("https://image.tmdb.org/t/p/w500/a.svg"))
        assertEquals("https://otro.cl/a.svg", Api.pngLogo("https://otro.cl/a.svg"))
    }
}
