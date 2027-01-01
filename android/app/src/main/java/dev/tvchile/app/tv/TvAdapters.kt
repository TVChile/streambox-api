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
// 30-12: se mueve con un resorte que se puede redirigir (Spring): toques seguidos o la tecla mantenida siguen desde la
// velocidad que traía, sin saltos ni frenadas entre un paso y otro.
class AnchorLayoutManager(ctx: android.content.Context, orientation: Int) : LinearLayoutManager(ctx, orientation, false) {
    private var last = 0L
    private var target = -1
    private var spring: Spring? = null
    private var dist = 0
    private var startedAt = 0L
    // 01-01-2027 (el usuario: «extremadamente rápido, tipo Netflix»): un paso suelto llega en ~0,18 s (antes 0,38: la mitad de los
    // cuadros que dibujar y el foco listo antes); con la flecha mantenida sigue el ritmo parejo de siempre
    private val step = if (orientation == VERTICAL) 28f else 30f
    private val run = if (orientation == VERTICAL) 17f else 19f
    /** 07-12: la fila del Catálogo con tarjetas que se abren se mueve sola (TvCardsAdapter.open): aquí no se desliza. */
    var manual = false
    /** 30-12: TV que dibuja lento (CatalogMotion): se mueve al instante, sin deslizar */
    var instant = CatalogMotion.instant(ctx)
    var gliding = false
        private set
    /** Terminó de deslizarse. */
    var onIdle: (() -> Unit)? = null
    /** 01-01-2027: cuánto queda armado a la izquierda de lo que se ve (volver con la flecha mantenida encuentra la tarjeta lista). */
    var behind = 0
    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extra: IntArray) { super.calculateExtraLayoutSpace(state, extra); if (behind > extra[0]) extra[0] = behind }

    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        if (manual) return true
        val now = SystemClock.uptimeMillis(); val fast = now - last < 150; last = now
        val pos = getPosition(child)
        if (immediate || instant) { val d = offsetOf(pos) ?: return false; parent.stopScroll(); move(d) { x, y -> parent.scrollBy(x, y) }; return d != 0 }
        return glideTo(parent, pos, fast)
    }

    private inline fun move(d: Int, f: (Int, Int) -> Unit) = if (orientation == VERTICAL) f(0, d) else f(d, 0)

    /** Cuánto falta para que [pos] quede en el lugar fijo (si aún no está armada, según el tamaño de las que se ven). */
    fun offsetOf(pos: Int): Int? {
        fun edge(v: View): Int { val m = v.layoutParams as ViewGroup.MarginLayoutParams; return if (orientation == VERTICAL) getDecoratedTop(v) - m.topMargin - paddingTop else getDecoratedLeft(v) - m.leftMargin - paddingLeft }
        findViewByPosition(pos)?.let { return edge(it) }
        val ref = getChildAt(0) ?: return null
        val m = ref.layoutParams as ViewGroup.MarginLayoutParams
        val size = if (orientation == VERTICAL) ref.height + m.topMargin + m.bottomMargin else ref.width + m.leftMargin + m.rightMargin
        return edge(ref) + (pos - getPosition(ref)) * size
    }

    /** Desliza hasta que [pos] quede en el lugar fijo. [flow]: viene de una seguidilla de pasos (conserva la velocidad). */
    fun glideTo(rv: RecyclerView, pos: Int, flow: Boolean): Boolean {
        if (gliding && target == pos) return true
        val d = offsetOf(pos) ?: return false
        val dir = if (d > 0) 1 else -1
        if (d == 0 || !(if (orientation == VERTICAL) rv.canScrollVertically(dir) else rv.canScrollHorizontally(dir))) { if (gliding) rv.stopScroll(); return false }
        if (instant) { rv.stopScroll(); move(d) { x, y -> rv.scrollBy(x, y) }; return false }
        val now = SystemClock.uptimeMillis()
        val omega = if (flow && gliding) run else step
        var u = spring?.takeIf { gliding }?.let { it.speed((now - startedAt) / 1000f) * dist / d } ?: 0f
        if (!flow || !gliding) u = maxOf(u, Spring.KICK * omega)
        val s = Spring(omega, u)
        spring = s; dist = d; startedAt = now; target = pos
        move(d) { x, y -> rv.smoothScrollBy(x, y, s, s.ms) }
        gliding = rv.scrollState == RecyclerView.SCROLL_STATE_SETTLING
        return gliding
    }

    override fun onScrollStateChanged(state: Int) {
        super.onScrollStateChanged(state)
        if (state == RecyclerView.SCROLL_STATE_SETTLING) return
        val was = gliding
        gliding = false; spring = null; target = -1
        if (was) onIdle?.invoke()
    }
}

// Tarjetas de la TV: al enfocar crecen un poco y llevan el anillo blanco de 4 dp (se ve de lejos), y avisan cuál es
// para que la portada de arriba muestre ese título. tall = alto de las tarjetas en dp (los pósters; "Continuar
// viendo" usa el mismo alto, apaisada).
class TvCardsAdapter(
    private var cards: List<Card>, private val onFocus: (Card) -> Unit, private val onClick: (Card) -> Unit,
    private val tall: Int = 189, private val gapV: Int = 0,
    // 1.9.237 (inicio estilo Disney+): aire entre tarjetas (dp a cada lado), cuánto crece la enfocada y su sombra
    private val gapH: Int = 4, private val focusScale: Float = FOCUS_SCALE, private val lift: Int = 10,
    // 07-12 (demo «I» elegida por el usuario): el póster enfocado se abre a lo ancho con la imagen y el logo del título
    private val expand: Boolean = false,
    // 11-12 (buscador estilo Netflix): etiqueta sobre el póster por id («TOP 10»); vacío = sin etiquetas
    private val badges: Map<String, String> = emptyMap(),
    // 11-12 (el usuario, sobre la demo del buscador estilo Netflix: «me gustan las carátulas, pero con menos redondeo»):
    // radio de las esquinas en dp (tarjeta y anillo de foco); 0 = el de siempre (12 dp)
    private val radius: Int = 0,
    // 13-12: mantener OK (o el dedo) sobre una tarjeta; null = no hace nada (solo «Continuar viendo»)
    private val onLong: ((Card) -> Unit)? = null,
    // 30-12: fila «Top 10»: el puesto en un número gigante a la izquierda de cada carátula (TopCell)
    private val ranked: Boolean = false,
    // 01-01-2027: fila sobre negro puro: la carátula ya trae sus esquinas (BlackCorners), sin recortarla en cada cuadro
    private val baked: Boolean = false,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>(), Reorderable {
    // 13-12: «Reordenar» de «Continuar viendo» (CwReorder)
    override var moving: String? = null
    override fun idAt(pos: Int) = cards.getOrNull(pos)?.id
    override fun indexOfId(id: String) = cards.indexOfFirst { it.id == id }
    override fun moveItem(from: Int, to: Int) {
        val l = cards as? MutableList<Card> ?: return
        l.add(to, l.removeAt(from)); notifyItemMoved(from, to)
    }
    /** 17-12 (el usuario: «el catálogo se recarga y se pierde el foco»): cambia las tarjetas en el lugar (HomeDiff): solo
     *  se repintan las que cambiaron, la enfocada no pierde el foco y la fila no vuelve al inicio. */
    fun update(next: List<Card>) {
        if (next == cards) { cards = next; return }
        val d = dev.tvchile.app.phone.HomeDiff.cards(cards, next)
        cards = next
        d.dispatchUpdatesTo(this)
    }
    inner class Poster(v: View) : RecyclerView.ViewHolder(v) {
        val img: ImageView = v.findViewById(R.id.poster); val name: TextView = v.findViewById(R.id.posterName)
        val wideBox: View? = v.findViewById(R.id.wideBox); val wideImg: ImageView? = v.findViewById(R.id.wideImg)
        val wideLogo: ImageView? = v.findViewById(R.id.wideLogo); val wideName: TextView? = v.findViewById(R.id.wideName)
    }
    /** Lo que crece y lleva el anillo: la tarjeta entera o, en el «Top 10», solo la carátula (el número queda quieto). */
    private fun frameOf(v: View): View = if (ranked) v.findViewById(R.id.topPoster) ?: v else v
    inner class Cw(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.cover); val badge: TextView = v.findViewById(R.id.badge)
        val title: TextView = v.findViewById(R.id.cwTitle); val bar: View = v.findViewById(R.id.cwBar)
        init { v.findViewById<View>(R.id.cwTrack)?.clipToOutline = true }
    }

    override fun getItemViewType(position: Int) = if (cards[position].wide) 1 else if (expand) 2 else if (ranked) 4 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        // 10-12 («sigue faltando fluidez en TV box lentas»): el póster se arma por código (posterCard), igual que el XML
        // item_poster pero sin leerlo: inflar tarjetas era un tercio del trabajo al abrir y al bajar por el Catálogo
        val box = if ((viewType == 0 || viewType == 4) && !expand) posterCard(parent)
            else LayoutInflater.from(ctx).inflate(if (viewType == 1) R.layout.item_cw else if (expand) R.layout.item_tv_poster else R.layout.item_poster, parent, false)
        box.foreground = null // en TV el realce es el anillo de foco, no el "ripple"
        // android:clipToOutline del XML solo vale desde Android 12: en las TV más viejas el póster quedaba cuadrado bajo el anillo redondeado
        box.clipToOutline = true
        if (radius > 0) box.background = roundCard(ctx, radius)
        if (viewType == 0 || viewType == 4) keepOutline(box)
        val v = if (viewType == 4) TopCell.wrap(ctx, box, ctx.dp(tall * 2 / 3), ctx.dp(tall)) else box
        v.layoutParams = (v.layoutParams as ViewGroup.MarginLayoutParams).apply {
            height = ctx.dp(tall); width = ctx.dp(if (viewType == 1) tall * 16 / 9 else tall * 2 / 3)
            topMargin = ctx.dp(gapV); bottomMargin = ctx.dp(gapV) // cuadrícula del buscador: aire entre filas
            leftMargin = ctx.dp(gapH); rightMargin = ctx.dp(gapH)
        }
        val vh = if (viewType == 1) Cw(v) else Poster(v)
        // 1.9.287 (optimización extrema): las escuchas de foco y de clic se arman UNA vez por tarjeta (antes, dos objetos
        // nuevos cada vez que una tarjeta aparecía al deslizar); leen la tarjeta que se le pintó (guardada en la vista, como antes la capturaba cada escucha)
        val lift = ctx.dp(lift).toFloat()
        val still = CatalogMotion.instant(ctx)
        // El realce de la tarjeta: crece y toma el anillo blanco
        val paint: (Boolean) -> Unit = { has ->
            // Las anchas («Continuar viendo») crecen menos: con 12 % se montaban sobre la de al lado
            val sc = if (viewType == 1 && focusScale > FOCUS_SCALE) 1.06f else focusScale
            // 10-12: sin capa aparte (withLayer): para un póster (una imagen y el anillo) armar y soltar una capa de la
            // tarjeta gráfica en cada flecha (dos tarjetas por paso) cuesta más que dibujarlo directo agrandado
            val to = if (has) sc else 1f
            // 30-12: en una TV que dibuja lento, crece de una vez (la animación eran ~4 cuadros a tirones por tecla)
            if (still) { box.animate().cancel(); box.scaleX = to; box.scaleY = to }
            else box.animate().scaleX(to).scaleY(to).setDuration(if (focusScale > FOCUS_SCALE) 160 else 130).start()
            box.foreground = if (has) (if (radius > 0) ringOf(ctx, radius) else focusRing(ctx)) else null
            box.elevation = if (has) lift else 0f
        }
        v.setTag(R.id.cardPaint, paint)
        v.setOnFocusChangeListener { _, has ->
            val c = v.getTag(R.id.poster) as? Card ?: return@setOnFocusChangeListener
            if (viewType == 2 && vh is Poster) {
                v.foreground = if (has) focusRing(ctx) else null
                // Las tarjetas se reusan entre filas (RecycledViewPool compartido): se le avisa a la fila que la muestra AHORA
                val a = vh.bindingAdapter as? TvCardsAdapter ?: return@setOnFocusChangeListener
                if (has) { a.open(vh); onFocus(c) } else v.post { if (a.openId == c.id && !v.hasFocus()) a.closeNow() }
                return@setOnFocusChangeListener
            }
            if (!holding) paint(has) // con la flecha mantenida el marco va fijo (HoldFrame)
            if (has) onFocus(c)
        }
        v.setOnClickListener { if (moving == null) (v.getTag(R.id.poster) as? Card)?.let { c -> if (c.id.isNotEmpty()) {
            // 30-12: el OK se siente: la tarjeta se hunde un instante
            if (viewType != 2) box.animate().scaleX(0.97f).scaleY(0.97f).setDuration(70).withEndAction { if (!holding) paint(v.hasFocus()) }.start()
            onClick(c)
        } } }
        // Mantener OK en la TV también llega aquí (Android lo convierte en «toque largo»); soltar después no abre la ficha
        onLong?.let { f -> v.setOnLongClickListener { if (moving != null) return@setOnLongClickListener true; (v.getTag(R.id.poster) as? Card)?.takeIf { it.id.isNotEmpty() }?.let { c -> f(c); true } ?: false } }
        return vh
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val c = cards[position]
        if (holder is Cw) CardsAdapter.bindCw(holder.title, holder.badge, holder.bar, holder.cover, c)
        holder.itemView.setTag(R.id.poster, c) // la tarjeta que muestra ahora (la leen las escuchas de foco y clic)
        if (holder is Poster && (holder.itemViewType == 0 || holder.itemViewType == 4)) frameOf(holder.itemView).let { b -> if (b.clipToOutline == baked) b.clipToOutline = !baked } // el depósito de tarjetas es de todas las filas
        if (holder is Poster) bindPoster(holder, c)
        if (ranked && holder is Poster) TopCell.bind(holder.itemView, position + 1, holder.itemView.context.dp(tall * 2 / 3), holder.itemView.context.dp(tall))
        if (holder is Poster && (badges.isNotEmpty() || holder.itemView.findViewById<View>(R.id.posterBadge) != null)) bindBadge(holder.itemView, badges[c.id])
        if (expand && holder is Poster) { val on = c.id.isNotEmpty() && c.id == openId; setWidth(holder.itemView, if (on) wideW else posterW); showWide(holder, c, on, 0) }
        holder.itemView.isFocusable = c.id.isNotEmpty() // las tarjetas vacías de "cargando" no se enfocan
        holder.itemView.alpha = CwReorder.alphaFor(moving, c.id)
    }

    // 10-12: el nombre del título (lo que se ve si el póster no está) se escribe solo mientras el póster no llegó o si
    // falló. Antes se escribía en cada tarjeta y quedaba dibujado DEBAJO de cada póster en cada cuadro (trabajo de la
    // tarjeta gráfica al deslizar) y se armaba el texto de 4 líneas aunque el póster saliera de la memoria al instante.
    // Se ve igual: mientras carga, el nombre; con el póster, el póster.
    private fun bindPoster(h: Poster, c: Card, retry: Int = 0) {
        val name = h.name
        val box = frameOf(h.itemView)
        var ready = false
        val l = object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
            override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, first: Boolean): Boolean {
                // 15-12 (pedido del usuario: «mientras carga no quiero que muestre el texto con el título»): el nombre solo si
                // falló del todo (tras los 3 reintentos); mientras carga, la tarjeta vacía
                if (retry >= 3 && h.itemView.getTag(R.id.poster) === c) showName(name, c)
                // 15-12: si falló (corte breve de internet, servidor lento) se pide otra vez sola, hasta 3 veces (1,5 / 4 / 10 s),
                // sin esperar a que se mueva el foco. Solo si la tarjeta sigue mostrando ese título
                if (retry < 3) h.itemView.postDelayed({
                    if (h.itemView.getTag(R.id.poster) === c && h.itemView.isAttachedToWindow) bindPoster(h, c, retry + 1)
                }, longArrayOf(1500, 4000, 10_000)[retry])
                return false
            }
            override fun onResourceReady(r: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, ds: com.bumptech.glide.load.DataSource, first: Boolean): Boolean {
                ready = true
                // 31-12: se sube ya a la tarjeta gráfica (otro hilo), no en el cuadro siguiente mientras se desliza
                ((r as? android.graphics.drawable.TransitionDrawable)?.let { if (it.numberOfLayers > 1) it.getDrawable(1) else null } ?: r)
                    .let { (it as? android.graphics.drawable.BitmapDrawable)?.bitmap?.prepareToDraw() }
                // 30-12 (el usuario: «igual anda medio pegado el catálogo en la tv»): con el póster puesto, la caja gris de
                // debajo ya no se ve y no se dibuja (una capa menos del tamaño de cada carátula en cada cuadro). Si llegó
                // por internet, después del fundido
                if (ds == com.bumptech.glide.load.DataSource.REMOTE) box.postDelayed({ if (h.itemView.getTag(R.id.poster) === c) cardBg(box, false) }, 220)
                else cardBg(box, false)
                if (retry == 0 && CatalogPics.inCatalog(h.itemView)) CatalogPics.poster(ds) // 16-12: reporte «imagenes»
                if (name.visibility == View.VISIBLE) {
                    // Llega por internet con fundido: el nombre se quita cuando el póster ya lo tapa
                    if (ds == com.bumptech.glide.load.DataSource.REMOTE) name.postDelayed({ if (h.itemView.getTag(R.id.poster) === c) name.visibility = View.INVISIBLE }, 220)
                    else name.visibility = View.INVISIBLE
                }
                return false
            }
        }
        cardBg(box, true) // mientras carga (o si falla), la caja gris de siempre
        if (c.image.isNullOrBlank() && c.alt.isNullOrBlank()) { h.img.loadFade(null); showName(name, c); return }
        val hp = h.itemView.context.dp(tall) // 12-12: póster de TMDB del tamaño justo (posterFit: w342 en vez de w500)
        // Con el tamaño de la tarjeta: Glide la pide al instante (antes esperaba un redibujo para medirla)
        // 15-12 (el usuario: «las carátulas aparecen y desaparecen según me muevo»): el tamaño es SIEMPRE el mismo para la
        // fila (alto de la fila y 2:3). En la 1.9.455 salía de lo medido o de lo pedido según la tarjeta (142 o 143 px) y
        // Glide lo tomaba como otra imagen: no la encontraba en memoria y la volvía a leer, con un parpadeo al moverse
        h.img.loadFade(dev.tvchile.app.phone.posterFit(c.image, hp), dev.tvchile.app.phone.posterFit(c.alt, hp), l, h.itemView.context.dp(tall * 2 / 3), hp, if (baked) h.itemView.context.dp(radius) else 0)
        if (name.visibility != View.INVISIBLE) name.visibility = View.INVISIBLE // 15-12: sin el nombre mientras carga
    }
    // «TOP 10» como Netflix: cuadrito rojo arriba a la derecha, «TOP» chico sobre «10». Se arma solo la 1.ª vez que una
    // tarjeta lo necesita (el Catálogo no lo usa: 0 trabajo extra ahí)
    private fun bindBadge(card: View, label: String?) {
        var b = card.findViewById<TextView>(R.id.posterBadge)
        if (label == null) { b?.visibility = View.GONE; return }
        val box = card as? android.widget.FrameLayout ?: return
        if (b == null) {
            val ctx = card.context
            b = TextView(ctx).apply {
                id = R.id.posterBadge
                gravity = android.view.Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt()); includeFontPadding = false
                setTypeface(typeface, android.graphics.Typeface.BOLD); setLineSpacing(0f, 0.85f)
                setPadding(ctx.dp(5), ctx.dp(4), ctx.dp(5), ctx.dp(4))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFFE50914.toInt()); val r = ctx.dp(5).toFloat()
                    cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, r, r) // solo abajo a la izquierda: arriba y a la derecha va pegado al borde
                }
            }
            box.addView(b, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP or android.view.Gravity.END))
        }
        val parts = label.split(' ', limit = 2)
        b.text = if (parts.size == 2) android.text.SpannableString("${parts[0]}\n${parts[1]}").apply {
            setSpan(android.text.style.AbsoluteSizeSpan(10, true), 0, parts[0].length, 0)
            setSpan(android.text.style.AbsoluteSizeSpan(19, true), parts[0].length + 1, length, 0)
        } else label
        b.visibility = View.VISIBLE
    }

    private fun showName(name: TextView, c: Card) {
        if (name.text.toString() != c.title) name.text = c.title
        if (name.visibility != View.VISIBLE) name.visibility = View.VISIBLE
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        val box = frameOf(holder.itemView)
        box.animate().cancel(); box.scaleX = 1f; box.scaleY = 1f
        box.foreground = null; box.elevation = 0f
        if (expand && holder is Poster) showWide(holder, null, false, 0)
    }

    override fun getItemCount() = cards.size

    // ---------- Tarjeta que se abre (07-12, demo «I»: «la enfocada se abre», como Netflix) ----------
    // Sin foco, póster 2:3; con foco, 16:9 del mismo alto, con la imagen del título y su logo. La fila no se desliza aparte:
    // la que se cierra y la que se abre cambian de ancho en el mismo cuadro, sin animación (08-12), y la nueva queda al
    // inicio de la fila. Pensado para TV box lentas: sin sombras ni agrandar (solo el anillo blanco), una sola animación
    // por paso (antes: escala + sombra de la tarjeta y el deslizamiento de la fila por separado), con la flecha mantenida
    // sin animación, y la imagen ancha (la chica de Cinemeta, ~25 KB, o la elegida de TMDB en w780) y el logo se piden
    // solo si el foco se queda 0,12 s (al pasar rápido no se baja nada). 0 peticiones a la API.
    private var rv: RecyclerView? = null
    private var openId = ""
    private var lastOpen = 0L
    private var posterW = 0; private var wideW = 0

    override fun onAttachedToRecyclerView(r: RecyclerView) {
        rv = r
        posterW = r.context.dp(tall * 2 / 3); wideW = r.context.dp(tall) * 16 / 9
        if (expand) (r.layoutManager as? AnchorLayoutManager)?.manual = true
    }
    override fun onDetachedFromRecyclerView(r: RecyclerView) {
        r.removeCallbacks(preloadRun); rv = null
        if (expand) (r.layoutManager as? AnchorLayoutManager)?.manual = false
    }

    private fun setWidth(v: View, w: Int) {
        val lp = v.layoutParams ?: return
        if (lp.width != w) { lp.width = w; v.layoutParams = lp }
    }

    private fun open(vh: Poster) {
        val list = rv ?: return
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val pos = vh.bindingAdapterPosition.takeIf { it >= 0 } ?: return
        val c = cards[pos]
        val prevId = openId
        val prevPos = cards.indexOfFirst { it.id == prevId }.takeIf { prevId.isNotEmpty() && prevId != c.id } ?: -1
        val old = if (prevPos >= 0) list.findViewHolderForAdapterPosition(prevPos) as? Poster else null
        openId = c.id
        val now = SystemClock.uptimeMillis(); val rapid = now - lastOpen < 150; lastOpen = now
        showWide(vh, c, true, if (rapid) 220 else 0)
        list.removeCallbacks(preloadRun); list.postDelayed(preloadRun, 150)
        old?.let { showWide(it, null, false, 0) }
        // 08-12 (pedido del usuario: «cada vez que cambio de foco hace una animación de ampliar la portada a horizontal y
        // se ve fea; mejor que el foco siempre esté en horizontal»): sin animación. La enfocada ya está ancha en el
        // mismo cuadro, siempre al inicio de la fila, y la fila se corre por debajo (como la guía de En vivo).
        setWidth(vh.itemView, wideW); old?.let { setWidth(it.itemView, posterW) }
        lm.scrollToPositionWithOffset(pos, 0)
    }

    /** El foco salió de la fila: la tarjeta abierta vuelve a ser póster, sin animación (la fila ya no es la del foco). */
    private fun closeNow() {
        val list = rv; val id = openId; openId = ""
        val pos = cards.indexOfFirst { it.id == id }
        if (list == null || pos < 0) return
        val vh = list.findViewHolderForAdapterPosition(pos) as? Poster ?: return
        showWide(vh, null, false, 0)
        setWidth(vh.itemView, posterW)
        (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(pos, 0)
    }

    /** La imagen ancha y el logo (on) o volver al póster. Se piden tras [delay] ms si la tarjeta sigue abierta. */
    private fun showWide(vh: Poster, c: Card?, on: Boolean, delay: Long) {
        val box = vh.wideBox ?: return; val img = vh.wideImg ?: return; val logo = vh.wideLogo ?: return; val name = vh.wideName ?: return
        val v = vh.itemView
        v.removeCallbacks(v.getTag(R.id.wideBox) as? Runnable)
        if (!on || c == null) {
            if (box.visibility != View.GONE) {
                if (!CatalogUi.gone(img)) { com.bumptech.glide.Glide.with(img).clear(img); com.bumptech.glide.Glide.with(logo).clear(logo) }
                img.setImageDrawable(null); logo.setImageDrawable(null); box.visibility = View.GONE
            }
            vh.img.visibility = View.VISIBLE
            return
        }
        // Al abrirse, el póster (recortado a lo ancho) no se ve nunca: queda la caja oscura hasta que la imagen ancha y
        // el logo están listos, y aparecen JUNTOS (antes asomaba el póster y después llegaba el fondo con el logo).
        vh.img.visibility = View.INVISIBLE
        box.visibility = View.VISIBLE; box.alpha = 1f; box.setBackgroundColor(0xFF15181C.toInt())
        img.animate().cancel(); logo.animate().cancel()
        img.setImageDrawable(null); logo.setImageDrawable(null); img.alpha = 0f; logo.alpha = 0f; name.visibility = View.GONE
        val run = Runnable { if (openId == c.id && v.getTag(R.id.poster) === c) loadWide(vh, c) }
        v.setTag(R.id.wideBox, run)
        if (delay <= 0) run.run() else v.postDelayed(run, delay)
    }

    private fun loadWide(vh: Poster, c: Card) {
        val img = vh.wideImg ?: return; val logo = vh.wideLogo ?: return; val name = vh.wideName ?: return
        if (CatalogUi.gone(img)) return
        val ctx = img.context
        val d = Api.detailsCached(c.type, c.id)
        val h = vh.itemView.height.takeIf { it > 0 } ?: ctx.dp(tall)
        val url = wideArt(ctx, c, d)
        val logoUrl = d?.logo ?: CatalogUi.logoOf(c.id)
        // Se muestran cuando están los dos (o a los 0,7 s lo que haya); de la memoria, al instante y sin fundido
        var imgOk = url == null; var logoOk = logoUrl == null; var instant = true; var shown = false
        val v = vh.itemView
        fun reveal() {
            if (shown || openId != c.id || v.getTag(R.id.poster) !== c) return
            shown = true
            if (instant) { img.alpha = 1f; logo.alpha = 1f }
            else { img.animate().alpha(1f).setDuration(140).start(); logo.animate().alpha(1f).setDuration(140).start() }
        }
        val late = Runnable { instant = false; reveal() }
        v.postDelayed(late, 400)
        fun ready(fromMemory: Boolean) {
            if (!fromMemory) instant = false
            if (imgOk && logoOk) { v.removeCallbacks(late); reveal() }
            else if (shown) { logo.animate().alpha(1f).setDuration(140).start(); img.animate().alpha(1f).setDuration(140).start() }
        }
        if (logoUrl == null) { name.text = c.title; name.visibility = View.VISIBLE }
        if (url != null) {
            wideRequest(com.bumptech.glide.Glide.with(img), url, h)
                .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                    override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean): Boolean {
                        img.post { if (openId == c.id) { imgOk = true; ready(false) } }; return false
                    }
                    override fun onResourceReady(resource: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean {
                        val mem = dataSource == com.bumptech.glide.load.DataSource.MEMORY_CACHE
                        // Desde la memoria llega en el mismo paso: se marca listo ya (el post llegaría un cuadro tarde)
                        if (mem) { imgOk = true; ready(true) } else img.post { if (openId == c.id) { imgOk = true; ready(false) } }
                        return false
                    }
                }).into(img)
        }
        if (logoUrl == null) { if (url == null) ready(true); return }
        // El logo: el de la ficha (en latino) si ya está en memoria y si no el de Cinemeta (el mismo que usa la portada:
        // queda en el disco una sola vez); sin logo, el nombre escrito
        logoRequest(com.bumptech.glide.Glide.with(logo), logoUrl, d, logo)
            .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean): Boolean {
                    name.post { if (openId == c.id) { name.text = c.title; name.visibility = View.VISIBLE; logoOk = true; ready(false) } }; return false
                }
                override fun onResourceReady(resource: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean {
                    val mem = dataSource == com.bumptech.glide.load.DataSource.MEMORY_CACHE
                    if (mem) { logoOk = true; ready(true) } else logo.post { if (openId == c.id) { logoOk = true; ready(false) } }
                    return false
                }
            }).into(logo)
    }

    /** Misma receta para mostrar y para precargar (si cambia algo, la precarga no serviría: otra clave en la memoria). */
    // 08-12 (el usuario: «la imagen horizontal, el logo y la portada tardan mucho en cargar»): la tarjeta enfocada pasa
    // primera en la fila de Glide (antes esperaba detrás de todos los pósters de la pantalla) y el logo queda en el disco
    // ya recortado (antes solo el original: había que bajarlo, achicarlo y recortarle el borde cada vez)
    private fun wideRequest(g: com.bumptech.glide.RequestManager, url: String, h: Int) =
        g.load(url).override(wideW, h).centerCrop().priority(com.bumptech.glide.Priority.IMMEDIATE)
            .format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565).diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)

    private fun logoRequest(g: com.bumptech.glide.RequestManager, url: String, d: Api.Details?, logo: ImageView): com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> {
        val steps = if (d?.logoDark == true && d.logo != null) arrayOf(com.bumptech.glide.load.resource.bitmap.FitCenter(), TrimTransparent(), WhitenLogo())
            else arrayOf(com.bumptech.glide.load.resource.bitmap.FitCenter(), TrimTransparent())
        return g.load(url).override(logo.maxWidth, logo.maxHeight).transform(*steps).priority(com.bumptech.glide.Priority.IMMEDIATE)
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
    }

    /** Con el foco quieto, las tarjetas de al lado dejan su imagen ancha y su logo en memoria: al llegar se abren ya
     *  completas, sin espera. Con el foco quieto 0,15 s, las vecinas (+1, +2, +3, −1), ~25 KB cada una la primera vez (después del disco). */
    private val preloadRun = Runnable {
        val list = rv ?: return@Runnable
        val pos = cards.indexOfFirst { it.id == openId }.takeIf { it >= 0 } ?: return@Runnable
        if (CatalogUi.gone(list)) return@Runnable
        val ref = (list.findViewHolderForAdapterPosition(pos) as? Poster) ?: return@Runnable
        val logoView = ref.wideLogo ?: return@Runnable
        val h = ref.itemView.height.takeIf { it > 0 } ?: list.context.dp(tall)
        val g = com.bumptech.glide.Glide.with(list)
        for (i in intArrayOf(pos + 1, pos + 2, pos - 1, pos + 3)) {
            val c = cards.getOrNull(i) ?: continue
            if (c.wide) continue
            val d = Api.detailsCached(c.type, c.id)
            wideArt(list.context, c, d)?.let { wideRequest(g, it, h).preload() }
            (d?.logo ?: CatalogUi.logoOf(c.id))?.let { logoRequest(g, it, d, logoView).preload() }
        }
    }

    companion object {
        const val FOCUS_SCALE = 1.08f
        /** Corriendo con la flecha mantenida: ninguna tarjeta crece ni lleva anillo (HoldFrame). */
        @JvmStatic var holding = false

        /** Lo mismo que res/layout/item_poster.xml, armado por código (10-12: varias veces más rápido que leer el XML
         *  en una TV box lenta). El tamaño y los márgenes los pone onCreateViewHolder, como con el XML. */
        fun posterCard(parent: ViewGroup): View {
            val ctx = parent.context
            val box = android.widget.FrameLayout(ctx)
            box.layoutParams = ViewGroup.MarginLayoutParams(ctx.dp(126), ctx.dp(189)).apply { leftMargin = ctx.dp(4); rightMargin = ctx.dp(4) }
            box.background = androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.nv_card)
            box.clipToOutline = true; box.isClickable = true; box.isFocusable = true
            val name = TextView(ctx).apply {
                id = R.id.posterName
                gravity = android.view.Gravity.CENTER; val p = ctx.dp(10); setPadding(p, p, p, p)
                maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.nv_muted))
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f); setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            box.addView(name, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val img = FixedImageView(ctx).apply { id = R.id.poster; scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = null }
            box.addView(img, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            return box
        }
        private val EASE = android.view.animation.DecelerateInterpolator(1.4f)

        /** 30-12: la forma redondeada de la tarjeta no depende de su fondo (así el fondo se puede quitar con el póster puesto
         *  sin que las esquinas queden rectas). Guarda el fondo para volver a ponerlo. */
        fun keepOutline(box: View) {
            val bg = box.background as? android.graphics.drawable.GradientDrawable ?: return
            if (android.os.Build.VERSION.SDK_INT < 24) return
            val r = bg.cornerRadius
            box.setTag(R.id.cardBg, bg)
            box.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
            }
            box.clipToOutline = true
        }
        fun cardBg(box: View, on: Boolean) {
            val bg = box.getTag(R.id.cardBg) as? android.graphics.drawable.Drawable ?: return
            val want = if (on) bg else null
            if (box.background !== want) box.background = want
        }

        /** Imagen ancha de la tarjeta abierta: el fondo elegido del título (BackPick, el mismo de la portada) en tamaño de
         *  tarjeta (TMDB w780, Cinemeta «small» 480x270 ~25 KB); si no, el de Cinemeta o el de la ficha en memoria. */
        fun wideArt(ctx: android.content.Context, c: Card, d: Api.Details?): String? {
            val u = BackPick.chosen(ctx, c.id) ?: d?.backPick ?: CatalogUi.backdropOf(c.id) ?: d?.backdrop ?: return null
            return u.replace("/t/p/w1280/", "/t/p/w780/").replace("/t/p/original/", "/t/p/w780/")
                .replace("metahub.space/background/medium/", "metahub.space/background/small/")
        }
        // 1.9.277: el anillo de foco se lee del XML UNA vez; cada tarjeta enfocada recibe una copia liviana del mismo
        // (antes se volvía a armar desde los recursos en cada flecha)
        private var ring: android.graphics.drawable.Drawable.ConstantState? = null
        /** Fondo de tarjeta y anillo de foco con otro radio (mismos colores y grosor que nv_card / nv_focus_ring). */
        fun roundCard(ctx: android.content.Context, r: Int) = android.graphics.drawable.GradientDrawable().apply {
            setColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.nv_card)); cornerRadius = ctx.dp(r).toFloat()
        }
        fun ringOf(ctx: android.content.Context, r: Int) = android.graphics.drawable.GradientDrawable().apply {
            setColor(0); setStroke(ctx.dp(4), android.graphics.Color.WHITE); cornerRadius = ctx.dp(r).toFloat()
        }
        fun focusRing(ctx: android.content.Context): android.graphics.drawable.Drawable? {
            val st = ring ?: ctx.getDrawable(R.drawable.nv_focus_ring)?.constantState?.also { ring = it } ?: return ctx.getDrawable(R.drawable.nv_focus_ring)
            return st.newDrawable(ctx.resources)
        }
    }
}

// Filas de la TV (título + fila horizontal de tarjetas). Cada fila recuerda hasta dónde se había deslizado: al
// volver a ella (subiendo o bajando) sigue donde quedó.
class TvRowsAdapter(private val onFocus: (Card) -> Unit, private val onClick: (Card) -> Unit, private val onLongCw: ((Card) -> Unit)? = null, private val onLong: ((Card) -> Unit)? = null) : RecyclerView.Adapter<TvRowsAdapter.VH>() {
    private var rows: List<RowModel> = emptyList()
    // 08-12 (medido con los «usuarios» de UsuariosTest: bajar costaba 15–30 veces más que subir): el depósito compartido
    // guardaba 5 tarjetas por tipo (lo normal de Android) y cada fila nueva usa ~10, así que al bajar se botaban tarjetas y
    // se armaban otras desde cero (inflar el XML era el 55–60 % del trabajo). Con espacio para 3–4 filas se reusan.
    private val pool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 36); setMaxRecycledViews(1, 12); setMaxRecycledViews(2, 36); setMaxRecycledViews(4, 12) }
    private val scrolls = HashMap<String, Parcelable?>()
    // 17-12 (el usuario: «el catálogo se recarga y se pierde el foco, o estoy haciendo scroll y me manda para arriba»):
    // antes se rearmaban TODAS las filas (notifyDataSetChanged, una fila nueva para cada una y se olvidaba hasta dónde se
    // había deslizado cada una): el foco se perdía y todo se volvía a pintar. Ahora solo cambia lo que cambió (HomeDiff):
    // las filas iguales no se tocan, las que cambiaron solo cambian sus tarjetas (la enfocada y la fila quedan donde
    // estaban) y las nuevas o quitadas entran o salen sin mover lo que se ve. La 1.ª vez (desde el esqueleto) se arma todo
    fun submit(list: List<RowModel>) {
        val old = rows
        rows = list
        if (!dev.tvchile.app.phone.HomeDiff.comparable(old, list)) { scrolls.clear(); notifyDataSetChanged(); return }
        dev.tvchile.app.phone.HomeDiff.rows(old, list).dispatchUpdatesTo(this)
    }
    /** Filas nuevas al final (HomeMore): lo que ya está no se toca. */
    fun append(more: List<RowModel>) { val at = rows.size; rows = rows + more; notifyItemRangeInserted(at, more.size) }
    /** 08-12: deja tarjetas de póster armadas de antemano en el depósito, de a 2 y solo con la pantalla libre (sin
     *  teclas ni dibujo pendiente): las filas de arriba no se desarman al bajar, así que el depósito empezaba vacío y cada
     *  fila nueva inflaba ~10 tarjetas en el momento de bajar. 0 peticiones; ~24 vistas vacías en memoria. */
    private var warmStarted = false
    fun warmPool(parent: RecyclerView, total: Int = 24) {
        val type = 0
        val maker = cardsAdapter(emptyList(), onLong)
        val host = RecyclerView(parent.context).apply { layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false) }
        android.os.Looper.myQueue().addIdleHandler(object : android.os.MessageQueue.IdleHandler {
            override fun queueIdle(): Boolean {
                // Se queda mientras la pantalla viva: cada vez que queda libre, rellena lo que se usó al bajar
                if (!parent.isAttachedToWindow && parent.windowToken == null && warmStarted) return false
                if (parent.isAttachedToWindow) warmStarted = true
                if (pool.getRecycledViewCount(type) < total) repeat(2) { pool.putRecycledView(maker.createViewHolder(host, type)) }
                return true
            }
        })
    }
    /** Las tarjetas de todas las filas y la medida de un póster (PosterAhead: carátulas listas antes de llegar, 1.9.514). */
    fun allCards(): List<List<Card>> = rows.map { it.cards }
    fun posterSize(ctx: android.content.Context) = ctx.dp(cardTall * 2 / 3) to ctx.dp(cardTall)

    fun titleAt(pos: Int): String? = rows.getOrNull(pos)?.title
    fun indexOf(title: String): Int = rows.indexOfFirst { it.title == title }
    fun cardIndex(row: Int, id: String): Int = rows.getOrNull(row)?.cards?.indexOfFirst { it.id == id } ?: -1
    fun ranked(row: Int) = rows.getOrNull(row)?.ranked == true
    fun cardCount(row: Int): Int = rows.getOrNull(row)?.cards?.size ?: 0
    fun cardsAt(row: Int): List<Card> = rows.getOrNull(row)?.cards ?: emptyList()
    // 08-12: la tarjeta en que quedó cada fila (por su título): al volver a esa fila con arriba/abajo se va a esa
    // 17-12: también por su id (si la fila cambió de orden, p. ej. «Continuar viendo», se va a la misma tarjeta)
    private val spots = HashMap<String, Pair<Int, String>>()
    fun setSpot(row: Int, card: Int) { rows.getOrNull(row)?.let { r -> spots[r.title] = card to (r.cards.getOrNull(card)?.id ?: "") } }
    fun spotOf(row: Int): Int? = rows.getOrNull(row)?.let { r ->
        val (i, id) = spots[r.title] ?: return null
        r.cards.indexOfFirst { it.id == id }.takeIf { id.isNotEmpty() && it >= 0 } ?: i.takeIf { it < r.cards.size }
    }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle); val list: RecyclerView = v.findViewById(R.id.rowList)
        var key: String? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_row, parent, false)
        v.setPadding(0, ctx.dp(ROW_TOP), 0, 0)
        val vh = VH(v)
        vh.title.textSize = 25f // 13-12 (pedido del usuario: «un poco más grande el texto»; antes 22)
        vh.title.setPadding(ctx.dp(28), 0, ctx.dp(28), ctx.dp(TITLE_GAP))
        // Al asomarse una fila nueva, sus tarjetas se preparan por adelantado (bajar de fila no da tirones)
        vh.list.layoutManager = AnchorLayoutManager(ctx, LinearLayoutManager.HORIZONTAL).apply { initialPrefetchItemCount = 9 }
        vh.list.setRecycledViewPool(pool)
        // Arriba y abajo queda aire para que la tarjeta enfocada crezca sin cortarse
        // 07-12: a la izquierda justo el doble del aire entre tarjetas: la tarjeta anterior queda entera fuera (no asoma junto al menú)
        vh.list.setPaddingRelative(ctx.dp(22), ctx.dp(LIST_TOP), ctx.dp(28), ctx.dp(LIST_BOTTOM))
        vh.list.clipToPadding = false
        // 07-12: lo que queda a la izquierda de la fila (la tarjeta anterior) no se dibuja junto al menú lateral
        val grow = ctx.dp(8)
        vh.list.addOnLayoutChangeListener { v, _, _, r, b, _, _, _, _ -> v.clipBounds = android.graphics.Rect(v.paddingLeft - grow, 0, v.width.coerceAtLeast(r - v.left), b - v.top) }
        vh.list.isNestedScrollingEnabled = false
        // 08-12: alto fijo (todas las tarjetas miden lo mismo): con «alto según el contenido» medir una fila obligaba a
        // armar y acomodar sus tarjetas, y al bajar se medían todas las filas a la vista
        vh.list.layoutParams = vh.list.layoutParams.apply { height = ctx.dp(LIST_TOP + cardTall + LIST_BOTTOM) }
        vh.list.itemAnimator = null
        return vh
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = rows[position]
        holder.title.text = r.title
        holder.title.visibility = if (r.title.isEmpty()) View.INVISIBLE else View.VISIBLE
        holder.key = r.title
        holder.list.clipChildren = !r.ranked // en el «Top 10» crece solo la carátula, dentro de su celda: que no se recorte
        // 08-12 (el usuario: «no resulta bien eso de que abra en horizontal»): pósters fijos, la enfocada crece un poco con el
        // anillo blanco (sin sombras: TV box lentas)
        holder.list.adapter = cardsAdapter(r.cards, if (r.title == CW_ROW) onLongCw else onLong, r.ranked, position > 0 && !r.ranked) // 30-12: mantener OK en cualquier título abre su panel
        scrolls[r.title]?.let { holder.list.layoutManager?.onRestoreInstanceState(it) }
    }

    // 17-12: una fila que cambió (mismo nombre, otras tarjetas) solo cambia sus tarjetas, sin rearmarse
    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        val a = holder.list.adapter as? TvCardsAdapter
        if (payloads.isNotEmpty() && a != null && holder.key == rows[position].title) { a.update(rows[position].cards); return }
        onBindViewHolder(holder, position)
    }

    // 09-12 (opción «A» elegida por el usuario con video: «lo de ampliar horizontalmente el título enfocado no queda bien
    // y se siente pegado»): pósters fijos que NUNCA cambian de ancho; la enfocada crece 10 % con el anillo blanco (sin
    // sombra: TV box lentas) y la fila se desliza suave por debajo (AnchorLayoutManager, 190 ms; con la flecha mantenida,
    // sin animación). Cambiar el ancho de dos tarjetas en cada paso obligaba a rearmar la fila entera; ahora un paso es
    // solo correr la fila y agrandar una tarjeta (lo dibuja la tarjeta gráfica). La tarjeta ancha (expand) queda sin usar.
    private fun cardsAdapter(cards: List<Card>, long: ((Card) -> Unit)? = null, ranked: Boolean = false, baked: Boolean = false) =
        TvCardsAdapter(cards, onFocus, onClick, tall = cardTall, gapH = GAP_H, focusScale = if (look.isEmpty()) 1.1f else 1.08f, lift = 0,
            radius = CATALOG_RADIUS, onLong = long, ranked = ranked, baked = baked) // 11-12: mismo tamaño que en el buscador; esquinas un poco más redondas (pedido del usuario)

    override fun onViewRecycled(holder: VH) {
        holder.key?.let { scrolls[it] = holder.list.layoutManager?.onSaveInstanceState() }
    }

    override fun getItemCount() = rows.size

    companion object {
        const val CW_ROW = "Continuar viendo"
        // 1.9.237 (pedido del usuario: «se nota muy poco cuando está enfocado», «está todo muy chico y apilado», «hazlo
        // como Disney+»): tarjetas 13 % más grandes (214 dp de alto), más aire entre tarjetas (14 dp) y entre filas,
        // títulos de fila de 22 sp y la enfocada crece 12 % (antes 8 %) y se despega con más sombra
        /** 08-12: diseño del Catálogo de la TV. «A» = portada fija arriba con los datos del título enfocado (en todas
         *  las filas); «B» = la portada se va al bajar y quedan varias filas a la vista; "" = el de la 1.9.378 (tarjeta que
         *  se abre a lo ancho), el que se usa mientras el usuario elige (A y B solo en las capturas de demo). */
        @JvmStatic var look = ""
        /** 11-12 (pedido del usuario: «que en el catálogo sean del mismo tamaño» que en el buscador): alto de los pósters,
         *  lo fija TvActivity con SearchActivity.posterTall (antes 214 fijo). */
        @JvmStatic var base = 214
        /** 11-12 (pedido del usuario: «en el catálogo, carátulas y Continuar viendo un poquito más redondeado»): 8 dp (buscador 5, antes 12). */
        const val CATALOG_RADIUS = 8
        val cardTall get() = when (look) { "A" -> 150; "B" -> 165; else -> base }
        const val ROW_TOP = 22
        const val GAP_H = 8
        const val TITLE_GAP = 8
        const val LIST_TOP = 16
        const val LIST_BOTTOM = 20
        /** Alto de una fila de pósters en dp: aire de arriba + título (25 sp ≈ 30 dp) + lista. */
        val rowHeight get() = ROW_TOP + 30 + TITLE_GAP + LIST_TOP + cardTall + LIST_BOTTOM
    }
}
