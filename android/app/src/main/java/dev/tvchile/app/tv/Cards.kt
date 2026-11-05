package dev.tvchile.app.tv

import android.view.ViewGroup
import androidx.leanback.widget.ImageCardView
import androidx.leanback.widget.Presenter
import com.bumptech.glide.Glide
import org.json.JSONObject

// Una tarjeta de "Continuar viendo" (del almacenamiento del equipo)
data class CwItem(val id: String, val type: String, val title: String, val image: String?, val sub: String?)

fun cwFrom(o: JSONObject): CwItem {
    val type = o.optString("type")
    val sub = if (type == "series") "T${o.optInt("season")}:E${o.optInt("episode")}" else "Continuar"
    val img = o.optString("backdrop").ifEmpty { o.optString("poster") }.ifEmpty { null }
    return CwItem(o.optString("id"), type, o.optString("title"), img, sub)
}

// Tarjeta con póster (2:3) para películas y series del catálogo
class CardPresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val card = ImageCardView(parent.context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setMainImageDimensions(dp(parent, 126), dp(parent, 189))
            mainImageView.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        }
        return ViewHolder(card)
    }

    override fun onBindViewHolder(vh: ViewHolder, item: Any) {
        val it = item as Api.Item
        val card = vh.view as ImageCardView
        card.titleText = it.title
        card.contentText = it.year?.toString() ?: (if (it.type == "series") "Serie" else "Película")
        card.mainImageView.setBackgroundColor(0xFF1A1A22.toInt())
        if (it.poster != null) Glide.with(card.context).load(it.poster).centerCrop().into(card.mainImageView)
        else card.mainImageView.setImageDrawable(null)
    }

    override fun onUnbindViewHolder(vh: ViewHolder) {
        val card = vh.view as ImageCardView
        Glide.with(card.context).clear(card.mainImageView)
        card.mainImage = null
    }
}

// Tarjeta ancha (16:9) para "Continuar viendo"
class ContinuePresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val card = ImageCardView(parent.context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setMainImageDimensions(dp(parent, 300), dp(parent, 169))
            mainImageView.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        }
        return ViewHolder(card)
    }

    override fun onBindViewHolder(vh: ViewHolder, item: Any) {
        val it = item as CwItem
        val card = vh.view as ImageCardView
        card.titleText = it.title
        card.contentText = it.sub
        card.mainImageView.setBackgroundColor(0xFF1A1A22.toInt())
        if (it.image != null) Glide.with(card.context).load(it.image).centerCrop().into(card.mainImageView)
        else card.mainImageView.setImageDrawable(null)
    }

    override fun onUnbindViewHolder(vh: ViewHolder) {
        val card = vh.view as ImageCardView
        Glide.with(card.context).clear(card.mainImageView)
        card.mainImage = null
    }
}

// Tarjeta de un episodio (en la ficha de una serie)
class EpisodePresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val card = ImageCardView(parent.context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setMainImageDimensions(dp(parent, 256), dp(parent, 144))
            mainImageView.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        }
        return ViewHolder(card)
    }

    override fun onBindViewHolder(vh: ViewHolder, item: Any) {
        val e = item as Api.Episode
        val card = vh.view as ImageCardView
        card.titleText = "E${e.episode} · ${e.title}"
        card.contentText = "Temporada ${e.season}"
        card.mainImageView.setBackgroundColor(0xFF1A1A22.toInt())
        if (e.thumbnail != null) Glide.with(card.context).load(e.thumbnail).centerCrop().into(card.mainImageView)
        else card.mainImageView.setImageDrawable(null)
    }

    override fun onUnbindViewHolder(vh: ViewHolder) {
        val card = vh.view as ImageCardView
        Glide.with(card.context).clear(card.mainImageView)
        card.mainImage = null
    }
}

private fun dp(parent: ViewGroup, v: Int) = (v * parent.resources.displayMetrics.density).toInt()
