package dev.tvchile.app.tv

import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.dp
import dev.tvchile.app.phone.loadFade
import kotlinx.coroutines.launch
import org.json.JSONObject

// Ficha de la TV (1.9.142, 2.ª versión; pedido del usuario: la primera le pareció «igual que antes y toda amontonada»).
// Tiene dos niveles, como las plataformas de pago:
//  1) La portada, limpia y con aire: el fondo a pantalla completa, el logo grande, UNA línea de datos (tipo, año,
//     duración o temporadas, nota de IMDb con su etiqueta, géneros), la sinopsis corta y pocos botones grandes (el
//     enfocado en blanco) con la barra de dónde quedó. Abajo solo se asoma el título de lo que sigue.
//  2) Al bajar con el control (o con el botón «Episodios», o tocando lo que se asoma), la portada se va y quedan solas
//     las temporadas y los episodios en tarjetas grandes; en las películas, «También te puede gustar». Arriba o Atrás
//     vuelven a la portada.
// Con el control el foco nunca salta a un lugar raro: cada nivel deja enfocar solo lo suyo y el cambio de nivel se hace
// aquí a mano (dispatchKeyEvent). Consumo: la misma ficha de siempre (1 petición; 0 si ya estaba en memoria por
// haberla visto en la portada del inicio); «También te puede gustar» sale del inicio ya bajado (0).
class DetailActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private lateinit var detail: Api.Details
    private lateinit var page1: ViewGroup
    private lateinit var page2: ViewGroup
    private lateinit var actions: LinearLayout
    private lateinit var strip: RecyclerView
    private val chips = ArrayList<TextView>()
    private var season: Api.Season? = null
    private var roomy = false     // pantalla alta (TV 16:9): caben más líneas y tarjetas más grandes
    private var level = 0         // 0 = portada, 1 = episodios / sugerencias
    private var hasPage2 = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_detail)
        // El menú marca la sección de donde se abrió la ficha (Catálogo o Búsqueda); tocarla vuelve a esa pantalla
        val section = TvSidebar.sectionOf(intent.getStringExtra(TvSidebar.EXTRA_FROM))
        TvSidebar.attach(this, section, sub = true) { TvSidebar.backToSection(this, section) }
        roomy = resources.displayMetrics.heightPixels >= dp(620)
        // Solo se oscurece la parte izquierda del fondo (donde va el texto); el resto se ve vivo
        findViewById<View>(R.id.scrimLeft).apply { layoutParams = layoutParams.apply { width = (resources.displayMetrics.widthPixels * 0.66).toInt() } }
        page1 = findViewById(R.id.page1); page2 = findViewById(R.id.page2)
        actions = findViewById(R.id.actions); strip = findViewById(R.id.strip)
        // Lo que se asoma abajo no se puede enfocar hasta bajar a él (si no, una tarjeta quedaba marcada sin estar elegida)
        page2.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        strip.isFocusable = false
        // La portada deja abajo el lugar de lo que se asoma (título + parte de las tarjetas)
        page1.setPadding(page1.paddingLeft, page1.paddingTop, page1.paddingRight, dp(peek() + 18))
        findViewById<View>(R.id.peekCatcher).apply { layoutParams = layoutParams.apply { height = dp(peek()) } }
        strip.layoutManager = AnchorLayoutManager(this, LinearLayoutManager.HORIZONTAL)
        strip.itemAnimator = null
        findViewById<View>(R.id.peekCatcher).setOnClickListener { go(1) }
        // Atrás desde los episodios vuelve a la portada; desde la portada, sale de la ficha
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (level == 1) go(0) else { isEnabled = false; onBackPressedDispatcher.onBackPressed() } }
        })
        val type = intent.getStringExtra("type") ?: "movie"
        val id = intent.getStringExtra("id") ?: return finish()
        // El fondo se empieza a cargar ya (no gasta la API), mientras llega la ficha
        CatalogUi.backdropOf(id)?.let { showBackdrop(it) }
        lifecycleScope.launch {
            Api.ensureConfig(this@DetailActivity)
            PlayLauncher.prepareQuick(this@DetailActivity, type, id) // 1.9.189: se prepara ya, sin esperar la ficha
            try { detail = Api.details(type, id); bind(); PlayLauncher.prepareBest(this@DetailActivity, detail) /* video listo de fondo (Prep) */ }
            catch (e: Exception) { Toast.makeText(this@DetailActivity, "No se pudo abrir. Revisa tu internet.", Toast.LENGTH_LONG).show(); finish() }
        }
    }

    // Al volver del reproductor: el botón ("Continuar…") y el avance de los episodios pueden haber cambiado
    override fun onResume() {
        super.onResume()
        if (!::detail.isInitialized) return
        buildButtons(false)
        season?.let { showSeason(it, false) }
    }

    private var backFailed = false

    private fun showBackdrop(url: String) {
        // 1.9.193: un solo fondo (el de Cinemeta; el de la ficha solo si ese falla), en 1280 y leído a 1280x720
        Glide.with(this).load(CatalogUi.sized(url)).override(CatalogUi.BACK_W, CatalogUi.BACK_H).format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888).centerCrop()
            .transition(DrawableTransitionOptions.withCrossFade(250))
            .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean): Boolean {
                    backFailed = true
                    if (::detail.isInitialized) (detail.backdrop ?: detail.poster)?.takeIf { it != url }?.let { u -> runOnUiThread { showBackdrop(u) } }
                    return false
                }
                override fun onResourceReady(resource: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean) = false
            })
            .into(findViewById<ImageView>(R.id.backdrop))
    }

    private fun cw(): JSONObject? = ContinueWatching.load(this).firstOrNull { it.optString("id") == detail.id }
    private val isSeries get() = detail.type == "series" && detail.seasons.isNotEmpty()

    private fun bind() {
        findViewById<View>(R.id.loading).visibility = View.GONE
        page1.visibility = View.VISIBLE
        // 1.9.193: el fondo de la ficha solo si el de Cinemeta no existe o falló (antes se cambiaba de uno a otro)
        if (CatalogUi.backdropOf(detail.id) == null || backFailed) (detail.backdrop ?: detail.poster)?.let { showBackdrop(it) }

        // Nombre: el logo del título (el de la ficha, en latino, o el de Cinemeta); si no hay, queda el nombre escrito
        val title = findViewById<TextView>(R.id.title); val logo = findViewById<ImageView>(R.id.logo)
        title.text = detail.title
        if (!roomy) { title.textSize = 38f; logo.maxHeight = dp(96); logo.maxWidth = dp(380) }
        CatalogUi.titleArt(logo, title, listOfNotNull(detail.logo, CatalogUi.logoOf(detail.id))) { !isFinishing }
        findViewById<TextView>(R.id.meta).text = CatalogUi.meta(detail.type, detail.year, detail, sep = "    ·    ")
        findViewById<TextView>(R.id.tags).text = CatalogUi.tags(detail.type, detail)
        findViewById<TextView>(R.id.overview).apply {
            text = detail.overview ?: ""
            visibility = if (detail.overview.isNullOrEmpty()) View.GONE else View.VISIBLE
            maxLines = if (roomy) 3 else 2
        }
        // Reparto: una sola línea, y solo si la pantalla es alta (en la baja la portada queda más limpia sin ella)
        val side = findViewById<TextView>(R.id.side)
        val cast = CatalogUi.credit("Reparto", detail.cast, 4)
        if (cast == null || !roomy) side.visibility = View.GONE else side.text = cast

        buildButtons(true)
        if (isSeries) buildSeasons() else buildMore()
    }

    // ---------- Botones de la portada ----------
    private fun buildButtons(focus: Boolean) {
        val hadFocus = focus || actions.hasFocus()
        actions.removeAllViews()
        val cw = cw()
        val pos = cw?.optDouble("pos", 0.0) ?: 0.0
        val dur = cw?.optDouble("dur", 0.0) ?: 0.0
        if (detail.type == "series") {
            val first = detail.seasons.firstOrNull()?.episodes?.firstOrNull()
            if (cw != null) pill("Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}", R.drawable.ic_play) { PlayLauncher.playEpisode(this, detail, cw.optInt("season"), cw.optInt("episode"), pos) }
            else if (first != null) pill("Reproducir", R.drawable.ic_play) { PlayLauncher.playEpisode(this, detail, first.season, first.episode) }
            if (isSeries) pill("Episodios", 0) { go(1) }
        } else {
            if (cw != null) pill("Continuar", R.drawable.ic_play) { PlayLauncher.playMovie(this, detail, pos) }
            pill(if (cw != null) "Desde el inicio" else "Reproducir", if (cw != null) 0 else R.drawable.ic_play) { PlayLauncher.playMovie(this, detail) }
        }
        detail.trailer?.let { url -> pill("Tráiler", 0) { runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.onFailure { Toast.makeText(this, "No hay una app para ver el tráiler.", Toast.LENGTH_LONG).show() } } }
        // Dónde quedó: barra y cuánto falta, debajo de los botones
        val on = cw != null && dur > 0
        findViewById<View>(R.id.resumeBox).visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            findViewById<View>(R.id.resumeBar).apply { pivotX = 0f; scaleX = (pos / dur).toFloat().coerceIn(0.03f, 1f) }
            findViewById<TextView>(R.id.resume).text = CatalogUi.remaining(pos, dur) ?: ""
        }
        if (hadFocus && level == 0) actions.getChildAt(0)?.requestFocus()
    }

    // Botones grandes. El blanco es SIEMPRE uno solo y se ve de lejos: el enfocado (con el control) o, si ninguno
    // tiene el foco (con el dedo, o mientras el foco está en otra parte), el principal: Reproducir / Continuar
    // (1.9.143: en la 1.9.142, sin foco, todos quedaban grises y la ficha se veía apagada). Los demás, vidrio gris.
    private fun pill(text: String, icon: Int, onClick: () -> Unit) {
        val ic = if (icon != 0) ImageView(this).apply { setImageResource(icon); layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(6) } } else null
        val label = TextView(this).apply { this.text = text; textSize = 19f; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt()); includeFontPadding = false }
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(if (ic != null) 24 else 30), 0, dp(32), 0)
            isClickable = true; isFocusable = true; contentDescription = text
            ic?.let { addView(it) }; addView(label)
            setOnClickListener { onClick() }
            tag = Pill(label, ic)
        }
        b.setOnFocusChangeListener { _, h ->
            b.animate().scaleX(if (h) 1.07f else 1f).scaleY(if (h) 1.07f else 1f).setDuration(120).start()
            actions.post { paintButtons() }
        }
        actions.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52)).apply { marginEnd = dp(14) })
        paintButtons()
    }

    private class Pill(val label: TextView, val icon: ImageView?)

    private fun paintButtons() {
        val focused = (0 until actions.childCount).map { actions.getChildAt(it) }.firstOrNull { it.isFocused }
        for (i in 0 until actions.childCount) {
            val b = actions.getChildAt(i); val p = b.tag as? Pill ?: continue
            val white = if (focused != null) b === focused else i == 0
            b.setBackgroundResource(if (white) R.drawable.nv_btn_primary else R.drawable.pm_btn_tv_ghost)
            p.label.setTextColor(if (white) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            p.icon?.setColorFilter(if (white) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        }
    }

    // ---------- Nivel 2: temporadas y episodios (series) ----------
    private fun buildSeasons() {
        val bar = findViewById<LinearLayout>(R.id.seasonBar); bar.removeAllViews(); chips.clear()
        for (s in detail.seasons) {
            val chip = TextView(this).apply {
                text = "Temporada ${s.number}"; textSize = 17f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(18), dp(7), dp(18), dp(7)); setBackgroundResource(R.drawable.pm_tab)
                isClickable = true; isFocusable = true; tag = s
                setOnClickListener { showSeason(s, true) }
                // Con el control, al pasar por una temporada ya se ven sus episodios (sin tener que apretar OK)
                setOnFocusChangeListener { _, h -> if (h && season !== s) showSeason(s, true) }
            }
            chips.add(chip)
            bar.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        }
        findViewById<View>(R.id.seasonScroll).visibility = if (detail.seasons.size > 1) View.VISIBLE else View.INVISIBLE
        // Se abre en la temporada del episodio en que se quedó (o la primera)
        val at = cw()?.optInt("season")
        showSeason(detail.seasons.firstOrNull { it.number == at } ?: detail.seasons.first(), true)
        showPage2()
    }

    private fun showSeason(s: Api.Season, reposition: Boolean) {
        season = s
        for (c in chips) { val on = c.tag === s; c.isSelected = on; c.setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()) }
        findViewById<TextView>(R.id.sectionTitle).text = if (detail.seasons.size > 1) "Episodios" else "Episodios  ·  ${s.episodes.size}"
        val cw = cw()?.takeIf { it.optInt("season") == s.number }
        val current = cw?.optInt("episode") ?: -1
        val dur = cw?.optDouble("dur", 0.0) ?: 0.0
        val progress = if (cw != null && dur > 0) (cw.optDouble("pos", 0.0) / dur).toFloat() else 0f
        val keep = if (reposition) null else strip.layoutManager?.onSaveInstanceState()
        val focused = if (reposition) -1 else strip.focusedChild?.let { strip.getChildAdapterPosition(it) } ?: -1
        strip.adapter = EpisodesAdapter(s.episodes, current, progress)
        if (keep != null) strip.layoutManager?.onRestoreInstanceState(keep)
        else s.episodes.indexOfFirst { it.episode == current }.takeIf { it > 0 }?.let { (strip.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(it, 0) }
        if (focused >= 0) strip.post { strip.findViewHolderForAdapterPosition(focused)?.itemView?.requestFocus() }
    }

    // ---------- Nivel 2: "También te puede gustar" (películas), del inicio ya bajado: no pide nada ----------
    private fun buildMore() {
        lifecycleScope.launch {
            // Del inicio ya bajado; si todavía no se abrió el Catálogo (ficha abierta desde la Búsqueda), se pide una vez
            // (la misma petición del Catálogo, que después ya queda guardada para él)
            val home = Api.homeCached(this@DetailActivity) ?: runCatching { Api.home(20, this@DetailActivity) }.getOrNull()
            val items = CatalogUi.similar(home.orEmpty(), detail.id, detail.type, 18)
            if (items.isEmpty()) { page1.setPadding(page1.paddingLeft, page1.paddingTop, page1.paddingRight, dp(48)); return@launch }
            findViewById<TextView>(R.id.sectionTitle).text = "También te puede gustar"
            findViewById<View>(R.id.seasonScroll).visibility = View.INVISIBLE
            strip.adapter = TvCardsAdapter(items.map { Card(it.id, it.type, it.title, null, it.poster, false, year = it.year) }, onFocus = {}, onClick = { c ->
                if (level == 0) go(1)
                else startActivity(android.content.Intent(this@DetailActivity, DetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id)
                    .putExtra(TvSidebar.EXTRA_FROM, intent.getStringExtra(TvSidebar.EXTRA_FROM)))
            }, tall = if (roomy) 240 else 200)
            showPage2()
        }
    }

    // ---------- Los dos niveles ----------
    // El nivel 2 queda asomado abajo de la portada (solo su título) hasta que se baja a él
    private fun showPage2() {
        hasPage2 = true
        page2.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val root = findViewById<View>(R.id.detailRoot)
        root.post {
            if (level == 0) page2.translationY = (root.height - dp(peek())).toFloat()
            page2.visibility = View.VISIBLE
            findViewById<View>(R.id.peekCatcher).visibility = if (level == 0) View.VISIBLE else View.GONE
        }
    }

    private fun go(to: Int) {
        if (!hasPage2 || to == level) return
        level = to
        val root = findViewById<View>(R.id.detailRoot)
        val (show, hide) = if (to == 1) page2 to page1 else page1 to page2
        // Primero se deja enfocar el nivel al que se va y se lleva el foco; después se cierra el que se deja
        show.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (to == 1) stripFocusTarget()?.requestFocus() else actions.getChildAt(0)?.requestFocus()
        hide.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        page1.animate().translationY(if (to == 1) -root.height * 0.22f else 0f).alpha(if (to == 1) 0f else 1f).setDuration(SLIDE_MS).setInterpolator(EASE).start()
        // En el nivel 2, el bloque (temporadas + tarjetas) queda centrado en el alto de la pantalla
        val content = (0 until page2.childCount).sumOf { page2.getChildAt(it).height }
        val top = ((root.height - content) / 2).coerceAtLeast(dp(24)).toFloat()
        page2.animate().translationY(if (to == 1) top else (root.height - dp(peek())).toFloat()).setDuration(SLIDE_MS).setInterpolator(EASE).start()
        findViewById<View>(R.id.dim).animate().alpha(if (to == 1) 0.78f else 0f).setDuration(SLIDE_MS).start()
        findViewById<View>(R.id.peekCatcher).visibility = if (to == 1) View.GONE else View.VISIBLE
    }

    // A dónde va el foco al bajar: la primera tarjeta que se ve entera (la fila ya está puesta en el episodio en que se quedó)
    private fun stripFocusTarget(): View? {
        val lm = strip.layoutManager as LinearLayoutManager
        val p = lm.findFirstCompletelyVisibleItemPosition().takeIf { it >= 0 } ?: lm.findFirstVisibleItemPosition()
        return strip.findViewHolderForAdapterPosition(p)?.itemView
    }

    private fun inside(v: View?, parent: View): Boolean { var p: Any? = v; while (p is View) { if (p === parent) return true; p = p.parent }; return false }

    // El control: abajo desde los botones pasa al nivel 2; arriba desde las temporadas (o desde los episodios, si no
    // hay temporadas que elegir) vuelve a la portada; arriba desde un episodio va a la temporada elegida y abajo desde
    // una temporada al primer episodio (nunca "al que quede más cerca", que cambiaría la temporada sin querer)
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && hasPage2) {
            val f = window.decorView.findFocus()
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (level == 0 && inside(f, actions)) { go(1); return true }
                    if (level == 1 && f in chips) { stripFocusTarget()?.requestFocus(); return true }
                    if (level == 1 && inside(f, strip)) return true // no hay nada más abajo
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (level == 1 && inside(f, strip)) {
                        val chip = chips.firstOrNull { it.isSelected }?.takeIf { chips.size > 1 }
                        if (chip != null) chip.requestFocus() else go(0)
                        return true
                    }
                    if (level == 1 && f in chips) { go(0); return true }
                    if (level == 0 && inside(f, actions)) return true // no hay nada más arriba
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private inner class EpisodesAdapter(val list: List<Api.Episode>, val current: Int, val progress: Float) : RecyclerView.Adapter<EpisodesAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val frame: View = v.findViewById(R.id.epFrame); val thumb: ImageView = v.findViewById(R.id.epThumb)
            val num: TextView = v.findViewById(R.id.epNum); val track: View = v.findViewById(R.id.epTrack); val bar: View = v.findViewById(R.id.epBar)
            val title: TextView = v.findViewById(R.id.epTitle); val overview: TextView = v.findViewById(R.id.epOverview)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tv_episode, parent, false)
            // En la TV 16:9 hay más alto: tarjetas más grandes
            val w = dp(if (roomy) 352 else 288)
            v.layoutParams = v.layoutParams.apply { width = w }
            v.findViewById<View>(R.id.epFrame).apply { layoutParams = layoutParams.apply { height = w * 9 / 16 } }
            return VH(v)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val e = list[position]
            h.num.text = e.episode.toString()
            h.title.text = e.title
            h.overview.text = e.overview ?: ""
            h.thumb.loadFade(e.thumbnail)
            val on = e.episode == current
            h.track.visibility = if (on) View.VISIBLE else View.GONE
            if (on) { h.bar.pivotX = 0f; h.bar.scaleX = progress.coerceIn(0.03f, 1f) }
            val v = h.itemView
            v.setOnFocusChangeListener { _, has ->
                // 1.9.189: el foco quieto 0,9 s sobre un episodio lo deja preparado (si se elige, parte al instante)
                v.removeCallbacks(v.getTag(R.id.prepTag) as? Runnable)
                if (has) Runnable { if (v.hasFocus() && !isFinishing) PlayLauncher.prepareEpisode(this@DetailActivity, detail, e.season, e.episode, if (on) cw()?.optDouble("pos", 0.0) ?: 0.0 else 0.0) }
                    .also { v.setTag(R.id.prepTag, it); v.postDelayed(it, 900) }
                h.frame.foreground = if (has) getDrawable(R.drawable.nv_focus_ring) else null
                v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(120).start()
            }
            v.setOnClickListener {
                if (level == 0) { go(1); return@setOnClickListener } // con el dedo sobre lo que se asoma: primero se abre
                val resume = if (on) cw()?.optDouble("pos", 0.0) ?: 0.0 else 0.0
                PlayLauncher.playEpisode(this@DetailActivity, detail, e.season, e.episode, resume)
            }
        }

        override fun onViewRecycled(h: VH) { h.itemView.animate().cancel(); h.itemView.scaleX = 1f; h.itemView.scaleY = 1f; h.frame.foreground = null }

        override fun getItemCount() = list.size
    }

    // Cuánto se asoma el nivel 2 debajo de la portada (dp): su título y la parte de arriba de las tarjetas
    private fun peek() = if (roomy) 150 else 112

    private companion object {
        const val SLIDE_MS = 280L
        val EASE = DecelerateInterpolator(1.8f)
    }
}
