package dev.tvchile.app.tv

import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.leanback.app.BackgroundManager
import androidx.leanback.app.DetailsSupportFragment
import androidx.leanback.widget.Action
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.ClassPresenterSelector
import androidx.leanback.widget.DetailsOverviewRow
import androidx.leanback.widget.FullWidthDetailsOverviewRowPresenter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.leanback.widget.AbstractDetailsDescriptionPresenter
import androidx.leanback.widget.Presenter
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import kotlinx.coroutines.launch

// Ficha de un título: imagen, datos, botones (Reproducir / Continuar / Tráiler) y, en series, los episodios por
// temporada. Al reproducir, abre el reproductor nativo (PlayLauncher → PlayerActivity).
class DetailFragment : DetailsSupportFragment() {
    private val presenterSelector = ClassPresenterSelector()
    private val rowsAdapter = ArrayObjectAdapter(presenterSelector)
    private lateinit var detail: Api.Details
    private var background: BackgroundManager? = null

    private val ACTION_PLAY = 1L
    private val ACTION_RESUME = 2L
    private val ACTION_RESTART = 3L
    private val ACTION_TRAILER = 4L

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        background = BackgroundManager.getInstance(requireActivity()).apply {
            if (!isAttached) attach(requireActivity().window)
            color = 0xFF0B0B10.toInt()
        }
        val type = requireActivity().intent.getStringExtra("type") ?: "movie"
        val id = requireActivity().intent.getStringExtra("id") ?: return

        val rowPresenter = FullWidthDetailsOverviewRowPresenter(DescriptionPresenter())
        rowPresenter.onActionClickedListener = androidx.leanback.widget.OnActionClickedListener { action -> onAction(action) }
        presenterSelector.addClassPresenter(DetailsOverviewRow::class.java, rowPresenter)
        presenterSelector.addClassPresenter(ListRow::class.java, ListRowPresenter())
        adapter = rowsAdapter

        onItemViewClickedListener = OnItemViewClickedListener { _, item, _, _ ->
            if (item is Api.Episode) PlayLauncher.playEpisode(requireContext(), detail, item.season, item.episode)
        }

        lifecycleScope.launch {
            Api.ensureConfig(requireContext())
            try {
                detail = Api.details(type, id)
                show()
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "No se pudo abrir la ficha: ${e.message}", Toast.LENGTH_LONG).show()
                requireActivity().finish()
            }
        }
    }

    private fun show() {
        val row = DetailsOverviewRow(detail)
        // Imagen: el póster
        detail.poster?.let { url ->
            Glide.with(this).load(url).into(object : CustomTarget<Drawable>() {
                override fun onResourceReady(resource: Drawable, t: Transition<in Drawable>?) { row.imageDrawable = resource }
                override fun onLoadCleared(placeholder: Drawable?) {}
            })
        }
        // Fondo: el backdrop
        (detail.backdrop ?: detail.poster)?.let { url ->
            Glide.with(this).load(url).into(object : CustomTarget<Drawable>() {
                override fun onResourceReady(resource: Drawable, t: Transition<in Drawable>?) { background?.drawable = resource }
                override fun onLoadCleared(placeholder: Drawable?) {}
            })
        }

        val actions = ArrayObjectAdapter()
        val cw = ContinueWatching.load(requireContext()).firstOrNull { it.optString("id") == detail.id }
        if (detail.type == "series") {
            if (cw != null) actions.add(Action(ACTION_RESUME, "▶ Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}"))
            val first = detail.seasons.firstOrNull()?.episodes?.firstOrNull()
            if (first != null) actions.add(Action(ACTION_PLAY, if (cw != null) "Desde el principio" else "▶ Reproducir T${first.season}:E${first.episode}"))
        } else {
            if (cw != null) actions.add(Action(ACTION_RESUME, "▶ Continuar"))
            actions.add(Action(if (cw != null) ACTION_RESTART else ACTION_PLAY, if (cw != null) "Desde el inicio" else "▶ Reproducir"))
        }
        if (detail.trailer != null) actions.add(Action(ACTION_TRAILER, "Tráiler"))
        row.actionsAdapter = actions
        rowsAdapter.add(row)

        // Series: una fila por temporada con sus episodios
        if (detail.type == "series") {
            for (s in detail.seasons) {
                val a = ArrayObjectAdapter(EpisodePresenter())
                a.addAll(0, s.episodes)
                rowsAdapter.add(ListRow(HeaderItem("Temporada ${s.number}"), a))
            }
        }
    }

    private fun onAction(action: Action) {
        val cw = ContinueWatching.load(requireContext()).firstOrNull { it.optString("id") == detail.id }
        val pos = cw?.optDouble("pos", 0.0) ?: 0.0
        when (action.id) {
            ACTION_PLAY -> if (detail.type == "series") {
                val first = detail.seasons.firstOrNull()?.episodes?.firstOrNull() ?: return
                PlayLauncher.playEpisode(requireContext(), detail, first.season, first.episode)
            } else PlayLauncher.playMovie(requireContext(), detail)
            ACTION_RESTART -> PlayLauncher.playMovie(requireContext(), detail)
            ACTION_RESUME -> if (detail.type == "series") {
                PlayLauncher.playEpisode(requireContext(), detail, cw?.optInt("season") ?: 1, cw?.optInt("episode") ?: 1, pos)
            } else PlayLauncher.playMovie(requireContext(), detail, pos)
            ACTION_TRAILER -> detail.trailer?.let {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
                    .onFailure { Toast.makeText(requireContext(), "No hay app para abrir el tráiler.", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    // Textos de la ficha (título, datos, sinopsis)
    private class DescriptionPresenter : AbstractDetailsDescriptionPresenter() {
        override fun onBindDescription(vh: ViewHolder, item: Any) {
            val d = item as Api.Details
            vh.title.text = d.title
            val meta = listOfNotNull(
                d.year?.toString(),
                d.rating?.let { "★ ${"%.1f".format(it)}" },
                d.runtime?.let { "$it min" },
                d.genres.take(3).joinToString(", ").ifEmpty { null },
            ).joinToString("  ·  ")
            vh.subtitle.text = meta
            vh.body.text = d.overview ?: ""
        }
    }
}
