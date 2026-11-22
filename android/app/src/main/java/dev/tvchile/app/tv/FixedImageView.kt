package dev.tvchile.app.tv

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import android.widget.ImageView

/**
 * Imagen de tamaño fijo que, al cambiar de imagen, NO hace recalcular la pantalla entera (1.9.277, optimización extrema).
 * Un ImageView normal pide «volver a medir todo» (requestLayout) cada vez que le llega una imagen de otro tamaño: con
 * cada póster que carga al navegar, Android volvía a medir y ubicar la tarjeta, la fila, todas las filas y la pantalla.
 * Si la vista ya tiene su tamaño y no depende de la imagen (no es wrap_content), con repintarla basta: el ImageView ya
 * acomoda la imagen a su tamaño (configureBounds) al recibirla. Se ve exactamente igual. Se usa en los pósters, «Continuar
 * viendo», los episodios y los logos de la guía de En vivo.
 */
class FixedImageView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null, def: Int = 0) : ImageView(ctx, attrs, def) {
    private var inSet = false

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        inSet = true
        try { super.setImageDrawable(drawable) } finally { inSet = false }
    }

    override fun requestLayout() {
        if (inSet && fixed()) return
        super.requestLayout()
    }

    private fun fixed(): Boolean {
        val lp = layoutParams ?: return false
        return isLaidOut && width > 0 && height > 0 && !isLayoutRequested &&
            lp.width != ViewGroup.LayoutParams.WRAP_CONTENT && lp.height != ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
