package dev.tvchile.app.tv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.phone.dp

// Tarjetas de la TV (diseño Nuvio): foco azul (anillo + escala 1.04) y, al enfocar, actualizan el fondo del título.
class TvCardsAdapter(private val cards: List<Card>, private val onFocus: (Card) -> Unit, private val onClick: (Card) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    inner class Poster(v: View) : RecyclerView.ViewHolder(v) { val img: ImageView = v.findViewById(R.id.poster) }
    inner class Cw(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.cover); val badge: TextView = v.findViewById(R.id.badge)
        val title: TextView = v.findViewById(R.id.cwTitle); val bar: View = v.findViewById(R.id.cwBar)
    }

    override fun getItemViewType(position: Int) = if (cards[position].wide) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        val v = inf.inflate(if (viewType == 1) R.layout.item_cw else R.layout.item_poster, parent, false)
        v.foreground = null // en TV el realce es el anillo de foco, no el "ripple"
        return if (viewType == 1) Cw(v) else Poster(v)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val c = cards[position]
        val ctx = holder.itemView.context
        if (holder is Cw) {
            holder.badge.text = c.subtitle ?: ""; holder.badge.visibility = if (c.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
            holder.title.text = c.title
            holder.bar.layoutParams = holder.bar.layoutParams.apply { width = (ctx.dp(34) * c.progress.coerceIn(0.03f, 1f)).toInt() }
            load(holder.cover, c.image)
        } else if (holder is Poster) load(holder.img, c.image)
        val v = holder.itemView
        v.setOnFocusChangeListener { _, has ->
            v.animate().scaleX(if (has) 1.04f else 1f).scaleY(if (has) 1.04f else 1f).setDuration(120).start()
            v.foreground = if (has) ctx.getDrawable(R.drawable.nv_focus_ring) else null
            v.elevation = if (has) ctx.dp(8).toFloat() else 0f
            if (has) onFocus(c)
        }
        v.setOnClickListener { onClick(c) }
    }

    private fun load(iv: ImageView, url: String?) {
        if (url != null) Glide.with(iv.context).load(url).centerCrop().into(iv)
        else { Glide.with(iv.context).clear(iv); iv.setImageDrawable(null) }
    }

    override fun getItemCount() = cards.size
}

// Filas de la TV (título + fila horizontal de tarjetas). En Nuvio el título de la fila es fino y pequeño.
class TvRowsAdapter(private val onFocus: (Card) -> Unit, private val onClick: (Card) -> Unit) : RecyclerView.Adapter<TvRowsAdapter.VH>() {
    private var rows: List<RowModel> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()
    fun submit(list: List<RowModel>) { rows = list; notifyDataSetChanged() }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle); val list: RecyclerView = v.findViewById(R.id.rowList)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false)
        val vh = VH(v)
        vh.title.textSize = 16f; vh.title.setTextColor(0xFFF4F4F6.toInt())
        vh.title.setPadding(parent.context.dp(28), 0, parent.context.dp(28), parent.context.dp(6))
        vh.title.setTypeface(vh.title.typeface, android.graphics.Typeface.NORMAL)
        vh.list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
        vh.list.setRecycledViewPool(pool)
        vh.list.setPaddingRelative(parent.context.dp(28), parent.context.dp(8), parent.context.dp(28), parent.context.dp(16))
        vh.list.clipToPadding = false
        vh.list.isNestedScrollingEnabled = false
        return vh
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = rows[position]
        holder.title.text = r.title
        holder.list.adapter = TvCardsAdapter(r.cards, onFocus, onClick)
    }

    override fun getItemCount() = rows.size
}
