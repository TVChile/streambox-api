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

// Interfaz nativa del celular (táctil). Reusa el mismo cliente de API y el reproductor; nada de WebView.
data class Card(val id: String, val type: String, val title: String, val subtitle: String?, val image: String?, val wide: Boolean)
data class RowModel(val title: String, val cards: List<Card>)

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

// Fila horizontal de tarjetas (pósters o, en "Continuar viendo", tarjetas anchas)
class CardsAdapter(private val cards: List<Card>, private val onClick: (Card) -> Unit) : RecyclerView.Adapter<CardsAdapter.VH>() {
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val poster: ImageView = v.findViewById(R.id.poster)
        val label: TextView = v.findViewById(R.id.label)
        val sub: TextView = v.findViewById(R.id.sub)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_poster, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = cards[position]
        val ctx = holder.itemView.context
        val w = if (c.wide) ctx.dp(200) else ctx.dp(120)
        val h = if (c.wide) ctx.dp(112) else ctx.dp(180)
        holder.poster.layoutParams = holder.poster.layoutParams.apply { width = w; height = h }
        for (tv in listOf(holder.label, holder.sub)) tv.layoutParams = tv.layoutParams.apply { width = w }
        holder.label.text = c.title
        holder.sub.text = c.subtitle ?: ""
        holder.sub.visibility = if (c.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (c.image != null) Glide.with(ctx).load(c.image).centerCrop().into(holder.poster)
        else { Glide.with(ctx).clear(holder.poster); holder.poster.setImageDrawable(null) }
        holder.itemView.setOnClickListener { onClick(c) }
    }

    override fun getItemCount() = cards.size
}

// Lista vertical de filas (cada una con su título y su fila horizontal)
class RowsAdapter(private val onClick: (Card) -> Unit) : RecyclerView.Adapter<RowsAdapter.VH>() {
    private var rows: List<RowModel> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    fun submit(list: List<RowModel>) { rows = list; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val list: RecyclerView = v.findViewById(R.id.rowList)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false)
        val vh = VH(v)
        vh.list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
        vh.list.setRecycledViewPool(pool)
        return vh
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = rows[position]
        holder.title.text = r.title
        holder.list.adapter = CardsAdapter(r.cards, onClick)
    }

    override fun getItemCount() = rows.size
}

// Fila de episodios (en la ficha de una serie)
class EpisodesAdapter(private val eps: List<Api.Episode>, private val onClick: (Api.Episode) -> Unit) : RecyclerView.Adapter<EpisodesAdapter.VH>() {
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val title: TextView = v.findViewById(R.id.epTitle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = eps[position]
        holder.title.text = "E${e.episode} · ${e.title}"
        if (e.thumbnail != null) Glide.with(holder.itemView.context).load(e.thumbnail).centerCrop().into(holder.thumb)
        else { Glide.with(holder.itemView.context).clear(holder.thumb); holder.thumb.setImageDrawable(null) }
        holder.itemView.setOnClickListener { onClick(e) }
    }

    override fun getItemCount() = eps.size
}
