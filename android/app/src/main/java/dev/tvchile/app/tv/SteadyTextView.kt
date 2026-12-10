package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.ViewGroup
import android.widget.TextView

/**
 * Texto de una línea cuyo tamaño no depende de lo que dice (ancho fijo o «match_parent»): al pasar a negrita y volver
 * NO pide recalcular la pantalla entera (10-12, «sigue faltando fluidez en TV box lentas»). En la guía de En vivo el
 * programa del canal marcado va en negrita: cada flecha cambiaba la letra de dos filas y cada cambio de letra hacía que
 * Android volviera a acomodar TODA la lista (onLayoutChildren) en el cuadro siguiente. La negrita tiene el mismo alto de
 * línea, así que con volver a dibujar basta: el texto se rearma solo al dibujarse (TextView.onDraw → assumeLayout).
 * Se ve exactamente igual.
 */
class SteadyTextView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null, def: Int = android.R.attr.textViewStyle) : TextView(ctx, attrs, def) {
    private var inFace = false

    override fun setTypeface(tf: Typeface?, style: Int) {
        inFace = true
        try { super.setTypeface(tf, style) } finally { inFace = false }
    }

    override fun requestLayout() {
        if (inFace && steady()) { invalidate(); return }
        super.requestLayout()
    }

    private fun steady(): Boolean {
        val lp = layoutParams ?: return false
        return isLaidOut && width > 0 && !isLayoutRequested && maxLines == 1 && lp.width != ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
