package dev.tvchile.app.tv

import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch

/**
 * Banner de recomendados del Catálogo de la TV (11-12, pedidos del usuario: «más tipo banner con bordes redondeados»,
 * «quizá más como DGO», «el banner del hero solo recomienda contenido»). Una tarjeta redondeada arriba con los destacados
 * del día (la fila «Destacados» de la API, que ya llegó con el inicio): fondo del título, PELÍCULA/SERIE, logo, una línea
 * de datos y «Reproducir»; el siguiente se asoma apagado a la derecha y abajo a la derecha los puntitos. Con el banner
 * enfocado (anillo blanco): izquierda/derecha cambian de destacado (izquierda en el primero va al menú), OK reproduce,
 * abajo baja a las filas. Avanza solo cada 8 s mientras está a la vista y nadie lo toca.
 * Consumo (REGLA 1): las fichas de los destacados se piden juntas en 1 pedido (Api.prefetchDetails, las ya guardadas no);
 * las imágenes son las mismas de la portada de antes.
 */
class TvBanner(
    private val act: FragmentActivity,
    private val onDown: () -> Unit,
) {
    val view: FrameLayout = act.findViewById(R.id.tvBanner)
    private val card: FrameLayout = act.findViewById(R.id.tvBannerCard)
    private val peek: ImageView = act.findViewById(R.id.tvPeek)
    private val info: View = act.findViewById(R.id.tvInfo)
    private val chip: TextView = act.findViewById(R.id.tvChip)
    private val logo: ImageView = act.findViewById(R.id.tvLogo)
    private val title: TextView = act.findViewById(R.id.tvTitle)
    private val meta: TextView = act.findViewById(R.id.tvMeta)
    private val play: TextView = act.findViewById(R.id.tvPlay)
    private val dots: LinearLayout = act.findViewById(R.id.tvDots)
    private val fade = Crossfade(act.findViewById(R.id.tvBackdrop), act.findViewById(R.id.tvBackdrop2))
    private val ui = Handler(Looper.getMainLooper())

    private var items: List<Card> = emptyList()
    private var index = 0
    private var shownId = ""
    private var lastTouch = 0L
    /** El banner está a la vista (la portada no se fue al bajar) y la pantalla al frente: solo así avanza solo. */
    var active = true
        set(v) { field = v; schedule() }

    init {
        val r = act.dp(RADIUS).toFloat()
        card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
        }
        card.clipToOutline = true // en código: android:clipToOutline del XML solo vale desde Android 12
        peek.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
        }
        peek.clipToOutline = true
        view.setOnFocusChangeListener { _, f -> view.background = if (f) act.getDrawable(R.drawable.pm_banner_ring) else null }
        view.setOnClickListener { playCurrent() }
        view.setOnKeyListener { _, code, e -> key(code, e) }
        // Con el dedo (celular en modo TV): tocar el siguiente que se asoma lo trae
        peek.setOnClickListener { move(1) }
    }

    /** Ubica el banner y el que se asoma: [left]/[top] y el alto en px; el ancho deja libre la derecha para asomarse. */
    fun place(screenW: Int, left: Int, top: Int, height: Int) {
        val pad = act.dp(6)
        val w = screenW - left - act.dp(PEEK_SPACE)
        view.layoutParams = (view.layoutParams as FrameLayout.LayoutParams).apply {
            width = w + 2 * pad; this.height = height + 2 * pad; leftMargin = left - pad; topMargin = top - pad
        }
        val ph = (height * 0.86f).toInt()
        peek.layoutParams = (peek.layoutParams as FrameLayout.LayoutParams).apply {
            width = act.dp(PEEK_SPACE + 40); this.height = ph; leftMargin = left + w + act.dp(PEEK_GAP); topMargin = top + (height - ph) / 2
        }
        // En pantallas bajas (celular acostado en modo TV) el logo se achica para que quepan los datos y el botón
        val d = act.resources.displayMetrics.density
        val logoH = ((height / d) - 190f).coerceIn(36f, 72f)
        logo.maxHeight = (logoH * d).toInt(); logo.maxWidth = (logoH * 300f / 72f * d).toInt()
        title.textSize = if (logoH >= 60) 32f else 24f
        // Banner bajo: sin la etiqueta PELÍCULA/SERIE y con menos margen abajo, así el botón nunca queda cortado
        val low = height / d < 240f
        chip.visibility = if (low) View.GONE else View.VISIBLE
        (info.layoutParams as FrameLayout.LayoutParams).bottomMargin = act.dp(if (low) 16 else 28)
        (title.layoutParams as LinearLayout.LayoutParams).topMargin = act.dp(if (low) 0 else 12)
        (logo.layoutParams as LinearLayout.LayoutParams).topMargin = act.dp(if (low) 0 else 14)
    }

    fun setItems(list: List<Card>) {
        val clean = list.filter { it.id.isNotEmpty() }.distinctBy { it.id }.take(MAX)
        if (clean.map { it.id } == items.map { it.id }) return
        val keep = items.getOrNull(index)?.id
        items = clean
        index = clean.indexOfFirst { it.id == keep }.coerceAtLeast(0)
        view.visibility = if (clean.isEmpty()) View.INVISIBLE else View.VISIBLE
        peek.visibility = if (clean.size > 1) View.VISIBLE else View.INVISIBLE
        Api.prefetchDetails(clean.map { it.type to it.id }) // 1 pedido por todas (las ya guardadas se saltan)
        buildDots()
        shownId = ""
        show()
    }

    fun hasItems() = items.isNotEmpty()

    private fun key(code: Int, e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN
        lastTouch = SystemClock.uptimeMillis()
        return when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> { move(1); true }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (index > 0) { move(-1); true } else false // en el primero, al menú lateral
            KeyEvent.KEYCODE_DPAD_DOWN -> { onDown(); true }
            KeyEvent.KEYCODE_DPAD_UP -> true // no hay nada arriba
            else -> false
        }
    }

    private fun move(step: Int) {
        if (items.size < 2) return
        index = (index + step + items.size) % items.size
        show()
    }

    private fun buildDots() {
        dots.removeAllViews()
        if (items.size < 2) return
        for (i in items.indices) dots.addView(View(act).apply {
            layoutParams = LinearLayout.LayoutParams(act.dp(7), act.dp(7)).apply { marginStart = act.dp(6) }
        })
    }

    private fun paintDots() {
        for (i in 0 until dots.childCount) {
            val on = i == index
            val v = dots.getChildAt(i)
            v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply { width = act.dp(if (on) 22 else 7) }
            v.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (on) 0xFFFFFFFF.toInt() else 0x8CFFFFFF.toInt()); cornerRadius = act.dp(4).toFloat()
            }
        }
    }

    private fun gone() = act.isFinishing || act.isDestroyed

    private fun show() {
        if (gone()) return
        val c = items.getOrNull(index) ?: return
        paintDots()
        showPeek()
        schedule()
        if (c.id == shownId) return
        shownId = c.id
        val d = Api.detailsCached(c.type, c.id)
        if (d != null) { fill(c, d); return }
        // Mientras llega la ficha: los datos se apagan (nada de un nombre suelto que después cambia) y queda el fondo anterior
        info.animate().cancel(); info.animate().alpha(0f).setDuration(120).withLayer().start()
        act.lifecycleScope.launch {
            val det = runCatching { Api.details(c.type, c.id) }.getOrNull()
            if (shownId != c.id || gone()) return@launch
            if (det != null) fill(c, det) else {
                chip.text = kindOf(c.type); title.text = c.title; title.visibility = View.VISIBLE; logo.visibility = View.GONE
                meta.text = CatalogUi.meta(c.type, c.year, null)
                fade.show(BackPick.chosen(act, c.id) ?: CatalogUi.backdropOf(c.id))
                reveal(c.id)
            }
        }
    }

    private fun fill(c: Card, d: Api.Details) {
        if (gone()) return
        chip.text = kindOf(c.type)
        meta.text = line(d)
        title.text = d.title.ifEmpty { c.title }
        BackPick.pick(act, d) { u -> if (shownId == c.id) fade.show(u) }
        val urls = listOfNotNull(d.logo, CatalogUi.logoOf(c.id))
        title.visibility = if (urls.isEmpty()) View.VISIBLE else View.GONE
        logo.visibility = if (urls.isEmpty()) View.GONE else View.INVISIBLE
        ui.removeCallbacks(late)
        late = Runnable { if (shownId == c.id && logo.visibility != View.VISIBLE) title.visibility = View.VISIBLE; reveal(c.id) }
        ui.postDelayed(late, 1500)
        CatalogUi.titleArt(logo, title, urls, onShown = { reveal(c.id) }, dark = d.logoDark && d.logo != null) { shownId == c.id }
    }
    private var late = Runnable {}

    private fun reveal(id: String) {
        if (shownId != id) return
        ui.removeCallbacks(late)
        info.animate().cancel()
        if (info.alpha < 1f) info.animate().alpha(1f).setDuration(220).withLayer().start()
    }

    /** «2026  [+13]  2 h 37 min  [IMDb] 8.4  · Ciencia ficción, Aventura» */
    private fun line(d: Api.Details): CharSequence {
        val out = android.text.SpannableStringBuilder(CatalogUi.badges(d))
        val g = d.genres.take(2)
        if (g.isNotEmpty()) {
            val a = out.length
            out.append(" · ").append(g.joinToString(", "))
            out.setSpan(android.text.style.ForegroundColorSpan(0xFFD2D5DC.toInt()), a, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    private fun kindOf(type: String) = if (type == "series") "SERIE" else "PELÍCULA"

    private fun showPeek() {
        if (items.size < 2 || gone()) return
        val n = items[(index + 1) % items.size]
        val u = BackPick.chosen(act, n.id) ?: Api.detailsCached(n.type, n.id)?.let { BackPick.known(act, it) } ?: CatalogUi.backdropOf(n.id)
        if (u == null) { Glide.with(peek).clear(peek); return }
        val small = u.replace("/t/p/w1280/", "/t/p/w780/").replace("/t/p/original/", "/t/p/w780/")
            .replace("metahub.space/background/medium/", "metahub.space/background/small/")
        Glide.with(peek).load(small).override(act.dp(PEEK_SPACE + 40), peek.layoutParams.height.coerceAtLeast(1)).centerCrop().into(peek)
    }

    private fun playCurrent() {
        val c = items.getOrNull(index) ?: return
        act.lifecycleScope.launch {
            val d = Api.detailsCached(c.type, c.id) ?: runCatching { Api.details(c.type, c.id) }.getOrNull()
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
        if (SystemClock.uptimeMillis() - lastTouch < AUTO_MS) { schedule(); return@Runnable }
        move(1)
    }
    private fun schedule() {
        ui.removeCallbacks(advance)
        if (active && items.size > 1) ui.postDelayed(advance, AUTO_MS)
    }

    fun release() { ui.removeCallbacksAndMessages(null) }

    companion object {
        const val RADIUS = 16
        const val PEEK_SPACE = 186 // dp libres a la derecha del banner (donde se asoma el siguiente)
        const val PEEK_GAP = 18
        const val MAX = 8
        const val AUTO_MS = 8000L
        const val TOP = 22
    }
}

