package dev.tvchile.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import dev.tvchile.app.R
import dev.tvchile.app.tv.CatalogUi
import kotlinx.coroutines.launch

// Interfaz nativa del Catálogo en el celular (1.9.142: portada tipo plataformas de pago, filas y tarjetas nuevas).
// Reusa el cliente de API y el reproductor. Las tarjetas y filas (Card / RowModel) las comparte la TV.
data class Card(
    val id: String, val type: String, val title: String, val subtitle: String?, val image: String?, val wide: Boolean,
    val progress: Float = 0f, val year: Int? = null,
    // 1.9.194: otra imagen por si la primera no existe (búsqueda: el póster oficial de Cinemeta y, si no hay, el del índice)
    val alt: String? = null,
    // 13-12: «Continuar viendo» anclado en su lugar
    val pinned: Boolean = false,
)

/** Tarjeta de un título: el póster OFICIAL (Cinemeta) y de respaldo el que trajo la API (1.9.194, pedido del usuario:
 *  «hay títulos que tienen portadas raras»: el índice a veces guardaba otra imagen de TMDB, no el póster).
 *  1.9.238: en TODAS las filas (inicio, Mi lista, sugerencias, búsqueda), no solo en la búsqueda (pedido del usuario con
 *  foto: «La edad dorada» mostraba una imagen apaisada de la serie, 342x192, en vez de su carátula). */
/** «tt» + números, a mano (01-01-2027: se llama por cada tarjeta del Catálogo en el hilo de la pantalla). */
fun isImdbId(s: String): Boolean { if (s.length < 3 || s[0] != 't' || s[1] != 't') return false; for (i in 2 until s.length) if (s[i] !in '0'..'9') return false; return true }
fun searchCard(it: dev.tvchile.app.tv.Api.Item): Card {
    // 1.9.229: un póster cambiado a mano en /mifuente manda sobre el oficial
    val official = if (!it.posterEdited && isImdbId(it.id)) "https://images.metahub.space/poster/medium/${it.id}/img" else null
    // 22-11: la copia liviana de Pages (PosterMirror: WebP del tamaño de la tarjeta) y, si falla, el oficial
    val light = if (official != null) dev.tvchile.app.tv.PosterMirror.url(it.id) else null
    // 01-12 (pedido del usuario: «portadas en español por defecto»): la de TMDB que entrega la API (la API elige la
    // española cuando existe y ya revisó que sea vertical) va antes que la oficial de Cinemeta, que casi siempre es en inglés
    val tmdb = it.poster?.takeIf { p -> p.contains("image.tmdb.org/") }
    if (light != null) return Card(it.id, it.type, it.title, null, light, false, year = it.year, alt = tmdb ?: official)
    if (tmdb != null) return Card(it.id, it.type, it.title, null, tmdb, false, year = it.year, alt = official)
    return Card(it.id, it.type, it.title, null, official ?: it.poster, false, year = it.year, alt = if (official != null) it.poster else null)
}

/**
 * 12-12 (el usuario: «los posters de las películas/series tardan pero demasiado»): la API entrega casi la mitad de los
 * pósters de TMDB en w500 (~65 KB) y la tarjeta mide ~400–500 px de alto: con w342 (~39 KB, 513 px de alto) se ve igual y
 * pesa 40 % menos. Solo en pantallas que dibujan la tarjeta más alta (TV en 4K) se pide w500 o w780.
 */
private const val TMDB_P = "image.tmdb.org/t/p/"
private const val META_MEDIUM = "metahub.space/poster/medium/"
fun posterFit(url: String?, heightPx: Int): String? {
    if (url == null) return null
    // 01-01-2027 (el usuario: «ultrapegada»): sin expresión regular: se llama por cada carátula al moverse y era lo que más
    // trabajo le daba al hilo de la pantalla. En una TV de 720p la carátula mide ~270 px de alto: w185 (278 px, ~20 KB) en vez de w342
    val at = url.indexOf(TMDB_P)
    if (at >= 0) {
        val from = at + TMDB_P.length; val to = url.indexOf('/', from)
        if (to < 0) return url
        val size = when { heightPx <= 280 -> "w185"; heightPx <= 560 -> "w342"; heightPx <= 800 -> "w500"; else -> "w780" }
        return if (url.regionMatches(from, size, 0, size.length) && to - from == size.length) url else url.substring(0, from) + size + url.substring(to)
    }
    // El póster oficial de Cinemeta: 300x450 (~40 KB) en vez de 500x750 (~100 KB) si la carátula no es más grande que eso
    if (heightPx <= 450 && url.contains(META_MEDIUM)) return url.replace(META_MEDIUM, "metahub.space/poster/small/")
    return url
}

// Fila de inicio. heroes != null -> es la portada (carrusel de destacados); si no, una fila de tarjetas.
// type: "movie" | "series" | "" (para el filtro Todo / Películas / Series).
// ranked (30-12): la fila «Top 10»: cada carátula con su puesto en un número grande (TopCell).
class RowModel(val title: String, val cards: List<Card>, val heroes: List<Card>? = null, val type: String = "", val ranked: Boolean = false) {
    /** 17-12: cómo se reconoce la fila al comparar dos inicios (la portada es una sola; las demás, por su nombre). */
    val key: String get() = if (heroes != null) "\u0000portada" else title
    fun sameAs(o: RowModel) = title == o.title && type == o.type && cards == o.cards && heroes == o.heroes && ranked == o.ranked
    companion object {
        /** Una fila de la API (inicio o «30 filas más») lista para dibujar. */
        fun of(r: dev.tvchile.app.tv.Api.Row): RowModel {
            val top = r.id.startsWith("top10~")
            return RowModel(r.title, r.items.let { if (top) it.take(10) else it }.map { searchCard(it) }, type = r.type, ranked = top)
        }
    }
}

/**
 * 17-12 (el usuario: «el catálogo se recarga y se pierde el foco, o estoy haciendo scroll y me manda para arriba de nuevo,
 * es pésima experiencia de usuario»): antes cada cambio del inicio rearmaba TODAS las filas (notifyDataSetChanged y una
 * fila nueva para cada una): se perdían el foco, el lugar de cada fila y los pósters se volvían a pintar. Ahora se
 * comparan el inicio dibujado y el nuevo: las filas iguales no se tocan, las que cambiaron solo cambian las tarjetas que
 * cambiaron (la enfocada y la fila quedan donde estaban), y las filas nuevas o quitadas entran o salen sin mover lo que se
 * está viendo. 0 peticiones; comparar ~25 filas de 30 tarjetas toma menos de 1 ms.
 */
object HomeDiff {
    /** Aviso para la fila que cambió: actualizar sus tarjetas en el lugar (sin rearmarla). */
    val CARDS = Any()
    fun rows(old: List<RowModel>, next: List<RowModel>): androidx.recyclerview.widget.DiffUtil.DiffResult =
        androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].key == next[n].key
            override fun areContentsTheSame(o: Int, n: Int) = old[o].sameAs(next[n])
            override fun getChangePayload(o: Int, n: Int): Any = CARDS
        }, true)
    fun cards(old: List<Card>, next: List<Card>): androidx.recyclerview.widget.DiffUtil.DiffResult =
        androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].id == next[n].id && old[o].wide == next[n].wide
            override fun areContentsTheSame(o: Int, n: Int) = old[o] == next[n]
        }, true)
    /** ¿Se puede comparar? Con las filas vacías del esqueleto de carga (sin nombre) se arma todo de nuevo. */
    fun comparable(old: List<RowModel>, next: List<RowModel>) =
        old.isNotEmpty() && next.isNotEmpty() && old.none { it.heroes == null && it.title.isEmpty() } && next.none { it.heroes == null && it.title.isEmpty() }
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Flecha fina hacia abajo al final del texto (15-12, en vez de «▾», que el usuario vio feo), del tamaño de la letra. */
fun TextView.chevronDown(show: Boolean) {
    if (!show) { setCompoundDrawablesRelative(null, null, null, null); return }
    val d = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_chevron_down)?.mutate() ?: return
    val size = (textSize * 0.95f).toInt()
    d.setBounds(0, 0, size, size); d.setTint(currentTextColor)
    setCompoundDrawablesRelative(null, null, d, null); compoundDrawablePadding = (textSize * 0.3f).toInt()
}

/** Carga una imagen con un fundido corto (aparece suave en vez de "saltar"); sin dirección, deja la tarjeta vacía. */
/** Fundido de 180 ms solo para lo que llega por internet (de la memoria o del disco del equipo, sin fundido). */
object NetFade : com.bumptech.glide.request.transition.TransitionFactory<android.graphics.drawable.Drawable> {
    private val fade = com.bumptech.glide.request.transition.DrawableCrossFadeFactory.Builder(180).build()
    override fun build(dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean) =
        if (dataSource == com.bumptech.glide.load.DataSource.REMOTE) fade.build(dataSource, isFirstResource)
        else com.bumptech.glide.request.transition.NoTransition.getFactory<android.graphics.drawable.Drawable>().build(dataSource, isFirstResource)
}

fun ImageView.loadFade(url0: String?, alt0: String? = null, listener: com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>? = null, w: Int = 0, h: Int = 0, corner: Int = 0) {
    // 29-11 (pedido del usuario): sin imagen propia (p. ej. un capítulo sin foto) se usa directo la de respaldo
    val url = url0?.takeIf { it.isNotBlank() } ?: alt0?.takeIf { it.isNotBlank() }
    val alt = alt0?.takeIf { it.isNotBlank() && it != url }
    // 1.9.234: también el póster ya achicado queda en el disco (DiskCacheStrategy.ALL): al abrir la app (memoria vacía) se lee
    // el chico ya recortado en vez de volver a decodificar y recortar el original en cada tarjeta
    // 08-12: el fundido solo cuando la imagen llega por internet; desde el disco del equipo sale de una (antes también se
    // fundía, y los pósters ya guardados parecían cargar lento)
    // 15-12 (el usuario: «hay carátulas que no cargan siendo que las estoy viendo, hasta que me mueva»): con el tamaño
    // conocido (w, h) Glide la pide al instante; sin él esperaba a que la pantalla se volviera a dibujar para medirla
    val sized = w > 0 && h > 0
    // 15-12 (el usuario: «hay carátulas que aparecen y desaparecen todo el tiempo, pestañean»): con imagen de respaldo, el
    // aviso de «falló» va SOLO cuando falló también la de respaldo. Antes llegaba al fallar la principal aunque la de
    // respaldo cargara bien, y la tarjeta (TvCardsAdapter.bindPoster) volvía a pedir la principal a los 1,5 / 4 / 10 s:
    // cada vez borraba la carátula que ya se veía y la volvía a poner
    val first = if (listener != null && alt != null) object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
        override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirst: Boolean) = false
        override fun onResourceReady(r: android.graphics.drawable.Drawable, model: Any, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, ds: com.bumptech.glide.load.DataSource, isFirst: Boolean) =
            listener.onResourceReady(r, model, t, ds, isFirst)
    } else listener
    if (url != null) dev.tvchile.app.tv.BlackCorners.crop(Glide.with(context).load(url).diskCacheStrategy(DiskCacheStrategy.ALL), corner).transition(DrawableTransitionOptions.with(NetFade))
        .let { r -> if (sized) r.override(w, h) else r }
        .let { r -> if (first != null) r.listener(first) else r }
        .let { r -> if (alt != null) r.error(dev.tvchile.app.tv.BlackCorners.crop(Glide.with(context).load(alt).diskCacheStrategy(DiskCacheStrategy.ALL), corner).let { e -> if (sized) e.override(w, h) else e }
            .let { e -> if (listener != null) e.listener(listener) else e }) else r }.into(this)
    else { Glide.with(context).clear(this); setImageDrawable(null) }
}

/** 15-12 (pedido del usuario: «mientras carga una carátula no quiero que muestre el texto con el título»): la carátula
 *  con su nombre escrito escondido mientras carga; el nombre aparece solo si la imagen no se pudo cargar. */
fun ImageView.loadPoster(name: TextView, url: String?, alt: String?, w: Int, h: Int) {
    name.visibility = View.INVISIBLE
    if (url.isNullOrBlank() && alt.isNullOrBlank()) { name.visibility = View.VISIBLE; loadFade(null); return }
    loadFade(url, alt, object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
        override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, first: Boolean): Boolean {
            name.post { name.visibility = View.VISIBLE } // debajo de la imagen: si la de respaldo carga, la tapa
            return false
        }
        override fun onResourceReady(r: android.graphics.drawable.Drawable, model: Any, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, ds: com.bumptech.glide.load.DataSource, first: Boolean) = false
    }, w, h)
}

/** 30-12 (como Netflix): al tocarla se hunde apenas y al soltar vuelve. Se lee del XML una vez; cada vista usa una copia. */
private var pressAnim: android.animation.StateListAnimator? = null
fun View.pressable() {
    val base = pressAnim ?: android.animation.AnimatorInflater.loadStateListAnimator(context.applicationContext, R.animator.pm_press).also { pressAnim = it }
    stateListAnimator = base.clone()
}

// Fila horizontal de tarjetas (póster 2:3, o apaisada para "Continuar viendo"). gridWidth>0 = modo cuadrícula.
// ranked (30-12): fila «Top 10», cada carátula con su puesto en un número grande (TopCell).
class CardsAdapter(private var cards: List<Card>, private val gridWidth: Int = 0, private val onLong: ((Card) -> Unit)? = null, private val ranked: Boolean = false, private val onClick: (Card) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>(), dev.tvchile.app.tv.Reorderable {
    /** 17-12: cambia las tarjetas en el lugar: solo se repintan las que cambiaron y la fila no vuelve al inicio (HomeDiff). */
    fun update(next: List<Card>) {
        if (next == cards) { cards = next; return }
        val d = HomeDiff.cards(cards, next)
        cards = next
        d.dispatchUpdatesTo(this)
    }
    // 13-12: «Reordenar» de «Continuar viendo» (CwReorder)
    override var moving: String? = null
    override fun idAt(pos: Int) = cards.getOrNull(pos)?.id
    override fun indexOfId(id: String) = cards.indexOfFirst { it.id == id }
    override fun moveItem(from: Int, to: Int) {
        val l = cards as? MutableList<Card> ?: return
        l.add(to, l.removeAt(from)); notifyItemMoved(from, to)
    }
    inner class Poster(v: View) : RecyclerView.ViewHolder(v) { val img: ImageView = v.findViewById(R.id.poster); val name: TextView = v.findViewById(R.id.posterName) }
    inner class Cw(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.cover); val badge: TextView = v.findViewById(R.id.badge)
        val title: TextView = v.findViewById(R.id.cwTitle); val bar: View = v.findViewById(R.id.cwBar)
    }

    override fun getItemViewType(position: Int) = if (cards[position].wide) 1 else if (ranked) 4 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        // clipToOutline en código: el del XML solo vale desde Android 12 (esquinas redondeadas)
        // 15-12 (opción «1» elegida por el usuario): «Continuar viendo» con la imagen del capítulo y el nombre debajo
        return if (viewType == 1) Cw(inf.inflate(R.layout.item_cw_phone, parent, false).apply { findViewById<View>(R.id.cwImage).clipToOutline = true; background = null; pressable() })
        else {
            // 30-12: la carátula armada por código (sin leer el XML en cada una: era lo más caro al deslizar rápido), con las
            // esquinas del Catálogo de la TV (8 dp, antes 12) y sin el brillo de Android: al tocarla se hunde (pressable)
            val v = dev.tvchile.app.tv.TvCardsAdapter.posterCard(parent)
            v.background = dev.tvchile.app.tv.TvCardsAdapter.roundCard(parent.context, dev.tvchile.app.tv.TvRowsAdapter.CATALOG_RADIUS)
            val w = if (gridWidth > 0) gridWidth else parent.context.dp(if (viewType == 4) TOP_W else POSTER_W)
            v.layoutParams = v.layoutParams.apply { width = w; height = w * 3 / 2 }
            // 15-12 (rediseño como Netflix): carátulas un poco más chicas, así se ven 3 y media por fila
            if (viewType == 4) Poster(dev.tvchile.app.tv.TopCell.wrap(parent.context, v, w, w * 3 / 2).apply { (layoutParams as ViewGroup.MarginLayoutParams).setMargins(context.dp(4), 0, context.dp(6), 0); pressable() })
            else Poster(v.apply { pressable() })
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val c = cards[position]
        if (holder is Cw) bindCw(holder.title, holder.badge, holder.bar, holder.cover, c)
        else if (holder is Poster) {
            holder.name.text = c.title
            val hp = holder.itemView.layoutParams.height.takeIf { it > 0 } ?: holder.itemView.context.dp(180)
            val wp = if (ranked) hp * 2 / 3 else holder.itemView.layoutParams.width.takeIf { it > 0 } ?: (hp * 2 / 3)
            if (ranked) dev.tvchile.app.tv.TopCell.bind(holder.itemView, position + 1, wp, hp)
            holder.img.loadPoster(holder.name, posterFit(c.image, hp), posterFit(c.alt, hp), wp, hp) // 15-12: al instante, sin esperar a medir
        }
        // Por posición al momento del toque (con «Reordenar» las tarjetas cambian de lugar sin volver a armarse)
        holder.itemView.setOnClickListener { if (moving == null) cards.getOrNull(holder.bindingAdapterPosition)?.let(onClick) }
        // 13-12: mantener el dedo (solo «Continuar viendo»): quitar o cambiar de lugar
        onLong?.let { f -> holder.itemView.setOnLongClickListener { if (moving == null) cards.getOrNull(holder.bindingAdapterPosition)?.let(f); true } }
        holder.itemView.alpha = dev.tvchile.app.tv.CwReorder.alphaFor(moving, c.id)
    }

    override fun getItemCount() = cards.size

    companion object {
        /** Ancho de una carátula en las filas del celular (dp) */
        const val POSTER_W = 114
        /** Y en la fila «Top 10» (30-12): un poco más grande, como en Netflix */
        const val TOP_W = 124
        /** Llena una tarjeta de "Continuar viendo" (la misma en la TV y el celular). */
        fun bindCw(title: TextView, sub: TextView, bar: View, cover: ImageView, c: Card) {
            title.text = c.title
            sub.text = c.subtitle ?: ""; sub.visibility = if (c.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
            bar.pivotX = 0f; bar.scaleX = c.progress.coerceIn(0.03f, 1f)
            cover.loadFade(c.image, c.alt)
            (cover.parent as? View)?.findViewById<View>(R.id.cwPin)?.visibility = if (c.pinned) View.VISIBLE else View.GONE
        }
    }
}

// Inicio: portada (carrusel de destacados) arriba y filas debajo.
class HomeAdapter(
    private val onCard: (String, String) -> Unit,
    private val onHeroPlay: (Card) -> Unit,
    private val onHeroInfo: (Card) -> Unit,
    private val onHeroShown: (Card) -> Unit = {},
    private val onLongCw: ((Card) -> Unit)? = null,
    // 30-12 (como Netflix): manteniendo el dedo en cualquier título, su hoja rápida (QuickSheet)
    private val onLong: ((Card) -> Unit)? = null,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var rows: List<RowModel> = emptyList()
    // 30-12 (fluidez): con 5 tarjetas guardadas por tipo (lo normal de Android) cada fila que entraba botaba y armaba otras
    private val pool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 30); setMaxRecycledViews(1, 6); setMaxRecycledViews(4, 10) }

    /** 30-12 (fluidez): carátulas armadas de antemano con la pantalla libre, así deslizar no las arma en el momento. */
    private var warmed = false
    fun warmPool(parent: RecyclerView, total: Int = 16) {
        if (warmed) return
        warmed = true
        val maker = CardsAdapter(emptyList(), onLong = onLong) { }
        val host = RecyclerView(parent.context).apply { layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false) }
        Looper.myQueue().addIdleHandler {
            repeat(2) { if (pool.getRecycledViewCount(0) < total) pool.putRecycledView(maker.createViewHolder(host, 0)) }
            parent.isAttachedToWindow && pool.getRecycledViewCount(0) < total
        }
    }
    // 17-12: hasta dónde se deslizó cada fila (por su nombre): al volver a verla (bajando y subiendo) sigue ahí, como en la TV
    private val scrolls = HashMap<String, android.os.Parcelable?>()

    // 17-12: solo cambia lo que cambió (HomeDiff): las filas iguales no se tocan y lo que se está viendo no se mueve
    fun submit(list: List<RowModel>) {
        val old = rows
        rows = list
        if (!HomeDiff.comparable(old, list)) { notifyDataSetChanged(); return }
        HomeDiff.rows(old, list).dispatchUpdatesTo(this)
    }
    /** Filas nuevas al final (HomeMore): lo que ya está no se toca. */
    fun append(more: List<RowModel>) { val at = rows.size; rows = rows + more; notifyItemRangeInserted(at, more.size) }
    /** Las tarjetas de todas las filas (PosterAhead: carátulas listas antes de llegar, 1.9.514). */
    fun allCards(): List<List<Card>> = rows.map { it.cards }
    // 15-12: ningún destacado tiene carátula vertical: el inicio se rearma sin carrusel (lo pone MainActivity)
    var onNoHeroes: () -> Unit = {}

    // 10-12 (testing «usuarios reales», FugasTest): la portada avanzaba sola cada 8 s y a los 3 s preparaba el destacado
    // (play de la API + carrera de fuentes) AUNQUE el inicio estuviera tapado por una película o la app atrás: competía con
    // el video y, como se reprogramaba sola, dejaba viva la pantalla cerrada para siempre. Ahora solo con el inicio a la vista.
    private var heroVH: HeroVH? = null
    private var visible = true
    fun parallax(off: Int) { heroVH?.takeIf { it.itemView.isAttachedToWindow }?.parallax(off) }
    fun pause() { visible = false; heroVH?.stop() }
    fun resume() { visible = true; heroVH?.let { if (it.itemView.isAttachedToWindow) it.start() } }

    // ---------- Portada (06-12, demo «B · Tarjetas que se asoman» elegida por el usuario) ----------
    // El póster del centro grande y los vecinos asomándose a los lados (más chicos y apagados), la luz de fondo con los
    // colores del póster del centro, y debajo SU logo, datos y botones. Se desliza con el dedo y avanza sola cada 8 s.
    // Consumo: 0 peticiones a la API (los datos de la ficha solo si ya están en memoria; el logo es una imagen de Cinemeta).
    inner class HeroVH(v: View) : RecyclerView.ViewHolder(v) {
        val pager: RecyclerView = v.findViewById(R.id.heroPager)
        val dots: LinearLayout = v.findViewById(R.id.heroDots)
        private val ambient: ImageView = v.findViewById(R.id.heroAmbient)
        private val info: View = v.findViewById(R.id.heroInfo)
        private val logo: ImageView = v.findViewById(R.id.heroLogo)
        private val name: TextView = v.findViewById(R.id.heroName)
        private val meta: TextView = v.findViewById(R.id.heroMeta)
        private val listIcon: ImageView = v.findViewById(R.id.heroListIcon)
        private val ui = Handler(Looper.getMainLooper())
        private val snap = PagerSnapHelper()
        private var count = 0
        // 30-12: destacados con la imagen ya bajada; el siguiente se deja listo mientras se mira el actual
        private val artReady = HashSet<String>()
        private var asking = ""
        private var waits = 0
        private fun warmNext() {
            val c = heroes.getOrNull((page + 1) % count.coerceAtLeast(1)) ?: return
            if (c.id in artReady || asking == c.id || CatalogUi.gone(pager)) return
            val d = dev.tvchile.app.tv.Api.detailsCached(c.type, c.id) ?: return // su ficha ya se pidió con las de los demás
            val art = d.keyArt ?: run { artReady.add(c.id); return }
            asking = c.id
            HeroPagesAdapter.request(Glide.with(pager), pager.context, art)
                // En equipos de poca memoria queda solo en el disco, ya recortada
                .let { if (dev.tvchile.app.tv.BackSize.tight) it.skipMemoryCache(true) else it }
                .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                    override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, first: Boolean): Boolean { ui.post { asking = "" }; return false }
                    override fun onResourceReady(r: android.graphics.drawable.Drawable, model: Any, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, ds: com.bumptech.glide.load.DataSource, first: Boolean): Boolean { ui.post { artReady.add(c.id); asking = "" }; return false }
                }).preload()
            (d.logo ?: CatalogUi.logoOf(c.id))?.let { u -> runCatching { Glide.with(pager.context.applicationContext).downloadOnly().load(u).priority(com.bumptech.glide.Priority.LOW).submit() } }
        }
        private var page = -1 // título del centro (0..count-1)
        private var raw = -1  // su lugar en el carrusel en bucle (06-12, pedido del usuario: siempre se asoman 3)
        private val next = object : Runnable {
            override fun run() {
                if (count < 2 || !visible) return
                // 30-12: no avanza hasta tener la imagen del siguiente (antes pasaba a un hueco gris mientras bajaba)
                if (heroes.getOrNull((page + 1) % count)?.id !in artReady && waits < 20) { waits++; warmNext(); ui.postDelayed(this, 1000); return }
                waits = 0
                pager.smoothScrollToPosition(raw + 1); ui.postDelayed(this, HERO_EVERY_MS)
            }
        }

        init {
            val ctx = v.context
            (v as? HeroSwipeLayout)?.target = pager // deslizar en todo el encabezado mueve el carrusel
            pager.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
            snap.attachToRecyclerView(pager)
            pager.isNestedScrollingEnabled = false
            // Relleno a los lados: la tarjeta del centro queda centrada y se asoman las de al lado
            fit()
            pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { shape() }
                override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                    if (state == RecyclerView.SCROLL_STATE_DRAGGING) { ui.removeCallbacks(next); return } // con el dedo encima no avanza sola
                    if (state != RecyclerView.SCROLL_STATE_IDLE) return
                    val p = snap.findSnapView(rv.layoutManager)?.let { rv.getChildAdapterPosition(it) } ?: -1
                    if (p >= 0) show(p)
                    start(); prepSoon()
                }
            })
            // Al girar el celular (06-12, el usuario: «al voltear en horizontal y después a vertical las carátulas colapsan»):
            // la pantalla no se rearma (configChanges), así que con otro ancho se recalculan el relleno y el tamaño de las
            // tarjetas y se vuelve a centrar la del medio
            pager.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
                if (r - l != or - ol && or - ol > 0) pager.post { fit(); pager.adapter?.notifyDataSetChanged(); recenter() }
                shape()
            }
            info.findViewById<View>(R.id.heroPlay).setOnClickListener { heroes.getOrNull(page)?.let(onHeroPlay) }
            info.findViewById<View>(R.id.heroMore).setOnClickListener { heroes.getOrNull(page)?.let(onHeroInfo) }
            // 15-12 (demo «B»): «Mi lista» al lado de Reproducir, como Netflix
            info.findViewById<View>(R.id.heroList).setOnClickListener {
                val c = heroes.getOrNull(page) ?: return@setOnClickListener
                val ctx = it.context
                val on = dev.tvchile.app.tv.MyList.toggle(ctx, dev.tvchile.app.tv.Api.Item(c.id, c.type, c.title, c.year, c.alt ?: c.image))
                listIcon.setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_add)
                android.widget.Toast.makeText(ctx, if (on) "Agregado a Mi lista" else "Quitado de Mi lista", android.widget.Toast.LENGTH_SHORT).show()
            }
            fitHeight()
        }

        var pool: List<Card> = emptyList()
        // keep (17-12): el título que estaba al centro sigue al centro si está entre los nuevos
        fun bind(heroes: List<Card>, keep: String? = null) {
            count = heroes.size; this.heroes = heroes; page = -1; raw = -1
            pager.adapter = HeroPagesAdapter(heroes, ::drop) { pos, c -> if (pos == raw) onHeroInfo(c) else pager.smoothScrollToPosition(pos) }
            dots.removeAllViews() // 15-12 (demo «B»): sin puntitos, como Netflix
            // Los géneros de cada destacado salen de su ficha: se piden juntas (1 pedido; las ya guardadas, no)
            dev.tvchile.app.tv.Api.prefetchDetails(heroes.map { it.type to it.id })
            // En bucle: se parte en el medio de una lista muy larga (al primer título), así hay vecinos a los dos lados
            val first = HeroPagesAdapter.startOf(count) + heroes.indexOfFirst { it.id == keep }.coerceAtLeast(0)
            (pager.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(first, 0)
            show(first, animate = false); prepSoon(); start()
        }
        /** 17-12: llegaron otros destacados: si los que se muestran son los mismos no se toca nada (antes el carrusel
         *  volvía al primero cada vez que se redibujaba el inicio); si cambiaron, sigue en el mismo título si está. */
        fun update(all: List<Card>) {
            pool = all
            val next = all.filter { it.id !in brokenHeroes }.take(5).ifEmpty { all.take(5) }
            if (next.map { it.id } == heroes.map { it.id }) return
            bind(next, keep = heroes.getOrNull(page)?.id)
        }

        // Un destacado sin carátula sale del carrusel (y no vuelve a entrar mientras la app siga abierta): se rearma con
        // los demás, en el mismo título que estaba al centro
        private fun drop(c: Card) {
            if (!brokenHeroes.add(c.id) && heroes.none { it.id == c.id }) return
            if (heroes.none { it.id == c.id }) return
            // 15-12: entra el siguiente de los de reserva (los que sobran de la fila de destacados)
            val rest = pool.filter { it.id !in brokenHeroes }.take(5)
            if (rest.isEmpty()) { itemView.post { onNoHeroes() }; return } // 15-12: ninguno con carátula vertical: sin carrusel
            bind(rest, keep = heroes.getOrNull(page)?.id?.takeIf { it != c.id })
        }

        private fun fit() { pager.setPadding(0, 0, 0, 0) } // 15-12 (demo «B»): cada página ocupa todo el ancho

        // La sombra de abajo cubre lo que va encima de la imagen (logo, géneros y botones) y un poco más
        private fun fitHeight() {
            val h = heroH(itemView.context)
            itemView.findViewById<View>(R.id.heroBottomShade)?.let { it.layoutParams = it.layoutParams.apply { height = (h * 0.56f).toInt() } }
        }

        private fun recenter() {
            val p = raw.takeIf { it >= 0 } ?: HeroPagesAdapter.startOf(count)
            (pager.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(p, 0)
            pager.post { shape() }
        }

        // Vecinos más chicos y apagados según qué tan lejos están del centro (se calcula en cada cuadro del deslizamiento)
        private fun shape() {
            if (true) return // 15-12 (demo «B»): sin vecinos asomándose
            val mid = pager.width / 2f
            if (mid <= 0f) return
            val span = heroCardW(pager.context) + pager.context.dp(HERO_GAP_DP * 2).toFloat()
            for (i in 0 until pager.childCount) {
                val c = pager.getChildAt(i)
                val f = (kotlin.math.abs((c.left + c.right) / 2f - mid) / span).coerceIn(0f, 1f)
                val sc = 1f - 0.14f * f
                c.scaleX = sc; c.scaleY = sc; c.alpha = 1f - 0.45f * f
            }
        }

        // Datos del título del centro: logo (o el nombre mientras no hay), «2023 · +12 · Serie · [IMDb] 7.1», puntitos y luz
        private fun show(r: Int, animate: Boolean = true) {
            if (r == raw || count == 0) return
            raw = r
            val p = r % count
            page = p
            waits = 0
            ui.postDelayed({ if (page == p && visible) warmNext() }, 900) // primero lo que está a la vista
            val c = heroes.getOrNull(p) ?: return
            val ctx = pager.context
            for (i in 0 until dots.childCount) dots.getChildAt(i).apply {
                alpha = if (i == p) 1f else 0.35f
                layoutParams = layoutParams.apply { width = ctx.dp(if (i == p) 22 else 6) }
            }
            val d = dev.tvchile.app.tv.Api.detailsCached(c.type, c.id)
            meta.text = heroTags(c, d)
            listIcon.setImageResource(if (dev.tvchile.app.tv.MyList.has(ctx, c.id)) R.drawable.ic_check else R.drawable.ic_add)
            // Si la ficha aún no estaba (géneros), se completa cuando llega, sin moverse de este título
            if (d?.genres.isNullOrEmpty()) ui.postDelayed({ if (page == p) dev.tvchile.app.tv.Api.detailsCached(c.type, c.id)?.let { meta.text = heroTags(c, it) } }, 1500)
            name.text = c.title
            // 15-12 (pedido del usuario: «mientras carga no quiero que muestre el texto con el título»): sin el nombre escrito
            // mientras llega el logo (solo si ningún logo carga).
            // 15-12 (el usuario con foto: «a veces se pone el logo en inglés»): sin la ficha todavía se ponía el de Cinemeta
            // (en inglés) y después no se cambiaba. Ahora se espera la ficha (que trae el logo en español) hasta 6 s; el de
            // Cinemeta queda solo de respaldo si la ficha no trae logo o no llega.
            fun showLogo(dd: dev.tvchile.app.tv.Api.Details?) =
                CatalogUi.titleArt(logo, name, listOfNotNull(dd?.logo, CatalogUi.logoOf(c.id)), reserve = true, dark = dd?.logoDark == true) { page == p }
            if (d != null) showLogo(d) else {
                name.visibility = View.GONE; logo.visibility = View.INVISIBLE
                var tries = 0
                val wait = object : Runnable { override fun run() {
                    if (page != p) return
                    val got = dev.tvchile.app.tv.Api.detailsCached(c.type, c.id)
                    if (got != null || ++tries >= 12) showLogo(got) else ui.postDelayed(this, 500)
                } }
                ui.postDelayed(wait, 500)
            }
            // 15-12 (el usuario: «al cambiar, el botón Reproducir e Información aparecen y desaparecen, viéndose feo»):
            // los botones quedan quietos; solo el logo y los datos del título nuevo aparecen con fundido
            if (animate) for (v in listOf(logo.parent as View, meta)) { v.animate().cancel(); v.alpha = 0f; v.animate().alpha(1f).setDuration(220).start() }
        }

        // Destacado que queda 3 s en pantalla: se deja listo su enlace (1.9.175, pedido del usuario), para que
        // «Reproducir» de la portada parta al instante. Solo el enlace (sin bajar video) y nunca Nuve+ (Prep)
        private var heroes: List<Card> = emptyList()
        private val prep = Runnable { if (visible) heroes.getOrNull(page)?.let { onHeroShown(it) } }
        // 31-12: el enlace a los 1,5 s (antes 3) y, si sigue ahí, a los 4 s lo esencial del video (Prep.essential)
        private val prepBytes = Runnable { if (visible) heroes.getOrNull(page)?.let { dev.tvchile.app.tv.PlayLauncher.prepareStart(itemView.context, it.type, it.id) } }
        private fun prepSoon() { ui.removeCallbacks(prep); ui.removeCallbacks(prepBytes); if (visible) { ui.postDelayed(prep, 1500); ui.postDelayed(prepBytes, 4000) } }

        /** 30-12 (como Netflix): al bajar, la imagen se mueve más lento que las filas y el logo y los botones se apagan. */
        fun parallax(off: Int) {
            val h = itemView.height.takeIf { it > 0 } ?: return
            val o = off.coerceIn(0, h)
            pager.translationY = o * 0.35f
            info.alpha = 1f - (o / (h * 0.62f)).coerceIn(0f, 1f)
        }
        fun start() { ui.removeCallbacks(next); if (count > 1 && visible) ui.postDelayed(next, HERO_EVERY_MS) }
        fun stop() { ui.removeCallbacks(next); ui.removeCallbacks(prep); ui.removeCallbacks(prepBytes) }
    }

    inner class RowVH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle); val list: RecyclerView = v.findViewById(R.id.rowList)
        var key: String? = null
    }

    // 2 (30-12): el espacio de la portada mientras llega el inicio por primera vez (tarjetas de carga)
    override fun getItemViewType(position: Int) = rows[position].heroes.let { if (it == null) 1 else if (it.isEmpty()) 2 else 0 }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 2) object : RecyclerView.ViewHolder(View(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(-1, heroH(parent.context))
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF1C1F24.toInt(), 0xFF15181C.toInt(), 0xFF000000.toInt()))
        }) {}
        else if (viewType == 0) HeroVH(inf.inflate(R.layout.item_hero, parent, false)).also { heroVH = it }
        else {
            val vh = RowVH(inf.inflate(R.layout.item_row, parent, false))
            // 30-12 (fluidez): las tarjetas de la fila que viene se preparan antes de que entre, y la fila no se vuelve a medir
            vh.list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false).apply { initialPrefetchItemCount = 4 }
            vh.list.setRecycledViewPool(pool)
            vh.list.isNestedScrollingEnabled = false
            vh.list.itemAnimator = null
            vh
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val r = rows[position]
        // 17-12: con los mismos destacados (p. ej. al volver a subir) el carrusel sigue en el título en que estaba
        if (holder is HeroVH && r.heroes != null) holder.update(r.heroes)
        else if (holder is RowVH) {
            holder.title.text = r.title
            holder.key = r.title
            holder.list.layoutParams?.let { lp ->
                // Alto fijo en las carátulas (en «Continuar viendo», según sus textos): deslizar no vuelve a medir la fila
                val h = if (r.cards.firstOrNull()?.wide == true) ViewGroup.LayoutParams.WRAP_CONTENT else holder.list.context.dp((if (r.ranked) CardsAdapter.TOP_W else CardsAdapter.POSTER_W) * 3 / 2)
                if (lp.height != h) { lp.height = h; holder.list.layoutParams = lp }
                holder.list.setHasFixedSize(h > 0)
            }
            holder.list.adapter = CardsAdapter(r.cards, onLong = if (r.title == "Continuar viendo") onLongCw else onLong, ranked = r.ranked) { c -> if (c.id.isNotEmpty()) onCard(c.type, c.id) }
            scrolls[r.title]?.let { holder.list.layoutManager?.onRestoreInstanceState(it) }
        }
    }

    // 17-12: una fila que cambió solo cambia sus tarjetas (sin volver al inicio de la fila); la portada solo si cambiaron sus títulos
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        val r = rows[position]
        if (payloads.isNotEmpty()) {
            if (holder is HeroVH && r.heroes != null) { holder.update(r.heroes); return }
            val a = (holder as? RowVH)?.takeIf { it.key == r.title }?.list?.adapter as? CardsAdapter
            if (a != null) { a.update(r.cards); return }
        }
        onBindViewHolder(holder, position)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is RowVH) holder.key?.let { scrolls[it] = holder.list.layoutManager?.onSaveInstanceState() }
    }

    // La portada solo avanza sola mientras está en pantalla
    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) { (holder as? HeroVH)?.start() }
    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) { (holder as? HeroVH)?.stop() }

    override fun getItemCount() = rows.size

    companion object {
        const val HERO_EVERY_MS = 8000L
        /** Destacados cuya carátula no cargó (15-12): no vuelven al carrusel mientras la app siga abierta */
        val brokenHeroes: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
        const val HERO_GAP_DP = 8
        /** 15-12 (demo «B»): cada página de la portada ocupa todo el ancho */
        fun heroCardW(ctx: Context) = ctx.resources.displayMetrics.widthPixels
        /** Alto de la portada: la carátula (2:3) recortada a ~1,4 veces el ancho, como mucho el 66 % del alto de la pantalla */
        // 15-12 (el usuario: «que no se ve tan vertical, se ven los personajes abajo»): el póster vertical (2:3) entero, sin recortarlo arriba ni abajo; como mucho 72 % del alto de la pantalla.
        fun heroH(ctx: Context): Int { val m = ctx.resources.displayMetrics; return minOf((m.widthPixels * 1.5f).toInt(), (m.heightPixels * 0.72f).toInt()) }
        /** «Acción • Aventura • Superhéroes» (de la ficha guardada); si aún no está, «2026 • Película» */
        fun heroTags(c: Card, d: dev.tvchile.app.tv.Api.Details?): String {
            val g = d?.genres?.take(3).orEmpty()
            return if (g.isNotEmpty()) g.joinToString("  •  ") else listOfNotNull((d?.year ?: c.year)?.toString(), CatalogUi.kind(c.type)).joinToString("  •  ")
        }
    }
}

// Tarjetas de la portada del celular: solo el póster grande (los botones van debajo, del título del centro).
// Tocar la del centro abre la ficha; tocar una de las que se asoman la trae al centro.
class HeroPagesAdapter(private val heroes: List<Card>, private val onBroken: (Card) -> Unit = {}, private val onTap: (Int, Card) -> Unit) : RecyclerView.Adapter<HeroPagesAdapter.VH>() {
    companion object {
        // En bucle (06-12, pedido del usuario): con 2 o más títulos, una lista larguísima que repite los mismos; se
        // parte en el medio, alineado al primero
        private const val LOOP = 100_000
        private val keyArtAsked: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
        /** La carátula de la portada, siempre con la misma receta (para mostrarla y para dejarla lista antes). */
        fun request(g: com.bumptech.glide.RequestManager, ctx: Context, u: String) =
            g.load(u).centerCrop().override(HomeAdapter.heroCardW(ctx), HomeAdapter.heroH(ctx)).diskCacheStrategy(DiskCacheStrategy.ALL)
        fun startOf(n: Int) = if (n > 1) LOOP / 2 - (LOOP / 2) % n else 0
    }
    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val art: ImageView = v.findViewById(R.id.heroArt); val title: TextView = v.findViewById(R.id.heroTitle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_hero_page, parent, false)
        v.clipToOutline = true // el del XML solo vale desde Android 12
        v.layoutParams = RecyclerView.LayoutParams(HomeAdapter.heroCardW(ctx), HomeAdapter.heroH(ctx))
        val vh = VH(v)
        v.setOnClickListener { val p = vh.bindingAdapterPosition; if (p >= 0) onTap(p, heroes[p % heroes.size]) }
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        // El tamaño se vuelve a medir en cada uso: al girar el celular cambia el ancho de la pantalla
        val w = HomeAdapter.heroCardW(h.itemView.context); val hh = HomeAdapter.heroH(h.itemView.context)
        (h.itemView.layoutParams as? RecyclerView.LayoutParams)?.let { lp -> if (lp.width != w || lp.height != hh) { lp.width = w; lp.height = hh; h.itemView.layoutParams = lp } }
        val c = heroes[position % heroes.size]
        h.title.text = "" // 15-12: sin el nombre escrito mientras carga la carátula
        h.itemView.contentDescription = c.title
        // 15-12 (el usuario con fotos: «¿son fondos posters? Es horrible porque son de mala calidad y con muchos textos
        // y logos»): primero la carátula vertical SIN texto de la ficha (key art de TMDB: la API la manda como `keyArt`),
        // después el fondo del título (sin texto, recortado al centro) y solo si no hay nada de eso el póster. Si la ficha
        // aún no está en memoria se espera a ella (como mucho 2,5 s) para no mostrar el póster y después cambiarlo
        val token = Any(); h.art.setTag(R.id.heroArt, token)
        // 15-12 (el usuario: «si no tiene carátula vertical no debería aparecer en el carrusel»): solo entra un título con
        // la carátula vertical sin texto (`keyArt`); si no la tiene, sale del carrusel (nada de fondos anchos recortados
        // ni pósters con letras). Una ficha guardada antes de la 1.9.460 no trae ese dato aunque exista: se pide al día
        // una vez por apertura (`keyArtAsked`) antes de sacarlo
        val d = dev.tvchile.app.tv.Api.detailsCached(c.type, c.id)
        if (d?.keyArt != null) { load(h, c, d); return }
        if (c.id.isEmpty() || c.id.startsWith("?")) { h.itemView.post { onBroken(c) }; return }
        Glide.with(h.art).clear(h.art)
        val owner = h.art.context as? androidx.lifecycle.LifecycleOwner ?: run { h.itemView.post { onBroken(c) }; return }
        owner.lifecycleScope.launch {
            var got = d ?: kotlinx.coroutines.withTimeoutOrNull(6000) { runCatching { dev.tvchile.app.tv.Api.details(c.type, c.id) }.getOrNull() }
            if (got != null && got.keyArt == null && keyArtAsked.add(c.type + ":" + c.id))
                got = kotlinx.coroutines.withTimeoutOrNull(6000) { dev.tvchile.app.tv.Api.refreshPending(c.type, c.id) } ?: got
            if (h.art.getTag(R.id.heroArt) !== token) return@launch
            if (got?.keyArt != null) load(h, c, got)
            else if (got != null || dev.tvchile.app.tv.NetWatch.online(h.art.context)) h.itemView.post { onBroken(c) }
        }
    }


    private fun load(h: VH, c: Card, d: dev.tvchile.app.tv.Api.Details?) {
        val backs = listOfNotNull(d?.keyArt)
        // 15-12 (el usuario con foto: «Héroes aparece sin carátula, si no tiene carátula no debería aparecer en el
        // carrusel»): la copia liviana de Pages de Héroes ya no existía (Pages responde una página en vez de la imagen) y
        // aquí no se probaba la de respaldo. Ahora: el grande, el normal y los de respaldo (la de TMDB o la oficial); si
        // no carga ninguno (y hay internet), el título sale del carrusel
        val urls = backs.filter { it.isNotBlank() }.distinct()
        if (urls.isEmpty()) { Glide.with(h.art).clear(h.art); h.itemView.post { onBroken(c) }; return }
        val ctx = h.art.context
        fun req(u: String) = request(Glide.with(h.art), ctx, u)
        var r = req(urls.last()).listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
            override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, first: Boolean): Boolean {
                if (dev.tvchile.app.tv.NetWatch.online(ctx)) h.itemView.post { onBroken(c) }
                return false
            }
            override fun onResourceReady(r: android.graphics.drawable.Drawable, model: Any, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, ds: com.bumptech.glide.load.DataSource, first: Boolean) = false
        })
        for (u in urls.dropLast(1).asReversed()) r = req(u).error(r)
        r.transition(DrawableTransitionOptions.withCrossFade(200)).into(h.art)
    }

    override fun getItemCount() = if (heroes.size > 1) LOOP else heroes.size
}

// Encabezado del celular (06-12, pedido del usuario: «que el carrusel funcione en todo el header, no solo en las
// carátulas»): un arrastre de lado en cualquier parte (logo, datos, botones, luz de fondo) se le pasa al carrusel, que
// se mueve y se acomoda igual que si se arrastrara una carátula. Un toque sigue siendo un toque (botones)
class HeroSwipeLayout @JvmOverloads constructor(ctx: Context, attrs: android.util.AttributeSet? = null) : android.widget.FrameLayout(ctx, attrs) {
    var target: View? = null
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var down: android.view.MotionEvent? = null
    private var dragging = false

    private fun over(t: View, e: android.view.MotionEvent): Boolean {
        val r = android.graphics.Rect(0, 0, t.width, t.height)
        offsetDescendantRectToMyCoords(t, r)
        return r.contains(e.x.toInt(), e.y.toInt())
    }

    private fun forward(e: android.view.MotionEvent) {
        val t = target ?: return
        val r = android.graphics.Rect(0, 0, t.width, t.height)
        offsetDescendantRectToMyCoords(t, r)
        val c = android.view.MotionEvent.obtain(e)
        c.offsetLocation(-r.left.toFloat(), -r.top.toFloat())
        t.dispatchTouchEvent(c)
        c.recycle()
    }

    private fun begin(e: android.view.MotionEvent) {
        downX = e.x; downY = e.y; dragging = false
        down?.recycle(); down = android.view.MotionEvent.obtain(e)
    }

    // ¿Empezó un arrastre de lado? Entonces el carrusel recibe todo desde el toque inicial
    private fun startDrag(e: android.view.MotionEvent): Boolean {
        val dx = kotlin.math.abs(e.x - downX); val dy = kotlin.math.abs(e.y - downY)
        if (dx <= slop || dx <= dy) return false
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        down?.let { forward(it) }
        return true
    }

    override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
        val t = target ?: return false
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { begin(e); if (over(t, e)) down = null.also { down?.recycle() } }
            android.view.MotionEvent.ACTION_MOVE -> if (down != null && !dragging && startDrag(e)) { forward(e); return true }
        }
        return false
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (target == null) return super.onTouchEvent(e)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { begin(e); return true } // zona sin botones: se sigue el dedo
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!dragging) { if (down == null || !startDrag(e)) return true }
                forward(e)
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (dragging) forward(e)
                dragging = false; down?.recycle(); down = null
            }
            else -> if (dragging) forward(e)
        }
        return true
    }
}
