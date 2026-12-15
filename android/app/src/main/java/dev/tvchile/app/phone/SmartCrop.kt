package dev.tvchile.app.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import com.bumptech.glide.load.resource.bitmap.TransformationUtils
import java.security.MessageDigest

/**
 * Recorte que busca lo importante (15-12, el usuario con foto de «The Fox and the Hound» en la portada del celular:
 * «el elemento principal de la imagen queda fuera»). Cuando la imagen es más ancha que el recuadro (un fondo 16:9 en
 * la portada o la ficha, que son altas), en vez de recortar siempre al centro se mira la imagen en chico (96 px de
 * ancho), se mide cuánto detalle tiene cada columna (bordes y variedad de tonos; el cielo, el negro y los degradados
 * casi no cuentan) y se recorta en la ventana con más detalle, con una leve preferencia por el centro. Si la imagen no
 * es más ancha que el recuadro, es el recorte al centro de siempre. Se hace una vez por imagen (Glide la guarda ya
 * recortada).
 */
class SmartCrop : BitmapTransformation() {
    override fun transform(pool: BitmapPool, src: Bitmap, outW: Int, outH: Int): Bitmap {
        if (src.width * outH <= src.height * outW * 1.04f) return TransformationUtils.centerCrop(pool, src, outW, outH)
        // Ancho de la ventana en la imagen original (mismo alto)
        val winW = src.height * outW / outH
        val left = bestLeft(src, winW)
        val scale = outH.toFloat() / src.height
        val out = pool.get(outW, outH, src.config ?: Bitmap.Config.ARGB_8888)
        out.setHasAlpha(src.hasAlpha())
        val m = Matrix().apply { setScale(scale, scale); postTranslate(-left * scale, 0f) }
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        return out
    }

    private fun bestLeft(src: Bitmap, winW: Int): Int {
        val sw = 96
        val sh = maxOf(8, sw * src.height / src.width)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val px = IntArray(sw * sh); small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== src) small.recycle()
        val lum = IntArray(px.size) { val c = px[it]; (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10 }
        // Detalle de cada columna: diferencia con el vecino de la derecha y el de abajo
        val col = DoubleArray(sw)
        for (y in 0 until sh - 1) for (x in 0 until sw - 1) {
            val i = y * sw + x
            col[x] += (Math.abs(lum[i] - lum[i + 1]) + Math.abs(lum[i] - lum[i + sw])).toDouble()
        }
        val w = (winW.toLong() * sw / src.width).toInt().coerceIn(1, sw)
        if (w >= sw) return 0
        var sum = 0.0
        for (x in 0 until w) sum += col[x]
        val total = col.sum().coerceAtLeast(1.0)
        var best = 0; var bestV = Double.NEGATIVE_INFINITY
        val center = (sw - w) / 2.0
        for (x in 0..sw - w) {
            if (x > 0) sum += col[x + w - 1] - col[x - 1]
            // Leve preferencia por el centro (a igual detalle, como antes)
            val v = sum / total - 0.08 * Math.abs(x - center) / sw
            if (v > bestV) { bestV = v; best = x }
        }
        return (best.toLong() * src.width / sw).toInt().coerceIn(0, src.width - winW)
    }

    override fun updateDiskCacheKey(md: MessageDigest) { md.update(ID) }
    override fun equals(other: Any?) = other is SmartCrop
    override fun hashCode() = ID_HASH

    private companion object {
        val ID = "dev.tvchile.app.phone.SmartCrop.1".toByteArray()
        val ID_HASH = "dev.tvchile.app.phone.SmartCrop.1".hashCode()
    }
}
