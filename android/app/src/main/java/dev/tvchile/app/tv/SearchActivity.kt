package dev.tvchile.app.tv

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Búsqueda de la TV (1.9.142): campo grande con lupa y cuadrícula de pósters con foco. Antes de escribir muestra
// sugerencias sacadas del inicio ya bajado (no pide nada); al escribir, los resultados (1 petición por búsqueda,
// como antes, tras 0,35 s sin teclear).
class SearchActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private var job: Job? = null
    private lateinit var results: RecyclerView
    private lateinit var hint: TextView
    private var tall = 189

    // Atrás vuelve a En vivo sin animación (igual que el menú)
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_search)
        window.setBackgroundDrawable(null) // 1.9.235: la pantalla ya es negra entera; así no se pinta 2 veces el negro en cada cuadro (gráficas débiles)
        dev.tvchile.app.GnulaNet.warm() // 1.9.234: cómo llegar a GnulaHD, de fondo (ya no al abrir la app)
        TvSidebar.attach(this, TvSidebar.Section.SEARCH)
        hint = findViewById(R.id.hint); results = findViewById(R.id.results)
        results.layoutManager = GridLayoutManager(this, COLUMNS)
        results.itemAnimator = null
        // Los pósters llenan justo las 7 columnas (8 dp de aire entre ellos)
        val dm = resources.displayMetrics
        val cellDp = ((dm.widthPixels - dp(72 + 80)) / COLUMNS / dm.density).toInt()
        tall = (cellDp - 8) * 3 / 2
        val q = findViewById<EditText>(R.id.query)
        q.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = search(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        q.requestFocus()
        // Buscar con la voz (1.9.180): el botón del micrófono, y también la tecla de búsqueda/voz del control si llega a la app
        voice = dev.tvchile.app.VoiceSearch(this, q)
        findViewById<android.view.View>(R.id.mic).setOnClickListener { voice.start() }
        lifecycleScope.launch { Api.ensureConfig(this@SearchActivity); LiveSearch.preconnect(this@SearchActivity); if (q.text.isNullOrBlank()) suggest() }
    }
    private lateinit var voice: dev.tvchile.app.VoiceSearch
    private val prepUi = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_SEARCH || keyCode == android.view.KeyEvent.KEYCODE_VOICE_ASSIST) { voice.start(); return true }
        return super.onKeyDown(keyCode, event)
    }

    private fun show(cards: List<Card>) {
        results.adapter = TvCardsAdapter(cards, onFocus = { c ->
            // 1.9.193: foco quieto 1,2 s en un resultado → su video se prepara de fondo (al abrirlo parte antes)
            prepUi.removeCallbacksAndMessages(null)
            prepUi.postDelayed({ if (!isFinishing) PlayLauncher.prepareQuick(this, c.type, c.id) }, 1200)
            // 1.9.214: su fondo se deja bajado a los 0,5 s (al abrir la ficha sale al instante)
            prepUi.postDelayed({ if (!isFinishing && !c.id.startsWith("?")) CatalogUi.preloadBack(this, c.id) }, 500)
        }, onClick = { c ->
            // 1.9.195: un resultado de una fuente aún sin identificar se identifica al abrirlo
            if (c.id.startsWith("?")) lifecycleScope.launch {
                val real = LiveSearch.open(Api.Item(c.id, c.type, c.title, c.year, c.image))
                if (real == null) android.widget.Toast.makeText(this@SearchActivity, "No se pudo abrir este título", android.widget.Toast.LENGTH_LONG).show()
                else startActivity(Intent(this@SearchActivity, DetailActivity::class.java).putExtra("type", real.type).putExtra("id", real.id).putExtra(TvSidebar.EXTRA_FROM, "search"))
            } else
            startActivity(Intent(this@SearchActivity, DetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id).putExtra(TvSidebar.EXTRA_FROM, "search"))
        }, tall = tall, gapV = 6)
    }

    // Antes de escribir: algunos títulos del inicio ya bajado (memoria o equipo), sin pedir nada
    private fun suggest() {
        lifecycleScope.launch {
            val cards = suggestions(Api.homeCached(this@SearchActivity).orEmpty(), COLUMNS * 2)
            hint.text = if (cards.isEmpty()) "Escribe el nombre de una película o serie" else "Sugerencias"
            show(cards)
        }
    }

    private fun search(query: String) {
        job?.cancel()
        if (query.trim().length < 2) { suggest(); return }
        job = lifecycleScope.launch {
            delay(250)
            Api.ensureConfig(this@SearchActivity)
            // 1.9.192: API + fuentes a la vez, mostrando cada parte apenas llega (LiveSearch)
            hint.text = "Buscando «${query.trim()}»…"
            var shown = -1
            LiveSearch.search(this@SearchActivity, query) { found, done ->
                val cards = found.map { dev.tvchile.app.phone.searchCard(it) }
                if (cards.size != shown || done) { if (cards.size != shown) show(cards); shown = cards.size }
                hint.text = if (cards.isEmpty()) (if (done) "Sin resultados para «${query.trim()}»" else "Buscando «${query.trim()}»…") else "Resultados para «${query.trim()}»"
            }
        }
    }

    companion object {
        const val COLUMNS = 7

        /** Sugerencias: de a uno por fila del inicio (se mezclan películas y series), sin repetir. */
        fun suggestions(home: List<Api.Row>, max: Int): List<Card> {
            val out = ArrayList<Card>(); val seen = HashSet<String>()
            var i = 0
            while (out.size < max && home.any { it.items.size > i }) {
                for (r in home) {
                    val it = r.items.getOrNull(i) ?: continue
                    if (it.poster != null && seen.add(it.id)) out.add(Card(it.id, it.type, it.title, null, it.poster, false, year = it.year))
                    if (out.size == max) break
                }
                i++
            }
            return out
        }
    }

    // Tope al final de las filas y del menú (1.9.225)
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = FocusWall.blocks(this, event) || super.dispatchKeyEvent(event)

}
