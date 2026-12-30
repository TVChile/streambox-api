package dev.tvchile.app.tv

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch

/**
 * SOLO en la fila «Top 10» (30-12, pedido del usuario; no volver a ponerlo en las demás).
 * Los datos del título enfocado en el Catálogo de la TV, como Netflix (30-12, pedido del usuario: «haz lo más parecido a
 * Netflix, no solo en diseño sino de experiencia»): al recorrer las filas solo se veían carátulas (muchas en inglés) y había
 * que entrar a la ficha para saber qué era. Ahora, debajo de la fila enfocada, salen el nombre, «2026 [+13] 2 h 25 min
 * [IMDb] 8.0  Acción • Aventura» y la sinopsis en 2 líneas; la fila de abajo se corre para dejarle espacio y su título se
 * ve más tenue que el de la fila en que se está.
 *
 * Liviano (TV box): es UNA vista fija (la fila enfocada queda siempre en el mismo lugar); las filas de abajo solo se corren
 * (translationY: lo hace la tarjeta gráfica, sin volver a acomodar nada). El texto cambia cuando el foco se queda un
 * instante; con la flecha mantenida no se arma nada. Consumo: 0 peticiones nuevas: usa las fichas que el Catálogo ya pide
 * juntas al enfocar una fila (Api.prefetchDetails).
 */
class RowInfo(private val act: FragmentActivity, private val rows: RecyclerView, private val moving: () -> Boolean = { false }) {
    private val box: View = act.findViewById(R.id.tvInfo)
    private val title: TextView = act.findViewById(R.id.tvInfoTitle)
    private val meta: TextView = act.findViewById(R.id.tvInfoMeta)
    private val text: TextView = act.findViewById(R.id.tvInfoText)
    private val ui = Handler(Looper.getMainLooper())

    private var row = -1       // fila enfocada (-1: ninguna, el banner a la vista)
    private var gap = 0        // cuánto se corren las filas de abajo
    private var want: Card? = null
    private var shownId = ""   // el título cuyos datos están puestos
    private var full = false   // con su ficha (no solo el nombre)
    private var lastAt = 0L
    private var lines = 2
    private var tall = 0
    private val fits = HashMap<String, String>() // la sinopsis ya cortada de cada título (medirla es lo más caro)
    private var rowH = 0       // alto real de una fila de carátulas (hasta conocerlo, el calculado)

    init {
        // El fundido se aplica a cada letra, sin armar una capa aparte en cada cuadro
        if (android.os.Build.VERSION.SDK_INT >= 24) box.forceHasOverlappingRendering(false)
        rows.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            // Una fila que entra a la pantalla ya viene corrida (y con su título tenue)
            override fun onChildViewAttachedToWindow(v: View) { place(v, false) }
            override fun onChildViewDetachedFromWindow(v: View) { v.animate().cancel() }
        })
        // La última fila también puede quedar arriba (así lo enfocado está siempre en el mismo lugar, con sus datos debajo)
        rows.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(out: android.graphics.Rect, v: View, p: RecyclerView, s: RecyclerView.State) {
                val pos = p.getChildAdapterPosition(v)
                if (pos >= 0 && pos == s.itemCount - 1) out.bottom = (p.height - p.paddingTop - rowHeight() + p.context.dp(12)).coerceAtLeast(0)
            }
        })
    }

    /** Medidas según el alto de la pantalla: en una baja (celular en modo TV) la sinopsis se acorta o no va. */
    fun measure(screenH: Int) {
        val free = screenH - rows.paddingTop - rowHeight() // lo que queda bajo la fila enfocada
        val d = act.resources.displayMetrics.density
        val n = when { free / d >= 230 -> 2; free / d >= 200 -> 1; else -> 0 }
        if (n != lines) { lines = n; fits.clear() }
        // Alto fijo en los tres textos: al cambiarlos Android solo los vuelve a dibujar (con «alto según el contenido» cada
        // título obligaba a acomodar otra vez toda la pantalla del Catálogo)
        val titleH = (title.paint.fontSpacing * 1.05f).toInt(); val textH = (text.paint.fontSpacing * 1.15f * lines).toInt() + act.dp(4)
        title.layoutParams = title.layoutParams.apply { height = titleH }
        text.layoutParams = text.layoutParams.apply { height = textH }
        text.visibility = if (lines == 0) View.GONE else View.VISIBLE
        tall = titleH + act.dp(6 + 26) + (if (lines > 0) act.dp(6) + textH else 0) + act.dp(8)
        settle()
        if (gap > 0) { gap = tall; placeAll(false) }
    }

    private fun rowHeight() = if (rowH > 0) rowH else act.dp(TvRowsAdapter.rowHeight)

    // Los datos van justo donde termina la fila enfocada
    private fun settle() {
        val lp = box.layoutParams as android.widget.FrameLayout.LayoutParams
        val top = rows.paddingTop + rowHeight() + act.dp(8)
        if (lp.topMargin != top) { lp.topMargin = top; box.layoutParams = lp }
    }

    /** El foco llegó a la tarjeta [c] de la fila [r]. */
    fun focus(r: Int, c: Card, top: Boolean) {
        val now = SystemClock.uptimeMillis(); val rapid = now - lastAt < RAPID_MS; lastAt = now
        // 30-12 (el usuario: «no sé si me gusta que cada vez que enfocas un título aparezca el título y una descripción abajo…
        // quizá está bien para el top»): solo en el «Top 10»; en las demás filas, las carátulas solas
        val g = if (!top || c.id.isEmpty()) 0 else tall
        if (r != row || g != gap) { row = r; gap = g; placeAll(!rapid) }
        want = c.takeIf { g > 0 }
        if (g > 0) rows.findViewHolderForAdapterPosition(r)?.itemView?.height?.takeIf { it > 0 && it != rowH }?.let { rowH = it; settle() }
        ui.removeCallbacksAndMessages(null)
        if (want == null) { hide(); return }
        if (c.id == shownId && full) { show(); return }
        if (shownId != c.id) hide()
        ui.postDelayed({ fill(c) }, SETTLE_MS)
    }

    /** El banner a la vista, o con el dedo (no hay título enfocado): sin datos y todas las filas en su lugar. */
    fun clear(animate: Boolean = true) {
        ui.removeCallbacksAndMessages(null)
        want = null
        hide()
        if (row != -1 || gap != 0) { row = -1; gap = 0; placeAll(animate) }
    }

    /** Las filas cambiaron (llegó otro inicio, se quitó una fila): cada una a su lugar según dónde quedó el foco. */
    fun refresh() {
        rows.invalidateItemDecorations()
        val f = act.window.decorView.findFocus() ?: return
        val r = rows.findContainingViewHolder(f)?.bindingAdapterPosition ?: return
        if (r >= 0 && row >= 0) row = r
        placeAll(false)
    }

    fun release() { ui.removeCallbacksAndMessages(null) }

    private fun gone() = act.isFinishing || act.isDestroyed

    private fun fill(c: Card, retry: Boolean = false) {
        if (want !== c || gone()) return
        if (moving()) { ui.postDelayed({ fill(c, retry) }, 40); return } // la fila aún viene llegando: se montarían sobre las carátulas
        val d = Api.detailsCached(c.type, c.id)
        shownId = c.id; full = d != null
        title.text = d?.title?.takeIf { it.isNotBlank() } ?: c.title
        if (d != null) {
            val m = android.text.SpannableStringBuilder(CatalogUi.badges(d))
            val g = d.genres.take(3).joinToString(" • ")
            if (g.isNotEmpty()) {
                if (m.isNotEmpty()) m.append("\u2003")
                val at = m.length; m.append(g)
                m.setSpan(android.text.style.ForegroundColorSpan(0xFFD6D6DA.toInt()), at, m.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            meta.text = m
            text.text = fits.getOrPut(c.id) { OverviewFit.fit(d.overview, text.paint, box.layoutParams.width, lines) }
        } else {
            meta.text = CatalogUi.meta(c.type, c.year, null).let { y -> if (y.isEmpty()) CatalogUi.kind(c.type) else "$y   ·   ${CatalogUi.kind(c.type)}" }
            text.text = ""
            // La ficha ya viene en camino (la fila entera se pide junta): se une a ese pedido, sin otro nuevo
            if (!retry) ui.postDelayed({
                if (want === c && !gone()) act.lifecycleScope.launch {
                    if (runCatching { Api.details(c.type, c.id) }.isSuccess) fill(c, true)
                }
            }, JOIN_MS)
        }
        show()
    }

    private fun show() {
        if (box.visibility == View.VISIBLE && box.alpha == 1f) return
        box.visibility = View.VISIBLE
        box.animate().cancel()
        box.animate().alpha(1f).setDuration(140).start()
    }

    private fun hide() {
        shownId = if (want == null) "" else shownId
        if (box.visibility != View.VISIBLE) return
        // Se va de una (el título ya no es ese) y vuelve con un fundido corto cuando el foco se queda quieto
        box.animate().cancel(); box.alpha = 0f
        if (want == null) box.visibility = View.INVISIBLE
    }

    private fun placeAll(animate: Boolean) { for (i in 0 until rows.childCount) place(rows.getChildAt(i), animate) }

    private fun place(v: View, animate: Boolean) {
        val pos = rows.getChildAdapterPosition(v)
        val y = if (row in 0 until pos) gap.toFloat() else 0f
        val t = (rows.getChildViewHolder(v) as? TvRowsAdapter.VH)?.title
        val a = if (row < 0 || pos == row) 1f else DIM
        if (!animate) { v.animate().cancel(); v.translationY = y; t?.let { it.animate().cancel(); it.alpha = a }; return }
        if (v.translationY != y) v.animate().translationY(y).setDuration(MOVE_MS).setInterpolator(EASE).start()
        if (t != null && t.alpha != a) t.animate().alpha(a).setDuration(MOVE_MS).start()
    }

    private companion object {
        const val RAPID_MS = 150L
        const val SETTLE_MS = 130L  // el foco se quedó en el título (con la flecha mantenida no se arma nada)
        const val JOIN_MS = 220L    // después de que el Catálogo pidió las fichas de la fila (300 ms de foco quieto)
        const val MOVE_MS = 190L    // lo mismo que tarda la fila en llegar a su lugar (AnchorLayoutManager)
        const val DIM = 0.7f        // títulos de las otras filas (nunca más oscuro que #A8A8AE: la usa gente mayor)
        val EASE = android.view.animation.DecelerateInterpolator(1.6f)
    }
}
