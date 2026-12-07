package dev.tvchile.app.phone

import android.graphics.Bitmap
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import java.security.MessageDigest

/**
 * 07-12 (el usuario con foto del celular: «no me gusta el degradado de fondo de los canales»): el fondo de la carga
 * de canales en pantalla completa se leía a 48x27 y al estirarlo a toda la pantalla se veían bloques y manchas. Ahora
 * va como en la TV (1.9.155): 150x84 en color completo y suavizado parejo (3x3, dos pasadas), así se estira limpio.
 * Se aplica sobre la imagen ya achicada (override 150x84): trabajo mínimo, en el hilo de Glide.
 */
class SoftBlur : BitmapTransformation() {
    override fun transform(pool: BitmapPool, toTransform: Bitmap, outWidth: Int, outHeight: Int): Bitmap {
        val w = toTransform.width; val h = toTransform.height
        if (w < 3 || h < 3) return toTransform
        val px = IntArray(w * h)
        toTransform.getPixels(px, 0, w, 0, 0, w, h)
        repeat(2) { box(px, w, h) }
        val out = pool.get(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    private fun box(px: IntArray, w: Int, h: Int) {
        val src = px.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0; var n = 0
            for (dy in -1..1) { val yy = y + dy; if (yy < 0 || yy >= h) continue
                for (dx in -1..1) { val xx = x + dx; if (xx < 0 || xx >= w) continue
                    val p = src[yy * w + xx]; r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++ } }
            px[y * w + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
    }

    override fun equals(other: Any?) = other is SoftBlur
    override fun hashCode() = ID.hashCode()
    override fun updateDiskCacheKey(messageDigest: MessageDigest) { messageDigest.update(ID.toByteArray()) }
    private companion object { const val ID = "dev.tvchile.app.phone.SoftBlur.1" }
}
