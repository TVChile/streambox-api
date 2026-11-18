package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

// Esqueleto de carga de la ficha (1.9.214, pedido del usuario: «en lugar de un loading al tardar abrir la ficha,
// algo como skeleton loading»). Dibuja bloques grises redondeados donde van el logo, las etiquetas, los géneros, la
// sinopsis, los botones y las pestañas, con un brillo suave que los cruza. Un solo View (sin vistas hijas) y una
// animación barata (solo mueve el degradado); se detiene al ocultarse. 0 peticiones.
class SkeletonView(ctx: Context) : View(ctx) {
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x0FFFFFFF } // apenas visible (pedido del usuario: «más sutil, premium»)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private var shift = 0f
    private val rects = ArrayList<Pair<RectF, Float>>() // bloque y su radio
    private val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2600; repeatCount = android.animation.ValueAnimator.INFINITE
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { shift = it.animatedValue as Float; invalidate() }
    }

    /** Bloques en px (izquierda, arriba, ancho, alto, radio). */
    fun setBlocks(list: List<FloatArray>) {
        rects.clear()
        for (b in list) rects += RectF(b[0], b[1], b[0] + b[2], b[1] + b[3]) to b[4]
        invalidate()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (visibility == VISIBLE) anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) { if (!anim.isStarted) anim.start() } else anim.cancel()
    }

    override fun onDraw(c: Canvas) {
        if (rects.isEmpty()) return
        val w = width.toFloat().coerceAtLeast(1f)
        val band = w * 0.6f
        shine.shader = LinearGradient(0f, 0f, band, 0f, intArrayOf(0x00FFFFFF, 0x0CFFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        m.setTranslate(-band + (w + band) * shift, 0f)
        shine.shader.setLocalMatrix(m)
        for ((r, rad) in rects) { c.drawRoundRect(r, rad, rad, base); c.drawRoundRect(r, rad, rad, shine) }
    }
}
