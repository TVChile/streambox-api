package dev.tvchile.app.tv

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Búsqueda de la TV. 1.9.242 (pedido del usuario 21-11: «mejora a full el buscador, mejor que Netflix, Disney…»):
//  • Teclado propio en pantalla, como Netflix: letras grandes (con Ñ), números, Espacio, Borrar (mantenido borra todo)
//    y Voz; nunca aparece el teclado del sistema (tapaba media pantalla y con el control era lento). Un teclado físico
//    o las letras del control también escriben.
//  • Debajo del teclado: sin escribir, las búsquedas recientes; escribiendo, nombres para completar con un toque.
//  • Sin escribir, a la derecha: categorías para explorar (Acción, Comedia, Anime…) y sugerencias del inicio.
//  • Resultados al instante: en la primera letra sale lo que ya está en el equipo (inicio, «Continuar viendo», «Mi
//    lista»); la búsqueda completa (API + fuentes, LiveSearch) los reemplaza apenas llega, sin perder el foco.
//  • Si la API corrigió lo escrito, lo avisa: «Mostrando resultados para «harry potter»».
// Consumo: igual que antes (1 búsqueda por lo escrito, tras 0,25 s sin teclear); lo demás sale del equipo.
class SearchActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private var job: Job? = null
    private lateinit var results: RecyclerView
    private lateinit var hint: TextView
    private lateinit var fix: TextView
    private lateinit var query: EditText
    private lateinit var caret: View
    private lateinit var keys: LinearLayout
    private lateinit var listTitle: TextView
    private lateinit var list: LinearLayout
    private var tall = 189
    private var numbers = false
    private var lastItems: List<Api.Item> = emptyList()
    private var shownIds: List<String>? = null
    private var shownHeader = false
    private var firstKey: View? = null
    // 11-12 (pedido del usuario con foto del buscador de Netflix): teclado compacto de 6 columnas, 4 columnas de pósters
    // grandes, categorías a la izquierda y «TOP 10» sobre los pósters. Detrás de `netflix` hasta que el usuario lo apruebe.
    private val cols get() = 4 // 11-12 (el usuario, de la demo estilo Netflix: «solo me gustan las carátulas»): 4 columnas, más grandes
    private val keyDp get() = if (netflix) NF_KEY_DP else KEY_DP
    private val gapDp get() = if (netflix) NF_GAP_DP else GAP_DP
    private var badges: Map<String, String> = emptyMap()

    // Atrás vuelve a En vivo sin animación (igual que el menú)
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.tvchile.app.Net.warmImageHosts() // 14-12: conexión lista con los servidores de imágenes
        setContentView(R.layout.activity_tv_search)
        window.setBackgroundDrawable(null) // 1.9.235: la pantalla ya es negra entera; así no se pinta 2 veces el negro en cada cuadro (gráficas débiles)
        dev.tvchile.app.GnulaNet.warm() // 1.9.234: cómo llegar a GnulaHD, de fondo (ya no al abrir la app)
        TvSidebar.attach(this, TvSidebar.Section.SEARCH) { firstKey?.requestFocus() }
        hint = findViewById(R.id.hint); fix = findViewById(R.id.fix); results = findViewById(R.id.results)
        query = findViewById(R.id.query); caret = findViewById(R.id.caret); keys = findViewById(R.id.keys)
        listTitle = findViewById(R.id.listTitle); list = findViewById(R.id.list)
        query.showSoftInputOnFocus = false
        results.itemAnimator = null
        // Los pósters llenan justo las columnas (8 dp de aire entre ellos), a la derecha del teclado
        tall = posterTall(this)
        val glm = GridLayoutManager(this, cols)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (shownHeader && position == 0) cols else 1
        }
        if (netflix) {
            // Lo escrito sin píldora: el texto grande sobre una línea fina, como Netflix
            findViewById<View>(R.id.field).background = getDrawable(R.drawable.pm_search_line)
            query.textSize = 24f; query.hint = "Buscar"
        }
        results.layoutManager = glm
        // 16-12: caben las tarjetas de una pantalla de resultados (de fábrica guardaba 5; 24, no más: cada una guarda su póster): al cambiar de resultados
        // se reusan en vez de armarse otra vez
        results.recycledViewPool.setMaxRecycledViews(0, 24)
        buildKeyboard()
        query.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { search(s?.toString().orEmpty()) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        voice = dev.tvchile.app.VoiceSearch(this, query)
        firstKey?.requestFocus()
        keys.post { firstKey?.requestFocus() } // al abrir, el foco en la «A» (antes de dibujarse Android lo ponía en la 1.ª tecla)
        // 08-12 (pedido del usuario con foto: «no me gusta esa barra azul»): sin la rayita azul que parpadeaba
        caret.visibility = View.GONE
        lifecycleScope.launch { Api.ensureConfig(this@SearchActivity); LiveSearch.preconnect(this@SearchActivity); if (query.text.isNullOrBlank()) suggest() }
    }
    private lateinit var voice: dev.tvchile.app.VoiceSearch
    private val prepUi = android.os.Handler(android.os.Looper.getMainLooper())
    private val blinker = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onDestroy() { blinker.removeCallbacksAndMessages(null); prepUi.removeCallbacksAndMessages(null); super.onDestroy() }

    // ---------- Teclado ----------

    private fun type(s: String) {
        val t = query.text.toString()
        if (s == " " && (t.isEmpty() || t.endsWith(" "))) return
        if (t.length >= 60) return
        query.setText(t + s); caret.alpha = 1f
    }

    // Un texto entero (pegado o mandado desde otra app): los saltos de línea pasan a espacio y se deja lo que se
    // puede escribir con el teclado propio, hasta 60 letras
    private fun typeText(raw: CharSequence) {
        val clean = raw.toString().replace(Regex("\\s+"), " ").lowercase()
            .filter { it == ' ' || it.isLetterOrDigit() || it.toString() in PUNCT }
        val t = (query.text.toString() + clean).replace(Regex(" {2,}"), " ").trimStart().take(60)
        if (t != query.text.toString()) { query.setText(t); caret.alpha = 1f }
    }

    private fun pasteClipboard() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        val clip = try { cm.primaryClip } catch (_: Exception) { null } ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(this) ?: return
        typeText(text)
    }

    private fun backspace() { val t = query.text.toString(); if (t.isNotEmpty()) { query.setText(t.dropLast(1)); caret.alpha = 1f } }
    private fun clearAll() { query.setText("") }

    private fun key(label: String?, span: Int, icon: Int = 0, textSp: Float = 22f, desc: String? = label, onClick: () -> Unit): View {
        val size = dp(keyDp)
        val v: View = if (icon != 0 && label == null) android.widget.FrameLayout(this).apply {
            addView(ImageView(context).apply {
                setImageResource(icon); imageTintList = getColorStateList(R.color.pm_key_text); isDuplicateParentStateEnabled = true
            }, android.widget.FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        } else if (icon != 0 && label != null) LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(ImageView(context).apply {
                setImageResource(icon); imageTintList = getColorStateList(R.color.pm_key_text); isDuplicateParentStateEnabled = true
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(TextView(context).apply {
                text = label; textSize = 17f; setTextColor(getColorStateList(R.color.pm_key_text)); isDuplicateParentStateEnabled = true
                typeface = Typeface.DEFAULT_BOLD; setPadding(dp(8), 0, 0, 0)
            })
        } else TextView(this).apply {
            text = label; gravity = Gravity.CENTER; textSize = textSp; typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColorStateList(R.color.pm_key_text)); includeFontPadding = false
        }
        v.background = getDrawable(if (netflix) R.drawable.pm_key_nf else R.drawable.pm_key)
        v.isFocusable = true; v.isClickable = true
        v.contentDescription = desc
        v.setOnClickListener { onClick() }
        v.layoutParams = LinearLayout.LayoutParams(size * span + dp(gapDp) * (span - 1), size).apply { marginEnd = dp(gapDp) }
        return v
    }

    private fun buildKeyboard() {
        keys.removeAllViews()
        fun row(vararg v: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            v.forEach { addView(it) }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(gapDp) }
        }
        if (netflix) {
            // Como Netflix: arriba Espacio y Borrar; las letras (con ñ) y los números juntos en 6 columnas, en minúscula.
            // Al final, el 0 y «Buscar con la voz» (Netflix no la tiene en el teclado; aquí la usa harto la gente mayor)
            val del = key(null, 3, R.drawable.ic_backspace, desc = "Borrar") { backspace() }
            del.setOnLongClickListener { clearAll(); true } // mantenido: borra todo
            keys.addView(row(key("Espacio", 3, textSp = 17f) { type(" ") }, del))
            NF_LETTERS.forEachIndexed { r, line ->
                val views = line.map { ch -> key(ch, 1, textSp = 21f) { type(ch) } }
                keys.addView(row(*views.toTypedArray()))
                if (r == 0) firstKey = views[0]
            }
            keys.addView(row(key("0", 1, textSp = 21f) { type("0") }, key("Buscar con la voz", 5, R.drawable.ic_mic) { voice.start() }))
            return
        }
        val del = key("Borrar", 2, R.drawable.ic_backspace) { backspace() }
        del.setOnLongClickListener { clearAll(); true } // mantenido: borra todo
        keys.addView(row(key("Espacio", 3, textSp = 17f) { type(" ") }, del, key("Voz", 2, R.drawable.ic_mic) { voice.start() }))
        val layout = if (numbers) NUMBERS else LETTERS
        layout.forEachIndexed { r, line ->
            val views = line.map { ch -> key(ch.uppercase(), 1) { type(ch) } }.toMutableList()
            if (r == layout.lastIndex) views.add(key(if (numbers) "ABC" else "123", 1, textSp = 16f) { toggleNumbers() })
            keys.addView(row(*views.toTypedArray()))
            if (r == 0) firstKey = views[0]
        }
    }

    private fun toggleNumbers() {
        numbers = !numbers
        buildKeyboard()
        // El foco vuelve a la misma tecla de cambio (abajo a la derecha)
        ((keys.getChildAt(keys.childCount - 1) as ViewGroup).let { it.getChildAt(it.childCount - 1) }).requestFocus()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH || keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) { voice.start(); return true }
        return super.onKeyDown(keyCode, event)
    }

    // ---------- Lista de abajo (recientes o para completar) ----------

    private var listKey: String? = null
    private fun fillList(title: String?, rows: List<String>, onPick: (String) -> Unit, extra: Pair<String, () -> Unit>? = null, icon: Int = 0,
                         iconAt: ((Int) -> Int)? = null) {
        val max = if (netflix) NF_LIST_MAX else LIST_MAX
        val k = "$title|${rows.take(max)}|${extra?.first}|$icon|${iconAt != null}"
        if (k == listKey) return
        listKey = k
        // Si el foco estaba en una fila, queda en la misma posición (o vuelve al teclado): nunca se pierde
        val f = window.decorView.findFocus()
        val at = if (f != null && f.parent === list) list.indexOfChild(f) else -1
        list.removeAllViews()
        listTitle.visibility = if (!netflix && title != null && rows.isNotEmpty()) View.VISIBLE else View.GONE
        listTitle.text = title
        if (rows.isEmpty()) { if (at >= 0) firstKey?.requestFocus(); return }
        fun line(text: String, muted: Boolean, click: () -> Unit) = TextView(this).apply {
            this.text = text; textSize = if (muted) 16f else 18f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (muted) getColorStateList(R.color.pm_key_text).withAlpha(200) else getColorStateList(R.color.pm_key_text))
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0)
            background = getDrawable(R.drawable.pm_list_row); isFocusable = true; isClickable = true
            setOnClickListener { click() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { bottomMargin = dp(2) }
        }
        rows.take(max).forEachIndexed { i, r -> list.addView(line(r, false) { onPick(r) }.apply {
            // 1.9.244 (pedido del usuario): las búsquedas recientes llevan el ícono de historial, que se pone negro con el foco
            val ic = iconAt?.invoke(i) ?: icon
            if (ic != 0) {
                setCompoundDrawablesRelative(getDrawable(ic)!!.mutate().apply { setBounds(0, 0, dp(22), dp(22)) }, null, null, null)
                compoundDrawablePadding = dp(12); compoundDrawableTintList = getColorStateList(R.color.pm_key_text)
            }
        }) }
        extra?.let { (t, fn) -> list.addView(line(t, true, fn)) }
        if (at >= 0) (list.getChildAt(at.coerceAtMost(list.childCount - 1)) ?: firstKey)?.requestFocus()
    }

    /** Escribe [text] entero (búsqueda reciente, sugerencia, categoría) y, cuando lleguen, el foco pasa a los resultados. */
    private fun pick(text: String) {
        firstKey?.requestFocus() // lo de donde se tocó desaparece: el foco espera en el teclado
        focusResults = true
        query.setText(text)
    }
    private var focusResults = false

    private fun showRecent() {
        if (netflix) {
            val rec = SearchKit.recent(this).take(2)
            val cats = SearchKit.CATEGORIES
            val qOf = cats.associate { it.label to it.query }
            fillList(null, rec + cats.map { it.label }.filter { it !in rec }, { pick(qOf[it] ?: it) },
                iconAt = { i -> if (i < rec.size) R.drawable.ic_history else 0 })
            return
        }
        val rec = SearchKit.recent(this)
        fillList("Búsquedas recientes", rec, { pick(it) }, "Borrar búsquedas recientes" to {
            firstKey?.requestFocus(); SearchKit.clearRecent(this); showRecent()
        }, icon = R.drawable.ic_history)
    }

    // ---------- Resultados ----------

    private fun open(c: Card) {
        SearchKit.remember(this, query.text.toString()) // lo que de verdad se buscó queda en «Búsquedas recientes»
        // 1.9.195: un resultado de una fuente aún sin identificar se identifica al abrirlo
        if (c.id.startsWith("?")) lifecycleScope.launch {
            val real = LiveSearch.open(Api.Item(c.id, c.type, c.title, c.year, c.image))
            if (real == null) android.widget.Toast.makeText(this@SearchActivity, "No se pudo abrir este título", android.widget.Toast.LENGTH_LONG).show()
            else startActivity(Intent(this@SearchActivity, DetailActivity::class.java).putExtra("type", real.type).putExtra("id", real.id).putExtra(TvSidebar.EXTRA_FROM, "search"))
        } else {
            // 07-12: el fondo de la ficha queda en memoria en el clic (sale en el mismo cuadro al abrirla)
            Api.detailsCached(c.type, c.id)?.let { d -> BackPick.known(this, d)?.let { CatalogUi.preloadBackUrl(this, it) } } ?: CatalogUi.warm(this, c.type, c.id)
            startActivity(Intent(this@SearchActivity, DetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id).putExtra(TvSidebar.EXTRA_FROM, "search"))
        }
    }

    private val calm by lazy { Calm.device(this) }
    private fun cardsAdapter(cards: List<Card>) = TvCardsAdapter(cards, onFocus = { c ->
        // 1.9.193: foco quieto 1,2 s en un resultado → su video se prepara de fondo (al abrirlo parte antes)
        prepUi.removeCallbacksAndMessages(null)
        // 01-01-2027: en un equipo lento nada de esto mientras se navega (Calm): parte al abrir la ficha
        if (!calm) prepUi.postDelayed({ if (!isFinishing) PlayLauncher.prepareQuick(this, c.type, c.id, precache = false) }, 800) // 22-11: 0,8 s (antes 1,2)
        // 1.9.246: a los 0,5 s su ficha queda lista (datos, fondo elegido y logo): al abrirla sale al instante
        if (!calm) prepUi.postDelayed({ if (!isFinishing) CatalogUi.warm(this, c.type, c.id) }, 500)
    }, onClick = { open(it) }, tall = tall, gapV = 8, gapH = NF_GAP_H, badges = badges, radius = POSTER_RADIUS,
        lift = 0) // 16-12: sin sombra (sobre el negro no se ve y la tarjeta gráfica la recalculaba en cada cuadro del agrandado)

    /** Muestra [cards] (con las categorías arriba si [header]); si el foco estaba en la cuadrícula, queda en el mismo lugar. */
    private fun show(cards: List<Card>, header: Boolean = false) {
        val ids = cards.map { it.id }
        if (ids == shownIds && header == shownHeader) return
        val f = window.decorView.findFocus()
        val inGrid = f != null && generateSequence(f) { it.parent as? View }.any { it === results }
        val pos = if (inGrid) results.findContainingViewHolder(f!!)?.absoluteAdapterPosition ?: 0 else -1
        shownIds = ids; shownHeader = header
        // 09-12 (el usuario: «busca los cuellos de botella al abrir fichas»): las fichas de los primeros resultados se
        // piden JUNTAS (1 pedido; solo las que no están en el equipo): al abrir una, sale al instante
        if (!header) Api.prefetchDetails(cards.take(12).map { it.type to it.id })
        val grid = cardsAdapter(cards)
        // 16-12 (el usuario: «que no se pegue… las búsquedas»): de una lista de resultados a otra se cambia la lista
        // SIN tirar las tarjetas ya armadas (setAdapter vaciaba el depósito y cada letra volvía a armar todas las
        // tarjetas desde cero en el hilo de la pantalla). Solo entre dos cuadrículas simples (mismos tipos de tarjeta);
        // con las categorías arriba, como siempre
        if (!header && results.adapter is TvCardsAdapter) results.swapAdapter(grid, true)
        else results.adapter = if (header) ConcatAdapter(CategoriesAdapter(), grid) else grid
        if (focusResults && !header && cards.isNotEmpty()) {
            focusResults = false
            results.scrollToPosition(0)
            results.post { results.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        } else if (inGrid) {
            val total = results.adapter!!.itemCount
            if (total == 0) { firstKey?.requestFocus(); return }
            val p = pos.coerceIn(0, total - 1)
            results.scrollToPosition(p)
            results.post { (results.findViewHolderForAdapterPosition(p)?.itemView ?: results).requestFocus() }
        } else results.scrollToPosition(0)
    }

    // Antes de escribir: categorías + algunos títulos del inicio ya bajado (memoria o equipo), sin pedir nada
    private fun suggest() {
        job?.cancel()
        fix.visibility = View.GONE
        showRecent()
        lifecycleScope.launch {
            val home = Api.homeCached(this@SearchActivity).orEmpty()
            if (netflix) badges = topBadges(home)
            val cards = suggestions(home, cols * 3)
            if (!query.text.isNullOrBlank()) return@launch
            if (netflix) { hint.visibility = View.VISIBLE; hint.text = "Recomendaciones para ti"; show(cards); return@launch }
            hint.visibility = View.GONE
            show(cards, header = true)
        }
    }

    // 21-11: cambios de /mifuente al instante: la búsqueda olvida lo recordado de los títulos cambiados
    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { Api.ensureConfig(this@SearchActivity); Api.editsCheck(this@SearchActivity) }
    }

    private fun search(text: String) {
        job?.cancel()
        if (text.trim().length < 2) { suggest(); return }
        val q = text.trim()
        hint.visibility = View.VISIBLE
        job = lifecycleScope.launch {
            // Al instante (0 peticiones): lo que ya está en el equipo y se parece
            // 21-11 (el usuario: «no me gusta que salgan unos y después otros»): lo del equipo ya no se muestra antes;
            // la lista anterior queda quieta y se reemplaza UNA vez, con todo junto (lo del equipo que no trajo, al final)
            val local = SearchKit.local(this@SearchActivity, q)
            if (netflix && badges.isEmpty()) badges = topBadges(Api.homeCached(this@SearchActivity).orEmpty())
            hint.text = "Buscando «$q»…"
            fix.visibility = View.GONE
            // 1.9.333 (el usuario: «queda lo anterior»): mientras busca, la lista de la búsqueda anterior se quita
            if (!LiveSearch.hasFresh(q)) { lastItems = emptyList(); show(emptyList()) }
            updateCompletions(q)
            delay(150) // 1.9.243: antes 250 ms
            Api.ensureConfig(this@SearchActivity)
            // 1.9.192: API + fuentes a la vez (LiveSearch); 1.9.242: lo del equipo que la búsqueda no trajo, al final
            LiveSearch.search(this@SearchActivity, q) { found, done ->
                val all = LiveSearch.dedupe(found + local) // 12-12: sin repetidos (también lo guardado en el equipo)
                lastItems = all
                show(all.map { dev.tvchile.app.phone.searchCard(it) })
                hint.text = if (all.isEmpty()) (if (done) "Sin resultados para «$q»" else "Buscando «$q»…") else "Resultados para «$q»"
                val corr = LiveSearch.corrected(q)
                fix.text = if (corr != null) "Mostrando resultados para «$corr»" else ""
                fix.visibility = if (corr != null && all.isNotEmpty()) View.VISIBLE else View.GONE
                updateCompletions(q)
            }
        }
    }

    private fun updateCompletions(q: String) {
        fillList("Sugerencias", SearchKit.completions(lastItems, q, LIST_MAX), { pick(it) }, icon = R.drawable.ic_tv_search) // 1.9.245: con la lupa (pedido del usuario)
    }

    // Fila de categorías arriba de las sugerencias (sin escribir): un toque las busca
    private inner class CategoriesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val box = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            fun title(t: String, top: Int) = TextView(parent.context).apply {
                text = t; textSize = 21f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFFFFFFF.toInt())
                setPadding(dp(4), dp(top), 0, dp(8))
            }
            box.addView(title("Explorar por categoría", 0))
            val chips = RecyclerView(parent.context).apply {
                layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
                itemAnimator = null; overScrollMode = View.OVER_SCROLL_NEVER; clipToPadding = false
                setPadding(dp(4), dp(4), dp(4), dp(4))
                adapter = ChipsAdapter()
            }
            box.addView(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
            box.addView(title("Sugerencias para ti", 18))
            return object : RecyclerView.ViewHolder(box) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }

    private inner class ChipsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = SearchKit.CATEGORIES.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val t = TextView(parent.context).apply {
                textSize = 18f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                setTextColor(getColorStateList(R.color.pm_key_text)); background = getDrawable(R.drawable.pm_chip)
                setPadding(dp(20), 0, dp(20), 0); isFocusable = true; isClickable = true
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46)).apply { marginEnd = dp(10) }
            }
            return object : RecyclerView.ViewHolder(t) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val c = SearchKit.CATEGORIES[position]
            (holder.itemView as TextView).text = c.label
            holder.itemView.setOnClickListener { pick(c.query) }
        }
    }

    companion object {
        const val COLUMNS = 5
        private const val KEY_DP = 46
        private const val GAP_DP = 6
        private const val KEYBOARD_DP = KEY_DP * 7 + GAP_DP * 7
        private const val LIST_MAX = 5
        private val LETTERS = listOf("abcdefg", "hijklmn", "ñopqrst", "uvwxyz").map { it.map(Char::toString) }
        /** 11-12: buscador estilo Netflix (demo). Apagado hasta que el usuario lo apruebe. */
        @JvmStatic var netflix = false
        /** Alto (dp) de los pósters del buscador: 4 columnas que llenan justo lo que queda a la derecha del teclado.
         *  11-12: el Catálogo usa el mismo (TvRowsAdapter.base), pedido del usuario: «que en el catálogo sean del mismo tamaño». */
        fun posterTall(ctx: android.content.Context): Int {
            val dm = ctx.resources.displayMetrics
            val kb = if (netflix) (NF_KEY_DP + NF_GAP_DP) * 6 else KEYBOARD_DP
            val rightDp = dm.widthPixels / dm.density - 72 - 36 - kb - 28 - 4 - 28
            return ((rightDp / 4 - NF_GAP_H * 2) * 3 / 2).toInt()
        }
        const val POSTER_RADIUS = 5 // dp: menos redondeo que el resto de la app (12), sin etiquetas «TOP 10»
        private const val NF_KEY_DP = 44
        private const val NF_GAP_DP = 5
        private const val NF_GAP_H = 7
        private const val NF_LIST_MAX = 7
        private val NF_LETTERS = listOf("abcdef", "ghijkl", "mnñopq", "rstuvw", "xyz123", "456789").map { it.map(Char::toString) }

        /** «TOP 10» sobre los títulos del Top 10 del inicio ya bajado (0 peticiones). */
        fun topBadges(home: List<Api.Row>): Map<String, String> =
            home.firstOrNull { it.id.startsWith("top10~") }?.items?.take(10)?.associate { it.id to "TOP 10" }.orEmpty()

        private val NUMBERS = listOf("1234567", "890&':-", ".,!?()/", "+#@\";_").map { it.map(Char::toString) }

        /**
         * Sugerencias: de a uno por fila del inicio (se mezclan películas y series), sin repetir. 1.9.449 (como Netflix:
         * «Recomendaciones» al abrir la búsqueda): primero las filas armadas para el perfil («Elegidos para…»), la
         * portada del día y el Top 10.
         */
        fun suggestions(rows: List<Api.Row>, max: Int): List<Card> {
            val rank = { r: Api.Row -> when { r.id == "parati~elegidos" -> 0; Api.isBillboard(r) -> 1; r.id.startsWith("top10~") -> 2; r.id.startsWith("parati~") || r.id.startsWith("porque~") -> 3; else -> 4 } }
            val home = rows.sortedBy(rank)
            val out = ArrayList<Card>(); val seen = HashSet<String>()
            var i = 0
            while (out.size < max && home.any { it.items.size > i }) {
                for (r in home) {
                    val it = r.items.getOrNull(i) ?: continue
                    if (it.poster != null && seen.add(it.id)) out.add(dev.tvchile.app.phone.searchCard(it))
                    if (out.size == max) break
                }
                i++
            }
            return out
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Tope al final de las filas y del menú (1.9.225)
        if (FocusWall.blocks(this, event)) return true
        // 04-12 (pedido del usuario): el botón GUÍA del control abre la guía de En vivo desde cualquier sección
        if (event.keyCode == KeyEvent.KEYCODE_GUIDE) { if (event.action == KeyEvent.ACTION_UP) TvSidebar.openLiveGuide(this); return true }
        // Un teclado físico (o las letras/números del control) escribe directo; Borrar borra
        // 08-12 (pedido del usuario: «me conecto por atvTools y no puedo pegar un texto»): pegar desde el
        // portapapeles (tecla PEGAR o Ctrl+V) y textos que llegan de una vez (ACTION_MULTIPLE) se escriben enteros
        if (event.keyCode == KeyEvent.KEYCODE_PASTE || (event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_V)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) pasteClipboard()
            return true
        }
        @Suppress("DEPRECATION")
        if (event.action == KeyEvent.ACTION_MULTIPLE && event.keyCode == KeyEvent.KEYCODE_UNKNOWN && !event.characters.isNullOrEmpty()) {
            typeText(event.characters); return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && !event.isCtrlPressed && !event.isAltPressed) {
            if (event.keyCode == KeyEvent.KEYCODE_DEL) { backspace(); return true }
            val ch = event.unicodeChar
            if (ch > 0 && event.keyCode !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER) {
                val s = String(Character.toChars(ch)).lowercase()
                if (s == " " || s.first().isLetterOrDigit() || s in PUNCT) { type(s); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }
    private val PUNCT = setOf("&", "'", ":", "-", ".", ",", "!", "?", "(", ")", "/", "+", "#", "@", "\"", ";", "_")
}
