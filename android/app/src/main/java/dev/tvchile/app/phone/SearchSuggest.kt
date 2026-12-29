package dev.tvchile.app.phone

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R

/**
 * Búsqueda del celular sin escribir (15-12, como Netflix, maqueta elegida por el usuario): una sola lista que se desliza
 * con lo de arriba (títulos y búsquedas recientes), las «Series y películas recomendadas» (imagen ancha a la izquierda,
 * nombre y un círculo con ▶) y lo de abajo (categorías). Tocar la fila abre la ficha; tocar ▶ reproduce.
 * Las imágenes son los fondos de Cinemeta (0 peticiones a la API).
 */
class SuggestAdapter(
    private val heads: List<View>,
    private val cards: List<Card>,
    private val tail: List<View>,
    private val onOpen: (Card) -> Unit,
    private val onPlay: (Card) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private class Fixed(v: View) : RecyclerView.ViewHolder(v)
    private class Row(v: View, val img: ImageView, val name: TextView, val play: View) : RecyclerView.ViewHolder(v)

    override fun getItemCount() = heads.size + cards.size + tail.size

    // Cada vista fija tiene su propio tipo (nunca se reusan entre lugares); las filas recomendadas, tipo 0
    override fun getItemViewType(position: Int): Int = when {
        position < heads.size -> 1 + position
        position < heads.size + cards.size -> 0
        else -> 1000 + position - heads.size - cards.size
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType >= 1000) return Fixed(tail[viewType - 1000].also { (it.parent as? ViewGroup)?.removeView(it) })
        if (viewType >= 1) return Fixed(heads[viewType - 1].also { (it.parent as? ViewGroup)?.removeView(it) })
        val ctx = parent.context
        val w = imgW(ctx); val h = imgH(ctx)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF16161A.toInt()); isClickable = true; foreground = ctx.getDrawable(R.drawable.nv_press)
            layoutParams = RecyclerView.LayoutParams(-1, h).apply { bottomMargin = ctx.dp(6) }
        }
        val img = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF22262C.toInt()) }
        row.addView(img, LinearLayout.LayoutParams(w, h))
        val name = TextView(ctx).apply {
            setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; setTypeface(typeface, Typeface.BOLD); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        row.addView(name, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = ctx.dp(16); rightMargin = ctx.dp(8) })
        val play = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_play); setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(8), ctx.dp(10))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(ctx.dp(2), 0xFFFFFFFF.toInt()) }
            foreground = ctx.getDrawable(R.drawable.nv_press); isClickable = true
            contentDescription = "Reproducir"
        }
        row.addView(play, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)).apply { rightMargin = ctx.dp(14) })
        return Row(row, img, name, play)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is Row) return
        val c = cards[position - heads.size]
        val ctx = holder.itemView.context
        holder.name.text = c.title
        // El fondo ancho del título (Cinemeta) y, si no hay, su carátula
        holder.img.loadFade(wideOf(c), c.alt ?: c.image, null, imgW(ctx), imgH(ctx))
        holder.itemView.setOnClickListener { cards.getOrNull(holder.bindingAdapterPosition - heads.size)?.let(onOpen) }
        holder.play.setOnClickListener { cards.getOrNull(holder.bindingAdapterPosition - heads.size)?.let(onPlay) }
    }

    companion object {
        private fun imgW(ctx: Context) = (ctx.resources.displayMetrics.widthPixels * 0.37f).toInt().coerceAtMost(ctx.dp(260))
        private fun imgH(ctx: Context) = imgW(ctx) * 52 / 100
        // 29-12 (el usuario: «esas imágenes de ahí siempre tardan en cargar»): se pedía el fondo grande (el de Moana, 931 KB)
        // para una miniatura de ~400 px; el chico es de 480x270 (39 KB)
        internal fun wideOf(c: Card) = dev.tvchile.app.tv.CatalogUi.backdropOf(c.id)?.replace("/medium/", "/small/")

        /** Las recomendadas, listas antes de abrir la Búsqueda (desde el Inicio), con la misma receta de loadFade. */
        fun warm(app: Context, cards: List<Card>) {
            val w = imgW(app); val h = imgH(app)
            for (c in cards) { val u = wideOf(c) ?: continue
                dev.tvchile.app.tv.ImgLane.run { r -> com.bumptech.glide.Glide.with(app).load(u).diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL).centerCrop()
                    .priority(com.bumptech.glide.Priority.LOW).override(w, h).listener(dev.tvchile.app.tv.ImgLane.listener(r)).preload(w, h) } }
        }
    }
}

/** Píldoras que bajan de línea cuando no caben (como la maqueta de «Búsquedas recientes»). */
class FlowLayout(ctx: Context, private val gap: Int) : ViewGroup(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams
            c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
                if (lp.height > 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gap; lineH = 0 }
            x += c.measuredWidth + gap
            lineH = maxOf(lineH, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + lineH + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gap; lineH = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gap
            lineH = maxOf(lineH, c.measuredHeight)
        }
    }
}
