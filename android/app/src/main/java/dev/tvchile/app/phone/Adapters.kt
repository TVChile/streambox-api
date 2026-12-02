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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import dev.tvchile.app.R
import dev.tvchile.app.tv.CatalogUi

// Interfaz nativa del Catálogo en el celular (1.9.142: portada tipo plataformas de pago, filas y tarjetas nuevas).
// Reusa el cliente de API y el reproductor. Las tarjetas y filas (Card / RowModel) las comparte la TV.
data class Card(
    val id: String, val type: String, val title: String, val subtitle: String?, val image: String?, val wide: Boolean,
    val progress: Float = 0f, val year: Int? = null,
    // 1.9.194: otra imagen por si la primera no existe (búsqueda: el póster oficial de Cinemeta y, si no hay, el del índice)
    val alt: String? = null,
)

/** Tarjeta de un título: el póster OFICIAL (Cinemeta) y de respaldo el que trajo la API (1.9.194, pedido del usuario:
 *  «hay títulos que tienen portadas raras»: el índice a veces guardaba otra imagen de TMDB, no el póster).
 *  1.9.238: en TODAS las filas (inicio, Mi lista, sugerencias, búsqueda), no solo en la búsqueda (pedido del usuario con
 *  foto: «La edad dorada» mostraba una imagen apaisada de la serie, 342x192, en vez de su carátula). */
private val TT = Regex("tt\\d+") // armada una vez (antes, una por tarjeta)
fun searchCard(it: dev.tvchile.app.tv.Api.Item): Card {
    // 1.9.229: un póster cambiado a mano en /mifuente manda sobre el oficial
    val official = if (!it.posterEdited && TT.matches(it.id)) "https://images.metahub.space/poster/medium/${it.id}/img" else null
    // 22-11: la copia liviana de Pages (PosterMirror: WebP del tamaño de la tarjeta) y, si falla, el oficial
    val light = if (official != null) dev.tvchile.app.tv.PosterMirror.url(it.id) else null
    // 01-12 (pedido del usuario: «portadas en español por defecto»): la de TMDB que entrega la API (la API elige la
    // española cuando existe y ya revisó que sea vertical) va antes que la oficial de Cinemeta, que casi siempre es en inglés
    val tmdb = it.poster?.takeIf { p -> p.contains("image.tmdb.org/") }
    if (light != null) return Card(it.id, it.type, it.title, null, light, false, year = it.year, alt = tmdb ?: official)
    if (tmdb != null) return Card(it.id, it.type, it.title, null, tmdb, false, year = it.year, alt = official)
    return Card(it.id, it.type, it.title, null, official ?: it.poster, false, year = it.year, alt = if (official != null) it.poster else null)
}

// Fila de inicio. heroes != null -> es la portada (carrusel de destacados); si no, una fila de tarjetas.
// type: "movie" | "series" | "" (para el filtro Todo / Películas / Series).
class RowModel(val title: String, val cards: List<Card>, val heroes: List<Card>? = null, val type: String = "")

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Carga una imagen con un fundido corto (aparece suave en vez de "saltar"); sin dirección, deja la tarjeta vacía. */
fun ImageView.loadFade(url0: String?, alt0: String? = null) {
    // 29-11 (pedido del usuario): sin imagen propia (p. ej. un capítulo sin foto) se usa directo la de respaldo
    val url = url0?.takeIf { it.isNotBlank() } ?: alt0?.takeIf { it.isNotBlank() }
    val alt = alt0?.takeIf { it.isNotBlank() && it != url }
    // 1.9.234: también el póster ya achicado queda en el disco (DiskCacheStrategy.ALL): al abrir la app (memoria vacía) se lee
    // el chico ya recortado en vez de volver a decodificar y recortar el original en cada tarjeta
    if (url != null) Glide.with(context).load(url).diskCacheStrategy(DiskCacheStrategy.ALL).centerCrop().transition(DrawableTransitionOptions.withCrossFade(180))
        .let { r -> if (alt != null) r.error(Glide.with(context).load(alt).diskCacheStrategy(DiskCacheStrategy.ALL).centerCrop()) else r }.into(this)
    else { Glide.with(context).clear(this); setImageDrawable(null) }
}

// Fila horizontal de tarjetas (póster 2:3, o apaisada para "Continuar viendo"). gridWidth>0 = modo cuadrícula.
class CardsAdapter(private val cards: List<Card>, private val gridWidth: Int = 0, private val onClick: (Card) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    inner class Poster(v: View) : RecyclerView.ViewHolder(v) { val img: ImageView = v.findViewById(R.id.poster); val name: TextView = v.findViewById(R.id.posterName) }
    inner class Cw(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.cover); val badge: TextView = v.findViewById(R.id.badge)
        val title: TextView = v.findViewById(R.id.cwTitle); val bar: View = v.findViewById(R.id.cwBar)
    }

    override fun getItemViewType(position: Int) = if (cards[position].wide) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        // clipToOutline en código: el del XML solo vale desde Android 12 (esquinas redondeadas)
        return if (viewType == 1) Cw(inf.inflate(R.layout.item_cw, parent, false).apply { clipToOutline = true })
        else {
            val v = inf.inflate(R.layout.item_poster, parent, false).apply { clipToOutline = true }
            if (gridWidth > 0) v.layoutParams = v.layoutParams.apply { width = gridWidth; height = gridWidth * 3 / 2 }
            Poster(v)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val c = cards[position]
        if (holder is Cw) bindCw(holder.title, holder.badge, holder.bar, holder.cover, c)
        else if (holder is Poster) { holder.name.text = c.title; holder.img.loadFade(c.image, c.alt) }
        holder.itemView.setOnClickListener { onClick(c) }
    }

    override fun getItemCount() = cards.size

    companion object {
        /** Llena una tarjeta de "Continuar viendo" (la misma en la TV y el celular). */
        fun bindCw(title: TextView, sub: TextView, bar: View, cover: ImageView, c: Card) {
            title.text = c.title
            sub.text = c.subtitle ?: ""; sub.visibility = if (c.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
            bar.pivotX = 0f; bar.scaleX = c.progress.coerceIn(0.03f, 1f)
            cover.loadFade(c.image, c.alt)
        }
    }
}

// Inicio: portada (carrusel de destacados) arriba y filas debajo.
class HomeAdapter(
    private val onCard: (String, String) -> Unit,
    private val onHeroPlay: (Card) -> Unit,
    private val onHeroInfo: (Card) -> Unit,
    private val onHeroShown: (Card) -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var rows: List<RowModel> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    fun submit(list: List<RowModel>) { rows = list; notifyDataSetChanged() }

    // ---------- Portada: un título destacado por página, se desliza con el dedo y avanza sola cada 8 s ----------
    inner class HeroVH(v: View) : RecyclerView.ViewHolder(v) {
        val pager: RecyclerView = v.findViewById(R.id.heroPager)
        val dots: LinearLayout = v.findViewById(R.id.heroDots)
        private val ui = Handler(Looper.getMainLooper())
        private var count = 0
        private var page = 0
        private val next = object : Runnable {
            override fun run() {
                if (count > 1) { pager.smoothScrollToPosition((page + 1) % count); ui.postDelayed(this, HERO_EVERY_MS) }
            }
        }

        init {
            pager.layoutManager = LinearLayoutManager(v.context, LinearLayoutManager.HORIZONTAL, false)
            PagerSnapHelper().attachToRecyclerView(pager)
            pager.isNestedScrollingEnabled = false
            pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                    if (state == RecyclerView.SCROLL_STATE_DRAGGING) { ui.removeCallbacks(next); return } // con el dedo encima no avanza sola
                    if (state != RecyclerView.SCROLL_STATE_IDLE) return
                    val p = (rv.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
                    if (p >= 0) { page = p; paintDots() }
                    start(); prepSoon()
                }
            })
        }

        fun bind(heroes: List<Card>) {
            count = heroes.size; page = 0; this.heroes = heroes; prepSoon()
            pager.adapter = HeroPagesAdapter(heroes, onHeroPlay, onHeroInfo)
            dots.removeAllViews()
            if (count > 1) repeat(count) {
                dots.addView(View(dots.context).apply { setBackgroundResource(R.drawable.pm_dot) },
                    LinearLayout.LayoutParams(dots.context.dp(8), dots.context.dp(8)).apply { marginStart = dots.context.dp(4); marginEnd = dots.context.dp(4) })
            }
            paintDots(); start()
        }

        // Destacado que queda 3 s en pantalla: se deja listo su enlace (1.9.175, pedido del usuario), para que
        // «Reproducir» de la portada parta al instante. Solo el enlace (sin bajar video) y nunca Nuve+ (Prep)
        private var heroes: List<Card> = emptyList()
        private val prep = Runnable { heroes.getOrNull(page)?.let { onHeroShown(it) } }
        private fun prepSoon() { ui.removeCallbacks(prep); ui.postDelayed(prep, 3000) }

        private fun paintDots() { for (i in 0 until dots.childCount) dots.getChildAt(i).alpha = if (i == page) 1f else 0.35f }
        fun start() { ui.removeCallbacks(next); if (count > 1) ui.postDelayed(next, HERO_EVERY_MS) }
        fun stop() { ui.removeCallbacks(next); ui.removeCallbacks(prep) }
    }

    inner class RowVH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle); val list: RecyclerView = v.findViewById(R.id.rowList)
    }

    override fun getItemViewType(position: Int) = if (rows[position].heroes != null) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeroVH(inf.inflate(R.layout.item_hero, parent, false))
        else {
            val vh = RowVH(inf.inflate(R.layout.item_row, parent, false))
            vh.list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
            vh.list.setRecycledViewPool(pool)
            vh.list.isNestedScrollingEnabled = false
            vh
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val r = rows[position]
        if (holder is HeroVH && r.heroes != null) holder.bind(r.heroes)
        else if (holder is RowVH) {
            holder.title.text = r.title
            holder.list.adapter = CardsAdapter(r.cards) { c -> onCard(c.type, c.id) }
        }
    }

    // La portada solo avanza sola mientras está en pantalla
    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) { (holder as? HeroVH)?.start() }
    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) { (holder as? HeroVH)?.stop() }

    override fun getItemCount() = rows.size

    companion object { const val HERO_EVERY_MS = 8000L }
}

// Páginas de la portada del celular: el póster grande del título en una tarjeta redondeada, con su luz de fondo
// (el mismo póster muy achicado y estirado: queda como un desenfoque suave, sin gastar nada) y los botones.
class HeroPagesAdapter(private val heroes: List<Card>, private val onPlay: (Card) -> Unit, private val onInfo: (Card) -> Unit) : RecyclerView.Adapter<HeroPagesAdapter.VH>() {
    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val ambient: ImageView = v.findViewById(R.id.heroAmbient); val card: View = v.findViewById(R.id.heroCard)
        val art: ImageView = v.findViewById(R.id.heroArt); val name: TextView = v.findViewById(R.id.heroName)
        val kind: TextView = v.findViewById(R.id.heroKind)
        val play: View = v.findViewById(R.id.heroPlay); val more: View = v.findViewById(R.id.heroMore)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_hero_page, parent, false)
        val vh = VH(v)
        vh.card.clipToOutline = true // el del XML solo vale desde Android 12
        // La tarjeta: casi todo el ancho en un celular (tope 360 dp en tablets o apaisado), póster 2:3
        val ctx = parent.context
        val w = minOf(ctx.resources.displayMetrics.widthPixels - ctx.dp(56), ctx.dp(360))
        vh.card.layoutParams = vh.card.layoutParams.apply { width = w; height = w * 3 / 2 }
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val c = heroes[position]
        h.name.text = c.title
        h.kind.text = listOfNotNull(CatalogUi.kind(c.type), c.year?.toString()).joinToString("  ·  ")
        if (c.image != null) {
            Glide.with(h.art).load(CatalogUi.bigPoster(c.image)).centerCrop()
                .thumbnail(Glide.with(h.art).load(c.image).centerCrop()) // mientras llega el grande, el chico que ya está en caché
                .transition(DrawableTransitionOptions.withCrossFade(200)).into(h.art)
            Glide.with(h.ambient).load(c.image).override(24, 36).centerCrop().into(h.ambient)
        } else { Glide.with(h.art).clear(h.art); Glide.with(h.ambient).clear(h.ambient) }
        h.play.setOnClickListener { onPlay(c) }
        h.more.setOnClickListener { onInfo(c) }
        h.card.setOnClickListener { onInfo(c) }
    }

    override fun getItemCount() = heroes.size
}
