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
        // 13-12 (pedido del usuario): manteniendo OK en «Continuar viendo», quitar o cambiar de lugar
        onLongCw = { c -> cwMenu(c) },
        // 30-12 (como Netflix): manteniendo OK en cualquier título, su panel (Reproducir, Mi lista, Información)
        onLong = { c -> titleMenu(c) },
    )
    private lateinit var hold: HoldFrame // 30-12: el marco fijo mientras se corre con la flecha mantenida
    private val glide get() = rows.layoutManager as AnchorLayoutManager
    private val motionInstant by lazy { CatalogMotion.instant(this) }
    private lateinit var dim: RowDim // títulos de las filas en que no se está, más tenues
    private lateinit var banner: TvBanner
    private lateinit var rows: RecyclerView
    private val ui = Handler(Looper.getMainLooper())
    private var home: List<Api.Row> = emptyList()
    private var because: Api.Row? = null // 1.9.314: «Porque viste…» (Because.kt)
    private var poolWarmed = false
    private var quiet = false   // 13-12: redibujar sin mover el foco (panel de «Continuar viendo» abierto)
    private var shownKey = ""     // lo que está dibujado (para no redibujar si nada cambió)
    // 22-11 (el usuario: «al salir de una ficha vuelve al inicio del catálogo, no donde estaba»): la fila y la tarjeta
    // enfocadas (título de la fila, id de la tarjeta y sus posiciones). Al volver de una ficha, si el catálogo se redibuja
    // (p. ej. cambió «Continuar viendo») o el foco se perdió, se vuelve a esa tarjeta en vez de a la primera
    private var spotRow = ""; private var spotCard = ""; private var spotRowPos = 0; private var spotCardPos = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.tvchile.app.StartupReport.launcher(this, savedInstanceState) // 04-12: comienzo de la apertura (en frío o tibia)
        if (dev.tvchile.app.Device.redirectIfNeeded(this)) return
        if (savedInstanceState == null) Family.onAppOpen(this, tv = true) // 14-12: familias y perfiles (de fondo)
        // Al abrir la app (13-12): de fábrica donde se dejó (la última sección principal: Catálogo o En vivo); con
        // Configuración → «Al abrir la app» se fija Catálogo o En vivo (TvSidebar.startAt). La sección en que abre es la base
        if (savedInstanceState == null && !intent.getBooleanExtra(TvSidebar.EXTRA_CATALOG, false)) {
            val live = TvSidebar.opensLive(this)
            TvSidebar.setLiveBase(live)
            if (live) { startActivity(android.content.Intent(this, LiveActivity::class.java)); TvSidebar.noAnim(this); finish(); return }
        } else if (isTaskRoot) TvSidebar.setLiveBase(false)
        // 11-12: pósters del tamaño del buscador y un poco más grandes (pedido del usuario: «los posters un poco más grandes»)
        // 14-12: conexión lista con los servidores de imágenes (16-12: recién aquí: si la app abre en En vivo no hace falta todavía)
        dev.tvchile.app.Net.warmImageHosts()
        TvRowsAdapter.base = SearchActivity.posterTall(this) * 11 / 10
        setContentView(R.layout.activity_tv)
        // 16-12: cuánto tardan banner, logo y pósters en salir al abrir el Catálogo (reporte «imagenes» a los 15 s)
        if (savedInstanceState == null) { CatalogPics.begin(); window.decorView.postDelayed({ CatalogPics.report(this) }, 15_000) }
        dev.tvchile.app.StartupReport.first(this, "catalogo-tv") // 22-11: medición del arranque (tras saber que esta pantalla se queda)
        window.setBackgroundDrawable(null) // 1.9.235: la pantalla ya es negra entera; así no se pinta 2 veces el negro en cada cuadro (gráficas débiles)
        // Pase de NetMirror listo de fondo para las películas (1.9.180: antes se sacaba al abrir En vivo)
        dev.tvchile.app.NetMirror.init(this)
        // 01-01-2027: cuando el Catálogo ya se ve y está quieto (antes, en el mismo momento de abrirlo: cifrado, Cronet y red
        // peleándole el procesador al banner y a las carátulas). Si se abre una ficha antes, cada fuente lo saca sola
        ui.postDelayed({ if (!gone()) { dev.tvchile.app.NetMirror.warmUp(); dev.tvchile.app.GnulaNet.warm() } }, if (Calm.device(this)) 12_000 else 4_000)
        famPid = Family.activeId(this); Family.listen(famListener)
        rows = findViewById(R.id.tvRows)
        banner = TvBanner(this) { moveToRow(0) }
        rows.layoutManager = AnchorLayoutManager(this, LinearLayoutManager.VERTICAL)
        // 1.9.277: la lista ocupa la pantalla (no depende de sus filas) y guarda 4 filas armadas fuera de la vista (antes 2):
        // subir y bajar entre filas cercanas no las vuelve a armar ni a pedir sus pósters
        rows.setHasFixedSize(true); rows.setItemViewCacheSize(4)
        rows.itemAnimator = null
        rows.adapter = adapter
        dim = RowDim(rows)
        hold = HoldFrame(this, findViewById(R.id.tvRoot), rows)
        // 01-01-2027: sin RowLayers aquí (1.9.589): con las esquinas ya puestas en la carátula (BlackCorners) dibujar una fila es pegar
        // rectángulos; la capa por fila costaba armarla en cada paso y ~4 MB de la tarjeta gráfica cada una en una TV de 1080p
        if (android.os.Build.VERSION.SDK_INT >= 26) rows.defaultFocusHighlightEnabled = false // guarda el foco mientras las filas corren
        glide.onIdle = { rows.post { landed() } }
        // Portada que se va al bajar (1.9.237): con la portada a la vista, las filas se corren hacia abajo para quedar en
        // los 300 dp de abajo, como siempre
        hero = findViewById(R.id.tvHero)
        // 01-01-2027: la portada se apaga pieza por pieza, sin armar una capa del tamaño de la pantalla (8 MB en 1080p) en cada paso
        if (android.os.Build.VERSION.SDK_INT >= 24) for (v in listOf(hero, findViewById(R.id.tvBanner), findViewById(R.id.tvBannerList))) v.forceHasOverlappingRendering(false)
        // 11-12: el banner arriba (13-12: en 16:9, la imagen entera)
        val root = findViewById<View>(R.id.tvRoot)
        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (bottom - top == oldBottom - oldTop && right - left == oldRight - oldLeft && heroOffset != 0f) return@addOnLayoutChangeListener
            val h = bottom - top
            val bTop = dp(22)
            // 13-12 (el usuario con foto: «el banner debe ser más alto, ideal que abarque toda la imagen»): el banner es
            // más alto que antes (43 % del ancho; probado 16:9 y 51 %: el usuario los vio muy altos); la 1.ª fila solo se
            // asoma abajo y al bajar el banner se va. Si la pantalla no alcanza, lo que quepa dejando 72 dp abajo (se asoma el título de la 1.ª fila).
            // Antes: tan alto como dejara la 1.ª fila entera a la vista (~316 dp en una TV, ~55 % en pantallas bajas)
            val bw = (right - left) - dp(BANNER_LEFT) - dp(186) // el alto sigue saliendo del ancho de antes (14-12: ahora la tarjeta es más ancha, no más alta)
            val bh = (bw * 43 / 100).coerceAtMost(h - bTop - dp(72)) // 43 % del ancho (16:9 sería 56 %; el usuario: «sigue muy alto»)
            // 1.9.516 (demo «2» del usuario): la imagen sigue 150 dp más abajo del texto y se apaga detrás de las primeras
            // carátulas (antes 50 dp: terminaba en el título de la 1.ª fila y se oscurecía casi media imagen)
            banner.place(right - left, bTop + bh, (bTop + bh + dp(150)).coerceAtMost(h))
            // El título de la 1.ª fila queda a ~28 dp bajo el banner (13-12: «un poquito más de distancia»; antes 16) (la fila trae su aire arriba: ROW_TOP y el padding de la lista)
            heroOffset = (bTop + bh + dp(28) - rows.paddingTop - dp(TvRowsAdapter.ROW_TOP)).toFloat().coerceAtLeast(0f)
            if (!heroAway) { rows.animate().cancel(); rows.translationY = heroOffset }
        }
        // Con el dedo (celular en modo TV, sin foco): la portada se va al deslizar las filas hacia arriba y vuelve arriba del todo
        rows.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (!rv.isInTouchMode) return
                dim.clear() // con el dedo no hay fila enfocada
                val first = (rv.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
                if (first != RecyclerView.NO_POSITION) setHeroAway(first > 0 && TvRowsAdapter.look != "A")
                val last = (rv.layoutManager as LinearLayoutManager).findLastVisibleItemPosition()
                if (last >= 0 && last != touchRow) { touchRow = last; posterAhead(last); moreRows(last) } // con el dedo no hay foco que avise
            }
        })
        sidebar = TvSidebar.attach(this, TvSidebar.Section.HOME) { toTop() }
        // Atrás: si se bajó por las filas, primero vuelve arriba (a la primera fila); desde arriba, vuelve a la base (En
        // vivo, si es la base) o, si el Catálogo es la base (13-12), pide confirmar para salir como En vivo
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val first = (rows.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                if (first > 0 || heroAway || !banner.view.hasFocus() && banner.hasItems()) toTop()
                else if (isTaskRoot) backToExit()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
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
        posterAhead(row)
    }
    // 1.9.514 (el usuario: «como Netflix, que las carátulas ya estén cargadas»): PosterAhead deja en memoria las 3 filas que
    // siguen y lo que viene a la derecha, y en el disco el comienzo de todas las demás
    private var ahead: PosterAhead? = null
    private var touchRow = -1
    // 27-12: 30 filas más al ir llegando al final (HomeMore); se agregan abajo aunque se esté navegando: nada se mueve
    private val more by lazy { HomeMore(applicationContext, lifecycleScope, { gone() }) { fresh ->
        val list = HomeMore.without(fresh, base)
        if (home.isNotEmpty() && list.isNotEmpty()) { adapter.append(list); rows.invalidateItemDecorations(); posterAhead(spotRowPos.coerceAtLeast(touchRow)) }
    } }
    private var base: List<RowModel> = emptyList() // las filas del inicio que se ven (sin las de más)
    private fun moreRows(row: Int) { if (home.isNotEmpty() && shownKey.isNotEmpty()) more.near(row, adapter.itemCount) }

    private fun posterAhead(row: Int) {
        if (gone() || row < 0 || stopped) return
        val a = ahead ?: adapter.posterSize(rows.context).let { (w, h) -> PosterAhead(this, w, h, dp(TvRowsAdapter.CATALOG_RADIUS), tv = true) }.also { ahead = it }
        a.update(adapter.allCards(), row, spotCardPos.coerceAtLeast(0) + 7, 8)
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
    private fun focusSpot(keepTop: Int? = null): Boolean {
        if (spotCard.isEmpty() || adapter.itemCount == 0) return false
        var row = adapter.indexOf(spotRow).takeIf { it >= 0 } ?: spotRowPos.coerceAtMost(adapter.itemCount - 1)
        if (row < 0) row = 0
        val n = adapter.cardCount(row)
        if (n == 0) return false
        val card = adapter.cardIndex(row, spotCard).takeIf { it >= 0 } ?: spotCardPos.coerceIn(0, n - 1)
        setHeroAway(row > 0 && TvRowsAdapter.look != "A")
        rows.stopScroll()
        (rows.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(row, keepTop ?: 0) // 15-12: a la misma altura en que estaba
        rows.post {
            val vh = rows.findViewHolderForAdapterPosition(row) as? TvRowsAdapter.VH ?: return@post focusFirst()
            vh.list.scrollToPosition(card)
            vh.list.post { (vh.list.layoutManager?.findViewByPosition(card) ?: vh.list.getChildAt(0))?.requestFocus() }
        }
        return true
    }

    // 17-12: con el dedo (celular en modo TV) también cuenta como «ya está navegando» (antes solo las teclas: deslizando
    // con el dedo, lo que llegaba de fondo se dibujaba al instante y la lista volvía arriba del todo)
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) feed.used = true
        return super.dispatchTouchEvent(ev)
    }

    // Con el control: si por algo no hay nada enfocado (p. ej. la fila se redibujó), la primera tecla devuelve el foco
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) { feed.used = true; dev.tvchile.app.FrameWatch.key() }
        if (CwPanel.key(this, event)) return true // 13-12: panel de «Continuar viendo» abierto
        if (CwReorder.key(this, event)) return true // 13-12: «Reordenar» (← → mueven, OK termina)
        if (rowKeys(event)) return true
        if (FocusWall.blocks(this, event)) { edge(event); return true } // tope al final de las filas y del menú
        // 04-12 (pedido del usuario): el botón GUÍA del control abre la guía de En vivo desde cualquier sección
        if (event.keyCode == android.view.KeyEvent.KEYCODE_GUIDE) { if (event.action == android.view.KeyEvent.ACTION_UP) TvSidebar.openLiveGuide(this); return true }
        if (event.action == android.view.KeyEvent.ACTION_DOWN && ::rows.isInitialized && window.decorView.findFocus() == null &&
            event.keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_CENTER) { if (!focusSpot()) focusFirst(); return true }
        return super.dispatchKeyEvent(event)
    }

    // ---------- Moverse por las filas (30-12, el usuario: «imagina navegar hacia abajo superrápido, seguro se pegaría») ----------
    // Un paso suelto: el foco va al tiro a la tarjeta de la otra fila y la lista se desliza. Pasos seguidos o la flecha
    // mantenida: las filas corren parejo bajo un marco fijo (HoldFrame) y el foco se pone recién en la fila en que se detiene
    // (enfocar cada fila de paso eran dos animaciones, pedir fichas y rearmar datos, varias veces por segundo).
    // 08-12 (el usuario: «si bajo rápido enfoca cualquier portada, no siempre de la misma línea»): arriba/abajo van siempre a
    // la tarjeta en que quedó esa fila, nunca a «la más cercana» que elegía Android mientras la lista aún se movía
    private var pendingRow = -1 // fila a la que se va corriendo
    private var lastRowAt = 0L
    private var repeatAt = 0L

    // Con la flecha mantenida el control manda ~20 pasos por segundo: se toman los justos para que se alcance a ver qué pasa.
    // Por la hora de la tecla (no la de llegada): en una TV lenta que las recibe de a varias, avanza lo mismo
    private fun tooSoon(e: android.view.KeyEvent, ms: Long): Boolean {
        if (e.repeatCount > 0 && e.eventTime - repeatAt < ms) return true
        repeatAt = e.eventTime
        return false
    }

    private fun rowKeys(e: android.view.KeyEvent): Boolean {
        if (!::rows.isInitialized) return false
        val code = e.keyCode; val down = e.action == android.view.KeyEvent.ACTION_DOWN
        val vertical = code == android.view.KeyEvent.KEYCODE_DPAD_DOWN || code == android.view.KeyEvent.KEYCODE_DPAD_UP
        val side = code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT || code == android.view.KeyEvent.KEYCODE_DPAD_LEFT
        // Otra tecla mientras las filas corren: el foco entra ya a la fila a la que se iba y la tecla vale ahí
        if (!vertical && pendingRow >= 0 && down && (side || code == android.view.KeyEvent.KEYCODE_DPAD_CENTER || code == android.view.KeyEvent.KEYCODE_ENTER)) {
            val t = cardIn(pendingRow) ?: return true
            pendingRow = -1; hold.end(); parked(false); t.requestFocus()
        }
        // Lo mismo si lo que corre es UNA fila hacia los lados
        if (sideList != null && down && !side) { if (!landSide(true)) return true }
        val f = window.decorView.findFocus() ?: return false
        val vh = sideRow.takeIf { it >= 0 }?.let { rows.findViewHolderForAdapterPosition(it) as? TvRowsAdapter.VH } ?: rows.findContainingViewHolder(f) as? TvRowsAdapter.VH
        if (vertical) {
            val from = if (pendingRow >= 0) pendingRow else vh?.bindingAdapterPosition?.takeIf { it >= 0 } ?: return false
            if (!down) return true
            FocusWall.passed(this)
            if (tooSoon(e, ROW_REPEAT_MS)) return true
            val to = from + if (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
            if (to in 0 until adapter.itemCount) moveToRow(to)
            else if (to < 0 && banner.hasItems()) { stopRun(); setHeroAway(false); banner.view.requestFocus() } // 11-12: de la 1.ª fila sube al banner
            else if (to > 0 && e.repeatCount == 0 && pendingRow < 0) HoldFrame.nudge(rows, false, -dp(14).toFloat())
            return true
        }
        if (side && down && vh != null) {
            if (tooSoon(e, CARD_REPEAT_MS)) return true
            val list = vh.list; val lm = list.layoutManager as? AnchorLayoutManager ?: return false
            val now = SystemClock.uptimeMillis(); val rapid = now - lastRowAt < 150; lastRowAt = now
            val at = if (sideList != null) sideCard else list.findContainingViewHolder(f)?.bindingAdapterPosition?.takeIf { it >= 0 } ?: return false
            val to = at + if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
            // En la punta de la fila: con la flecha mantenida se queda ahí; una pulsación nueva hace lo de siempre (el menú / el golpecito)
            if (to !in 0 until (list.adapter?.itemCount ?: 0)) { if (sideList == null) { hold.end(); return e.repeatCount > 0 }; return true }
            FocusWall.passed(this)
            // Marco fijo solo si la fila corre por debajo (al final de la fila ya no hay más que correr: se mueve el foco)
            val runs = if (to > at) list.canScrollHorizontally(1) else (lm.offsetOf(to) ?: 0) < 0
            // 01-01-2027: con la flecha mantenida la fila corre igual para los dos lados (como las filas al bajar): el foco lo guarda la
            // lista y entra a la tarjeta al detenerse. Antes iba de tarjeta en tarjeta y, hacia la izquierda, la anterior aún no existía
            if ((rapid || sideList != null) && runs && !motionInstant) {
                sideList = list; sideRow = vh.bindingAdapterPosition; sideCard = to
                hold.start(sideRow, to); parked(true)
                lm.onIdle = { list.post { if (sideList === list && !lm.gliding) landSide(false) } }
                if (to % 3 == 0) { spotCardPos = to; posterAhead(sideRow) }
                if (!lm.glideTo(list, to, true)) landSide(true)
                return true
            }
            if (sideList != null) { sideCard = to; landSide(true); return true }
            hold.end()
            val t = lm.findViewByPosition(to) ?: run { list.scrollBy(if (to < at) -1 else 1, 0); lm.findViewByPosition(to) } ?: run { list.stopScroll(); list.scrollBy(lm.offsetOf(to) ?: 0, 0); lm.findViewByPosition(to) } ?: return true
            t.requestFocus() // la fila se desliza sola (AnchorLayoutManager)
            return true
        }
        return false
    }

    // Una fila corriendo a los lados con la flecha mantenida: cuál es, su lugar y la tarjeta a la que va
    private var sideList: RecyclerView? = null
    private var sideRow = -1
    private var sideCard = -1
    private fun sideOff() { sideList?.let { (it.layoutManager as? AnchorLayoutManager)?.onIdle = null }; sideList = null; sideRow = -1; sideCard = -1 }

    /** La fila se detuvo ([now]: se la detiene ya): el foco entra a su tarjeta. */
    private fun landSide(now: Boolean): Boolean {
        val list = sideList ?: return true; val lm = list.layoutManager as AnchorLayoutManager; val to = sideCard
        if (now && lm.findViewByPosition(to) == null) { list.stopScroll(); list.scrollBy(lm.offsetOf(to) ?: 0, 0) }
        val t = lm.findViewByPosition(to)
        sideOff(); parked(false); hold.end()
        if (t?.requestFocus() == true) return true
        if (!focusSpot()) focusFirst()
        return false
    }

    // Tope a la derecha: un golpecito en la fila
    private fun edge(e: android.view.KeyEvent) {
        if (e.action != android.view.KeyEvent.ACTION_DOWN || e.repeatCount > 0 || e.keyCode != android.view.KeyEvent.KEYCODE_DPAD_RIGHT || !::rows.isInitialized) return
        val vh = window.decorView.findFocus()?.let { rows.findContainingViewHolder(it) } as? TvRowsAdapter.VH ?: return
        HoldFrame.nudge(vh.list, true, -dp(14).toFloat())
    }

    private fun cardIn(row: Int): View? {
        val lm = (rows.findViewHolderForAdapterPosition(row) as? TvRowsAdapter.VH)?.list?.layoutManager as? LinearLayoutManager ?: return null
        val card = adapter.spotOf(row) ?: lm.findFirstCompletelyVisibleItemPosition().takeIf { p -> p >= 0 } ?: lm.findFirstVisibleItemPosition()
        return if (card >= 0) lm.findViewByPosition(card) else null
    }

    // Mientras las filas corren el foco lo guarda la lista misma: la tarjeta enfocada se recicla al salir de la pantalla y
    // Android mandaría el foco a cualquier parte (y con filas nuevas al final, RecyclerView lo pondría en otra tarjeta)
    // 01-01-2027 (el usuario: «al mantener la flecha derecha se va para la fila de arriba, y la izquierda igual»): la lista de filas
    // reparte el foco a sus tarjetas primero (afterDescendants), así que pedirle el foco se lo daba a la primera tarjeta armada, que
    // está en una fila de ARRIBA: esa tarjeta quedaba como «dónde estaba» y al detenerse el foco podía caer ahí. Mientras guarda el
    // foco, lo toma ella misma
    private fun parked(on: Boolean) {
        rows.preserveFocusAfterLayout = !on
        if (on) {
            rows.isFocusable = true; rows.descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
            if (!rows.isFocused) rows.requestFocus()
        } else rows.descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
    }

    private fun stopRun() { sideOff(); pendingRow = -1; parked(false); hold.end(); dim.clear(); glide.glideTo(rows, 0, true) }

    private fun moveToRow(to: Int) {
        // 30-12: en una TV que dibuja lento (CatalogMotion) cada paso es directo: la fila queda arriba y el foco entra al tiro
        val now = SystemClock.uptimeMillis(); val rapid = !motionInstant && now - lastRowAt < 150; lastRowAt = now
        // 13-12 (el usuario: «Continuar viendo queda cortado abajo… lo enfocado debería estar enfocado bien»): con el banner
        // alto, la 1.ª fila no cabe entera debajo; al enfocarla el banner se va como en las demás filas (vuelve al subir)
        if (TvRowsAdapter.look != "A") setHeroAway(true)
        // 01-01-2027: al instante (TV lenta) el foco entra aunque haya un acomodo pendiente (el de la portada que se va): antes lo
        // hacía de casualidad la lista al guardar el foco, que se lo daba a su primera tarjeta
        if (!rapid && pendingRow < 0 && (motionInstant || !rows.isLayoutRequested)) {
            val t = cardIn(to)
            if (t != null && t.requestFocus()) return // requestFocus ya la desliza (AnchorLayoutManager)
        }
        pendingRow = to
        ui.removeCallbacksAndMessages(TOKEN); ui.removeCallbacks(prefetchRun) // de paso no se prepara nada
        if (!motionInstant) hold.start(to, adapter.spotOf(to) ?: 0)
        parked(true)
        dim.focus(to)
        moreRows(to)
        if (to % 2 == 0) posterAhead(to)
        if (!glide.glideTo(rows, to, rapid)) { if ((glide.offsetOf(to) ?: 1) != 0) glide.scrollToPositionWithOffset(to, 0); focusRow(to, 0) }
    }

    // Las filas se detuvieron: el foco entra a la tarjeta de esa fila
    private fun landed() { if (pendingRow >= 0 && !glide.gliding && !gone()) focusRow(pendingRow, 0) }

    private fun focusRow(to: Int, tries: Int) {
        if (pendingRow != to || gone() || glide.gliding) return
        val vh = rows.findViewHolderForAdapterPosition(to) as? TvRowsAdapter.VH
        val target = cardIn(to)
        if (target != null && !rows.isLayoutRequested && vh?.list?.isLayoutRequested != true) {
            pendingRow = -1; parked(false); hold.end()
            if (!target.requestFocus()) vh?.list?.getChildAt(0)?.requestFocus()
            return
        }
        if (vh != null && target == null) adapter.spotOf(to)?.let { (vh.list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(it, 0) }
        if (tries < 30) rows.postDelayed({ focusRow(to, tries + 1) }, 16) // al cuadro siguiente (la fila ya dibujada)
        else { pendingRow = -1; parked(false); hold.end(); if (!focusSpot()) focusFirst() }
    }

    // Arriba del todo (Atrás, o tocar «Catálogo» en el menú): se desliza; desde muy abajo, solo el último tramo
    private fun toTop() {
        spotCard = ""; sideOff(); pendingRow = -1; parked(false); hold.end()
        val first = glide.findFirstVisibleItemPosition()
        focusFirst()
        rows.post { rows.stopScroll(); if (first > 3) glide.scrollToPositionWithOffset(3, 0); rows.post { if (pendingRow < 0 && !glide.glideTo(rows, 0, false)) rows.scrollToPosition(0) } }
    }

    // ---------- Catálogo como base (13-12) ----------
    private lateinit var sidebar: View

    // Salir con doble Atrás (como En vivo): el 1.º avisa, el 2.º (antes de 2 s) cierra
    private var backAt = 0L
    private var backToast: android.widget.Toast? = null
    private fun backToExit() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - backAt < 2000) { backToast?.cancel(); finish(); return }
        backAt = now
        backToast?.cancel()
        backToast = android.widget.Toast.makeText(this, "Presiona Atrás otra vez para salir", android.widget.Toast.LENGTH_SHORT).also { it.show() }
    }

    // Se vuelve al Catálogo desde el menú de otra sección (ya estaba abierto debajo): llega con el menú abierto y lo cierra
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (::sidebar.isInitialized) TvSidebar.arriveFromMenu(this, sidebar, intent)
    }

    // Al irse a otra sección desde el menú, el Catálogo queda debajo con el foco en el menú abierto: ya tapado, el foco
    // vuelve a la tarjeta en que estaba y el menú se cierra al instante (al volver no se ve cerrarse; como En vivo)
    override fun onStop() {
        super.onStop()
        stopped = true; ahead?.pause()
        CatalogPics.report(this) // 16-12: lo medido hasta aquí (se sale antes de los 15 s)
        if (!::sidebar.isInitialized) return
        var f = window.decorView.findFocus()
        while (f != null && f !== sidebar) f = f.parent as? View
        if (f != null) {
            if (TvSidebar.returnTarget(sidebar)?.requestFocus() != true && !focusSpot()) focusFirst()
            rows.post { TvSidebar.collapseNow(this, sidebar) }
        }
        // 17-12: lo que llegó de fondo mientras se navegaba se pone ahora, con la pantalla tapada (al volver ya está y el
        // foco sigue en la misma tarjeta); la próxima vez que se muestre se vuelve a esperar a que se navegue
        if (pendingBg && home.isNotEmpty()) render()
        feed.stopped()
    }

    override fun onStart() { super.onStart(); stopped = false; if (feed.started() && home.isNotEmpty()) load(); ahead?.resume() }

    override fun onResume() {
        super.onResume(); paused = false; if (::banner.isInitialized) banner.active = !heroAway
        ui.removeCallbacks(memSnap); ui.postDelayed(memSnap, 25_000)
        TvSidebar.noteSection(this, false) // 13-12: «donde lo dejé» (la próxima vez abre en el Catálogo)
        if (isTaskRoot) TvSidebar.setLiveBase(false)
        if (home.isNotEmpty()) render()
        // 21-11: cambios de /mifuente al instante (nombres, pósters, fondos): si hubo, se vuelve a pedir el inicio
        lifecycleScope.launch { Because.row(this@TvActivity).let { b -> if (b?.id != because?.id && !gone()) { because = b; if (home.isNotEmpty()) render(bg = true) } } }
        lifecycleScope.launch { Api.ensureConfig(this@TvActivity); if (Api.editsCheck(this@TvActivity).isNotEmpty() && !gone()) { renamed = true; load(); if (!feed.fixed) more.refresh { render(bg = true) } } }
    }

    // ---------- La portada se va al bajar (1.9.237, pedido del usuario: «no me gusta que el hero sea pegajoso») ----------
    // En la 1.ª fila se ve la portada; al bajar, sube y se apaga y las filas usan toda la pantalla sobre fondo negro (como
    // Disney+); al volver a la 1.ª fila, vuelve. Mientras no está, la ficha del título enfocado 0,5 s se deja lista (1.9.271);
    // el video del título enfocado se sigue preparando si el foco se queda 1,2 s (como siempre).
    private lateinit var hero: View
    private var heroAway = false
    private var heroOffset = 0f

    private val calm by lazy { Calm.device(this) }
    private fun onCardFocus(c: Card) {
        val v = window.decorView.findFocus()
        rememberSpot(v, c)
        prefetchRows()
        val row = v?.let { rows.findContainingViewHolder(it)?.bindingAdapterPosition } ?: 0
        // 11-12: el banner ya no muestra el título enfocado (solo recomienda): en la 1.ª fila se ve, al bajar se va
        moreRows(row)
        setHeroAway(row > 0 || TvRowsAdapter.look != "A") // 13-12: también en la 1.ª fila (se veía cortada bajo el banner)
        if (row >= 0) dim.focus(row)
        ui.removeCallbacksAndMessages(TOKEN)
        if (c.id.isNotEmpty()) {
            // 1.9.271: con el foco quieto 0,5 s la ficha queda lista (datos, fondo elegido y logo); 1 ficha por título
            // 12-12: con prioridad baja y solo si el foco sigue en ese título cuando llega la ficha (antes cada título por el
            // que se pasaba dejaba bajando su fondo grande y los pósters a la vista esperaban)
            // 01-01-2027: en un equipo lento, nada de esto mientras se navega (abrir un fondo grande por cada título y buscar su
            // video en todas las fuentes a la vez era lo que más procesador gastaba): parte al abrir la ficha
            if (!calm) ui.postAtTime({ if (!isFinishing) CatalogUi.warm(this, c.type, c.id, low = true) { spotCard == c.id && !isFinishing } }, TOKEN, SystemClock.uptimeMillis() + 500)
            if (!calm) ui.postAtTime({ if (!isFinishing) PlayLauncher.prepareQuick(this, c.type, c.id, precache = false) }, TOKEN, SystemClock.uptimeMillis() + PREP_FOCUS_MS)
            // 31-12: con el foco quieto 2,8 s, también lo esencial del video (mantener OK → Reproducir parte sin pasar por la ficha)
            ui.postAtTime({ if (!isFinishing) PlayLauncher.prepareStart(this, c.type, c.id) }, TOKEN, SystemClock.uptimeMillis() + 2_800)
        }
    }

    private fun setHeroAway(away: Boolean) {
        if (away == heroAway || !::hero.isInitialized) return
        heroAway = away
        banner.active = !away && !paused
        hero.animate().cancel(); rows.animate().cancel()
        if (motionInstant) { // 30-12: TV que dibuja lento: de una vez
            if (away) { hero.alpha = 0f; hero.translationY = -dp(48).toFloat(); hero.visibility = View.INVISIBLE; rows.translationY = 0f }
            else { dim.clear(); hero.visibility = View.VISIBLE; hero.alpha = 1f; hero.translationY = 0f; rows.translationY = heroOffset }
            return
        }
        val ease = android.view.animation.DecelerateInterpolator(1.6f)
        if (away) {
            hero.animate().alpha(0f).translationY(-dp(48).toFloat()).setDuration(180).setInterpolator(ease)
                .withEndAction { if (heroAway) hero.visibility = View.INVISIBLE }.start()
            rows.animate().translationY(0f).setDuration(180).setInterpolator(ease).start()
        } else {
            dim.clear()
            hero.visibility = View.VISIBLE
            hero.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(ease).withEndAction(null).start()
            rows.animate().translationY(heroOffset).setDuration(200).setInterpolator(ease).start()
        }
    }

    // 1.9.251: la pantalla se está cerrando o ya se cerró: no se le pide nada a Glide (la app se cerraba)
    private fun gone() = isFinishing || isDestroyed

    // 22-11: la ficha se empieza a pedir en el mismo clic (la pantalla nueva tarda en armarse); la ficha se une a ese pedido
    private fun openDetail(type: String, id: String) {
        // 07-12 («sigue optimizando las fichas»): con la ficha ya guardada, el clic igual deja el fondo elegido en memoria
        // (con la receta de la ficha): sale en el mismo cuadro, sin fundido ni espera
        Api.detailsCached(type, id)?.let { d -> BackPick.known(this, d)?.let { CatalogUi.preloadBackUrl(this, it) } } ?: CatalogUi.warm(this, type, id)
        if (!calm) PlayLauncher.prepareQuick(this, type, id, precache = false) // 01-01-2027: en un equipo lento lo pide la ficha, ya dibujada; 22-11: el video se empieza a preparar en el clic (Prep no repite lo que ya va); 16-12: solo el enlace (el comienzo lo baja la ficha)
        startActivity(Intent(this, DetailActivity::class.java).putExtra("type", type).putExtra("id", id).putExtra(TvSidebar.EXTRA_FROM, "home"))
    }

    // Mientras llega el inicio por primera vez: filas de tarjetas vacías (después se muestra al instante el guardado)
    private fun showSkeleton() {
        val blank = List(9) { Card("", "", "", null, null, false) }
        adapter.submit(listOf(RowModel("", blank), RowModel("", blank)))
        pulse(true)
    }

    // 30-12 (como Netflix): mientras llega el inicio por primera vez, las tarjetas vacías laten suave (se nota que carga)
    private var pulsing: android.animation.ObjectAnimator? = null
    private fun pulse(on: Boolean) {
        if (on == (pulsing != null)) return
        pulsing?.cancel(); pulsing = null; rows.alpha = 1f
        if (on) pulsing = android.animation.ObjectAnimator.ofFloat(rows, View.ALPHA, 1f, 0.45f).apply {
            duration = 850; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE; start()
        }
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
            // 15-12: lo guardado solo se redibuja si es distinto de lo que ya se ve (al volver con cambios de /mifuente se
            // rearmaba todo aunque fuera igual y el foco saltaba)
            Api.homeCached(this@TvActivity)?.let { val saved = Novedades.merge(it, nov0); if (saved != home) { home = saved; render(bg = true) }; tGuardado = android.os.SystemClock.elapsedRealtime() - tC }
            if (!Api.homeFresh()) {
                val fresh = try { Api.home(30, this@TvActivity) } catch (e: Exception) { emptyList() }.let { Novedades.merge(it, nov0) }
                if (fresh.isNotEmpty() && fresh != home) { home = fresh; render(bg = true) }
                tInternet = android.os.SystemClock.elapsedRealtime() - tC
            }
            dev.tvchile.app.TimingReport.add(this@TvActivity, "catalogo", org.json.JSONObject().put("guardado", tGuardado).put("internet", tInternet)
                .put("filas", home.size).put("pantalla", "tv")
                .apply { if (tInternet >= 0) put("red", Api.homeNetMs).put("armar", Api.homeParseMs).put("kb", Api.homeKb) }) // 16-12
            // Las novedades se renuevan como mucho cada 1 h; solo se redibuja si cambiaron
            Novedades.refresh(this@TvActivity)?.takeIf { it != nov0 && home.isNotEmpty() }?.let { home = Novedades.merge(home, it); render(bg = true) }
            if (renamed) { renamed = false; feed.rename(home); if (home.isNotEmpty()) render() }
            if (home.isEmpty()) {
                adapter.submit(emptyList())
                Toast.makeText(this@TvActivity, "No se pudo cargar el catálogo. Revisa tu internet.", Toast.LENGTH_LONG).show()
            }
        }
    }

    // 13-12 (pedido del usuario): manteniendo OK en «Continuar viendo», el panel para mover, reordenar, anclar o quitar
    private fun cwMenu(c: dev.tvchile.app.phone.Card) {
        CwPanel.open(this, c, changed = { spotRow = TvRowsAdapter.CW_ROW; spotCard = c.id; quiet = true; render(); quiet = false },
            closed = { focusSpot() },
            reorder = {
                val list = (rows.findViewHolderForAdapterPosition(adapter.indexOf(TvRowsAdapter.CW_ROW)) as? TvRowsAdapter.VH)?.list
                if (list != null) CwReorder.start(this, list, c.id) { spotRow = TvRowsAdapter.CW_ROW; spotCard = c.id; render(); focusSpot() }
            })
    }

    // 30-12: panel de un título (como mantener OK en Netflix): sin entrar a la ficha
    private fun titleMenu(c: dev.tvchile.app.phone.Card) {
        if (c.id.isEmpty()) return
        CwPanel.openTitle(this, c, info = { openDetail(c.type, c.id) }, closed = {
            if (window.decorView.findFocus()?.let { rows.findContainingItemView(it) } == null) focusSpot()
            rows.postDelayed({ if (!stopped) render() }, 250) // «Mi lista» al día, sin mover lo que se está viendo
        })
    }

    // 15-12 (el usuario: «a veces navegando por el catálogo como que se recarga y cambia el foco hacia otro lado»): lo que
    // llega de fondo (el inicio de internet, las novedades, «Porque viste…», cambios de /mifuente o de la familia) rearmaba
    // todas las filas en el momento, mientras se navegaba: el foco y la fila saltaban.
    // 17-12 (el usuario: «el catálogo se recarga y se pierde el foco, o estoy haciendo scroll y me manda para arriba de
    // nuevo»): esperar 2,5 s quieto no bastaba (al leer una portada se quedaba quieto y ahí se rearmaba todo; con el dedo ni
    // siquiera se esperaba y la lista volvía arriba). Ahora, como Netflix, el inicio NO cambia mientras se está usando:
    // lo que llega de fondo después de la primera tecla o el primer toque se guarda (HomeHold: desde el 31-12, tampoco
    // cambia al ir y volver de una ficha). Antes de tocar nada (al abrir, lo guardado y enseguida lo de internet) sí se pone al
    // instante. Y cuando se pone, solo cambia lo que cambió (TvRowsAdapter.submit): el foco y las filas quedan donde estaban
    private var renamed = false // hubo cambios en /mifuente: su nombre y póster se ponen en las tarjetas que ya se ven
    private val feed = dev.tvchile.app.tv.HomeHold() // 31-12: las filas no cambian mientras se usa (tampoco al volver de una ficha)
    private var pendingBg = false // llegó algo de fondo mientras se navegaba: se pone al dejar la pantalla
    private var stopped = false
    private var modelsOf: List<Api.Row>? = null; private var models: List<RowModel> = emptyList()
    private fun render(bg: Boolean = false) {
        if (gone()) return
        val home = feed.home(this.home); val because = feed.because(this.because) // 31-12: fijas mientras se usa
        val list = ArrayList<RowModel>()
        val cw = ContinueWatching.load(this).map { MainActivity.cwCard(it) }
        if (cw.isNotEmpty()) list.add(RowModel("Continuar viendo", cw))
        // «Mi lista» (1.9.231): lo guardado en el equipo para ver después
        val mine = dev.tvchile.app.tv.MyList.load(this).map { i -> dev.tvchile.app.phone.searchCard(i) }
        if (mine.isNotEmpty()) list.add(RowModel("Mi lista", mine))
        // 14-12: si el inicio (del perfil) ya trae «Porque viste…», el de la app no va (salía repetido: se armaba antes de leer el inicio)
        val bc = because?.takeIf { !Api.homePersonal && home.none { r -> r.id.startsWith("porque~") } }
        bc?.let { b -> list.add(RowModel(b.title, b.items.map { i -> dev.tvchile.app.phone.searchCard(i) })) }
        // 1.9.449 (el usuario: «que no tenga nombres como "Destacados"… Netflix no lo hace así»): la portada del día es el
        // banner; no se repite debajo como una fila más
        // 01-01-2027: las tarjetas de un mismo inicio se arman una vez (antes, más de mil cada vez que se volvía al Catálogo)
        if (modelsOf !== home) { models = home.filterNot { Api.isBillboard(it) }.map { RowModel.of(it) }; modelsOf = home }
        list.addAll(models)
        // Si no cambió nada (volver de una ficha sin reproducir), no se redibuja: el foco y las filas quedan donde estaban
        // 15-12: por el contenido del inicio (no por el objeto): el mismo inicio vuelto a leer no rearma nada
        val key = cw.joinToString(",") { "${it.id}:${it.subtitle}:${it.progress}:${it.pinned}" } + "|" + mine.joinToString(",") { it.id } + "|" + bc?.id + "|" + home.hashCode() + "|" + more.version
        if (key == shownKey) { if (!bg) pendingBg = false; return }
        if (bg && shownKey.isNotEmpty() && feed.used && !stopped) { pendingBg = true; return }
        pendingBg = false
        val first = shownKey.isEmpty()
        shownKey = key
        // Dónde está el foco ahora (para dejarlo igual después de cambiar las filas)
        val f = window.decorView.findFocus()
        val onBanner = !first && f != null && banner.view.hasFocus()
        val inRows = f != null && rows.findContainingItemView(f) != null
        val rowTop = f?.let { rows.findContainingItemView(it) }?.top
        // 11-12: el banner recomienda los destacados del día (o, si no llegaron, la 1.ª fila del inicio)
        (home.firstOrNull { Api.isBillboard(it) } ?: home.firstOrNull())
            ?.let { r -> banner.setItems(r.items.map { i -> dev.tvchile.app.phone.searchCard(i) }) }
        base = list
        adapter.submit(list + HomeMore.without(more.rows, list))
        pulse(false)
        afterLayout { dim.refresh(window.decorView.findFocus()) }
        if (!poolWarmed) { poolWarmed = true; adapter.warmPool(rows) } // 08-12: tarjetas listas para bajar sin trabarse
        if (first) ui.postDelayed({ if (spotCard.isEmpty()) posterAhead(0) }, 1200) // lo de abajo, cuando lo de la pantalla ya se pidió
        // 13-12: con el panel de «Continuar viendo» abierto el foco se queda en el panel
        if (quiet) return
        // La 1.ª vez parte arriba (o, si Android rearmó la pantalla, en la tarjeta recordada)
        if (first) { if (!focusSpot()) { rows.scrollToPosition(0); setHeroAway(false); focusFirst() }; return }
        if (onBanner) { rows.post { if (!banner.view.hasFocus()) banner.view.requestFocus() }; return }
        // 17-12: las filas que no cambiaron no se tocaron: si el foco sigue en su tarjeta, nada más (antes se volvía a
        // llevar la fila a su lugar y la tarjeta a su posición: la lista daba un salto). Con el dedo (sin foco) la lista
        // queda donde estaba: nunca vuelve arriba sola. Solo si el foco se perdió (se quitó su fila), a la tarjeta recordada
        afterLayout {
            if (rows.isInTouchMode) return@afterLayout
            val now = window.decorView.findFocus()
            if (now != null && (!inRows || rows.findContainingItemView(now) != null)) return@afterLayout
            if (!focusSpot(rowTop)) focusFirst()
        }
    }

    // 17-12: cuando la lista ya acomodó los cambios (sin eso, el foco todavía está en la vista de antes)
    private fun afterLayout(tries: Int = 0, f: () -> Unit) {
        if (gone()) return
        if ((rows.isLayoutRequested || rows.hasPendingAdapterUpdates()) && tries < 10) { rows.postDelayed({ afterLayout(tries + 1, f) }, 16); return }
        f()
    }

    private fun focusFirst() {
        setHeroAway(false)
        if (banner.hasItems()) { rows.post { banner.view.requestFocus() }; return } // 11-12: arriba del todo, el banner
        rows.post {
            val first = rows.findViewHolderForAdapterPosition(0) as? TvRowsAdapter.VH ?: return@post
            first.list.post { first.list.getChildAt(0)?.requestFocus() }
        }
    }

    private var paused = false
    private val memSnap = Runnable { if (!paused && !gone()) dev.tvchile.app.MemWatch.snapshot("catalogo") }
    override fun onPause() { paused = true; ui.removeCallbacks(memSnap); if (::banner.isInitialized) banner.active = false; super.onPause() }
    // 14-12 (familias): otro perfil → otro inicio; lo del mismo perfil que llegó de otro equipo → se redibuja
    private var famPid: String? = null
    private val famListener: () -> Unit = {
        if (!gone()) {
            val p = Family.activeId(this)
            // 17-12: otro perfil = otro inicio entero (se arma desde arriba, como al abrir)
            if (p != famPid) { famPid = p; feed.reset(); because = null; home = emptyList(); shownKey = ""; spotCard = ""; more.reset(); load() } else if (home.isNotEmpty()) render(bg = true)
        }
    }

    override fun onDestroy() { Family.unlisten(famListener); ui.removeCallbacksAndMessages(null); pulsing?.cancel(); if (::banner.isInitialized) banner.release(); super.onDestroy() }

    private companion object {
        val TOKEN = Any()
        const val BANNER_LEFT = 106 // dp: alineado con las tarjetas de las filas (84 de la lista + 22 de su borde)
        // 22-11 (optimización extrema): el video del título enfocado se prepara con el foco quieto 0,8 s (antes 1,2)
        const val PREP_FOCUS_MS = 800L
        const val ROW_REPEAT_MS = 100L // con la flecha mantenida: ~10 filas por segundo
        const val CARD_REPEAT_MS = 65L // ~15 carátulas por segundo
    }
}
