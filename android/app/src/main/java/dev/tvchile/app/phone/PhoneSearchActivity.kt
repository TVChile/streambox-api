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
import dev.tvchile.app.tv.LiveSearch
import dev.tvchile.app.tv.SearchActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Búsqueda del celular (1.9.142): campo con lupa y cuadrícula de pósters. Antes de escribir muestra sugerencias
// sacadas del inicio ya bajado (no pide nada); al escribir, los resultados (1 petición por búsqueda, como antes).
class PhoneSearchActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) } // 1.9.231: tamaño de letra
    private var job: Job? = null
    private lateinit var results: RecyclerView
    private lateinit var hint: TextView
    private var span = 3
    private var gridWidth = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_phone_search)
        dev.tvchile.app.GnulaNet.warm() // 1.9.234: cómo llegar a GnulaHD, de fondo (ya no al abrir la app)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        hint = findViewById(R.id.hint)
        results = findViewById(R.id.results)
        val w = resources.displayMetrics.widthPixels
        span = (w / dp(120)).coerceIn(3, 6)
        gridWidth = (w - dp(20)) / span - dp(8)
        results.layoutManager = GridLayoutManager(this, span)
        results.setHasFixedSize(true)
        // Aire entre las filas de pósters
        results.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) { out.bottom = dp(8) }
        })

        val query = findViewById<EditText>(R.id.query)
        query.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = search(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        query.requestFocus()
        // Buscar con la voz (1.9.180)
        val voice = dev.tvchile.app.VoiceSearch(this, query)
        findViewById<View>(R.id.mic).setOnClickListener { voice.start() }
        lifecycleScope.launch { Api.ensureConfig(this@PhoneSearchActivity); LiveSearch.preconnect(this@PhoneSearchActivity); if (query.text.isNullOrBlank()) suggest() }
    }

    private fun show(cards: List<Card>) {
        results.adapter = CardsAdapter(cards, gridWidth) { c ->
            // 1.9.195: un resultado de una fuente aún sin identificar se identifica al abrirlo
            if (c.id.startsWith("?")) lifecycleScope.launch {
                val real = LiveSearch.open(dev.tvchile.app.tv.Api.Item(c.id, c.type, c.title, c.year, c.image))
                if (real == null) android.widget.Toast.makeText(this@PhoneSearchActivity, "No se pudo abrir este título", android.widget.Toast.LENGTH_LONG).show()
                else startActivity(Intent(this@PhoneSearchActivity, PhoneDetailActivity::class.java).putExtra("type", real.type).putExtra("id", real.id))
            } else
            startActivity(Intent(this@PhoneSearchActivity, PhoneDetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id))
        }
    }

    // Antes de escribir: algunos títulos del inicio ya bajado (memoria o equipo), sin pedir nada
    private fun suggest() {
        lifecycleScope.launch {
            val cards = SearchActivity.suggestions(Api.homeCached(this@PhoneSearchActivity).orEmpty(), span * 4)
            hint.text = if (cards.isEmpty()) "Escribe el nombre de una película o serie" else "Sugerencias"
            show(cards)
        }
    }

    private fun search(q: String) {
        job?.cancel()
        if (q.trim().length < 2) { suggest(); return }
        job = lifecycleScope.launch {
            delay(250)
            Api.ensureConfig(this@PhoneSearchActivity)
            // 1.9.192: API + fuentes a la vez, mostrando cada parte apenas llega (LiveSearch)
            hint.text = "Buscando «${q.trim()}»…"
            var shown = -1
            LiveSearch.search(this@PhoneSearchActivity, q) { found, done ->
                if (found.size != shown) { show(found.map { searchCard(it) }); shown = found.size }
                hint.text = if (found.isEmpty()) (if (done) "Sin resultados para «${q.trim()}»" else "Buscando «${q.trim()}»…") else "Resultados para «${q.trim()}»"
            }
        }
    }
}
