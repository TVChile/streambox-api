package dev.tvchile.app.tv

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.NetFade
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 1.9.515 (27-12, demo «E» elegida por el usuario entre 5, con el negro de atrás del texto transparente, el menú negro y
 * un degradado «sutil»; el banner en tarjeta redondeada no le gustaba): la imagen llega a los bordes de la pantalla y se
 * funde con el negro del menú y de las filas (SoftScrim.soft); a la izquierda el logo, los datos, una frase de la
 * sinopsis y dos botones: Reproducir y Más información (derecha pasa de uno a otro y de ahí al siguiente título; con la
 * tecla mantenida, directo de título en título). Sigue siendo la tira que se desliza de abajo.
 *
 * Banner de recomendados del Catálogo de la TV (11-12, pedidos del usuario: «más tipo banner con bordes redondeados»,
 * «quizá más como DGO», «el banner del hero solo recomienda contenido»). Los destacados del día (la fila «Destacados» de
 * la API, que ya llegó con el inicio) en tarjetas redondeadas: fondo del título, PELÍCULA/SERIE, logo, una línea de datos
 * y «Reproducir».
 *
 * 12-12 (el usuario: «el banner no se desplaza como tal, funciona raro»): ahora es una TIRA de tarjetas que se desliza de
 * verdad (RecyclerView horizontal, sin fin): al pasar al siguiente, la tarjeta del lugar fijo sale hacia la izquierda
 * apagándose hasta el negro y la de la derecha (que se asomaba apagada y un poco más chica) entra creciendo, con su
 * imagen, su logo y sus datos YA cargados (se armó mientras se asomaba). Antes se cambiaba la imagen con un fundido y
 * los datos se apagaban y volvían. El anillo blanco del foco queda fijo y las tarjetas pasan por debajo.
 * Con el control (banner enfocado): izquierda/derecha deslizan (sin fin; izquierda dos veces seguidas o mantenida abre el menú), OK reproduce, abajo
 * baja a las filas; con la tecla mantenida desliza seguido. Con el dedo (celular en modo TV): se arrastra y se suelta
 * (queda en la tarjeta más cercana o la siguiente según el tirón); tocar la del lugar fijo reproduce y tocar la de al
 * lado la trae. Avanza solo cada 8 s mientras está a la vista y nadie lo toca.
 * Liviano (TV box): las tarjetas solo se corren, se achican y se apagan (propiedades de la tarjeta gráfica, sin volver a
 * dibujar nada); la portada compuesta en una capa (1.9.273) se suelta solo mientras se desliza.
 * Consumo (REGLA 1): las fichas de los destacados se piden juntas en 1 pedido (Api.prefetchDetails, las ya guardadas no);
 * los fondos de los demás destacados se bajan con prioridad baja (después de los pósters a la vista), una vez.
 */
class TvBanner(
    private val act: FragmentActivity,
    private val onDown: () -> Unit,
) {
    val view: FrameLayout = act.findViewById(R.id.tvBanner)
    private val list: RecyclerView = act.findViewById(R.id.tvBannerList)
    private val dots: LinearLayout = act.findViewById(R.id.tvDots)
    // 16-12: la capa compuesta va en el marco del banner (su tamaño) y no en la portada entera (toda la pantalla, casi toda
    // transparente): en cada cuadro la tarjeta gráfica pegaba una imagen de pantalla completa; ahora solo la del banner
    private val hero: View = act.findViewById(R.id.tvBanner)
    private val ui = Handler(Looper.getMainLooper())

    private var items: List<Card> = emptyList()
    /** Las fichas que ya llegaron (una ficha leída del equipo con más de 30 min no cuenta como «en memoria» en Api) */
    private val got = HashMap<String, Api.Details>()
    private fun detailsOf(c: Card) = Api.detailsCached(c.type, c.id) ?: got[c.id]
    /** Posición (en la tira sin fin) de la tarjeta que está o va al lugar fijo */
    private var pos = 0
    private var lastTouch = 0L
    private var cardW = 0
    private var cardH = 0
    private var textH = 0  // hasta dónde llega el texto (debajo, la imagen se funde con la 1.ª fila)
    private var logoH = 106f
    private var ovLines = 4
    /** Botón marcado: 0 Reproducir, 1 Más información */
    private var sel = 0
    private var dragged = false
    /** Último toque de izquierda y dónde estaba el banner antes (para «dos toques = menú») */
    private var leftPending = false
    private val leftRun = Runnable { leftPending = false; move(-1, STEP_MS) }
    private val relayer = Runnable {
        if (list.scrollState == RecyclerView.SCROLL_STATE_IDLE && !gone()) { artLayers(false); TvSidebar.composeLayer(hero) }
    }

    /**
     * 16-12 (el usuario: «que no se pegue… al navegar por el carousel»; los reportes de fluidez de la TV box: los cuadros
     * lentos se van en la tarjeta gráfica): mientras la tira se desliza, el fondo, la imagen y los dos degradados de cada
     * tarjeta van en una capa propia (se pintan UNA vez); en cada cuadro la tarjeta gráfica solo pega esa imagen achicada
     * y apagada, en vez de volver a pintar cuatro capas del tamaño de la tarjeta. Quieta, las capas se sueltan (vuelve la
     * capa de toda la portada). Se ve igual.
     */
    private var artOn = false
    private fun artLayers(on: Boolean) {
        if (artOn == on) return
        artOn = on
        for (i in 0 until list.childCount) (list.getChildViewHolder(list.getChildAt(i)) as? VH)?.let { artLayer(it) }
    }
    private fun artLayer(h: VH) {
        val t = if (artOn) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (h.art.layerType != t) h.art.setLayerType(t, null)
    }

    /** El banner está a la vista (la portada no se fue al bajar) y la pantalla al frente: solo así avanza solo. */
    var active = true
        set(v) { field = v; schedule() }

    private val lm = object : LinearLayoutManager(act, HORIZONTAL, false) {
        override fun onLayoutCompleted(state: RecyclerView.State?) { super.onLayoutCompleted(state); effects() }
        override fun canScrollHorizontally() = items.size > 1 && super.canScrollHorizontally()
        // 15-12 (el usuario: «el banner se siente lento, como se mueve todo»): la tarjeta que viene después de la siguiente
        // se arma ANTES de entrar a la pantalla (imagen y logo listos), no a mitad del deslizamiento
        override fun calculateExtraLayoutSpace(state: RecyclerView.State, extra: IntArray) { extra[0] = 0; extra[1] = cardW.coerceAtLeast(0) }
    }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val back: BiasImageView = v.findViewById(R.id.bnBack)
        val scrimL: View = v.findViewById(R.id.bnScrimL)
        val scrimB: View = v.findViewById(R.id.bnScrimB)
        val overview: TextView = v.findViewById(R.id.bnOverview)
        val play: TextView = v.findViewById(R.id.bnPlay)
        val more: TextView = v.findViewById(R.id.bnMore)
        val art: View = v.findViewById(R.id.bnArt)
        val info: View = v.findViewById(R.id.bnInfo)
        val logo: ImageView = v.findViewById(R.id.bnLogo)
        val title: TextView = v.findViewById(R.id.bnTitle)
        val meta: TextView = v.findViewById(R.id.tvMeta)
        val dim: View = v.findViewById(R.id.bnDim)
        var id = ""
        var filled = false
        /** Los datos ya están listos (logo cargado o, si no hay, el nombre): recién ahí se ven */
        var ready = false
        var backUrl: String? = null
        /** Los datos están apareciendo con su fundido (solo ahí hay que cortarlo al deslizar) */
        var fading = false
        val late = Runnable { if (!ready) { if (logo.visibility != View.VISIBLE) title.visibility = View.VISIBLE; markReady(this, id) } }
    }

    private val adapter = object : RecyclerView.Adapter<VH>() {
        // 14-12 (el usuario: «al abrir el Catálogo quedó negro y seguía sonando el canal»; reporte del 13-12: sin memoria al
        // armar el banner): si el banner aún no tiene medida, las tarjetas medían 1 px y la tira armaba miles de tarjetas
        // para llenar la pantalla (16.000 en la lista) hasta agotar la memoria. Sin medida, la tira queda vacía; place() la llena
        override fun getItemCount() = if (cardW <= 1 || cardH <= 1) 0 else if (items.size > 1) items.size * LOOP else items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tv_banner, parent, false)
            v.layoutParams = RecyclerView.LayoutParams(cardW.coerceAtLeast(1), cardH.coerceAtLeast(1))
            val h = VH(v)
            h.scrimL.background = SoftScrim.soft(1.7)
            h.scrimB.background = SoftScrim.soft(1.25, up = true)
            // Se apagan y se aclaran en cada cuadro del deslizamiento: sin capa aparte (más liviano en las TV box)
            if (android.os.Build.VERSION.SDK_INT >= 24) h.dim.forceHasOverlappingRendering(false)
            // 15-12: los datos (logo, textos con sombra, botón) en su propia capa de la tarjeta gráfica: la tarjeta que entra
            // se agranda y sus datos aparecen en cada cuadro, y sin capa la TV volvía a dibujar cada letra y cada sombra
            // en el tamaño nuevo en cada cuadro (lo más caro del deslizamiento). Con capa solo se estira y se aclara
            h.info.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            v.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                lastTouch = SystemClock.uptimeMillis()
                if (p == pos && list.scrollState == RecyclerView.SCROLL_STATE_IDLE) playCurrent() else goTo(p, STEP_MS)
            }
            h.more.setOnClickListener { lastTouch = SystemClock.uptimeMillis(); if (h.bindingAdapterPosition == pos) items.getOrNull(logical())?.let { openDetail(it) } } // con el dedo
            return h
        }
        override fun onBindViewHolder(h: VH, position: Int) {
            if (items.isEmpty()) return
            sizeOf(h); paintButtons(h)
            bind(h, items[Math.floorMod(position, items.size)])
        }
        override fun onViewAttachedToWindow(h: VH) { artLayer(h) }
        override fun onViewRecycled(h: VH) {
            // La imagen queda en la memoria de Glide (vuelve al instante); la tarjeta reciclada no la sujeta
            ui.removeCallbacks(h.late)
            Glide.with(h.back).clear(h.back); h.backUrl = null
            Glide.with(h.logo).clear(h.logo)
            h.id = ""; h.filled = false
        }
    }

    init {
        list.layoutManager = lm
        list.adapter = adapter
        list.itemAnimator = null
        list.setItemViewCacheSize(1)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { effects() }
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                if (state == RecyclerView.SCROLL_STATE_DRAGGING) { dragged = true; lastTouch = SystemClock.uptimeMillis() }
                if (state == RecyclerView.SCROLL_STATE_IDLE) {
                    // quieto: la portada vuelve a ir en una capa (1.9.273). 15-12: recién si sigue quieta 0,6 s; con la
                    // tecla mantenida o pasos seguidos se rehacía la capa entera entre un paso y otro (un tirón cada vez)
                    ui.removeCallbacks(relayer); ui.postDelayed(relayer, 600)
                    settled()
                } else { // deslizando: sin rehacer la capa de la portada en cada cuadro; cada tarjeta en su capa
                    ui.removeCallbacks(relayer)
                    if (hero.layerType != View.LAYER_TYPE_NONE) hero.setLayerType(View.LAYER_TYPE_NONE, null)
                    artLayers(true)
                }
            }
        })
        // Con el dedo: un tirón va a la siguiente (o la anterior), nunca salta varias
        list.onFlingListener = object : RecyclerView.OnFlingListener() {
            override fun onFling(vx: Int, vy: Int): Boolean {
                val f = frac() ?: return false
                goTo(if (vx > 0) kotlin.math.floor(f).toInt() + 1 else kotlin.math.ceil(f).toInt() - 1, STEP_MS)
                dragged = false
                return true
            }
        }
        // 13-12 (el usuario con foto: «se ve cortado en la izquierda»): sin el resaltado de foco de Android, que pintaba un
        // rectángulo gris muy oscuro desde el borde del menú hasta la derecha (con corte recto a la izquierda); el foco ya
        // lo marca el anillo blanco
        if (android.os.Build.VERSION.SDK_INT >= 26) view.defaultFocusHighlightEnabled = false
        view.setOnFocusChangeListener { _, _ -> select(0) }
        view.setOnClickListener { if (sel == 1) items.getOrNull(logical())?.let { openDetail(it) } else playCurrent() }
        view.setOnKeyListener { _, code, e -> key(code, e) }
    }

    /** Ubica el banner: ocupa desde el menú hasta el borde derecho y desde arriba [height] px; el texto llega hasta [text] px. */
    fun place(screenW: Int, text: Int, height: Int) {
        val side = act.dp(SIDE)
        val w = screenW - side
        view.layoutParams = (view.layoutParams as FrameLayout.LayoutParams).apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT; this.height = height; leftMargin = side; topMargin = 0
        }
        val d = act.resources.displayMetrics.density
        // En pantallas bajas (celular acostado en modo TV) el logo se achica y la sinopsis se acorta o no va: los botones
        // nunca quedan cortados
        val t = text / d
        ovLines = when { t >= 390 -> 4; t >= 360 -> 3; t >= 320 -> 2; else -> 0 }
        logoH = (t - 165f - ovLines * 24f - 40f).coerceIn(36f, 106f)
        dots.layoutParams = (dots.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = act.dp(TEXT_LEFT); topMargin = text - act.dp(10) }
        val changed = w != cardW || height != cardH || text != textH
        cardW = w; cardH = height; textH = text
        if (changed && items.isNotEmpty()) { adapter.notifyDataSetChanged(); lm.scrollToPositionWithOffset(pos, 0) }
    }

    private fun sizeOf(h: VH) {
        val lp = h.itemView.layoutParams
        if (lp.width != cardW || lp.height != cardH) { lp.width = cardW; lp.height = cardH; h.itemView.layoutParams = lp }
        val dd = act.resources.displayMetrics.density
        h.logo.maxHeight = (logoH * dd).toInt(); h.logo.maxWidth = act.dp(375)
        h.title.textSize = if (logoH >= 60) 32f else 24f
        h.info.layoutParams = (h.info.layoutParams as FrameLayout.LayoutParams).apply { height = textH - act.dp(12) }
        h.scrimL.layoutParams = h.scrimL.layoutParams.apply { width = cardW * 87 / 100 }
        h.scrimB.layoutParams = h.scrimB.layoutParams.apply { height = cardH * 65 / 100 }
    }

    // Reproducir / Más información: el marcado en blanco con letra negra; el otro, gris translúcido
    private fun select(i: Int) {
        if (sel == i) return
        sel = i
        for (k in 0 until list.childCount) (list.getChildViewHolder(list.getChildAt(k)) as? VH)?.let { paintButtons(it) }
    }
    private fun paintButtons(h: VH) {
        fun paint(t: TextView, on: Boolean) {
            t.setBackgroundResource(if (on) R.drawable.pm_banner_btn else R.drawable.pm_banner_btn_ghost)
            t.setTextColor(if (on) 0xFF000000.toInt() else -1)
            if (t === h.play) t.compoundDrawablesRelative[0]?.setTint(if (on) 0xFF000000.toInt() else -1)
        }
        paint(h.play, sel == 0); paint(h.more, sel == 1)
    }

    // La sinopsis hasta un fin de frase (o un corte natural) que quepa en las líneas que hay; nunca con «…». Si no hay
    // corte bueno, no va. Se mide aquí mismo: el texto no salta después
    private fun overviewOf(h: VH, d: Api.Details): String {
        if (ovLines == 0) return ""
        val full = d.overview?.trim()?.replace(SPACES, " ").orEmpty()
        if (full.isEmpty()) return ""
        dev.tvchile.app.PauseScreen.firstSentence(full)?.let { if (lines(h, it) <= ovLines) return it }
        val l = layout(h, full)
        if (l.lineCount <= ovLines) return full
        val end = l.getLineEnd(ovLines - 1)
        return SentenceFit.cut(full, end) ?: full.takeUnless { SUBORD.containsMatchIn(it) }?.let { dev.tvchile.app.PauseScreen.shorten(it, end - 1) } ?: ""
    }
    private fun layout(h: VH, t: String) = android.text.StaticLayout.Builder.obtain(t, 0, t.length, h.overview.paint, act.dp(OV_W)).build()
    private fun lines(h: VH, t: String) = layout(h, t).lineCount

    fun setItems(list0: List<Card>) {
        val clean = list0.filter { it.id.isNotEmpty() }.distinctBy { it.id }.take(MAX)
        if (clean.map { it.id } == items.map { it.id }) return
        val keep = items.getOrNull(logical())?.id
        items = clean
        got.keys.retainAll(clean.map { it.id }.toSet())
        val start = clean.indexOfFirst { it.id == keep }.coerceAtLeast(0)
        pos = if (clean.size > 1) clean.size * (LOOP / 2) + start else 0
        view.visibility = if (clean.isEmpty()) View.INVISIBLE else View.VISIBLE
        Api.prefetchDetails(clean.map { it.type to it.id }) // 1 pedido por todas (las ya guardadas se saltan)
        adapter.notifyDataSetChanged()
        list.stopScroll()
        lm.scrollToPositionWithOffset(pos, 0)
        buildDots(); paintDots(); schedule()
        warmAll(clean)
    }

    fun hasItems() = items.isNotEmpty()

    private fun logical() = if (items.isEmpty()) 0 else Math.floorMod(pos, items.size)

    // Fichas de los destacados (1 pedido, ya hecho) y su fondo elegido de antemano, así cada tarjeta entra ya armada.
    // Los fondos de los que no están a la vista van con prioridad baja: primero los pósters de las filas
    // Cada una por su lado (si una ficha tarda, las demás no la esperan); se juntan con el pedido que ya va (fetchShared)
    private fun warmAll(all: List<Card>) {
        for ((i, c) in all.withIndex()) act.lifecycleScope.launch {
            val d = runCatching { Api.details(c.type, c.id) }.getOrNull() ?: return@launch
            if (items !== all || gone()) return@launch
            got[c.id] = d
            refresh(c.id)
            val near = i <= 1
            val known = BackPick.known(act, d)
            // 16-12 (el usuario: «las imágenes del carrusel y los pósters se demoran»): los fondos de las tarjetas que no se
            // ven (~300–500 KB cada uno) se bajaban todos juntos al abrir el Catálogo, peleándole el internet a los pósters y
            // logos de la pantalla. Ahora esperan 4 s (lo de la pantalla ya llegó) y salen de a uno cada 0,5 s; el banner
            // avanza solo recién a los 8 s
            if (known != null) { if (!near) ui.postDelayed({ if (items === all && !gone()) CatalogUi.preloadBackUrl(act, known, low = true) }, FAR_WARM_MS + 500L * i) }
            else BackPick.pick(act, d, low = !near) { u -> backFor(c.id, u) }
        }
    }

    /** Vuelve a armar las tarjetas a la vista de este título (llegó su ficha) */
    private fun refresh(id: String) {
        for (i in 0 until list.childCount) {
            val h = list.getChildViewHolder(list.getChildAt(i)) as? VH ?: continue
            if (h.id == id && !h.filled) { val p = h.bindingAdapterPosition; if (p != RecyclerView.NO_POSITION) bind(h, items[Math.floorMod(p, items.size)]) }
        }
    }

    private fun backFor(id: String, u: String) {
        for (i in 0 until list.childCount) {
            val h = list.getChildViewHolder(list.getChildAt(i)) as? VH ?: continue
            if (h.id == id) loadBack(h, u)
        }
    }

    private fun key(code: Int, e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN
        lastTouch = SystemClock.uptimeMillis()
        // Con la tecla mantenida: un paso a la vez (cada deslizamiento termina antes del siguiente), más ligero
        val held = e.repeatCount > 0
        if (code != KeyEvent.KEYCODE_DPAD_LEFT && leftPending) { ui.removeCallbacks(leftRun); leftRun.run() }
        return when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (!held && sel == 0) { select(1); true } else { select(0); if (!(held && list.scrollState != RecyclerView.SCROLL_STATE_IDLE)) move(1, if (held) HELD_MS else STEP_MS); true }
            // 13-12 (pedido del usuario): izquierda desliza al anterior también en el primero (da la vuelta al último);
            // dos toques seguidos o la tecla mantenida abren el menú lateral (y el banner vuelve a donde estaba antes del
            // primer toque). El banner ocupa todo el ancho y Android no ve el menú «a su izquierda»: se enfoca a mano
            // 14-12 (el usuario: «al apretar dos veces a la izquierda pasa a la anterior pensando que eso quiero y luego se
            // regresa»): el primer toque espera un instante antes de deslizar; si llega el segundo (o la tecla queda
            // mantenida) va directo al menú sin mover nada
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (sel == 1) { select(0); true } // de «Más información» a «Reproducir»
                else if (items.size < 2 || held || leftPending) {
                    ui.removeCallbacks(leftRun); leftPending = false
                    FocusWall.focusSidebar(act.window)
                } else {
                    leftPending = true
                    ui.postDelayed(leftRun, DOUBLE_LEFT_MS)
                    true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> { onDown(); true }
            KeyEvent.KEYCODE_DPAD_UP -> true // no hay nada arriba
            else -> false
        }
    }

    private fun move(step: Int, ms: Int) {
        if (items.size < 2) return
        goTo(pos + step, ms)
    }

    /** Desliza la tira hasta que la tarjeta [target] quede en el lugar fijo (sigue desde donde vaya si ya se movía). */
    private fun goTo(target: Int, ms: Int) {
        if (items.size < 2) return
        val t = target.coerceIn(0, adapter.itemCount - 1)
        pos = t
        paintDots(); schedule()
        val ref = firstChild()
        if (ref == null || cardW == 0) { lm.scrollToPositionWithOffset(t, 0); return }
        val (c, p) = ref
        val dx = (c.left - slotX()) + (t - p) * step()
        if (dx == 0) return
        list.stopScroll()
        list.smoothScrollBy(dx, 0, EASE, ms)
    }

    private fun slotX() = list.paddingLeft
    private fun step() = cardW

    private fun firstChild(): Pair<View, Int>? {
        for (i in 0 until list.childCount) {
            val c = list.getChildAt(i); val p = list.getChildAdapterPosition(c)
            if (p != RecyclerView.NO_POSITION) return c to p
        }
        return null
    }

    /** Dónde va la tira, en tarjetas (3.0 = la tarjeta 3 justo en el lugar fijo; 3.5 = a medio camino hacia la 4) */
    private fun frac(): Float? {
        val (c, p) = firstChild() ?: return null
        val s = step().takeIf { it > 0 } ?: return null
        return p + (slotX() - c.left).toFloat() / s
    }

    // Quieto: si el dedo la dejó a medias, termina en la más cercana; si no, se anota cuál quedó
    private fun settled() {
        val f = frac() ?: return
        val near = Math.round(f)
        if (abs(f - near) > 0.002f) { goTo(near, if (dragged) STEP_MS else 160); dragged = false; return }
        dragged = false
        if (near != pos) { pos = near; paintDots() }
        schedule()
    }

    /** Lo que cambia en cada cuadro: la que se va por la izquierda se apaga hasta el negro; la que entra por la derecha
     *  se aclara, y sus datos aparecen recién al llegar. Solo propiedades de las vistas. */
    private fun effects() {
        val s = step().toFloat().takeIf { it > 0 } ?: return
        val x0 = slotX()
        for (i in 0 until list.childCount) {
            val c = list.getChildAt(i)
            val h = list.getChildViewHolder(c) as? VH ?: continue
            val d = (c.left - x0) / s
            // 13-12: la que ya salió por la izquierda (apagada hasta el negro) no se dibuja: asomaba una orilla junto al menú
            c.alpha = if (d <= -0.7f) 0f else 1f
            h.dim.alpha = if (d < 0) min(1f, -d * 1.5f) else PEEK_DIM * min(d, 1f)
            if (h.fading) { h.info.animate().cancel(); h.fading = false }
            h.info.alpha = (if (d < 0) 1f else max(0f, 1f - d * 2.4f)) * (if (h.ready) 1f else 0f)
        }
    }

    // 15-12: los puntitos son UNA vista que se dibuja sola (antes uno por título y al cambiar se le cambiaba el ancho: eso
    // obligaba a volver a acomodar TODA la pantalla del Catálogo, filas incluidas, justo al empezar cada paso)
    private val dotsView = object : View(act) {
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val r = android.graphics.RectF()
        var n = 0; var on = 0
        override fun onDraw(c: android.graphics.Canvas) {
            val d = act.dp(7).toFloat(); val wOn = act.dp(22).toFloat(); val gap = act.dp(6).toFloat()
            var x = 0f
            for (i in 0 until n) {
                val w = if (i == on) wOn else d
                p.color = if (i == on) DOT_ON else DOT_OFF
                r.set(x, 0f, x + w, d); c.drawRoundRect(r, d / 2, d / 2, p)
                x += w + gap
            }
        }
    }
    private fun buildDots() {
        if (dotsView.parent == null) { dots.removeAllViews(); dots.addView(dotsView) }
        dotsView.n = if (items.size < 2) 0 else items.size
        val w = if (dotsView.n == 0) 0 else act.dp(22) + (dotsView.n - 1) * (act.dp(7) + act.dp(6))
        dotsView.layoutParams = LinearLayout.LayoutParams(w, act.dp(7))
        paintedDot = -1
    }

    private var paintedDot = -1
    private fun paintDots() {
        val on = logical()
        if (on == paintedDot) return
        paintedDot = on
        dotsView.on = on; dotsView.invalidate()
    }

    private fun gone() = act.isFinishing || act.isDestroyed

    private fun bind(h: VH, c: Card) {
        if (gone()) return
        val same = h.id == c.id
        h.id = c.id
        val d = detailsOf(c)
        if (d == null) {
            // Mientras llega la ficha (ya pedida para todos los destacados): la tarjeta sin datos (nunca un nombre suelto
            // que después cambia por el logo) y el fondo si ya se sabe cuál es
            h.filled = false
            if (!same) {
                h.ready = false; h.title.text = c.title; h.meta.text = CatalogUi.meta(c.type, c.year, null); h.overview.visibility = View.GONE
                Glide.with(h.logo).clear(h.logo); h.logo.visibility = View.GONE; h.title.visibility = View.GONE
            }
            BackPick.chosen(act, c.id)?.let { loadBack(h, it) }
            ui.removeCallbacks(h.late); ui.postDelayed(h.late, 1500)
            if (!same) act.lifecycleScope.launch { runCatching { Api.details(c.type, c.id) }.getOrNull()?.let { got[c.id] = it; if (!gone()) refresh(c.id) } }
            effects()
            return
        }
        if (same && h.filled) return
        h.filled = true
        h.meta.text = CatalogUi.badges(d)
        overviewOf(h, d).let { h.overview.text = it; h.overview.visibility = if (it.isEmpty()) View.GONE else View.VISIBLE }
        h.title.text = d.title.ifEmpty { c.title }
        val known = BackPick.known(act, d)
        if (known != null) loadBack(h, known) else BackPick.pick(act, d) { u -> if (h.id == c.id) loadBack(h, u) }
        val urls = listOfNotNull(d.logo, CatalogUi.logoOf(c.id))
        h.title.visibility = if (urls.isEmpty()) View.VISIBLE else View.GONE
        h.logo.visibility = if (urls.isEmpty()) View.GONE else View.INVISIBLE
        h.ready = false
        ui.removeCallbacks(h.late)
        if (urls.isEmpty()) { markReady(h, c.id); return }
        ui.postDelayed(h.late, 1500)
        CatalogUi.titleArt(h.logo, h.title, urls, reserve = true, onShown = { markReady(h, c.id) }, dark = d.logoDark && d.logo != null) { h.id == c.id }
        effects()
    }

    // Los datos de la tarjeta ya están: si está en el lugar fijo aparecen con un fundido corto
    private fun markReady(h: VH, id: String) {
        if (h.id != id || h.ready) return
        ui.removeCallbacks(h.late)
        h.ready = true
        val p = h.bindingAdapterPosition
        if (p == pos) CatalogPics.logoReady(null) // 16-12: reporte «imagenes» (logo y datos de la 1.ª tarjeta a la vista)
        val atSlot = p == pos && list.scrollState == RecyclerView.SCROLL_STATE_IDLE && abs(h.itemView.left - slotX()) < 2
        if (atSlot) { h.fading = true; h.info.alpha = 0f; h.info.animate().alpha(1f).setDuration(200).withEndAction { h.fading = false }.start() } else effects()
    }

    // Mismo fondo y misma receta que la ficha (CatalogUi.preloadBackUrl): sale de la memoria al instante y al abrir la ficha
    // también. La del lugar fijo primera en la fila de Glide; la que se asoma, después
    private fun loadBack(h: VH, u: String) {
        if (gone() || u == h.backUrl) return
        h.backUrl = u
        val slot = h.bindingAdapterPosition == pos
        if (slot) CatalogPics.bannerAsked(CatalogUi.sized(u)) // 16-12: reporte «imagenes»
        Glide.with(h.back).load(CatalogUi.sized(u)).override(CatalogUi.BACK_W, CatalogUi.BACK_H).format(DecodeFormat.PREFER_ARGB_8888)
            .centerCrop().diskCacheStrategy(DiskCacheStrategy.ALL).priority(if (slot) Priority.IMMEDIATE else Priority.HIGH)
            .transition(DrawableTransitionOptions.with(NetFade)).listener(uploadEarly).into(h.back)
    }

    // 15-12: la imagen se sube a la tarjeta gráfica apenas llega (prepareToDraw, en el hilo de dibujo), no en el primer
    // cuadro en que la tarjeta aparece a mitad del deslizamiento (en una TV box, un tirón de ~20 ms por imagen grande)
    private val uploadEarly = object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
        override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, first: Boolean) = false
        override fun onResourceReady(r: android.graphics.drawable.Drawable, model: Any, t: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, ds: com.bumptech.glide.load.DataSource, first: Boolean): Boolean {
            CatalogPics.bannerReady(model as? String, ds)
            (r as? android.graphics.drawable.BitmapDrawable)?.bitmap?.prepareToDraw(); return false
        }
    }

    private fun playCurrent() {
        val c = items.getOrNull(logical()) ?: return
        act.lifecycleScope.launch {
            val d = detailsOf(c) ?: runCatching { Api.details(c.type, c.id) }.getOrNull()
            if (gone()) return@launch
            if (d == null || !PlayLauncher.playBest(act, d)) openDetail(c)
        }
    }
    private fun openDetail(c: Card) {
        act.startActivity(android.content.Intent(act, DetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id)
            .putExtra(TvSidebar.EXTRA_FROM, "home"))
    }

    private val advance = Runnable {
        if (!active || gone()) return@Runnable
        if (SystemClock.uptimeMillis() - lastTouch < AUTO_MS || list.scrollState != RecyclerView.SCROLL_STATE_IDLE) { schedule(); return@Runnable }
        move(1, AUTO_SLIDE_MS)
    }
    private fun schedule() {
        ui.removeCallbacks(advance)
        if (active && items.size > 1) ui.postDelayed(advance, AUTO_MS)
    }

    fun release() { ui.removeCallbacksAndMessages(null); list.stopScroll() }

    companion object {
        // 15-12 (el usuario: «tarda mucho en aparecer las imágenes del banner en el Catálogo, optimízalo al máximo»): la
        // 1.ª vez de cada día el banner tenía que traer las fichas de los destacados, elegir el fondo y bajar la imagen
        // grande (~300 KB) recién al entrar al Catálogo. Ahora, con la app abierta en otra sección (En vivo, ya con el canal
        // a la vista), se dejan bajados de fondo los 3 primeros: ficha, fondo elegido y logo, solo al disco (0 memoria).
        // Al entrar al Catálogo salen del equipo al instante. Una vez por apertura de la app; ~1 MB la 1.ª vez del día,
        // después nada (ya están guardados)
        @Volatile private var prewarmed = false
        fun prewarm(ctx: android.content.Context) {
            if (prewarmed) return
            prewarmed = true
            val app = ctx.applicationContext
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                val rows = runCatching { Api.homeCached(app) }.getOrNull() ?: return@launch
                val firsts = rows.firstOrNull { Api.isBillboard(it) }?.items?.filter { it.id.isNotEmpty() }?.distinctBy { it.id }?.take(3) ?: return@launch
                Api.prefetchDetails(firsts.map { it.type to it.id })
                for (it in firsts) {
                    val d = runCatching { Api.details(it.type, it.id) }.getOrNull() ?: continue
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        val known = BackPick.known(app, d)
                        // 16-12: por el carril de lo de antemano (de a 2), detrás de lo que está a la vista
                        if (known != null) ImgLane.run { r -> runCatching {
                            Glide.with(app).downloadOnly().load(CatalogUi.sized(known)).priority(Priority.LOW).addListener(ImgLane.listener(r)).submit()
                        }.onFailure { r() } } else BackPick.pick(app, d, low = true)
                        (d.logo ?: CatalogUi.logoOf(it.id))?.let { u -> ImgLane.run { r -> runCatching { Glide.with(app).downloadOnly().load(u).priority(Priority.LOW).addListener(ImgLane.listener(r)).submit() }.onFailure { r() } } }
                    }
                }
            }
        }

        const val TEXT_LEFT = 30 // dp desde el borde del menú: alineado con los títulos y las tarjetas de las filas
        const val OV_W = 440 // dp: ancho de la sinopsis
        private val SPACES = Regex("\\s+")
        // Una frase que empieza así, cortada en una coma, queda sin sentido («Tras romper el sauce… que le gusta.»): no va
        private val SUBORD = Regex("^(tras|a medida|cuando|mientras|despu[eé]s|luego|si|aunque|al|en est[ae]|con|para)\\s", RegexOption.IGNORE_CASE)
        const val SIDE = 84 // dp: el borde del menú lateral (donde empiezan también las filas)
        const val PEEK_DIM = 0.5f // y apagada a la mitad
        const val MAX = 8
        const val LOOP = 2000 // vueltas de la tira «sin fin» (se parte a la mitad)
        const val AUTO_MS = 8000L
        const val FAR_WARM_MS = 4000L // 16-12: fondos de las tarjetas que no se ven, después de lo de la pantalla
        // 15-12 (el usuario: «se siente lento, como se mueve todo»): pasos más cortos (antes 420 y 240 ms)
        const val STEP_MS = 300 // un paso con el control o el dedo
        const val HELD_MS = 190 // con la tecla mantenida
        const val AUTO_SLIDE_MS = 700 // el paso solo, cada 8 s (más calmado)
        const val TOP = 22
        const val DOUBLE_LEFT_MS = 300L // dos toques de izquierda más juntos que esto = abrir el menú
        private const val DOT_ON = 0xFFFFFFFF.toInt()
        private const val DOT_OFF = 0x8CFFFFFF.toInt()
        private val EASE = android.view.animation.PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    }
}
