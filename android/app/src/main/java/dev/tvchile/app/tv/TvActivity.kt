package dev.tvchile.app.tv

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import dev.tvchile.app.MainActivity
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch

// Catálogo de la TV (1.9.142, diseño tipo plataformas de pago, hecho a mano sin Leanback): arriba la portada del
// título enfocado (fondo grande que cambia con fundido, logo, datos y sinopsis); abajo las filas, con la fila y la tarjeta enfocadas siempre en el mismo lugar (la lista se desliza por debajo).
// Consumo (REGLA 1): igual o menos que antes. El inicio se muestra al instante desde el equipo y solo se vuelve a
// pedir si el guardado tiene más de 5 min; la ficha del título enfocado se pide cuando el foco se detiene 0,45 s
// (como antes) y queda en memoria 30 min (volver a un título o abrir su ficha ya no la pide de nuevo).
class TvActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private val adapter = TvRowsAdapter(
        onFocus = { c -> onCardFocus(c) },
        onClick = { c -> openDetail(c.type, c.id) },
    )
    private lateinit var fade: Crossfade
    private lateinit var info: View
    private lateinit var logo: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var tags: TextView
    private lateinit var overview: TextView
    private lateinit var rows: RecyclerView
    private val ui = Handler(Looper.getMainLooper())
    private var focusedId = ""
    private var home: List<Api.Row> = emptyList()
    private var because: Api.Row? = null // 1.9.314: «Porque viste…» (Because.kt)
    private var poolWarmed = false
    private var shownKey = ""     // lo que está dibujado (para no redibujar si nada cambió)
    // 22-11 (el usuario: «al salir de una ficha vuelve al inicio del catálogo, no donde estaba»): la fila y la tarjeta
    // enfocadas (título de la fila, id de la tarjeta y sus posiciones). Al volver de una ficha, si el catálogo se redibuja
    // (p. ej. cambió «Continuar viendo») o el foco se perdió, se vuelve a esa tarjeta en vez de a la primera
    private var spotRow = ""; private var spotCard = ""; private var spotRowPos = 0; private var spotCardPos = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.tvchile.app.StartupReport.launcher(this, savedInstanceState) // 04-12: comienzo de la apertura (en frío o tibia)
        if (dev.tvchile.app.Device.redirectIfNeeded(this)) return
        // Al abrir la app se entra siempre a En vivo (1.9.49, pedido del usuario); el catálogo se abre desde el menú
        if (!intent.getBooleanExtra(TvSidebar.EXTRA_CATALOG, false)) {
            startActivity(android.content.Intent(this, LiveActivity::class.java)); TvSidebar.noAnim(this); finish(); return
        }
        TvRowsAdapter.base = SearchActivity.posterTall(this) // 11-12: pósters del mismo tamaño que en el buscador
        setContentView(R.layout.activity_tv)
        dev.tvchile.app.StartupReport.first(this, "catalogo-tv") // 22-11: medición del arranque (tras saber que esta pantalla se queda)
        TvSidebar.composeLayer(findViewById(R.id.tvHero)) // 1.9.273: portada (fondos, degradados y datos) compuesta una vez
        window.setBackgroundDrawable(null) // 1.9.235: la pantalla ya es negra entera; así no se pinta 2 veces el negro en cada cuadro (gráficas débiles)
        // Pase de NetMirror listo de fondo para las películas (1.9.180: antes se sacaba al abrir En vivo)
        dev.tvchile.app.NetMirror.init(this); dev.tvchile.app.NetMirror.warmUp()
        dev.tvchile.app.GnulaNet.warm() // 1.9.234: cómo llegar a GnulaHD, de fondo (ya no al abrir la app)
        val backdrop = findViewById<ImageView>(R.id.tvBackdrop); val backdrop2 = findViewById<ImageView>(R.id.tvBackdrop2)
        val bdFade = findViewById<View>(R.id.tvBdFade)
        info = findViewById(R.id.tvInfo); logo = findViewById(R.id.tvLogo)
        title = findViewById(R.id.tvTitle); meta = findViewById(R.id.tvMeta); overview = findViewById(R.id.tvOverview)
        tags = findViewById(R.id.tvTags)
        rows = findViewById(R.id.tvRows)
        // El fondo ocupa toda la pantalla (1.9.143); solo se oscurece la parte izquierda (60 % del ancho), donde va el texto
        val dm = resources.displayMetrics
        bdFade.layoutParams = bdFade.layoutParams.apply { width = (dm.widthPixels * 0.62).toInt() }
        fade = Crossfade(backdrop, backdrop2)
        // Con más alto (TV 16:9) cabe una línea más de sinopsis
        overview.maxLines = if (dm.heightPixels >= dp(620)) 3 else 2
        rows.layoutManager = AnchorLayoutManager(this, LinearLayoutManager.VERTICAL)
        // 1.9.277: la lista ocupa la pantalla (no depende de sus filas) y guarda 4 filas armadas fuera de la vista (antes 2):
        // subir y bajar entre filas cercanas no las vuelve a armar ni a pedir sus pósters
        rows.setHasFixedSize(true); rows.setItemViewCacheSize(4)
        rows.itemAnimator = null
        rows.adapter = adapter
        // Portada que se va al bajar (1.9.237): con la portada a la vista, las filas se corren hacia abajo para quedar en
        // los 300 dp de abajo, como siempre
        hero = findViewById(R.id.tvHero)
        // Los datos del título, justo encima de la 1.ª fila (que mide TvRowsAdapter.rowHeight)
        info.layoutParams = (info.layoutParams as android.widget.FrameLayout.LayoutParams).apply { bottomMargin = dp(TvRowsAdapter.rowHeight + HERO_PEEK + 4) }
        val root = findViewById<View>(R.id.tvRoot)
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top == oldBottom - oldTop && heroOffset != 0f) return@addOnLayoutChangeListener
            heroOffset = (bottom - top - dp(TvRowsAdapter.rowHeight + HERO_PEEK) - rows.paddingTop).toFloat().coerceAtLeast(0f)
            if (!heroAway) { rows.animate().cancel(); rows.translationY = heroOffset }
            fitHero(bottom - top)
        }
        // Con el dedo (celular en modo TV, sin foco): la portada se va al deslizar las filas hacia arriba y vuelve arriba del todo
        rows.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (!rv.isInTouchMode) return
                val first = (rv.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
                if (first != RecyclerView.NO_POSITION) setHeroAway(first > 0 && TvRowsAdapter.look != "A")
            }
        })
        TvSidebar.attach(this, TvSidebar.Section.HOME) { spotCard = ""; rows.scrollToPosition(0); focusFirst() }
        // Atrás: si se bajó por las filas, primero vuelve arriba (a la primera fila); desde arriba, sale a En vivo
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val first = (rows.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                if (first > 0) { spotCard = ""; rows.scrollToPosition(0); focusFirst() } else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        savedInstanceState?.let { b ->
            spotRow = b.getString("spotRow", ""); spotCard = b.getString("spotCard", "")
            spotRowPos = b.getInt("spotRowPos"); spotCardPos = b.getInt("spotCardPos")
        }
        showSkeleton()
        load()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("spotRow", spotRow); out.putString("spotCard", spotCard)
        out.putInt("spotRowPos", spotRowPos); out.putInt("spotCardPos", spotCardPos)
    }

    // Fichas por adelantado (22-11, el usuario: «en fichas no visitadas sigue siendo lentito»): con el foco quieto 0,3 s en
    // una fila, se piden juntas las fichas de esa fila desde la tarjeta enfocada (≈8) y las primeras de la fila de abajo;
    // al hacer clic abren al instante. Api.prefetchDetails salta lo que ya está y lo ya pedido
    private val prefetchRun = Runnable {
        if (gone() || spotCard.isEmpty()) return@Runnable
        val row = spotRowPos
        // Por bloques de 10 (y el siguiente si se está cerca del final del bloque): avanzar de a una tarjeta no hace un
        // pedido por tarjeta; las ya pedidas se saltan
        val block = spotCardPos / 10 * 10
        val here = adapter.cardsAt(row).drop(block).take(if (spotCardPos - block >= 6) 20 else 10)
        val below = adapter.cardsAt(row + 1).take(6)
        Api.prefetchDetails((here + below).map { it.type to it.id })
    }
    private fun prefetchRows() { ui.removeCallbacks(prefetchRun); ui.postDelayed(prefetchRun, 300) }

    // Recuerda dónde está el foco (se llama en cada cambio de tarjeta)
    private fun rememberSpot(v: View?, c: Card) {
        if (v == null || c.id.isEmpty()) return
        val row = rows.findContainingViewHolder(v)?.bindingAdapterPosition ?: return
        if (row < 0) return
        val inner = (rows.findViewHolderForAdapterPosition(row) as? TvRowsAdapter.VH)?.list
        val card = inner?.findContainingViewHolder(v)?.bindingAdapterPosition ?: -1
        spotRow = adapter.titleAt(row) ?: ""; spotRowPos = row
        spotCard = c.id; if (card >= 0) { spotCardPos = card; adapter.setSpot(row, card) }
    }

    // Vuelve a la tarjeta recordada (la misma fila por su título y la misma tarjeta por su id; si ya no están, la misma
    // posición). Sin nada recordado, la primera
    private fun focusSpot(): Boolean {
        if (spotCard.isEmpty() || adapter.itemCount == 0) return false
        var row = adapter.indexOf(spotRow).takeIf { it >= 0 } ?: spotRowPos.coerceAtMost(adapter.itemCount - 1)
        if (row < 0) row = 0
        val n = adapter.cardCount(row)
        if (n == 0) return false
        val card = adapter.cardIndex(row, spotCard).takeIf { it >= 0 } ?: spotCardPos.coerceIn(0, n - 1)
        setHeroAway(row > 0 && TvRowsAdapter.look != "A")
        (rows.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(row, 0)
        rows.post {
            val vh = rows.findViewHolderForAdapterPosition(row) as? TvRowsAdapter.VH ?: return@post focusFirst()
            vh.list.scrollToPosition(card)
            vh.list.post { (vh.list.layoutManager?.findViewByPosition(card) ?: vh.list.getChildAt(0))?.requestFocus() }
        }
        return true
    }

    // Con el control: si por algo no hay nada enfocado (p. ej. la fila se redibujó), la primera tecla devuelve el foco
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (FocusWall.blocks(this, event)) return true // tope al final de las filas y del menú
        // 04-12 (pedido del usuario): el botón GUÍA del control abre la guía de En vivo desde cualquier sección
        if (event.keyCode == android.view.KeyEvent.KEYCODE_GUIDE) { if (event.action == android.view.KeyEvent.ACTION_UP) TvSidebar.openLiveGuide(this); return true }
        // 08-12 (el usuario: «si bajo rápido enfoca cualquier portada, no siempre de la misma línea»): arriba/abajo entre
        // filas van siempre a la tarjeta en que quedó esa fila (la que está al inicio), nunca a «la más cercana» que elegía
        // Android mientras la lista aún se movía
        if (::rows.isInitialized && (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP)) {
            val f = window.decorView.findFocus()
            val row = f?.let { rows.findContainingViewHolder(it)?.bindingAdapterPosition }?.takeIf { it >= 0 }
            if (row != null || pendingRow >= 0) {
                if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                    val base = if (pendingRow >= 0) pendingRow else row!!
                    val to = base + if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                    if (to in 0 until adapter.itemCount) moveToRow(to)
                }
                return true
            }
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN && ::rows.isInitialized && window.decorView.findFocus() == null &&
            event.keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_CENTER) { if (!focusSpot()) focusFirst(); return true }
        return super.dispatchKeyEvent(event)
    }

    // Fila a la que se va (con la tecla mantenida pueden llegar varios pasos antes de que la fila nueva esté dibujada)
    private var pendingRow = -1
    private var lastRowAt = 0L
    private fun moveToRow(to: Int) {
        val now = SystemClock.uptimeMillis(); val rapid = now - lastRowAt < 150; lastRowAt = now
        pendingRow = to
        if (TvRowsAdapter.look != "A") setHeroAway(to > 0)
        // 09-12 (opción A, pedido del usuario: «busca a full la fluidez»): un paso suelto a una fila que ya está dibujada
        // la desliza suave (el foco va directo a su tarjeta y AnchorLayoutManager la corre en 190 ms) en vez del salto
        // seco; con la tecla mantenida (o si la fila aún no está armada) sigue el salto inmediato de siempre
        if (!rapid && !rows.isLayoutRequested) {
            val vh = rows.findViewHolderForAdapterPosition(to) as? TvRowsAdapter.VH
            val lm = vh?.list?.layoutManager as? LinearLayoutManager
            val card = lm?.let { adapter.spotOf(to) ?: it.findFirstCompletelyVisibleItemPosition().takeIf { p -> p >= 0 } ?: it.findFirstVisibleItemPosition() }
            val target = if (card != null && card >= 0) lm.findViewByPosition(card) else null
            if (target != null && vh?.list?.isLayoutRequested != true && target.requestFocus()) { pendingRow = -1; return }
        }
        (rows.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(to, 0) // (medido: correrla con scrollBy era más lento)
        focusRow(to, 0)
    }
    private fun focusRow(to: Int, tries: Int) {
        if (pendingRow != to || gone()) return
        val vh = rows.findViewHolderForAdapterPosition(to) as? TvRowsAdapter.VH
        val lm = vh?.list?.layoutManager as? LinearLayoutManager
        val card = lm?.let { adapter.spotOf(to) ?: it.findFirstCompletelyVisibleItemPosition().takeIf { p -> p >= 0 } ?: it.findFirstVisibleItemPosition() }
        val target = if (card != null && card >= 0) lm.findViewByPosition(card) else null
        if (target != null && !rows.isLayoutRequested && vh?.list?.isLayoutRequested != true) {
            pendingRow = -1
            if (!target.requestFocus()) vh?.list?.getChildAt(0)?.requestFocus()
            return
        }
        if (card != null && card >= 0 && target == null) lm.scrollToPositionWithOffset(card, 0)
        if (tries < 30) rows.postDelayed({ focusRow(to, tries + 1) }, 16) else pendingRow = -1 // al cuadro siguiente (la fila ya dibujada)
    }

    override fun onResume() {
        super.onResume(); if (home.isNotEmpty()) render()
        // 21-11: cambios de /mifuente al instante (nombres, pósters, fondos): si hubo, se vuelve a pedir el inicio
        lifecycleScope.launch { Because.row(this@TvActivity).let { b -> if (b?.id != because?.id && !gone()) { because = b; if (home.isNotEmpty()) render() } } }
        lifecycleScope.launch { Api.ensureConfig(this@TvActivity); if (Api.editsCheck(this@TvActivity).isNotEmpty() && !gone()) load() }
    }

    // ---------- La portada se va al bajar (1.9.237, pedido del usuario: «no me gusta que el hero sea pegajoso») ----------
    // En la 1.ª fila se ve la portada; al bajar, sube y se apaga y las filas usan toda la pantalla sobre fondo negro (como
    // Disney+); al volver a la 1.ª fila, vuelve. Mientras no está, la ficha del título enfocado 0,5 s se deja lista (1.9.271);
    // el video del título enfocado se sigue preparando si el foco se queda 1,2 s (como siempre).
    private lateinit var hero: View
    private var heroAway = false
    private var heroOffset = 0f

    private fun onCardFocus(c: Card) {
        val v = window.decorView.findFocus()
        rememberSpot(v, c)
        prefetchRows()
        val row = v?.let { rows.findContainingViewHolder(it)?.bindingAdapterPosition } ?: 0
        if (row > 0 && TvRowsAdapter.look != "A") {
            setHeroAway(true)
            ui.removeCallbacksAndMessages(TOKEN)
            if (c.id.isNotEmpty()) {
                // 1.9.271 (el usuario: «igual demora harto en abrir una ficha»): con la portada fuera no se pedía nada y la
                // ficha de las filas 2+ se pedía recién al abrirla. Con el foco quieto 0,5 s queda lista (datos, fondo
                // elegido y logo, CatalogUi.warm); 1 ficha por título enfocado, la misma que se pediría al abrirla
                ui.postAtTime({ if (!isFinishing) CatalogUi.warm(this, c.type, c.id) }, TOKEN, android.os.SystemClock.uptimeMillis() + 500)
                ui.postAtTime({ if (!isFinishing) PlayLauncher.prepareQuick(this, c.type, c.id) }, TOKEN, android.os.SystemClock.uptimeMillis() + PREP_FOCUS_MS)
            }
            return
        }
        if (heroAway) { setHeroAway(false); focusedId = "" } // vuelve: se repinta (lo pendiente pudo quedar a medias)
        showHero(c)
    }

    private fun setHeroAway(away: Boolean) {
        if (away == heroAway || !::hero.isInitialized) return
        heroAway = away
        hero.animate().cancel(); rows.animate().cancel()
        val ease = android.view.animation.DecelerateInterpolator(1.6f)
        if (away) {
            hero.animate().alpha(0f).translationY(-dp(48).toFloat()).setDuration(220).setInterpolator(ease).withLayer()
                .withEndAction { if (heroAway) hero.visibility = View.INVISIBLE }.start()
            rows.animate().translationY(0f).setDuration(220).setInterpolator(ease).start()
        } else {
            hero.visibility = View.VISIBLE
            hero.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(ease).withLayer().withEndAction(null).start()
            rows.animate().translationY(heroOffset).setDuration(240).setInterpolator(ease).start()
        }
    }

    // ---------- Portada del título enfocado ----------
    // 1.9.235 (pedido del usuario con fotos: «al cargar el hero del catálogo carga feo»): si la ficha del título aún no
    // está, antes salía al tiro el nombre escrito con solo «Serie» y después saltaba al logo con año, nota, géneros y
    // sinopsis. Ahora el bloque de datos se apaga suave y vuelve de UNA vez, ya completo (logo incluido), con un fundido.
    // El primer título (al abrir el Catálogo) pide su ficha al instante, sin la espera de 0,45 s de cuando se navega.
    private var lastHeroAt = 0L
    private fun showHero(c: Card, first: Boolean = false) {
        if (gone()) return // 1.9.251: la pantalla ya se cerró (registro de cierres: «cannot start a load for a destroyed activity»)
        if (c.id.isEmpty() || c.id == focusedId) return
        focusedId = c.id
        ui.removeCallbacksAndMessages(TOKEN)
        // 1.9.189: si el foco se queda 1,2 s en este título, su video se prepara de fondo (reproducir al instante)
        ui.postAtTime({ if (focusedId == c.id && !isFinishing) PlayLauncher.prepareQuick(this, c.type, c.id) }, TOKEN, android.os.SystemClock.uptimeMillis() + PREP_FOCUS_MS)
        val known = Api.detailsCached(c.type, c.id)
        // 1.9.287 (optimización extrema): con la flecha mantenida (pasos a menos de 160 ms) la portada no se arma en cada
        // tarjeta de paso (cada una decodificaba un fondo de 1280x720 —~3,7 MB— y el logo): se arma al detenerse 160 ms.
        // Un toque suelto sigue siendo al instante, como siempre
        val now = android.os.SystemClock.uptimeMillis()
        val rapid = now - lastHeroAt < HERO_RAPID_MS
        lastHeroAt = now
        if (known != null && rapid) { ui.postAtTime({ if (focusedId == c.id && !gone()) fill(c, known, true) }, TOKEN, now + HERO_RAPID_MS); return }
        if (known != null) { fill(c, known, true); return } // 1.9.246: el fondo lo pone fill (el definitivo; antes salía antes el guardado y a veces se cambiaba)
        // Mientras llega: el bloque de datos se apaga (nada de nombre suelto que después cambia)
        hideInfo()
        // El fondo se carga cuando el foco se detiene un momento (1.9.53, rendimiento): al recorrer rápido la fila no
        // se baja ni decodifica una imagen grande en cada paso
        // 1.9.246 (pedido del usuario: «no quiero que cambien de fondo»): el fondo llega con la ficha (fill), que casi
        // siempre ya está en el equipo; antes salía el guardado y, si la API traía otro, se cambiaba
        // La ficha se pide con un respiro (no en cada movimiento); la primera, al instante
        ui.postAtTime({
            lifecycleScope.launch {
                val d = runCatching { Api.details(c.type, c.id) }.getOrNull()
                if (focusedId != c.id || gone()) return@launch
                if (d != null) fill(c, d) else { fillBasic(c); BackPick.chosen(this@TvActivity, c.id)?.let { fade.show(it) } } // sin ficha (sin red): lo que se sabe
            }
        }, TOKEN, SystemClock.uptimeMillis() + if (first) 0 else 450)
    }

    private fun hideInfo() {
        info.animate().cancel()
        if (info.alpha > 0f) info.animate().alpha(0f).setDuration(120).withLayer().start()
    }
    private fun showInfo(id: String) {
        if (focusedId != id) return
        ui.removeCallbacks(revealLate)
        info.animate().cancel()
        if (info.alpha < 1f) info.animate().alpha(1f).setDuration(220).withLayer().start()
    }
    private var revealLate = Runnable {}

    // 1.9.251: la pantalla se está cerrando o ya se cerró (p. ej. se abrió Configuración mientras llegaba el inicio):
    // no se le pide nada a Glide (la app se cerraba)
    private fun gone() = isFinishing || isDestroyed

    private fun fillBasic(c: Card) {
        if (gone()) return
        Glide.with(this).clear(logo); logo.visibility = View.GONE
        title.text = c.title; title.visibility = View.VISIBLE
        meta.text = CatalogUi.meta(c.type, c.year, null)
        tags.text = CatalogUi.tags(c.type, null)
        setOverview("")
        showInfo(c.id)
    }

    // ---------- Portada en pantallas bajas (07-12, el usuario con foto de un celular en modo TV: «el diseño del header en
    // pantallas chicas no se ve bien, en TV grandes sí, debe verse bien en todas») ----------
    // La interfaz de TV mide al menos 1200 dp de ancho (TvScale): en una TV 16:9 quedan ~675 dp de alto, pero en un
    // celular acostado (2000x900) solo ~540, y el bloque de datos (logo de 96 dp + 2 líneas + sinopsis) no cabía entre
    // el borde de arriba y las filas: el logo quedaba pegado arriba y la sinopsis terminaba en «…». Ahora el bloque se
    // acomoda al alto que queda: en una TV grande, igual que siempre; si falta, el logo se achica (hasta 48 dp) y la
    // sinopsis pasa a 1 línea (o no va). La sinopsis se corta siempre en un fin de frase, nunca con «…».
    private var overviewLines = 2
    private var fullOverview = ""
    private fun fitHero(h: Int) {
        if (h <= 0) return
        val d = resources.displayMetrics.density
        // 07-12 (el usuario con foto de un celular acostado: «no arreglaste el hero en pantallas distintas»): las alturas se
        // miden de las vistas de verdad (con el tamaño de letra elegido en Configuración), no estimadas; arriba quedan 28 dp
        val room = (h - (info.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin) / d - 28f // dp libres arriba de las filas
        fun mt(v: View) = (v.layoutParams as android.view.ViewGroup.MarginLayoutParams).topMargin / d
        fun lh(v: android.widget.TextView) = v.paint.fontMetricsInt.let { it.descent - it.ascent } / d
        val fixed = lh(meta) * 1.2f + mt(meta) + lh(tags) + mt(tags) + 4f // las 2 líneas de datos (la 1.ª crece con la etiqueta IMDb)
        val line = overview.lineHeight / d // una línea de sinopsis (con su interlineado)
        val ovTop = mt(overview)
        overviewLines = when {
            room - fixed - (ovTop + 3 * line) >= 96 -> 3 // TV grande: como siempre
            room - fixed - (ovTop + 2 * line) >= 72 -> 2
            room - fixed - (ovTop + line) >= 48 -> 1
            else -> 0
        }
        val logoH = (room - fixed - (if (overviewLines > 0) ovTop + overviewLines * line else 0f)).coerceIn(40f, 96f)
        logo.maxHeight = (logoH * d).toInt(); logo.maxWidth = (logoH * 380f / 96f * d).toInt()
        title.maxLines = if (logoH >= 80) 2 else 1
        title.textSize = if (logoH >= 80) 40f else maxOf(28f, logoH * 0.55f)
        setOverview(fullOverview)
    }

    private fun setOverview(full: String) {
        fullOverview = full
        val tv = overview
        if (full.isEmpty() || overviewLines == 0) { tv.text = ""; tv.visibility = if (full.isEmpty()) View.VISIBLE else View.GONE; return }
        tv.visibility = View.VISIBLE
        tv.maxLines = overviewLines; tv.ellipsize = android.text.TextUtils.TruncateAt.END; tv.text = full
        tv.post {
            if (tv.text.toString() != full) return@post
            val l = tv.layout ?: return@post
            if (l.lineCount == 0) return@post
            val ln = minOf(overviewLines, l.lineCount) - 1
            val ell = l.getEllipsisCount(ln)
            if (ell == 0 && l.lineCount <= overviewLines) return@post // entra entera
            val end = if (ell > 0) l.getLineStart(ln) + l.getEllipsisStart(ln) else l.getLineEnd(ln)
            // En 1 línea solo una frase entera (un corte natural ahí deja la idea a medias); en 2, también un corte natural
            val cut = SentenceFit.cut(full, end) ?: if (overviewLines >= 2) dev.tvchile.app.PauseScreen.shorten(full, end) else null
            if (cut == null) tv.visibility = View.GONE else tv.text = cut
        }
    }

    // known = la ficha ya estaba en memoria: el logo sale casi seguro al instante, así que no se muestra antes el nombre
    private fun fill(c: Card, d: Api.Details, known: Boolean = false) {
        if (gone()) return
        meta.text = CatalogUi.meta(c.type, c.year, d)
        tags.text = CatalogUi.tags(c.type, d)
        setOverview(d.overview ?: "")
        BackPick.pick(this, d) { u -> if (focusedId == c.id) fade.show(u) } // 1.9.224: el elegido (o el que eligió otro equipo) se ve ya en la portada
        title.text = d.title.ifEmpty { c.title }
        // El nombre como imagen (logo del título): el de la ficha (en latino) o, si no hay, el de Cinemeta
        val urls = listOfNotNull(d.logo, CatalogUi.logoOf(c.id))
        if (known && urls.isNotEmpty()) { title.visibility = View.GONE; logo.visibility = View.VISIBLE } else title.visibility = View.VISIBLE
        if (!known && urls.isNotEmpty()) { title.visibility = View.GONE; logo.visibility = View.INVISIBLE } // apagado hasta que llegue el logo
        // Todo junto apenas está el logo; si tarda más de 1,5 s, igual se muestra (con el nombre escrito si el logo no llegó)
        ui.removeCallbacks(revealLate)
        revealLate = Runnable {
            if (focusedId == c.id && logo.visibility != View.VISIBLE) title.visibility = View.VISIBLE
            showInfo(c.id)
        }
        ui.postDelayed(revealLate, 1500)
        CatalogUi.titleArt(logo, title, urls, onShown = { showInfo(c.id) }, dark = d.logoDark && d.logo != null) { focusedId == c.id }
    }

    // 22-11: la ficha se empieza a pedir en el mismo clic (la pantalla nueva tarda en armarse); la ficha se une a ese pedido
    private fun openDetail(type: String, id: String) {
        // 07-12 («sigue optimizando las fichas»): con la ficha ya guardada, el clic igual deja el fondo elegido en memoria
        // (con la receta de la ficha): sale en el mismo cuadro, sin fundido ni espera
        Api.detailsCached(type, id)?.let { d -> BackPick.known(this, d)?.let { CatalogUi.preloadBackUrl(this, it) } } ?: CatalogUi.warm(this, type, id)
        PlayLauncher.prepareQuick(this, type, id) // 22-11: el video se empieza a preparar en el clic (Prep no repite lo que ya va)
        startActivity(Intent(this, DetailActivity::class.java).putExtra("type", type).putExtra("id", id).putExtra(TvSidebar.EXTRA_FROM, "home"))
    }

    // Mientras llega el inicio por primera vez: filas de tarjetas vacías (después se muestra al instante el guardado)
    private fun showSkeleton() {
        val blank = List(9) { Card("", "", "", null, null, false) }
        adapter.submit(listOf(RowModel("", blank), RowModel("", blank)))
    }

    private fun load() {
        lifecycleScope.launch {
            Api.ensureConfig(this@TvActivity)
            // Al instante lo guardado en el equipo; lo nuevo lo reemplaza en silencio (solo si cambió)
            val nov0 = Novedades.cached(this@TvActivity) // 1.9.192: novedades del día (Novedades.kt), al instante lo guardado
            // 1.9.253: reporte de tiempos (cuánto tarda el catálogo en salir: lo guardado y lo de internet)
            val tC = android.os.SystemClock.elapsedRealtime()
            var tGuardado = -1L; var tInternet = -1L
            because = Because.row(this@TvActivity) // 1.9.314: «Porque viste…» (de la ficha guardada, 0 peticiones)
            Api.homeCached(this@TvActivity)?.let { home = Novedades.merge(it, nov0); render(); tGuardado = android.os.SystemClock.elapsedRealtime() - tC }
            if (!Api.homeFresh()) {
                val fresh = try { Api.home(30, this@TvActivity) } catch (e: Exception) { emptyList() }.let { Novedades.merge(it, nov0) }
                if (fresh.isNotEmpty() && fresh != home) { home = fresh; render() }
                tInternet = android.os.SystemClock.elapsedRealtime() - tC
            }
            dev.tvchile.app.TimingReport.add(this@TvActivity, "catalogo", org.json.JSONObject().put("guardado", tGuardado).put("internet", tInternet)
                .put("filas", home.size).put("pantalla", "tv"))
            // Las novedades se renuevan como mucho cada 1 h; solo se redibuja si cambiaron
            Novedades.refresh(this@TvActivity)?.takeIf { it != nov0 && home.isNotEmpty() }?.let { home = Novedades.merge(home, it); render() }
            if (home.isEmpty()) {
                adapter.submit(emptyList())
                Toast.makeText(this@TvActivity, "No se pudo cargar el catálogo. Revisa tu internet.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun render() {
        if (gone()) return
        val list = ArrayList<RowModel>()
        val cw = ContinueWatching.load(this).map { MainActivity.cwCard(it) }
        if (cw.isNotEmpty()) list.add(RowModel("Continuar viendo", cw))
        // «Mi lista» (1.9.231): lo guardado en el equipo para ver después
        val mine = dev.tvchile.app.tv.MyList.load(this).map { i -> dev.tvchile.app.phone.searchCard(i) }
        if (mine.isNotEmpty()) list.add(RowModel("Mi lista", mine))
        because?.let { b -> list.add(RowModel(b.title, b.items.map { i -> dev.tvchile.app.phone.searchCard(i) })) }
        home.mapTo(list) { r -> RowModel(r.title, r.items.map { i -> dev.tvchile.app.phone.searchCard(i) }, type = r.type) }
        // Si no cambió nada (volver de una ficha sin reproducir), no se redibuja: el foco y las filas quedan donde estaban
        val key = cw.joinToString(",") { "${it.id}:${it.subtitle}:${it.progress}" } + "|" + mine.joinToString(",") { it.id } + "|" + because?.id + "|" + System.identityHashCode(home)
        if (key == shownKey) return
        shownKey = key
        focusedId = ""
        adapter.submit(list)
        if (!poolWarmed) { poolWarmed = true; adapter.warmPool(rows) } // 08-12: tarjetas listas para bajar sin trabarse
        // 22-11: al volver de una ficha (u otra pantalla) se queda donde estaba; solo la primera vez parte arriba
        if (focusSpot()) return
        rows.scrollToPosition(0); setHeroAway(false)
        list.firstOrNull()?.cards?.firstOrNull()?.let { showHero(it, first = true) }
        focusFirst()
    }

    private fun focusFirst() {
        rows.post {
            val first = rows.findViewHolderForAdapterPosition(0) as? TvRowsAdapter.VH ?: return@post
            first.list.post { first.list.getChildAt(0)?.requestFocus() }
        }
    }

    override fun onDestroy() { ui.removeCallbacksAndMessages(null); super.onDestroy() }

    private companion object {
        val TOKEN = Any()
        const val HERO_PEEK = 54 // con la portada a la vista, se asoma entero el título de la 2.ª fila
        // 22-11 (optimización extrema): el video del título enfocado se prepara con el foco quieto 0,8 s (antes 1,2)
        const val PREP_FOCUS_MS = 800L
        const val HERO_RAPID_MS = 280L // 1.9.287: pasos más seguidos que esto = flecha mantenida (09-12: 280, antes 160: la portada no se arma mientras la fila todavía se desliza)
    }
}
