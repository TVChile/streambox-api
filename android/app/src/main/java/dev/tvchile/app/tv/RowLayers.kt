package dev.tvchile.app.tv

import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * 31-12 (el usuario: «al mantener la flecha anda lento, se siente pegado. Haz que todo consuma casi nada del chip gráfico.
 * Prefiero movimientos suaves»). Las filas de una lista vertical (las del Catálogo, las de la guía de En vivo) se guardan
 * cada una como UNA imagen en la tarjeta gráfica (capa) mientras no tienen el foco. Al deslizar, el chip solo pega 3–5
 * imágenes ya hechas en vez de volver a dibujar en cada cuadro decenas de carátulas recortadas con esquinas redondeadas,
 * textos y anillos (los reportes `fluidez` de la TV box de Entel: el tiempo de los cuadros lentos se iba en mandarle esos
 * dibujos y en el chip). La fila con el foco se dibuja directo (ahí la tarjeta crece y la fila se desliza a los lados).
 * Una fila que cambia (llega una carátula) rehace su imagen una vez. [live] = filas que se mueven solas (en la guía, la
 * del canal que suena con sus barritas): sin capa. Se ve igual. En pantallas de más de 2,3 millones de puntos (4K) no se
 * hace (cada imagen ocuparía mucho). 0 peticiones.
 */
class RowLayers(private val list: RecyclerView, private val live: (View) -> Boolean = { false }) {
    private val on = android.os.Build.VERSION.SDK_INT >= 24 && list.resources.displayMetrics.let { it.widthPixels.toLong() * it.heightPixels <= 2_300_000L }

    init {
        if (on) {
            list.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(v: View) { apply(v) }
                override fun onChildViewDetachedFromWindow(v: View) { if (v.layerType != View.LAYER_TYPE_NONE) v.setLayerType(View.LAYER_TYPE_NONE, null) }
            })
            list.viewTreeObserver.addOnGlobalFocusChangeListener { _, _ -> refresh() }
        }
    }

    /** Vuelve a decidir qué fila va como imagen (el foco cambió de fila, o cambió la fila «viva»). */
    fun refresh() { if (on) for (i in 0 until list.childCount) apply(list.getChildAt(i)) }

    private fun apply(v: View) {
        val want = if (v.hasFocus() || live(v)) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE
        if (v.layerType != want) v.setLayerType(want, null)
    }
}
