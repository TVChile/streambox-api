package dev.tvchile.app.tv

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp

/**
 * El marco blanco quieto mientras el Catálogo de la TV corre con la flecha mantenida (30-12): las carátulas pasan por
 * debajo de UN marco fijo, como en Netflix, en vez de que cada una crezca, se ponga el anillo y lo suelte (el foco saltaba
 * de tarjeta en tarjeta varias veces por segundo, y cada salto eran dos animaciones). Al detenerse, la tarjeta que quedó
 * debajo toma el anillo y crece.
 */
class HoldFrame(act: Activity, root: ViewGroup, private val rows: RecyclerView) {
    private val frame = View(act).apply { visibility = View.INVISIBLE; background = TvCardsAdapter.ringOf(act, TvRowsAdapter.CATALOG_RADIUS); isFocusable = false }
    val on get() = TvCardsAdapter.holding

    init { TvCardsAdapter.holding = false; root.addView(frame, root.indexOfChild(rows) + 1, FrameLayout.LayoutParams(1, 1)) }

    /** Marco puesto sobre el lugar fijo, con la forma de la tarjeta [card] de la fila [row]. */
    fun start(row: Int, card: Int) {
        val a = rows.adapter as? TvRowsAdapter ?: return
        val any = (0 until rows.childCount).firstNotNullOfOrNull { rows.getChildViewHolder(rows.getChildAt(it)) as? TvRowsAdapter.VH } ?: return
        val ctx = rows.context
        val h = ctx.dp(TvRowsAdapter.cardTall); val wide = a.cardsAt(row).firstOrNull()?.wide == true
        val w = if (wide) ctx.dp(TvRowsAdapter.cardTall * 16 / 9) else ctx.dp(TvRowsAdapter.cardTall * 2 / 3)
        val num = if (a.ranked(row)) TopCell.cellWidth(ctx, card + 1, w, h) - w else 0
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; frame.layoutParams = lp }
        frame.translationX = (rows.left + any.list.left + any.list.paddingLeft + ctx.dp(TvRowsAdapter.GAP_H) + num).toFloat()
        frame.translationY = (rows.top + rows.paddingTop + any.list.top + any.list.paddingTop).toFloat()
        val s = if (wide) 1.06f else 1.1f
        frame.scaleX = s; frame.scaleY = s
        if (on) return
        TvCardsAdapter.holding = true
        paint(false)
        frame.visibility = View.VISIBLE
    }

    /** Se detuvo: el marco se va y la tarjeta enfocada toma el suyo. */
    fun end() {
        if (!on) return
        TvCardsAdapter.holding = false
        frame.visibility = View.INVISIBLE
        paint(true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun paint(has: Boolean) { (rows.findFocus()?.getTag(R.id.cardPaint) as? (Boolean) -> Unit)?.invoke(has) }

    companion object {
        /** Golpecito contra el tope (última fila o última tarjeta): se nota que no hay más, en vez de que no pase nada. */
        fun nudge(v: View, x: Boolean, px: Float) {
            fun to(d: Float, ms: Long, end: (() -> Unit)?) = v.animate().let { if (x) it.translationX(d) else it.translationY(d) }
                .setDuration(ms).setInterpolator(android.view.animation.DecelerateInterpolator()).withEndAction { end?.invoke() }.start()
            v.animate().cancel()
            to(px, 80) { to(0f, 220, null) }
        }
    }
}
