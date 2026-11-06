package dev.tvchile.app.tv

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Búsqueda de la TV (Nuvio): campo arriba + cuadrícula de pósters con foco azul.
class SearchActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private var job: Job? = null
    private lateinit var results: RecyclerView
    private lateinit var hint: TextView

    // Atrás vuelve a En vivo sin animación (igual que el menú)
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_search)
        TvSidebar.attach(this, TvSidebar.Section.SEARCH)
        hint = findViewById(R.id.hint); results = findViewById(R.id.results)
        results.layoutManager = GridLayoutManager(this, 7)
        val q = findViewById<EditText>(R.id.query)
        q.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = search(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        q.requestFocus()
        lifecycleScope.launch { Api.ensureConfig(this@SearchActivity) }
    }

    private fun search(query: String) {
        job?.cancel()
        if (query.trim().length < 2) { results.adapter = null; hint.text = "Escribe para buscar"; hint.visibility = View.VISIBLE; return }
        job = lifecycleScope.launch {
            delay(350)
            Api.ensureConfig(this@SearchActivity)
            val found = try { Api.search(query) } catch (e: Exception) { emptyList() }
            val cards = found.map { Card(it.id, it.type, it.title, null, it.poster, false) }
            results.adapter = TvCardsAdapter(cards, onFocus = {}, onClick = { c ->
                startActivity(Intent(this@SearchActivity, DetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id))
            })
            hint.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
            if (cards.isEmpty()) hint.text = "Sin resultados para «$query»"
        }
    }
}
