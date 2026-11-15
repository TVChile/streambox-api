package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import android.widget.ImageView

// Logo de la pantalla de carga con una luz suave que lo cruza (1.9.155, demo «B + C» elegida por el usuario 15-11).
// `sheen` va de 0 a 1 (dónde está la luz; menos de 0 = sin luz). La luz solo cae sobre el logo: se dibuja el logo otra
// vez, recortado a una franja diagonal con degradado (DST_IN), encima del logo normal. 0 peticiones.
class SheenImageView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : ImageView(ctx, attrs) {
    var sheen = -1f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Cuánta luz suma en el centro de la franja (0..1) */
    var sheenAmount = 0.35f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (sheen < 0f || drawable == null || width == 0) return
        val w = width.toFloat(); val h = height.toFloat()
        val half = w * 0.14f // ancho de la franja (como en la demo)
        val pos = -0.5f * w + sheen * 2f * w
        val save = canvas.saveLayer(0f, 0f, w, h, null)
        super.onDraw(canvas)
        val a = (255 * sheenAmount).toInt().coerceIn(0, 255)
        paint.shader = LinearGradient(pos - half, -h * 0.35f * 0.5f, pos + half, h * 0.35f * 0.5f,
            intArrayOf(0x00FFFFFF, (a shl 24) or 0xFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        canvas.restoreToCount(save)
    }
}
