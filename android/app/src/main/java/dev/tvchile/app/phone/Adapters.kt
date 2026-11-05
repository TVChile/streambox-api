package dev.tvchile.app.phone

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.tv.Api

// Interfaz nativa del celular con el diseño de Nuvio. Reusa el cliente de API y el reproductor.
data class Card(val id: String, val type: String, val title: String, val subtitle: String?, val image: String?, val wide: Boolean, val progress: Float = 0f)

// Fila de inicio. hero != null -> es la portada; si no, una fila de tarjetas.
class RowModel(val title: String, val cards: List<Card>, val hero: Hero? = null)
class Hero(val id: String, val type: String, val title: String, val overview: String?, val image: String?)

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

// Fila horizontal de tarjetas (póster 2:3, o apaisada para "Continuar viendo"). gridWidth>0 = modo cuadrícula.
class CardsAdapter(private val cards: List<Card>, private val gridWidth: Int = 0, private val onClick: (Card) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    inner class Poster(v: View) : RecyclerView.ViewHolder(v) { val img: ImageView = v.findViewById(R.id.poster) }
    inner class Cw(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.cover); val badge: TextView = v.findViewById(R.id.badge)
        val title: TextView = v.findViewById(R.id.cwTitle); val bar: View = v.findViewById(R.id.cwBar)
    }

    override fun getItemViewType(position: Int) = if (cards[position].wide) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 1) Cw(inf.inflate(R.layout.item_cw, parent, false))
        else {
            val v = inf.inflate(R.layout.item_poster, parent, false)
            if (gridWidth > 0) v.layoutParams = v.layoutParams.apply { width = gridWidth; height = gridWidth * 189 / 126 }
            Poster(v)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val c = cards[position]
        val ctx = holder.itemView.context
        if (holder is Cw) {
            holder.badge.text = c.subtitle ?: ""
            holder.badge.visibility = if (c.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
            holder.title.text = c.title
            holder.bar.layoutParams = holder.bar.layoutParams.apply { width = (ctx.dp(34) * c.progress.coerceIn(0.03f, 1f)).toInt() }
            loadInto(holder.cover, c.image)
        } else if (holder is Poster) {
            loadInto(holder.img, c.image)
        }
        holder.itemView.setOnClickListener { onClick(c) }
    }

    private fun loadInto(iv: ImageView, url: String?) {
        if (url != null) Glide.with(iv.context).load(url).centerCrop().into(iv)
        else { Glide.with(iv.context).clear(iv); iv.setImageDrawable(null) }
    }

    override fun getItemCount() = cards.size
}

// Inicio: portada (hero) arriba y filas debajo (la primera fila sube un poco sobre el hero, como Nuvio).
class HomeAdapter(private val onCard: (String, String) -> Unit, private val onHero: (Hero) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var rows: List<RowModel> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    fun submit(list: List<RowModel>) { rows = list; notifyDataSetChanged() }

    inner class HeroVH(v: View) : RecyclerView.ViewHolder(v) {
        val bg: ImageView = v.findViewById(R.id.heroBg); val title: TextView = v.findViewById(R.id.heroTitle)
        val overview: TextView = v.findViewById(R.id.heroOverview)
        val play: View = v.findViewById(R.id.heroPlay); val more: View = v.findViewById(R.id.heroMore)
    }
    inner class RowVH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle); val list: RecyclerView = v.findViewById(R.id.rowList)
    }

    override fun getItemViewType(position: Int) = if (rows[position].hero != null) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeroVH(inf.inflate(R.layout.item_hero, parent, false))
        else {
            val v = inf.inflate(R.layout.item_row, parent, false)
            val vh = RowVH(v)
            vh.list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
            vh.list.setRecycledViewPool(pool)
            vh.list.isNestedScrollingEnabled = false
            return vh
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val r = rows[position]
        if (holder is HeroVH && r.hero != null) {
            val h = r.hero
            holder.title.text = h.title
            holder.overview.text = h.overview ?: ""
            holder.overview.visibility = if (h.overview.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (h.image != null) Glide.with(holder.bg.context).load(h.image).centerCrop().into(holder.bg) else holder.bg.setImageDrawable(null)
            holder.play.setOnClickListener { onHero(h) }
            holder.more.setOnClickListener { onHero(h) }
            holder.itemView.setOnClickListener { onHero(h) }
        } else if (holder is RowVH) {
            holder.title.text = r.title
            holder.list.adapter = CardsAdapter(r.cards) { c -> onCard(c.type, c.id) }
            // La primera fila sube sobre el hero (efecto Nuvio)
            (holder.itemView.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.topMargin = if (position == 1) -holder.itemView.context.dp(56) else 0
                holder.itemView.layoutParams = it
            }
        }
    }

    override fun getItemCount() = rows.size
}
