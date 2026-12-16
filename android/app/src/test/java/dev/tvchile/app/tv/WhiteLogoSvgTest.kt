package dev.tvchile.app.tv

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.view.ViewGroup
import android.widget.ImageView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

// Logos blancos en vector (07-12, «se ven borrosos»): con el SVG guardado, el logo se dibuja al tamaño en que se ve
// (aquí 290 px de alto, como la pantalla de carga) y no estirado desde el PNG de 160 px. Desde el 16-12, de fondo.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WhiteLogoSvgTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun seDibujaAlTamanoQueSeVe() {
        val svg = javaClass.classLoader!!.getResourceAsStream("wlogo/tvn.svg")!!.readBytes()
        File(ctx.filesDir, "wlogo").apply { mkdirs() }.resolve("15_777.svg").writeBytes(svg)
        val ch = Api.Channel(15, "TVN", "General", "https://x/tvn.m3u8", null, whiteLogo = "http://127.0.0.1:9/v1/live/wlogo/15?v=777",
            whiteLogoSvg = "http://127.0.0.1:9/v1/live/wsvg/15?v=777")
        val iv = ImageView(ctx).apply { layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 290); maxWidth = 2000 }
        WhiteLogos.show(iv, ch)
        // 16-12: el vector se lee y se dibuja de fondo (nunca en el hilo de la pantalla) y se pone al terminar
        val end = System.currentTimeMillis() + 10_000
        while (iv.drawable == null && System.currentTimeMillis() < end) { Thread.sleep(20); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        val b = (iv.drawable as BitmapDrawable).bitmap
        assertEquals(290, b.height)
        // La forma del dibujo (121 x 51,75 en el viewBox)
        assertEquals(678f, b.width.toFloat(), 3f)
        var white = 0
        for (y in 0 until b.height step 3) for (x in 0 until b.width step 3) if ((b.getPixel(x, y) ushr 24) > 200) white++
        assertTrue("el logo se dibujó ($white)", white > 2000)
        // Borde nítido: casi no hay puntos a medias (el PNG estirado deja una franja borrosa de ~2 px)
        var half = 0
        for (y in 0 until b.height) for (x in 0 until b.width) { val a = b.getPixel(x, y) ushr 24; if (a in 40..215) half++ }
        assertTrue("borde nítido ($half)", half < b.width * 6)
    }
}
