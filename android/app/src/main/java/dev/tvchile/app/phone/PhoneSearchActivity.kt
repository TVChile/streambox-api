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
import dev.tvchile.app.tv.SearchKit
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Búsqueda del celular (1.9.142): campo con lupa y cuadrícula de pósters. Antes de escribir muestra sugerencias
// sacadas del inicio ya bajado (no pide nada); al escribir, los resultados (1 petición por búsqueda, como antes).
// 1.9.242 (pedido del usuario: «mejora a full el buscador»): sin escribir, búsquedas recientes y categorías para
// explorar (píldoras); al escribir, lo que ya está en el equipo sale al instante y la búsqueda completa lo reemplaza;
// aviso «Mostrando resultados para…» si la API corrigió lo escrito. 0 peticiones nuevas (SearchKit).
class PhoneSearchActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) } // 1.9.231: tamaño de letra
    private var job: Job? = null
    private lateinit var results: RecyclerView
    private lateinit var hint: TextView
    private var span = 3
    private var gridWidth = 0
    private lateinit var fix: TextView
    private lateinit var explore: android.widget.LinearLayout
    private lateinit var queryField: EditText
    private var lastItems: List<Api.Item> = emptyList()
    private var shownIds: List<String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.tvchile.app.Net.warmImageHosts() // 14-12: conexión lista con los servidores de imágenes
        setContentView(R.layout.activity_phone_search)
        dev.tvchile.app.GnulaNet.warm() // 1.9.234: cómo llegar a GnulaHD, de fondo (ya no al abrir la app)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        hint = findViewById(R.id.hint)
        fix = findViewById(R.id.fix); explore = findViewById(R.id.explore)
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
        queryField = query
        query.setOnEditorActionListener { _, _, _ -> hideKeyboard(); true } // «Buscar» del teclado: lo esconde (ya se buscó)
        query.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = search(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        query.requestFocus()
        // 02-12 (pedido del usuario): la barra de abajo también aquí; tocar «Búsqueda» de nuevo abre el teclado
        PhoneNav.attach(this, PhoneNav.Tab.SEARCH) {
            query.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(query, 0)
        }
        // Buscar con la voz (1.9.180)
        val voice = dev.tvchile.app.VoiceSearch(this, query)
        findViewById<View>(R.id.mic).setOnClickListener { voice.start() }
        lifecycleScope.launch { Api.ensureConfig(this@PhoneSearchActivity); LiveSearch.preconnect(this@PhoneSearchActivity); if (query.text.isNullOrBlank()) suggest() }
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(queryField.windowToken, 0)
    }

    // Píldoras: búsquedas recientes y categorías (sin escribir)
    private fun buildExplore() {
        explore.removeAllViews()
        fun title(t: String) = TextView(this).apply {
            text = t; textSize = 17f; setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        fun chips(items: List<Pair<String, () -> Unit>>, icon: Int = 0, iconCount: Int = 0): View {
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), 0) }
            items.forEachIndexed { i, (label, click) ->
                row.addView(TextView(this).apply {
                    text = label; textSize = 15f; gravity = android.view.Gravity.CENTER
                    // 1.9.244 (pedido del usuario): las búsquedas recientes llevan el ícono de historial
                    if (icon != 0 && i < iconCount) {
                        setCompoundDrawablesRelative(getDrawable(icon)!!.mutate().apply { setBounds(0, 0, dp(18), dp(18)) }, null, null, null)
                        compoundDrawablePadding = dp(8); compoundDrawableTintList = getColorStateList(R.color.pm_key_text)
                    }
                    setTextColor(getColorStateList(R.color.pm_key_text)); background = getDrawable(R.drawable.pm_chip)
                    setPadding(dp(16), 0, dp(16), 0); isClickable = true; setOnClickListener { click() }
                }, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(8) })
            }
            return android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(row) }
        }
        val rec = SearchKit.recent(this)
        if (rec.isNotEmpty()) {
            explore.addView(title("Búsquedas recientes"))
            explore.addView(chips(rec.map { r -> r to { pick(r) } } + ("Borrar" to { SearchKit.clearRecent(this); buildExplore() }), R.drawable.ic_history, rec.size))
        }
        explore.addView(title("Explorar por categoría"))
        explore.addView(chips(SearchKit.CATEGORIES.map { c -> c.label to { pick(c.query) } }))
    }

    private fun pick(text: String) { queryField.setText(text); queryField.setSelection(text.length); hideKeyboard() }

    private fun show(cards: List<Card>) {
        val ids = cards.map { it.id }
        if (ids == shownIds) return
        shownIds = ids
        // 09-12: las fichas de los primeros resultados se piden juntas (1 pedido): al abrir una, sale al instante
        dev.tvchile.app.tv.Api.prefetchDetails(cards.take(12).map { it.type to it.id })
        results.adapter = CardsAdapter(cards, gridWidth) { c ->
            SearchKit.remember(this, queryField.text.toString()) // lo que de verdad se buscó queda en «Búsquedas recientes»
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
        job?.cancel()
        fix.visibility = View.GONE
        buildExplore(); explore.visibility = View.VISIBLE
        lifecycleScope.launch {
            val cards = SearchActivity.suggestions(Api.homeCached(this@PhoneSearchActivity).orEmpty(), span * 4)
            if (!queryField.text.isNullOrBlank() && queryField.text.trim().length >= 2) return@launch
            hint.text = if (cards.isEmpty()) "Escribe el nombre de una película o serie" else "Sugerencias para ti"
            lastItems = emptyList()
            show(cards)
        }
    }

    // 21-11: cambios de /mifuente al instante: la búsqueda olvida lo recordado de los títulos cambiados
    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { Api.ensureConfig(this@PhoneSearchActivity); Api.editsCheck(this@PhoneSearchActivity) }
    }

    private fun search(text: String) {
        job?.cancel()
        if (text.trim().length < 2) { suggest(); return }
        val q = text.trim()
        explore.visibility = View.GONE
        job = lifecycleScope.launch {
            // Al instante (0 peticiones): lo que ya está en el equipo y se parece; lo ya mostrado que sigue calzando se queda
            // 21-11 (el usuario: «no me gusta que salgan unos y después otros»): se reemplaza UNA vez, con todo junto
            val local = SearchKit.local(this@PhoneSearchActivity, q)
            hint.text = "Buscando «$q»…"
            fix.visibility = View.GONE
            // 1.9.333 (el usuario: «queda lo anterior»): mientras busca, la lista de la búsqueda anterior se quita
            if (!LiveSearch.hasFresh(q)) { lastItems = emptyList(); show(emptyList()) }
            delay(150) // 1.9.243: antes 250 ms
            Api.ensureConfig(this@PhoneSearchActivity)
            // 1.9.192: API + fuentes a la vez (LiveSearch); 1.9.242: lo del equipo que la búsqueda no trajo, al final
            LiveSearch.search(this@PhoneSearchActivity, q) { found, done ->
                val all = LiveSearch.dedupe(found + local) // 12-12: sin repetidos (también lo guardado en el equipo)
                lastItems = all
                show(all.map { searchCard(it) })
                hint.text = if (all.isEmpty()) (if (done) "Sin resultados para «$q»" else "Buscando «$q»…") else "Resultados para «$q»"
                val corr = LiveSearch.corrected(q)
                fix.text = if (corr != null) "Mostrando resultados para «$corr»" else ""
                fix.visibility = if (corr != null && all.isNotEmpty()) View.VISIBLE else View.GONE
            }
        }
    }
}
