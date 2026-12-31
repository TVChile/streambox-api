package dev.tvchile.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.HomeAdapter
import dev.tvchile.app.phone.PhoneDetailActivity
import dev.tvchile.app.phone.PhoneSearchActivity
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.Because
import dev.tvchile.app.tv.CatalogUi
import dev.tvchile.app.tv.ContinueWatching
import dev.tvchile.app.tv.PlayLauncher
import dev.tvchile.app.tv.Novedades
import kotlinx.coroutines.launch
import org.json.JSONObject

// Catálogo del celular (1.9.142, diseño tipo plataformas de pago): inicio limpio, sin filtros ni barras arriba
// (el usuario no quiso el filtro Todo / Películas / Series: no volver a ponerlo);
// portada con un carrusel de destacados (póster grande + Reproducir / Información), "Continuar viendo" y las filas.
// Consumo (REGLA 1): la portada sale de las filas ya bajadas (antes pedía una ficha al abrir: ahora 0); el inicio se
// muestra al instante desde el equipo y solo se vuelve a pedir si el guardado tiene más de 5 min.
class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) } // 1.9.231: tamaño de letra
    private val adapter = HomeAdapter(
        onCard = { type, id -> openDetail(type, id) },
        onHeroPlay = { c -> playHero(c) },
        // Destacado en pantalla 3 s: su enlace queda listo (ficha de la caché de 30 min + Prep, sin Nuve+ ni video)
        onHeroShown = { c -> lifecycleScope.launch { runCatching { Api.details(c.type, c.id) }.getOrNull()?.let { PlayLauncher.prepareBest(this@MainActivity, it, precache = false) } } },
        onHeroInfo = { c -> openDetail(c.type, c.id) },
        // 13-12 (pedido del usuario): manteniendo el dedo en «Continuar viendo», quitar o cambiar de lugar
        onLongCw = { c ->
            dev.tvchile.app.tv.CwPanel.open(this, c, changed = { render() }, reorder = {
                // La fila de «Continuar viendo» a la vista: con el dedo se arrastran sus tarjetas (CwReorder)
                val row = (0 until rows.childCount).map { rows.getChildAt(it) }
                    .firstOrNull { it.findViewById<TextView>(R.id.rowTitle)?.text?.toString() == "Continuar viendo" }
                    ?.findViewById<RecyclerView>(R.id.rowList)
                if (row != null) dev.tvchile.app.tv.CwReorder.start(this, row, c.id) { render() }
            })
        },
        // 30-12 (como Netflix): manteniendo el dedo en cualquier título, su hoja rápida sin entrar a la ficha
        onLong = { c -> dev.tvchile.app.phone.QuickSheet.open(this, c, changed = { render() }) },
    )
    private lateinit var loading: ProgressBar
    private lateinit var empty: TextView
    private lateinit var rows: RecyclerView
    private var home: List<Api.Row> = emptyList()
    private var because: Api.Row? = null // 1.9.314: «Porque viste…» (Because.kt)
    private var shownKey = ""      // lo que está dibujado (para no redibujar si nada cambió)
    private var opening = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        adapter.onNoHeroes = { if (!noHeroes) { noHeroes = true; render() } } // 15-12: sin carátulas verticales, sin carrusel
        dev.tvchile.app.Net.warmImageHosts() // 14-12: conexión lista con los servidores de imágenes
        StartupReport.launcher(this, savedInstanceState) // 04-12: comienzo de la apertura (en frío o tibia)
        if (Device.redirectIfNeeded(this)) return
        if (savedInstanceState == null) dev.tvchile.app.tv.Family.onAppOpen(this, tv = false) // 14-12: familias y perfiles (de fondo)
        setContentView(R.layout.activity_main)
        StartupReport.first(this, "inicio-cel") // 22-11: medición del arranque (tras saber que esta pantalla se queda)
        GnulaNet.warm() // 1.9.234: cómo llegar a GnulaHD, de fondo (ya no al abrir la app)
        loading = findViewById(R.id.loading)
        empty = findViewById(R.id.empty)
        rows = findViewById(R.id.rows)
        rows.layoutManager = LinearLayoutManager(this)
        rows.adapter = adapter
        // 30-12 (fluidez): la lista ocupa la pantalla, no anima cambios y guarda 4 filas armadas fuera de la vista
        rows.setHasFixedSize(true); rows.itemAnimator = null; rows.setItemViewCacheSize(4)
        // 02-12: barra de abajo única (PhoneNav): Inicio (esta pantalla) primero; tocarlo de nuevo sube al principio
        dev.tvchile.app.phone.PhoneNav.attach(this, dev.tvchile.app.phone.PhoneNav.Tab.HOME) { toTop() }
        topBar()
        NetMirror.init(this)
        NetMirror.warmUp()
        famPid = dev.tvchile.app.tv.Family.activeId(this); dev.tvchile.app.tv.Family.listen(famListener)
        load()
    }

    // 14-12 (familias): otro perfil → otro inicio; lo del mismo perfil que llegó de otro equipo → se redibuja
    private var famPid: String? = null
    private val famListener: () -> Unit = {
        if (!isFinishing && !isDestroyed) {
            val p = dev.tvchile.app.tv.Family.activeId(this)
            // 17-12: otro perfil = otro inicio entero; lo del mismo perfil que llega de otro equipo, como todo lo de fondo
            if (p != famPid) { famPid = p; feed.reset(); because = null; home = emptyList(); shownKey = ""; more.reset(); load() } else if (home.isNotEmpty()) render(bg = true)
        }
    }

    // 10-12: la portada avanza y prepara destacados solo con el inicio a la vista (HomeAdapter.pause)
    override fun onStart() { super.onStart(); stopped = false; if (feed.started() && home.isNotEmpty()) load(); adapter.resume(); ahead?.resume() }
    override fun onStop() {
        adapter.pause(); ahead?.pause(); super.onStop()
        stopped = true
        // 17-12: lo que llegó de fondo mientras se deslizaba se pone ahora, con la pantalla tapada (al volver ya está, en el mismo lugar)
        if (pendingBg && home.isNotEmpty()) render()
        feed.stopped()
    }

    // 17-12: tocar la pantalla (o una tecla) cuenta como «ya está usando el inicio»
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) feed.used = true
        return super.dispatchTouchEvent(ev)
    }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) feed.used = true
        return super.dispatchKeyEvent(event)
    }
    override fun onDestroy() { dev.tvchile.app.tv.Family.unlisten(famListener); pulsing?.cancel(); adapter.pause(); super.onDestroy() }

    override fun onResume() {
        super.onResume()
        if (home.isNotEmpty()) render() // "Continuar viendo" pudo cambiar al volver del reproductor
        // 21-11: cambios de /mifuente al instante: si hubo, se vuelve a pedir el inicio
        lifecycleScope.launch { Because.row(this@MainActivity).let { b -> if (b?.id != because?.id && !(isFinishing || isDestroyed)) { because = b; if (home.isNotEmpty()) render(bg = true) } } }
        lifecycleScope.launch { Api.ensureConfig(this@MainActivity); if (Api.editsCheck(this@MainActivity).isNotEmpty() && !isFinishing && !isDestroyed) { renamed = true; load(); if (!feed.fixed) more.refresh { render(bg = true) } } }
    }

    // 15-12 (demo «B · portada a pantalla completa», como el Netflix clásico): la portada empieza detrás de la hora; arriba
    // van «Para ti» y la lupa, y al bajar la barra de arriba se vuelve negra de a poco (se lee sobre las filas)
    private fun topBar() {
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        val top = findViewById<View>(R.id.homeTop)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(top) { v, ins ->
            v.setPadding(0, ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top, 0, v.paddingBottom); ins
        }
        findViewById<View>(R.id.homeSearch).setOnClickListener { startActivity(Intent(this, PhoneSearchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)) }
        // El fondo es el de la misma barra (una vista aparte con «match_parent» tomaba toda la pantalla). 30-12: el negro
        // termina suave (antes, un corte recto sobre las carátulas)
        val bg = SoftBar(resources.displayMetrics.density * 20f).apply { alpha = 0 }
        top.background = bg
        val line = findViewById<View>(R.id.homeTopBar)
        rows.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val off = rv.computeVerticalScrollOffset()
                posterAhead()
                bg.alpha = (255 * (off / (resources.displayMetrics.density * 160f)).coerceIn(0f, 1f)).toInt()
                adapter.parallax(off)
                // La barra sigue al dedo: se va hacia arriba al bajar y vuelve al subir (queda solo la franja de la hora)
                if (dy != 0) { top.animate().cancel(); top.translationY = if (off <= 0) 0f else (top.translationY - dy).coerceIn(-line.height.toFloat(), 0f) }
            }
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                if (state != RecyclerView.SCROLL_STATE_IDLE) return
                // Al soltar, entera o escondida: nunca a medias
                val bar = line.height.toFloat()
                val to = if (top.translationY < -bar / 2 && rv.computeVerticalScrollOffset() > bar) -bar else 0f
                if (top.translationY != to) top.animate().translationY(to).setDuration(160).start()
            }
        })
    }

    /** Barra de arriba: negro casi entero que en sus últimos [soft] px se apaga. */
    private class SoftBar(private val soft: Float) : android.graphics.drawable.Drawable() {
        private val p = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
        private var a = 255
        override fun onBoundsChange(b: android.graphics.Rect) {
            val h = b.height().toFloat().coerceAtLeast(1f); val s = (1f - soft / h).coerceIn(0f, 1f)
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h, intArrayOf(0xF2000000.toInt(), 0xF2000000.toInt(), 0), floatArrayOf(0f, s, 1f), android.graphics.Shader.TileMode.CLAMP)
        }
        override fun draw(c: android.graphics.Canvas) { if (a > 0) { p.alpha = a; c.drawRect(bounds, p) } }
        override fun setAlpha(alpha: Int) { if (alpha != a) { a = alpha; invalidateSelf() } }
        override fun getAlpha() = a
        override fun setColorFilter(f: android.graphics.ColorFilter?) {}
        @Deprecated("") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    // 30-12: tocar «Inicio» otra vez sube al principio en un instante aunque se esté 100 filas abajo (antes las recorría todas)
    private fun toTop() {
        val lm = rows.layoutManager as LinearLayoutManager
        if (lm.findFirstVisibleItemPosition() > 5) lm.scrollToPositionWithOffset(4, 0)
        rows.post { rows.smoothScrollToPosition(0) }
    }

    // 30-12 (como Netflix): la 1.ª vez, mientras llega el inicio, la portada y las filas vacías que laten suave (antes una ruedita)
    private var pulsing: android.animation.ObjectAnimator? = null
    private fun skeleton(on: Boolean) {
        if (on == (pulsing != null)) return
        pulsing?.cancel(); pulsing = null; rows.alpha = 1f
        if (!on) return
        val blank = List(6) { Card("", "", "", null, null, false) }
        adapter.submit(listOf(RowModel("", emptyList(), emptyList()), RowModel("", blank), RowModel("", blank)))
        pulsing = android.animation.ObjectAnimator.ofFloat(rows, View.ALPHA, 1f, 0.5f).apply {
            duration = 850; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE; start()
        }
    }

    // 1.9.514 (el usuario: «como Netflix, que las carátulas ya estén cargadas»): antes el celular no adelantaba nada y cada
    // carátula se pedía al asomarse. PosterAhead deja listas las filas que siguen mientras se desliza
    private var ahead: dev.tvchile.app.tv.PosterAhead? = null
    private var aheadRow = -1
    // 27-12: 30 filas más al ir llegando al final (HomeMore); se agregan abajo sin mover lo que se ve
    private val more by lazy { dev.tvchile.app.tv.HomeMore(applicationContext, lifecycleScope, { isFinishing || isDestroyed }) { fresh ->
        val list = dev.tvchile.app.tv.HomeMore.without(fresh, base)
        if (home.isNotEmpty() && list.isNotEmpty()) { adapter.append(list); posterAhead(force = true) }
    } }
    private var base: List<RowModel> = emptyList() // las filas del inicio que se ven (sin las de más)

    private fun posterAhead(force: Boolean = false) {
        if (isFinishing || isDestroyed || stopped || home.isEmpty()) return
        val last = (rows.layoutManager as LinearLayoutManager).findLastVisibleItemPosition().coerceAtLeast(0)
        if (last == aheadRow && !force) return
        aheadRow = last
        if (shownKey.isNotEmpty()) more.near(last, adapter.itemCount)
        val d = resources.displayMetrics.density
        val w = (dev.tvchile.app.phone.CardsAdapter.POSTER_W * d).toInt(); val h = (dev.tvchile.app.phone.CardsAdapter.POSTER_W * 3 / 2 * d).toInt()
        val a = ahead ?: dev.tvchile.app.tv.PosterAhead(this, w, h).also { ahead = it }
        val seen = (resources.displayMetrics.widthPixels / w.coerceAtLeast(1) + 2).coerceIn(5, 12)
        a.update(adapter.allCards(), last, seen - 1, seen)
    }

    private fun openDetail(type: String, id: String) {
        startActivity(Intent(this, PhoneDetailActivity::class.java).putExtra("type", type).putExtra("id", id))
    }

    // "Reproducir" de la portada: pide la ficha (la misma petición que abrirla) y empieza donde quedó o desde el principio
    private fun playHero(c: Card) {
        if (opening) return
        opening = true
        PlayLauncher.prepareQuick(this, c.type, c.id, precache = false) // 31-12: ya, en el mismo toque
        lifecycleScope.launch {
            val d = runCatching { Api.details(c.type, c.id) }.getOrNull()
            opening = false
            if (d == null) { Toast.makeText(this@MainActivity, dev.tvchile.app.tv.Api.openError(this@MainActivity), Toast.LENGTH_LONG).show(); return@launch }
            if (!PlayLauncher.playBest(this@MainActivity, d)) openDetail(c.type, c.id)
        }
    }

    private fun load() {
        lifecycleScope.launch {
            Api.ensureConfig(this@MainActivity)
            // 1.9.189: lo primero de «Continuar viendo» queda preparado de fondo (al tocarlo parte al instante)
            ContinueWatching.load(this@MainActivity).firstOrNull()?.let { PlayLauncher.prepareQuick(this@MainActivity, it.optString("type"), it.optString("id")) }
            // Al instante lo guardado en el equipo; lo nuevo lo reemplaza en silencio (solo si cambió)
            val nov0 = Novedades.cached(this@MainActivity) // 1.9.192: novedades del día (Novedades.kt), al instante lo guardado
            // 1.9.253: reporte de tiempos (cuánto tarda el catálogo en salir: lo guardado y lo de internet)
            val tC = android.os.SystemClock.elapsedRealtime()
            var tGuardado = -1L; var tInternet = -1L
            because = Because.row(this@MainActivity) // 1.9.314: «Porque viste…» (de la ficha guardada, 0 peticiones)
            Api.homeCached(this@MainActivity)?.let { home = Novedades.merge(it, nov0); render(bg = true); tGuardado = android.os.SystemClock.elapsedRealtime() - tC }
            empty.visibility = View.GONE
            if (home.isEmpty()) skeleton(true)
            if (!Api.homeFresh()) {
                val fresh = try { Api.home(30, this@MainActivity) } catch (e: Exception) { emptyList() }.let { Novedades.merge(it, nov0) }
                if (fresh.isNotEmpty() && fresh != home) { home = fresh; render(bg = true) }
                tInternet = android.os.SystemClock.elapsedRealtime() - tC
            }
            dev.tvchile.app.TimingReport.add(this@MainActivity, "catalogo", org.json.JSONObject().put("guardado", tGuardado).put("internet", tInternet)
                .put("filas", home.size).put("pantalla", "celular"))
            // Las novedades se renuevan como mucho cada 1 h; solo se redibuja si cambiaron
            Novedades.refresh(this@MainActivity)?.takeIf { it != nov0 && home.isNotEmpty() }?.let { home = Novedades.merge(home, it); render(bg = true) }
            if (renamed) { renamed = false; feed.rename(home); if (home.isNotEmpty()) render() }
            loading.visibility = View.GONE
            skeleton(false)
            empty.visibility = if (home.isEmpty()) View.VISIBLE else View.GONE
            if (home.isEmpty()) {
                adapter.submit(emptyList())
                empty.text = "No se pudo cargar.\nRevisa tu internet y toca aquí para reintentar."
                empty.setOnClickListener { load() }
            }
        }
    }

    private var noHeroes = false

    // 17-12 (el usuario: «el catálogo se recarga… o estoy haciendo scroll y me manda para arriba de nuevo, es pésima
    // experiencia de usuario»): antes cada cosa que llegaba de fondo (el inicio de internet, las novedades, «Porque
    // viste…», cambios de /mifuente o de la familia) rearmaba el inicio entero mientras se deslizaba: el carrusel volvía al
    // primero y las filas a su comienzo. Ahora, como Netflix, el inicio NO cambia mientras se está usando: lo que llega de
    // fondo después del primer toque se guarda (HomeHold: desde el 31-12, tampoco cambia al ir y volver de una ficha); antes de tocar nada se pone al instante. Y
    // al ponerlo solo cambia lo que cambió (HomeAdapter.submit): lo que se está viendo no se mueve
    private var renamed = false // hubo cambios en /mifuente: su nombre y póster se ponen en las tarjetas que ya se ven
    private val feed = dev.tvchile.app.tv.HomeHold() // 31-12: las filas no cambian mientras se usa (tampoco al volver de una ficha)
    private var pendingBg = false // llegó algo de fondo mientras se usaba: se pone al dejar la pantalla
    private var stopped = false

    private fun render(bg: Boolean = false) {
        if (isFinishing || isDestroyed) return
        val home = feed.home(this.home); val because = feed.because(this.because) // 31-12: fijas mientras se usa
        val list = ArrayList<RowModel>()
        // 1.9.449: la portada del día (la de la API, armada para el perfil) es el carrusel de arriba; no va también como fila
        val board = home.firstOrNull { Api.isBillboard(it) }
        val shown = home.filterNot { Api.isBillboard(it) }.map { RowModel.of(it) }
        val heroes = if (noHeroes) emptyList() else board?.items?.filter { it.poster != null && it.id !in dev.tvchile.app.phone.HomeAdapter.brokenHeroes }?.take(9)?.map { dev.tvchile.app.phone.searchCard(it) }?.takeIf { it.size >= 3 } ?: heroesOf(shown) // 15-12: hasta 9, se muestran 5 (los demás reemplazan a los sin carátula vertical)
        if (heroes.isNotEmpty()) list.add(RowModel("", emptyList(), heroes))
        val cw = ContinueWatching.load(this).map { cwCard(it) }
        if (cw.isNotEmpty()) list.add(RowModel("Continuar viendo", cw))
        // «Mi lista» (1.9.231): lo guardado en el equipo para ver después
        val mine = dev.tvchile.app.tv.MyList.load(this).map { i -> dev.tvchile.app.phone.searchCard(i) }
        if (mine.isNotEmpty()) list.add(RowModel("Mi lista", mine))
        // 14-12: si el inicio (del perfil) ya trae «Porque viste…», el de la app no va (salía repetido: se armaba antes de leer el inicio)
        val bc = because?.takeIf { !Api.homePersonal && home.none { r -> r.id.startsWith("porque~") } }
        bc?.let { b -> list.add(RowModel(b.title, b.items.map { i -> dev.tvchile.app.phone.searchCard(i) })) }
        list.addAll(shown)
        // Si no cambió nada (volver de una ficha sin reproducir), no se redibuja: las filas quedan donde estaban
        // 17-12: por el contenido del inicio (antes por el objeto: el mismo inicio vuelto a leer lo rearmaba entero)
        val key = cw.joinToString(",") { "${it.id}:${it.subtitle}:${it.progress}:${it.pinned}" } + "|" + mine.joinToString(",") { it.id } + "|" + bc?.id + "|" + home.hashCode() + "|" + noHeroes + "|" + more.version
        if (key == shownKey) { if (!bg) pendingBg = false; return }
        if (bg && shownKey.isNotEmpty() && feed.used && !stopped) { pendingBg = true; return }
        pendingBg = false
        shownKey = key
        base = list
        skeleton(false)
        adapter.submit(list + dev.tvchile.app.tv.HomeMore.without(more.rows, list))
        adapter.warmPool(rows)
        rows.postDelayed({ posterAhead(force = true) }, 1200)
        rows.postDelayed({ if (!stopped) dev.tvchile.app.phone.SuggestAdapter.warm(applicationContext, dev.tvchile.app.tv.SearchActivity.suggestions(home, 12)) }, 2500)
        // 15-12: sin portada, las filas empiezan debajo de «Para ti» (la portada va detrás de la hora)
        findViewById<View>(R.id.homeTopBar).let { t -> t.post {
            val top = if (heroes.isEmpty()) t.bottom else 0
            if (rows.paddingTop != top) {
                // 30-12: si se está arriba del todo, la lista se acomoda al espacio nuevo («Para ti» quedaba montado sobre la 1.ª fila)
                val atTop = !rows.canScrollVertically(-1) || rows.computeVerticalScrollOffset() == 0
                rows.setPadding(0, top, 0, rows.paddingBottom)
                if (atTop) (rows.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
            }
        } }
    }

    // Destacados de la portada: el primero de cada fila (así se mezclan películas y series), hasta 5 distintos
    private fun heroesOf(rows: List<RowModel>): List<Card> {
        val out = ArrayList<Card>(); val seen = HashSet<String>()
        for (pick in 0..1) for (r in rows) {
            val c = r.cards.getOrNull(pick) ?: continue
            if (c.image != null && c.id !in dev.tvchile.app.phone.HomeAdapter.brokenHeroes && seen.add(c.id)) out.add(c)
            if (out.size == 5) return out
        }
        return out
    }

    companion object {
        /** Tarjeta de "Continuar viendo" (la usan el celular y la TV): episodio y cuánto falta. */
        fun cwCard(o: JSONObject): Card {
            val type = o.optString("type")
            val pos = o.optDouble("pos", 0.0); val dur = o.optDouble("dur", 0.0)
            val left = CatalogUi.remaining(pos, dur)
            val sub = listOfNotNull(if (type == "series") "T${o.optInt("season")}:E${o.optInt("episode")}" else null, left).joinToString("  ·  ").ifEmpty { null }
            val img = o.optString("backdrop").ifEmpty { o.optString("poster") }.ifEmpty { null }
            // 29-11 (pedido del usuario con foto de «Pulentos»: la tarjeta salía negra): si la imagen del capítulo no
            // existe, el fondo de la serie (el guardado al verla o, en las ya guardadas, el de Cinemeta)
            val show = o.optString("showBackdrop").ifEmpty { null } ?: CatalogUi.backdropOf(o.optString("id"))
            return Card(o.optString("id"), type, o.optString("title"), sub, img, true, if (dur > 0) (pos / dur).toFloat() else 0f,
                alt = show?.takeIf { it != img } ?: o.optString("poster").ifEmpty { null }?.takeIf { it != img },
                pinned = o.optBoolean("pin"))
        }
    }
}
