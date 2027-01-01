package dev.tvchile.app.tv

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.phone.dp

/**
 * Filas del Catálogo de la TV: el título de la fila en que se está va blanco y los de las demás más tenues, y la última fila
 * también puede quedar arriba (lo enfocado está siempre en el mismo lugar).
 * 01-01-2027 (pedido del usuario: «quiero que el top no muestre esa metadata abajo»): antes (RowInfo, 1.9.585) debajo de la fila
 * «Top 10» salían el nombre, los datos y la sinopsis del título enfocado. NO volver a ponerlos en ninguna fila.
 */
class RowDim(private val rows: RecyclerView) {
    private var row = -1 // fila enfocada (-1: ninguna, el banner a la vista o con el dedo)

    init {
        rows.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(v: View) { place(v) } // una fila que entra ya viene tenue
            override fun onChildViewDetachedFromWindow(v: View) {}
        })
        rows.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(out: android.graphics.Rect, v: View, p: RecyclerView, s: RecyclerView.State) {
                val pos = p.getChildAdapterPosition(v)
                if (pos >= 0 && pos == s.itemCount - 1) {
                    // Alto real de una fila (la primera a la vista); antes de medirse, el calculado. Un poco de más: que alcance a subir
                    val h = p.getChildAt(0)?.height?.takeIf { it > 0 } ?: p.context.dp(TvRowsAdapter.rowHeight)
                    out.bottom = (p.height - p.paddingTop - h + p.context.dp(12)).coerceAtLeast(0)
                }
            }
        })
    }

    /** El foco llegó a la fila [r]. */
    fun focus(r: Int) { if (r != row) { row = r; all() } }

    /** El banner a la vista, o con el dedo: todos los títulos iguales. */
    fun clear() { if (row != -1) { row = -1; all() } }

    /** Las filas cambiaron (llegó otro inicio, se quitó una fila). */
    fun refresh(focused: View?) {
        rows.invalidateItemDecorations()
        val r = focused?.let { rows.findContainingViewHolder(it)?.bindingAdapterPosition } ?: return
        if (r >= 0 && row >= 0) row = r
        all()
    }

    private fun all() { for (i in 0 until rows.childCount) place(rows.getChildAt(i)) }

    private fun place(v: View) {
        val t = (rows.getChildViewHolder(v) as? TvRowsAdapter.VH)?.title ?: return
        val a = if (row < 0 || rows.getChildAdapterPosition(v) == row) 1f else DIM
        if (t.alpha != a) t.alpha = a
    }

    private companion object { const val DIM = 0.7f } // nunca más oscuro que #A8A8AE: la usa gente mayor
}
