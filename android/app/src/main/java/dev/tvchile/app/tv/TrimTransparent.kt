package dev.tvchile.app.tv

import android.graphics.Bitmap
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import java.security.MessageDigest

// Recorta el borde transparente de una imagen (logos blancos PNG; 1.9.104, pedido del usuario): muchos logos traen
// margen transparente a los lados y así no empezaban alineados con el título de abajo (p. ej. el 13). Se busca el
// rectángulo con píxeles visibles (alfa > 16) y se deja solo eso. Los logos son chicos (≤ 160 px de alto): es rápido.
class TrimTransparent : BitmapTransformation() {
    override fun transform(pool: BitmapPool, toTransform: Bitmap, outWidth: Int, outHeight: Int): Bitmap = trimTransparent(toTransform)

    override fun updateDiskCacheKey(messageDigest: MessageDigest) { messageDigest.update(ID) }
    override fun equals(other: Any?) = other is TrimTransparent
    override fun hashCode() = ID_STR.hashCode()

    private companion object {
        const val ID_STR = "dev.tvchile.app.tv.TrimTransparent.1"
        val ID = ID_STR.toByteArray()
    }
}

// El mismo recorte sin Glide (lo usa WhiteLogos para guardar el logo ya recortado en el equipo)
fun trimTransparent(toTransform: Bitmap): Bitmap {
    val w = toTransform.width; val h = toTransform.height
    if (!toTransform.hasAlpha() || w <= 0 || h <= 0) return toTransform
    val px = IntArray(w * h)
    toTransform.getPixels(px, 0, w, 0, 0, w, h)
    var l = w; var t = h; var r = -1; var b = -1
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
            if ((px[row + x] ushr 24) > 16) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
        }
    }
    if (r < 0 || (l == 0 && t == 0 && r == w - 1 && b == h - 1)) return toTransform
    return Bitmap.createBitmap(toTransform, l, t, r - l + 1, b - t + 1)
}
