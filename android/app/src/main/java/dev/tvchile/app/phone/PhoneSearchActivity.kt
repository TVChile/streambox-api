package dev.tvchile.app.phone

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.tv.Api
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Búsqueda táctil: campo de texto + resultados en cuadrícula. Usa /v1/search, igual que la web.
class PhoneSearchActivity : ComponentActivity() {
    private var job: Job? = null
    private lateinit var results: RecyclerView
    private lateinit var hint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_phone_search)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        hint = findViewById(R.id.hint)
        results = findViewById(R.id.results)
        val span = (resources.displayMetrics.widthPixels / dp(128)).coerceIn(2, 6)
        results.layoutManager = GridLayoutManager(this, span)
        results.setHasFixedSize(true)

        val query = findViewById<EditText>(R.id.query)
        query.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = search(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        query.requestFocus()
        lifecycleScope.launch { Api.ensureConfig(this@PhoneSearchActivity) }
    }

    private fun search(q: String) {
        job?.cancel()
        if (q.trim().length < 2) {
            results.adapter = null
            hint.text = "Escribe para buscar"
            hint.visibility = View.VISIBLE
            return
        }
        job = lifecycleScope.launch {
            delay(350) // no se pide en cada letra
            Api.ensureConfig(this@PhoneSearchActivity)
            val found = try { Api.search(q) } catch (e: Exception) { emptyList() }
            val cards = found.map { Card(it.id, it.type, it.title, it.year?.toString(), it.poster, false) }
            results.adapter = CardsAdapter(cards) { c ->
                startActivity(Intent(this@PhoneSearchActivity, PhoneDetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id))
            }
            hint.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
            if (cards.isEmpty()) hint.text = "Sin resultados para «$q»"
        }
    }
}
