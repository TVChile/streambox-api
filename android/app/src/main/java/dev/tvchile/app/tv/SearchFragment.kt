package dev.tvchile.app.tv

import android.content.Intent
import androidx.leanback.app.SearchSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.ObjectAdapter
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Búsqueda con el buscador de Leanback (teclado en pantalla y voz del control). Usa /v1/search, igual que la web.
class SearchFragment : SearchSupportFragment(), SearchSupportFragment.SearchResultProvider {
    private val rowsAdapter = ArrayObjectAdapter(ListRowPresenter())
    private val results = ArrayObjectAdapter(CardPresenter())
    private var job: Job? = null

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        setSearchResultProvider(this)
        setOnItemViewClickedListener(OnItemViewClickedListener { _, item, _, _ ->
            if (item is Api.Item) startActivity(Intent(requireContext(), DetailActivity::class.java)
                .putExtra("type", item.type).putExtra("id", item.id))
        })
        lifecycleScope.launch { Api.ensureConfig(requireContext()) }
    }

    override fun getResultsAdapter(): ObjectAdapter = rowsAdapter

    override fun onQueryTextChange(newQuery: String): Boolean {
        search(newQuery, 350)
        return true
    }

    override fun onQueryTextSubmit(query: String): Boolean {
        search(query, 0)
        return true
    }

    private fun search(query: String, debounceMs: Long) {
        job?.cancel()
        if (query.trim().length < 2) {
            rowsAdapter.clear()
            return
        }
        job = lifecycleScope.launch {
            delay(debounceMs) // espera breve: no se pide en cada letra
            Api.ensureConfig(requireContext())
            val found = try { Api.search(query) } catch (e: Exception) { emptyList() }
            results.clear()
            results.addAll(0, found)
            rowsAdapter.clear()
            val header = if (found.isEmpty()) "Sin resultados para «$query»" else "Resultados"
            rowsAdapter.add(ListRow(HeaderItem(header), results))
        }
    }
}
