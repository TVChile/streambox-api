package dev.tvchile.app.tv

import android.graphics.Bitmap
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import com.bumptech.glide.load.resource.bitmap.FitCenter
import com.bumptech.glide.load.resource.bitmap.TransformationUtils
import java.security.MessageDigest

// Redondea las esquinas de los logos de los canales (pedido del usuario, 06-11, 1.9.83: "redondear los logos por
// defecto, quizá unos 30 px"). El radio es proporcional al logo (25 % de su lado corto), así se ve igual en todos los
// tamaños: en la franja de la TV (logo de ~118 px) da ~30 px. Se aplica después de ajustar el tamaño (FitCenter), al
// bitmap ya chico: no gasta casi nada y Glide lo guarda en caché así.
// Nota: si el logo es un PNG con bordes transparentes, el redondeo cae en esa zona transparente y no se nota.
class RoundLogo(private val ratio: Float = 0.25f) : BitmapTransformation() {
    override fun transform(pool: BitmapPool, toTransform: Bitmap, outWidth: Int, outHeight: Int): Bitmap {
        val r = (minOf(toTransform.width, toTransform.height) * ratio).toInt().coerceAtLeast(1)
        return TransformationUtils.roundedCorners(pool, toTransform, r)
    }

    override fun updateDiskCacheKey(messageDigest: MessageDigest) {
        messageDigest.update("dev.tvchile.RoundLogo:$ratio".toByteArray())
    }

    override fun equals(other: Any?) = other is RoundLogo && other.ratio == ratio
    override fun hashCode() = "dev.tvchile.RoundLogo:$ratio".hashCode()
}

// Transformaciones del logo de un canal: ajuste (fit) + esquinas redondeadas, salvo que en /tv se haya marcado
// "No redondear el logo" (logoFlat, pedido del usuario, 06-11): entonces el logo va entero, sin recortar ni redondear.
fun logoTx(ch: Api.Channel, fit: BitmapTransformation = FitCenter()): Array<BitmapTransformation> =
    if (ch.logoFlat) arrayOf(FitCenter()) else arrayOf(fit, RoundLogo())
