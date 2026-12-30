package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.widget.FrameLayout
import kotlin.math.roundToInt

/**
 * Imagen de un título del banner con sus degradados, ya mezclada en una sola sin transparencia (30-12; lo mismo que la
 * ficha, DetailBackLayer). El apagado y el corrimiento van en ese mismo dibujo: un cuadro del deslizamiento es pegar una
 * imagen. Mientras no está armada, dibuja las vistas de adentro como siempre.
 */
class BannerArt @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    private var art: Bitmap? = null
    private var shift = 0f
    private var dark = 0
    private val dst = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init { setWillNotDraw(false) }

    fun show(b: Bitmap) { art = b; invalidate() }
    fun clear() { if (art != null) { art = null; invalidate() } }

    /** [x]: corrimiento de la imagen dentro de su tarjeta; [dim]: 0 normal, 1 negro. */
    fun pose(x: Float, dim: Float) {
        val d = (dim * 255).roundToInt().coerceIn(0, 255)
        if (x == shift && d == dark) return
        if (d != dark) { val k = 255 - d; paint.colorFilter = if (d == 0) null else LightingColorFilter(Color.rgb(k, k, k), 0) }
        shift = x; dark = d
        invalidate()
    }

    override fun draw(c: Canvas) {
        val b = art
        if (b != null) { dst.set(shift, 0f, shift + width, height.toFloat()); c.drawBitmap(b, null, dst, paint); edge(c); return }
        c.save(); c.translate(shift, 0f); super.draw(c); c.restore()
        if (dark > 0) c.drawColor(dark shl 24)
        edge(c)
    }

    // La tarjeta que se va termina en negro suave por la derecha: sin eso se veía un corte recto contra la que entra
    private val soft = SoftScrim.soft(1.0)
    private fun edge(c: Canvas) {
        if (shift <= 0f || width == 0) return
        val w = (width * 0.2f).toInt()
        soft.alpha = (shift / width * 6000).toInt().coerceIn(0, 255)
        soft.setBounds(0, 0, w, height)
        c.save(); c.translate(width.toFloat(), 0f); c.scale(-1f, 1f); soft.draw(c); c.restore()
    }

    companion object {
        const val SCRIM_L = 0.87f
        const val SCRIM_B = 0.52f

        fun bake(src: Bitmap, viewW: Int, viewH: Int): Bitmap? = runCatching {
            if (viewW <= 1 || viewH <= 1) return null
            // Una imagen que vive en la tarjeta gráfica no se puede dibujar aquí: se copia
            val s = if (Build.VERSION.SDK_INT >= 26 && src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
            val k = maxOf(viewW.toFloat() / s.width, viewH.toFloat() / s.height)
            val cw = (viewW / k).roundToInt().coerceIn(1, s.width); val ch = (viewH / k).roundToInt().coerceIn(1, s.height)
            val x = (s.width - cw) / 2; val y = ((s.height - ch) * BiasImageView.TOP).roundToInt()
            val w = minOf(cw, viewW); val h = minOf(ch, viewH)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(out).apply {
                drawColor(Color.BLACK)
                drawBitmap(s, Rect(x, y, x + cw, y + ch), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                SoftScrim.soft(1.7).apply { setBounds(0, 0, (w * SCRIM_L).toInt(), h) }.draw(this)
                SoftScrim.soft(1.0, up = true).apply { setBounds(0, h - (h * SCRIM_B).toInt(), w, h) }.draw(this)
            }
            out.setHasAlpha(false) // sin transparencia: la tarjeta gráfica la pega sin mezclar
            out.prepareToDraw()
            out
        }.getOrNull()
    }
}
