package dev.tvchile.app.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import java.security.MessageDigest

/**
 * Carátula con las esquinas redondeadas YA dibujadas en la imagen (01-01-2027, el usuario: «la app está ultrapegada, lenta en
 * el catálogo; yo busco que sea extremadamente rápido, tipo Netflix»). Las filas del Catálogo van sobre negro puro: las
 * esquinas se pintan de negro UNA vez, al achicar la imagen, y desde ahí cada cuadro es pegar un rectángulo sin
 * transparencia. Antes la tarjeta gráfica recortaba con esquinas redondeadas cada carátula en cada cuadro. Se ve igual.
 * Solo donde el fondo es negro (no en la 1.ª fila, que asoma sobre la imagen del banner, ni en el «Top 10»).
 */
class BlackCorners(private val r: Int) : BitmapTransformation() {
    override fun transform(pool: BitmapPool, src: Bitmap, outWidth: Int, outHeight: Int): Bitmap {
        val w = src.width; val h = src.height
        val out = pool.get(w, h, if (src.config == Bitmap.Config.RGB_565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawBitmap(src, 0f, 0f, null)
            // Lo que queda fuera del rectángulo redondeado, en negro
            drawPath(Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(-1f, -1f, w + 1f, h + 1f, Path.Direction.CW)
                addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r.toFloat(), r.toFloat(), Path.Direction.CW)
            }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
            setBitmap(null)
        }
        out.setHasAlpha(false)
        return out
    }
    override fun equals(other: Any?) = other is BlackCorners && other.r == r
    override fun hashCode() = ID.hashCode() * 31 + r
    override fun updateDiskCacheKey(d: MessageDigest) { d.update((ID + r).toByteArray()) }

    companion object {
        private const val ID = "dev.tvchile.app.tv.BlackCorners.1"
        /** El recorte de una carátula: al centro y, con [r] > 0, las esquinas ya puestas. La MISMA receta en la tarjeta y en el
         *  adelanto (PosterAhead): si no, Glide las toma por dos imágenes distintas. */
        fun <T> crop(b: com.bumptech.glide.RequestBuilder<T>, r: Int): com.bumptech.glide.RequestBuilder<T> =
            if (r <= 0) b.centerCrop() else b.transform(com.bumptech.glide.load.resource.bitmap.CenterCrop(), BlackCorners(r))
    }
}
