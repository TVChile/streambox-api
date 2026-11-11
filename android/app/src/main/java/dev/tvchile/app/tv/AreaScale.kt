package dev.tvchile.app.tv

import android.graphics.Bitmap

// Achica una imagen promediando TODOS los píxeles que caen en cada píxel nuevo (como el navegador), no solo los 4 más
// cercanos (11-11, pedido del usuario con foto: el logo blanco de Sony Cine se veía «cortado»). El logo guardado mide
// 160 px de alto y en la TV se dibuja a ~50: Android lo achicaba de golpe con filtro bilineal, que con un factor de 3
// salta píxeles, y las líneas finas (el marco de 2 px del logo) desaparecían a la derecha y abajo pero no a la
// izquierda ni arriba. Promediando, el marco queda igual de visible por los cuatro lados. Es chico (≤ 640x160): rápido.
object AreaScale {
    // px: ARGB sin premultiplicar (lo que da getPixels). Se promedia con alfa premultiplicado (los bordes transparentes
    // no ensucian el color).
    fun scale(px: IntArray, w: Int, h: Int, tw: Int, th: Int): IntArray {
        val out = IntArray(tw * th)
        val sx = w.toDouble() / tw; val sy = h.toDouble() / th
        for (oy in 0 until th) {
            val y0 = oy * sy; val y1 = y0 + sy
            for (ox in 0 until tw) {
                val x0 = ox * sx; val x1 = x0 + sx
                var a = 0.0; var r = 0.0; var g = 0.0; var b = 0.0; var area = 0.0
                var y = y0.toInt()
                while (y < y1 && y < h) {
                    val wy = minOf(y1, y + 1.0) - maxOf(y0, y.toDouble())
                    var x = x0.toInt()
                    while (x < x1 && x < w) {
                        val k = wy * (minOf(x1, x + 1.0) - maxOf(x0, x.toDouble()))
                        val p = px[y * w + x]
                        val pa = (p ushr 24) / 255.0
                        a += pa * k; r += ((p shr 16) and 0xFF) * pa * k; g += ((p shr 8) and 0xFF) * pa * k; b += (p and 0xFF) * pa * k
                        area += k; x++
                    }
                    y++
                }
                if (area <= 0 || a <= 0) continue
                val ia = (a / area * 255 + 0.5).toInt().coerceIn(0, 255)
                val c = { v: Double -> (v / a + 0.5).toInt().coerceIn(0, 255) }
                out[oy * tw + ox] = (ia shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
            }
        }
        return out
    }

    // La imagen achicada para que quepa en maxW x maxH (sin agrandar nunca); la misma si ya cabe
    fun fit(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
        val w = src.width; val h = src.height
        if (w <= 0 || h <= 0 || maxW <= 0 || maxH <= 0) return src
        val k = minOf(maxW.toDouble() / w, maxH.toDouble() / h)
        if (k >= 1) return src
        val tw = maxOf(1, (w * k + 0.5).toInt()); val th = maxOf(1, (h * k + 0.5).toInt())
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        return Bitmap.createBitmap(scale(px, w, h, tw, th), tw, th, Bitmap.Config.ARGB_8888)
    }
}
