package dev.tvchile.app.tv

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.leanback.app.BrowseSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

// Pantalla de inicio: filas con las mismas listas que la web (/v1/home) y "Continuar viendo" (del equipo). D-pad,
// búsqueda arriba. El trabajo pesado (red) va en segundo plano; la lista se arma cuando llega.
class HomeFragment : BrowseSupportFragment() {
    private val rowsAdapter = ArrayObjectAdapter(ListRowPresenter())

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        title = "Películas y Series"
        headersState = HEADERS_ENABLED
        isHeadersTransitionOnBackEnabled = true
        brandColor = 0xFF000000.toInt()
        searchAffordanceColor = 0xFF1E88E5.toInt()
        adapter = rowsAdapter

        setOnSearchClickedListener {
            startActivity(Intent(requireContext(), SearchActivity::class.java))
        }
        onItemViewClickedListener = OnItemViewClickedListener { _, item, _, _ ->
            when (item) {
                is Api.Item -> openDetail(item.type, item.id)
                is CwItem -> openDetail(item.type, item.id)
            }
        }
        load()
    }

    override fun onResume() {
        super.onResume()
        // Al volver del reproductor, se refresca "Continuar viendo"
        if (rowsAdapter.size() > 0) refreshContinue()
    }

    private fun openDetail(type: String, id: String) {
        startActivity(Intent(requireContext(), DetailActivity::class.java)
            .putExtra("type", type).putExtra("id", id))
    }

    private fun load() {
        lifecycleScope.launch {
            Api.ensureConfig(requireContext())
            refreshContinue()
            try {
                val rows = Api.home(20)
                for (r in rows) {
                    val a = ArrayObjectAdapter(CardPresenter())
                    a.addAll(0, r.items)
                    rowsAdapter.add(ListRow(HeaderItem(r.title), a))
                }
                if (rows.isEmpty() && rowsAdapter.size() == 0) {
                    Toast.makeText(requireContext(), "No se pudo cargar el inicio. Revisa tu internet.", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "No se pudo cargar: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // "Continuar viendo" siempre es la primera fila (si hay algo)
    private fun refreshContinue() {
        val cw = ContinueWatching.load(requireContext())
        val existing = (0 until rowsAdapter.size()).map { rowsAdapter.get(it) as ListRow }
            .firstOrNull { it.headerItem.name == "Continuar viendo" }
        if (cw.isEmpty()) {
            existing?.let { rowsAdapter.remove(it) }
            return
        }
        val a = ArrayObjectAdapter(ContinuePresenter())
        a.addAll(0, cw.map { cwFrom(it) })
        if (existing != null) {
            rowsAdapter.replace(rowsAdapter.indexOf(existing), ListRow(existing.headerItem, a))
        } else {
            rowsAdapter.add(0, ListRow(HeaderItem("Continuar viendo"), a))
        }
    }
}
