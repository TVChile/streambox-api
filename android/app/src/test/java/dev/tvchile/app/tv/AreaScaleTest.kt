package dev.tvchile.app.tv

import org.junit.Assert.assertTrue
import org.junit.Test

// Logo blanco con marco fino (Sony Cine, 11-11): al achicarlo a ~1/3 el marco debe seguir viéndose por los 4 lados
class AreaScaleTest {
    @Test fun marcoFinoSeVePorLosCuatroLados() {
        val w = 161; val h = 160; val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w)
            if (x < 2 || y < 2 || x >= w - 2 || y >= h - 2) px[y * w + x] = 0xFFFFFFFF.toInt()
        val th = 48; val tw = 48
        val out = AreaScale.scale(px, w, h, tw, th)
        fun a(x: Int, y: Int) = out[y * tw + x] ushr 24
        val izq = a(0, th / 2); val der = a(tw - 1, th / 2); val arr = a(tw / 2, 0); val abj = a(tw / 2, th - 1)
        for (v in listOf(izq, der, arr, abj)) assertTrue("borde $izq $der $arr $abj", v > 120)
        assertTrue(a(tw / 2, th / 2) == 0) // el centro sigue transparente
    }
}
