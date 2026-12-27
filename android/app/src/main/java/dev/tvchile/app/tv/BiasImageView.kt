package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.widget.ImageView
import kotlin.math.max

/** Llena el espacio como centerCrop, pero de alto deja más de la parte de arriba (ahí van las caras): banner del Catálogo. */
class BiasImageView(ctx: Context, attrs: AttributeSet? = null) : ImageView(ctx, attrs) {
    private val m = Matrix()
    init { scaleType = ScaleType.MATRIX }

    private fun fit() {
        val d = drawable ?: return
        val dw = d.intrinsicWidth; val dh = d.intrinsicHeight
        if (dw <= 0 || dh <= 0 || width == 0 || height == 0) return
        val k = max(width / dw.toFloat(), height / dh.toFloat())
        m.setScale(k, k)
        m.postTranslate((width - dw * k) / 2, (height - dh * k) * TOP)
        imageMatrix = m
    }
    override fun setImageDrawable(d: Drawable?) { super.setImageDrawable(d); fit() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); fit() }

    private companion object { const val TOP = 0.22f }
}
