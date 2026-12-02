package dev.tvchile.app.tv

import android.os.Parcelable
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.CardsAdapter
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.phone.dp
import dev.tvchile.app.phone.loadFade

// Lista en la que lo enfocado queda siempre en el mismo lugar (al inicio), como en las plataformas de pago: la fila
// se desliza por debajo del foco en vez de que el foco recorra la pantalla. Vale para las filas (vertical: la fila
// enfocada siempre arriba, la siguiente asomándose) y para las tarjetas de cada fila (horizontal).
// Con la tecla mantenida o toques muy seguidos, el movimiento es instantáneo (sin animación que se quede atrás).
class AnchorLayoutManager(ctx: android.content.Context, orientation: Int) : LinearLayoutManager(ctx, orientation, false) {
    private var last = 0L
    private companion object { val EASE = android.view.animation.DecelerateInterpolator(1.6f) }
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        val now = SystemClock.uptimeMillis(); val fast = now - last < 150; last = now
        val lp = child.layoutParams as ViewGroup.MarginLayoutParams
        val dx = if (orientation == HORIZONTAL) getDecoratedLeft(child) - lp.leftMargin - parent.paddingLeft else 0
        val dy = if (orientation == VERTICAL) getDecoratedTop(child) - lp.topMargin - parent.paddingTop else 0
        if (dx == 0 && dy == 0) return false
        if (immediate || fast) { parent.stopScroll(); parent.scrollBy(dx, dy) } else parent.smoothScrollBy(dx, dy, EASE, 190)
        return true
    }
}

// Tarjetas de la TV: al enfocar crecen un poco y llevan el anillo blanco de 4 dp (se ve de lejos), y avisan cuál es
// para que la portada de arriba muestre ese título. tall = alto de las tarjetas en dp (los pósters; "Continuar
// viendo" usa el mismo alto, apaisada).
class TvCardsAdapter(
    private val cards: List<Card>, private val onFocus: (Card) -> Unit, private val onClick: (Card) -> Unit,
    private val tall: Int = 189, private val gapV: Int = 0,
    // 1.9.237 (inicio estilo Disney+): aire entre tarjetas (dp a cada lado), cuánto crece la enfocada y su sombra
    private val gapH: Int = 4, private val focusScale: Float = FOCUS_SCALE, private val lift: Int = 10,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    inner class Poster(v: View) : RecyclerView.ViewHolder(v) { val img: ImageView = v.findViewById(R.id.poster); val name: TextView = v.findViewById(R.id.posterName) }
    inner class Cw(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.cover); val badge: TextView = v.findViewById(R.id.badge)
        val title: TextView = v.findViewById(R.id.cwTitle); val bar: View = v.findViewById(R.id.cwBar)
    }

    override fun getItemViewType(position: Int) = if (cards[position].wide) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val v = LayoutInflater.from(ctx).inflate(if (viewType == 1) R.layout.item_cw else R.layout.item_poster, parent, false)
        v.foreground = null // en TV el realce es el anillo de foco, no el "ripple"
        // android:clipToOutline del XML solo vale desde Android 12: en las TV más viejas el póster quedaba cuadrado bajo el anillo redondeado
        v.clipToOutline = true
        v.layoutParams = (v.layoutParams as ViewGroup.MarginLayoutParams).apply {
            height = ctx.dp(tall); width = ctx.dp(if (viewType == 1) tall * 16 / 9 else tall * 2 / 3)
            topMargin = ctx.dp(gapV); bottomMargin = ctx.dp(gapV) // cuadrícula del buscador: aire entre filas
            leftMargin = ctx.dp(gapH); rightMargin = ctx.dp(gapH)
        }
        val vh = if (viewType == 1) Cw(v) else Poster(v)
        // 1.9.287 (optimización extrema): las escuchas de foco y de clic se arman UNA vez por tarjeta (antes, dos objetos
        // nuevos cada vez que una tarjeta aparecía al deslizar); leen la tarjeta que se le pintó (guardada en la vista, como antes la capturaba cada escucha)
        val lift = ctx.dp(lift).toFloat()
        v.setOnFocusChangeListener { _, has ->
            val c = v.getTag(R.id.poster) as? Card ?: return@setOnFocusChangeListener
            // Las anchas («Continuar viendo») crecen menos: con 12 % se montaban sobre la de al lado
            val sc = if (c.wide && focusScale > FOCUS_SCALE) 1.06f else focusScale
            v.animate().scaleX(if (has) sc else 1f).scaleY(if (has) sc else 1f).setDuration(if (focusScale > FOCUS_SCALE) 160 else 130).start()
            v.foreground = if (has) focusRing(ctx) else null
            v.elevation = if (has) lift else 0f
            if (has) onFocus(c)
        }
        v.setOnClickListener { (v.getTag(R.id.poster) as? Card)?.let { c -> if (c.id.isNotEmpty()) onClick(c) } }
        return vh
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val c = cards[position]
        if (holder is Cw) CardsAdapter.bindCw(holder.title, holder.badge, holder.bar, holder.cover, c)
        else if (holder is Poster) { holder.name.text = c.title; holder.img.loadFade(c.image, c.alt) }
        holder.itemView.setTag(R.id.poster, c) // la tarjeta que muestra ahora (la leen las escuchas de foco y clic)
        holder.itemView.isFocusable = c.id.isNotEmpty() // las tarjetas vacías de "cargando" no se enfocan
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        holder.itemView.animate().cancel(); holder.itemView.scaleX = 1f; holder.itemView.scaleY = 1f
        holder.itemView.foreground = null; holder.itemView.elevation = 0f
    }

    override fun getItemCount() = cards.size

    companion object {
        const val FOCUS_SCALE = 1.08f
        // 1.9.277: el anillo de foco se lee del XML UNA vez; cada tarjeta enfocada recibe una copia liviana del mismo
        // (antes se volvía a armar desde los recursos en cada flecha)
        private var ring: android.graphics.drawable.Drawable.ConstantState? = null
        fun focusRing(ctx: android.content.Context): android.graphics.drawable.Drawable? {
            val st = ring ?: ctx.getDrawable(R.drawable.nv_focus_ring)?.constantState?.also { ring = it } ?: return ctx.getDrawable(R.drawable.nv_focus_ring)
            return st.newDrawable(ctx.resources)
        }
    }
}

// Filas de la TV (título + fila horizontal de tarjetas). Cada fila recuerda hasta dónde se había deslizado: al
// volver a ella (subiendo o bajando) sigue donde quedó.
class TvRowsAdapter(private val onFocus: (Card) -> Unit, private val onClick: (Card) -> Unit) : RecyclerView.Adapter<TvRowsAdapter.VH>() {
    private var rows: List<RowModel> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()
    private val scrolls = HashMap<String, Parcelable?>()
    fun submit(list: List<RowModel>) { rows = list; scrolls.clear(); notifyDataSetChanged() }
    fun titleAt(pos: Int): String? = rows.getOrNull(pos)?.title
    fun indexOf(title: String): Int = rows.indexOfFirst { it.title == title }
    fun cardIndex(row: Int, id: String): Int = rows.getOrNull(row)?.cards?.indexOfFirst { it.id == id } ?: -1
    fun cardCount(row: Int): Int = rows.getOrNull(row)?.cards?.size ?: 0
    fun cardsAt(row: Int): List<Card> = rows.getOrNull(row)?.cards ?: emptyList()

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle); val list: RecyclerView = v.findViewById(R.id.rowList)
        var key: String? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_row, parent, false)
        v.setPadding(0, ctx.dp(ROW_TOP), 0, 0)
        val vh = VH(v)
        vh.title.textSize = 22f
        vh.title.setPadding(ctx.dp(28), 0, ctx.dp(28), ctx.dp(TITLE_GAP))
        // Al asomarse una fila nueva, sus tarjetas se preparan por adelantado (bajar de fila no da tirones)
        vh.list.layoutManager = AnchorLayoutManager(ctx, LinearLayoutManager.HORIZONTAL).apply { initialPrefetchItemCount = 9 }
        vh.list.setRecycledViewPool(pool)
        // Arriba y abajo queda aire para que la tarjeta enfocada crezca sin cortarse
        vh.list.setPaddingRelative(ctx.dp(24), ctx.dp(LIST_TOP), ctx.dp(28), ctx.dp(LIST_BOTTOM))
        vh.list.clipToPadding = false
        vh.list.isNestedScrollingEnabled = false
        vh.list.itemAnimator = null
        return vh
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = rows[position]
        holder.title.text = r.title
        holder.title.visibility = if (r.title.isEmpty()) View.INVISIBLE else View.VISIBLE
        holder.key = r.title
        holder.list.adapter = TvCardsAdapter(r.cards, onFocus, onClick, tall = CARD_TALL, gapH = 7, focusScale = 1.12f, lift = 18)
        scrolls[r.title]?.let { holder.list.layoutManager?.onRestoreInstanceState(it) }
    }

    override fun onViewRecycled(holder: VH) {
        holder.key?.let { scrolls[it] = holder.list.layoutManager?.onSaveInstanceState() }
    }

    override fun getItemCount() = rows.size

    companion object {
        // 1.9.237 (pedido del usuario: «se nota muy poco cuando está enfocado», «está todo muy chico y apilado», «hazlo
        // como Disney+»): tarjetas 13 % más grandes (214 dp de alto), más aire entre tarjetas (14 dp) y entre filas,
        // títulos de fila de 22 sp y la enfocada crece 12 % (antes 8 %) y se despega con más sombra
        const val CARD_TALL = 214
        const val ROW_TOP = 22
        const val TITLE_GAP = 8
        const val LIST_TOP = 16
        const val LIST_BOTTOM = 20
        /** Alto de una fila de pósters en dp: aire de arriba + título (22 sp ≈ 26 dp) + lista. */
        const val ROW_HEIGHT = ROW_TOP + 26 + TITLE_GAP + LIST_TOP + CARD_TALL + LIST_BOTTOM
    }
}
