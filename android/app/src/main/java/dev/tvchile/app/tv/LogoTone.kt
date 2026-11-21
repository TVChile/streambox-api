package dev.tvchile.app.tv

import android.graphics.Bitmap
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import java.security.MessageDigest

// Logos oscuros (1.9.247, pedido del usuario con foto de «El club del pie izquierdo»: el logo era negro y no se veía
// sobre el fondo oscuro; eligió la opción A). La API elige el logo que se ve y, si TODOS los del título son oscuros, lo
// marca (`logoDark`): entonces la app lo aclara: lo negro y gris oscuro pasa a blanco y gris claro (se invierte el
// brillo); los colores se quedan (el rojo de «CLUB» sigue rojo) y un color muy oscuro se aclara un poco. La
// transparencia y los bordes suaves no cambian. 0 peticiones.
object LogoTone {
    fun whiten(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        if (w <= 0 || h <= 0) return src
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) px[i] = light(px[i])
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun mix(c: Int) = (c + (255 - c) * 0.55).toInt()

    internal fun light(p: Int): Int {
        val a = p ushr 24
        if (a == 0) return p
        val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
        val lum = 0.299 * r + 0.587 * g + 0.114 * b
        val sat = maxOf(r, g, b) - minOf(r, g, b)
        return when {
            // Negro o gris (poco color) y oscuro: se invierte el brillo (negro → blanco, gris oscuro → gris claro)
            sat < 60 && lum < 128 -> { val v = (255 - lum).toInt().coerceIn(0, 255); (a shl 24) or (v shl 16) or (v shl 8) or v }
            // Color muy oscuro (azul marino, rojo oscuro): se mezcla con blanco para que se vea
            lum < 55 -> (a shl 24) or (mix(r) shl 16) or (mix(g) shl 8) or mix(b)
            else -> p
        }
    }
}

/** Lo mismo como paso de Glide (ficha, portada del Catálogo, ficha del celular). */
class WhitenLogo : BitmapTransformation() {
    override fun transform(pool: BitmapPool, toTransform: Bitmap, outWidth: Int, outHeight: Int): Bitmap = LogoTone.whiten(toTransform)
    override fun updateDiskCacheKey(messageDigest: MessageDigest) { messageDigest.update(ID) }
    override fun equals(other: Any?) = other is WhitenLogo
    override fun hashCode() = ID_STR.hashCode()
    private companion object {
        const val ID_STR = "dev.tvchile.app.tv.WhitenLogo.1"
        val ID = ID_STR.toByteArray()
    }
}
