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
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.tvchile.app.R
import kotlin.math.roundToInt

// Piezas livianas de la ficha de la TV (30-12, 1.9.577; el usuario: «que moverse por la ficha prácticamente no consuma
// gráfica, sin cambiar funcionalidad ni diseño»). En la TV Entel casi todo el tiempo de cada cuadro de la ficha era de la
// tarjeta gráfica: mezclaba varias capas del tamaño de la pantalla. Se ve igual; solo cambia cómo se dibuja.

/**
 * Fondo de la ficha con sus degradados. Apenas llega la imagen se arma UNA vez, fuera del hilo de la pantalla, una sola
 * imagen SIN transparencia con todo ya mezclado (fondo + los dos degradados), del tamaño de la imagen que llegó. Desde ahí
 * cada cuadro es pegar esa imagen, sin mezclar nada. El oscurecido al pasar a los episodios ([dark]) va en ese mismo
 * dibujo (multiplicar los colores da lo mismo que un negro translúcido encima). Mientras no está armada, como siempre.
 */
class DetailBackLayer @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    private var baked: Bitmap? = null
    private val dst = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init { setWillNotDraw(false) }

    /** 0 = normal; 0,78 = como con un negro del 78 % encima. */
    var dark = 0f
        set(v) {
            if (field == v) return
            field = v
            val k = ((1f - v) * 255).roundToInt().coerceIn(0, 255)
            paint.colorFilter = if (k == 255) null else LightingColorFilter(Color.rgb(k, k, k), 0)
            invalidate()
        }

    val isBaked get() = baked != null

    fun show(b: Bitmap) { baked = b; setLayerType(View.LAYER_TYPE_NONE, null); invalidate() }

    fun clear() {
        if (baked == null) return
        baked = null; TvSidebar.composeLayer(this); invalidate()
    }

    override fun draw(canvas: Canvas) {
        val b = baked
        if (b != null) { dst.set(0f, 0f, width.toFloat(), height.toFloat()); canvas.drawBitmap(b, null, dst, paint); return }
        super.draw(canvas)
        if (dark > 0f) canvas.drawColor((dark * 255).roundToInt() shl 24)
    }

    companion object {
        /** Lo mismo que dibuja la vista (centerCrop + degradado izquierdo al 95 % del ancho + el de abajo), en una imagen. */
        fun bake(ctx: Context, src: Bitmap, viewW: Int, viewH: Int): Bitmap? = runCatching {
            if (viewW <= 0 || viewH <= 0) return null
            // Una imagen que vive en la tarjeta gráfica no se puede dibujar aquí: se copia
            val s = if (Build.VERSION.SDK_INT >= 26 && src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
            val k = maxOf(viewW.toFloat() / s.width, viewH.toFloat() / s.height) // centerCrop
            val cw = (viewW / k).roundToInt().coerceIn(1, s.width); val ch = (viewH / k).roundToInt().coerceIn(1, s.height)
            val x = (s.width - cw) / 2; val y = (s.height - ch) / 2
            val w = minOf(cw, viewW); val h = minOf(ch, viewH)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(out).apply {
                drawColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.nv_bg))
                drawBitmap(s, Rect(x, y, x + cw, y + ch), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                leftScrim().apply { setBounds(0, 0, (LEFT * w).toInt(), h) }.draw(this)
                androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.pm_scrim_bottom_detail)!!.mutate().apply { setBounds(0, 0, w, h) }.draw(this)
            }
            out.setHasAlpha(false) // sin transparencia: la tarjeta gráfica la pega sin mezclar
            out.prepareToDraw()
            out
        }.getOrNull()

        /** Hasta dónde llega el degradado de la izquierda (parte del ancho) y su forma (14-12: 68 % de negro desde el borde). */
        const val LEFT = 0.95f
        fun leftScrim() = SoftScrim.create(top = 0.68, edge = 0.0)
    }
}

/**
 * Columna que se funde pieza por pieza: la transparencia va a cada texto y botón en vez de a una capa aparte del tamaño
 * de la pantalla (~8 MB que se armaban y se mezclaban enteros en cada cuadro al abrir la ficha y al bajar o subir de nivel).
 * Como las piezas no se montan unas sobre otras, se ve igual.
 */
class DetailColumn @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : LinearLayout(ctx, attrs) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        // Los textos con sombra, el logo y las rayas se funden directo; los que tienen algo dibujado debajo de la letra
        // (etiquetas, botones, barra de avance) usan una capa de su propio tamaño (chica)
        if (Build.VERSION.SDK_INT >= 24) for (i in 0 until childCount) getChildAt(i).let { c ->
            if (c !is android.view.ViewGroup && c.id != R.id.meta) c.forceHasOverlappingRendering(false)
        }
    }
    override fun onSetAlpha(alpha: Int): Boolean {
        val a = alpha / 255f
        for (i in 0 until childCount) getChildAt(i).let { if (it.alpha != a) it.alpha = a }
        return true
    }
}
