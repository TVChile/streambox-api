package dev.tvchile.app.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.dp
import dev.tvchile.app.phone.loadFade
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Panel de «Continuar viendo» (13-12, pedidos del usuario: «manteniendo OK en la TV o el dedo en Continuar viendo, poder
 * eliminar o reordenar» y, al ver la primera versión en un cuadro al centro: «horrible, debe ser más bonito, con iconos,
 * reordenar, y más un panel que se abre desde la derecha»).
 *
 * Entra deslizándose desde la derecha sobre la pantalla oscurecida: arriba la imagen del título (con su barra de avance),
 * el nombre, el episodio y «Lugar 2 de 5»; debajo «Cambiar de lugar» (al principio y al final, cada uno con su ícono; el panel queda abierto y la fila de atrás se reordena a la vista, así se puede mover
 * varias veces) y «Reordenar» (CwReorder: ← → o arrastrar), «Anclar en este lugar», «Quitar de Continuar viendo» y «Listo». Con el control: arriba/abajo y OK; Atrás cierra. Con el dedo:
 * tocar una opción, o fuera del panel para cerrarlo. Las opciones que no corresponden (p. ej. «a la izquierda» en el
 * primero) quedan tenues y no se pueden elegir. Todo en el equipo: 0 peticiones.
 */
class CwPanel private constructor(
    private val a: ComponentActivity,
    private val card: Card,
    private val changed: () -> Unit,
    private val closed: () -> Unit,
    private val reorder: () -> Unit,
    // 30-12: panel de un título cualquiera (como mantener OK en Netflix); null = el de «Continuar viendo»
    private val info: (() -> Unit)? = null,
    // 30-12: la ficha del título (si ya estaba en memoria o llegó antes de abrir el panel)
    private var det: Api.Details? = null,
) {
    private var artImg: ImageView? = null
    private var meta: LinearLayout? = null
    private val root = FrameLayout(a)
    private val scrim = View(a)
    // El panel desliza su contenido si no cabe (celular chico o letra grande); en la TV cabe entero
    private val panel = android.widget.ScrollView(a)
    private val col = LinearLayout(a)
    private var touch = false
    private val place = TextView(a)
    private val rows = ArrayList<Row>()
    private var focus = 0
    private var gone = false
    private val back = object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { close() } }
    private val guard = ViewTreeObserver.OnGlobalFocusChangeListener { _, now ->
        // Mientras está abierto, el foco no sale del panel (la fila de atrás se redibuja al mover)
        if (!gone && now != null && !inside(now)) root.post { if (!gone) rows.getOrNull(focus)?.view?.requestFocus() }
    }

    private class Row(val view: LinearLayout, val icon: ImageView, val label: TextView, val danger: Boolean, val enabled: () -> Boolean, val act: () -> Unit, val text: (() -> Pair<String, Int>)? = null)

    private fun inside(v: View): Boolean { var p: View? = v; while (p != null) { if (p === panel) return true; p = p.parent as? View }; return false }

    private fun index(): Pair<Int, Int> {
        val l = ContinueWatching.load(a)
        return l.indexOfFirst { it.optString("id") == card.id } to l.size
    }

    private fun build() {
        val content = a.findViewById<ViewGroup>(android.R.id.content)
        val tv = a is TvActivity
        val w = if (tv) a.dp(460) else minOf(a.dp(380), (a.resources.displayMetrics.widthPixels * 0.88f).toInt())
        root.isClickable = true // nada de atrás recibe toques
        scrim.setBackgroundColor(0xB3000000.toInt())
        scrim.setOnClickListener { close() }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        col.orientation = LinearLayout.VERTICAL
        panel.isFillViewport = true; panel.isVerticalScrollBarEnabled = false
        panel.addView(col, FrameLayout.LayoutParams(-1, -2))
        panel.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF15181C.toInt(), 0xFF101215.toInt()))
        panel.isClickable = true
        val pad = a.dp(if (tv) 32 else 22)
        col.setPadding(pad, a.dp(if (tv) 28 else 28), pad, a.dp(if (tv) 16 else 24))
        root.addView(panel, FrameLayout.LayoutParams(w, -1, Gravity.END))

        // Cabecera: la imagen del título con su avance, el nombre y el episodio
        val art = FrameLayout(a).apply {
            background = GradientDrawable().apply { setColor(0xFF22262C.toInt()); cornerRadius = a.dp(12).toFloat() }
            clipToOutline = true
        }
        val img = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        art.addView(img, FrameLayout.LayoutParams(-1, -1))
        if (card.progress > 0f) {
            art.addView(View(a).apply { setBackgroundColor(0x66FFFFFF) }, FrameLayout.LayoutParams(-1, a.dp(4), Gravity.BOTTOM))
            art.addView(View(a).apply { setBackgroundColor(0xFF1E88E5.toInt()) }, // (ancho del avance)
                FrameLayout.LayoutParams(((w - 2 * pad) * card.progress.coerceIn(0f, 1f)).toInt(), a.dp(4), Gravity.BOTTOM))
        }
        val d = det
        // La imagen no pasa de un 28 % del alto (en la TV todo tiene que caber sin cortar «Quitar» ni «Listo»)
        val artH = minOf((w - 2 * pad) * 9 / 16, (a.resources.displayMetrics.heightPixels * 0.28f).toInt())
        col.addView(art, LinearLayout.LayoutParams(-1, artH))
        // La tarjeta es una carátula vertical: arriba va el fondo ancho del título (el mismo de su ficha)
        // 30-12 (el usuario con Frozen 2: «al principio sin descripción y otra imagen; al abrir la ficha carga bien»): el
        // fondo es el MISMO de la ficha (BackPick) y se pone una sola vez, cuando se sabe; mientras llega, la caja gris
        artImg = img
        if (info != null) { if (d != null) showArt(d) } else img.loadFade(card.image, card.alt)
        col.addView(TextView(a).apply {
            text = card.title.substringBefore(" · "); textSize = if (tv) 24f else 20f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(if (tv) 12 else 16) })
        card.subtitle?.let { s ->
            col.addView(TextView(a).apply { text = s; textSize = 16f; setTextColor(0xFFC2C6D0.toInt()) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(4) })
        }

        if (info != null) { titleRows(tv, d); mount(content, w); return }
        // Cambiar de lugar
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(a).apply {
            maxLines = 1
            text = "CAMBIAR DE LUGAR"; textSize = 15f; letterSpacing = 0.08f; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFFA8A8AE.toInt())
        }, LinearLayout.LayoutParams(0, -2, 1f))
        place.textSize = 15f; place.setTextColor(0xFFA8A8AE.toInt())
        head.addView(place)
        col.addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(if (tv) 18 else 22); bottomMargin = a.dp(4) })
        row(R.drawable.ic_move_first, "Mover al principio", enabled = { index().first > 0 }) { move { 0 } }
        // «Reordenar»: se cierra el panel y la tarjeta se mueve en la fila con ← → o arrastrándola (CwReorder)
        row(R.drawable.ic_reorder, "Reordenar", enabled = { index().second > 1 }) { close(); reorder() }
        row(R.drawable.ic_move_last, "Mover al final", enabled = { index().let { (i, n) -> i in 0 until n - 1 } }) { move { Int.MAX_VALUE } }
        // Anclar: se queda en este lugar aunque se vean otros títulos (al terminarlo sale igual)
        row(R.drawable.ic_pin, "Anclar en este lugar", text2 = {
            if (ContinueWatching.isPinned(a, card.id)) "Desanclar" to R.drawable.ic_pin else "Anclar en este lugar" to R.drawable.ic_pin
        }) { ContinueWatching.setPinned(a, card.id, !ContinueWatching.isPinned(a, card.id)); changed(); refresh(); paint() }
        col.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, a.dp(1)).apply { topMargin = a.dp(if (tv) 6 else 12); bottomMargin = a.dp(if (tv) 6 else 12) })
        row(R.drawable.ic_trash, "Quitar de Continuar viendo", danger = true) { ContinueWatching.remove(a, card.id); changed(); close() }
        col.addView(View(a), LinearLayout.LayoutParams(-1, 0, 1f))
        row(R.drawable.ic_check, "Listo") { close() }
        mount(content, w)
    }

    // 30-12: datos y opciones de un título: Reproducir (o Continuar), Mi lista e Información
    private fun titleRows(tv: Boolean, d: Api.Details?) {
        val m = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        meta = m
        col.addView(m, LinearLayout.LayoutParams(-1, -2))
        fillMeta(d)
        col.addView(View(a), LinearLayout.LayoutParams(-1, a.dp(if (tv) 18 else 14)))
        val cw = ContinueWatching.load(a).firstOrNull { it.optString("id") == card.id }
        val play = when { cw == null -> "Reproducir"; card.type == "series" -> "Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}"; else -> "Continuar" }
        row(R.drawable.ic_play, play) {
            val act = a
            close()
            act.lifecycleScope.launch {
                val full = det ?: runCatching { Api.details(card.type, card.id) }.getOrNull()
                if (act.isFinishing || act.isDestroyed) return@launch
                if (full == null || !PlayLauncher.playBest(act, full)) info?.invoke()
            }
        }
        row(R.drawable.ic_add, "Agregar a Mi lista", text2 = {
            if (MyList.has(a, card.id)) "Quitar de Mi lista" to R.drawable.ic_check else "Agregar a Mi lista" to R.drawable.ic_add
        }) { MyList.toggle(a, Api.Item(card.id, card.type, card.title, card.year, card.alt ?: card.image)); changed(); refresh(); paint() }
        row(R.drawable.ic_info, if (card.type == "series") "Episodios e información" else "Más información") { close(); info?.invoke() }
    }

    private fun innerW(): Int {
        val tv = a is TvActivity
        return (if (tv) a.dp(460) else minOf(a.dp(380), (a.resources.displayMetrics.widthPixels * 0.88f).toInt())) - 2 * a.dp(if (tv) 32 else 22)
    }

    // Datos del título: con la ficha, la línea de etiquetas (año, edad, duración, IMDb) y la sinopsis; sin ella, año y tipo
    private fun fillMeta(d: Api.Details?, inner: Int = innerW()) {
        val m = meta ?: return
        m.removeAllViews()
        fun line(t: CharSequence, size: Float, color: Int, top: Int) = m.addView(TextView(a).apply { text = t; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(top) })
        if (d != null) {
            line(CatalogUi.badges(d), 16f, Color.WHITE, 8)
            val p = android.text.TextPaint().apply { textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 16f, a.resources.displayMetrics) }
            OverviewFit.fit(d.overview, p, inner, 4).takeIf { it.isNotEmpty() }?.let { line(it, 16f, 0xFFD6D6DA.toInt(), 10) }
        } else card.year?.let { line("$it   ·   ${CatalogUi.kind(card.type)}", 16f, 0xFFC2C6D0.toInt(), 8) }
    }

    // El fondo de la ficha en tamaño de panel (TMDB w780, Cinemeta «small»): el ya elegido o se elige ahora (~0,3 s)
    private fun showArt(d: Api.Details) {
        fun put(u: String) { if (!gone) artImg?.loadFade(small(u), card.image) }
        BackPick.known(a, d)?.let { put(it); return }
        BackPick.pick(a, d) { put(it) }
    }
    private fun small(u: String) = u.replace("/t/p/w1280/", "/t/p/w780/").replace("/t/p/original/", "/t/p/w780/")
        .replace("metahub.space/background/medium/", "metahub.space/background/small/")

    // La ficha llegó con el panel ya abierto: se completan los datos y se pone el fondo (sin rearmar nada más)
    private fun arrived(d: Api.Details?) {
        if (gone) return
        if (d == null) { artImg?.loadFade(TvCardsAdapter.wideArt(a, card, null), card.image); return }
        det = d
        fillMeta(d)
        showArt(d)
    }

    private fun mount(content: ViewGroup, w: Int) {
        content.addView(root, FrameLayout.LayoutParams(-1, -1))
        touch = content.isInTouchMode // con el dedo no se marca ninguna opción en blanco (hasta que se use el control)
        a.onBackPressedDispatcher.addCallback(back)
        root.viewTreeObserver.addOnGlobalFocusChangeListener(guard)
        refresh()
        // Parte en «Reordenar» (lo más usado); si no se puede (un solo título), en lo primero que se pueda
        focus = rows.indices.firstOrNull { it == 1 && info == null && rows[it].enabled() } ?: rows.indices.first { rows[it].enabled() }
        paint(); rows[focus].view.requestFocus()

        // Entra deslizándose desde la derecha
        panel.translationX = w.toFloat(); scrim.alpha = 0f
        panel.animate().translationX(0f).setDuration(240).setInterpolator(DecelerateInterpolator(1.6f)).start()
        scrim.animate().alpha(1f).setDuration(240).start()
    }

    private fun row(icon: Int, text: String, danger: Boolean = false, enabled: () -> Boolean = { true }, text2: (() -> Pair<String, Int>)? = null, act: () -> Unit) {
        val tv = a is TvActivity
        val v = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(18), 0, a.dp(18), 0); isFocusable = true; isClickable = true
            if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        }
        val ic = ImageView(a).apply { setImageResource(icon) }
        val lb = TextView(a).apply { this.text = text; textSize = if (tv) 19f else 17f; setTypeface(typeface, Typeface.BOLD) }
        v.addView(ic, LinearLayout.LayoutParams(a.dp(26), a.dp(26)))
        v.addView(lb, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(16) })
        val r = Row(v, ic, lb, danger, enabled, act, text2)
        val i = rows.size
        rows += r
        v.setOnClickListener { if (r.enabled()) { focus = i; r.act() } }
        v.setOnFocusChangeListener { _, has -> if (has) { focus = i; paint() } }
        col.addView(v, LinearLayout.LayoutParams(-1, a.dp(if (tv) 50 else 54)).apply { bottomMargin = a.dp(if (tv) 3 else 6) })
    }

    // Mueve el título y deja el panel abierto (la fila de atrás se reordena a la vista)
    private fun move(to: (Int) -> Int) {
        val (i, n) = index()
        if (i < 0) return close()
        ContinueWatching.move(a, card.id, to(i).coerceIn(0, n - 1))
        changed()
        refresh()
        if (!rows[focus].enabled()) {
            // Llegó al borde: el foco pasa a la opción de al lado que sí se puede (p. ej. de «a la izquierda» a «a la derecha»)
            focus = listOf(focus + 2, focus - 2, focus + 1, focus - 1).firstOrNull { it in 0..2 && rows[it].enabled() } ?: rows.indices.first { rows[it].enabled() }
        }
        paint(); rows[focus].view.requestFocus()
    }

    private fun refresh() {
        val (i, n) = if (info != null) -1 to 0 else index()
        place.text = if (i >= 0) "Lugar ${i + 1} de $n" + (if (ContinueWatching.isPinned(a, card.id)) " · Anclado" else "") else ""
        for (r in rows) {
            val on = r.enabled(); r.view.isFocusable = on; r.view.alpha = if (on) 1f else 0.32f
            r.text?.invoke()?.let { (t, ic) -> r.label.text = t; r.icon.setImageResource(ic) }
        }
    }

    private fun paint() {
        for ((k, r) in rows.withIndex()) {
            val f = !touch && k == focus && r.enabled()
            r.view.background = if (f) GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = a.dp(27).toFloat() } else null
            val c = if (f) Color.BLACK else if (r.danger) 0xFFFF6B6B.toInt() else Color.WHITE
            r.label.setTextColor(c); r.icon.setColorFilter(c)
        }
    }

    /** Teclas del control mientras está abierto (antes que la pantalla de atrás). */
    fun key(e: KeyEvent): Boolean {
        if (gone) return false
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || e.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) return false
        if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE) { if (e.action == KeyEvent.ACTION_UP) close(); return true }
        if (e.action != KeyEvent.ACTION_DOWN) return true
        if (touch) { touch = false; paint() }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> step(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> step(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                // La tecla OK que abrió el panel sigue apretada (repeticiones): no elige nada
                if (e.repeatCount == 0) rows.getOrNull(focus)?.takeIf { it.enabled() }?.act?.invoke()
        }
        return true
    }

    private fun step(d: Int) {
        var k = focus + d
        while (k in rows.indices && !rows[k].enabled()) k += d
        if (k !in rows.indices) return
        focus = k; paint(); rows[k].view.requestFocus()
    }

    fun close() {
        if (gone) return
        gone = true
        if (current?.get() === this) current = null
        back.remove()
        root.viewTreeObserver.removeOnGlobalFocusChangeListener(guard)
        panel.animate().translationX(panel.width.toFloat()).setDuration(180).start()
        scrim.animate().alpha(0f).setDuration(180).withEndAction { (root.parent as? ViewGroup)?.removeView(root) }.start()
        closed()
    }

    companion object {
        // Débil: una pantalla cerrada con el panel abierto no queda viva por esto (FugasTest)
        private var current: java.lang.ref.WeakReference<CwPanel>? = null
        val isOpen get() = current?.get()?.gone == false

        fun open(a: ComponentActivity, card: Card, changed: () -> Unit, closed: () -> Unit = {}, reorder: () -> Unit = {}) {
            if (ContinueWatching.load(a).none { it.optString("id") == card.id }) return
            current?.get()?.close()
            current = java.lang.ref.WeakReference(CwPanel(a, card, changed, closed, reorder).also { it.build() })
        }

        /** 30-12: el panel de un título cualquiera del Catálogo (mantener OK, como en Netflix). 0 peticiones al abrirlo. */
        fun openTitle(a: ComponentActivity, card: Card, info: () -> Unit, closed: () -> Unit = {}) {
            current?.get()?.close()
            val cached = Api.detailsCached(card.type, card.id)
            if (cached != null) {
                current = java.lang.ref.WeakReference(CwPanel(a, card, {}, closed, {}, info, cached).also { it.build() })
                return
            }
            // 30-12: sin la ficha en memoria se pide (la misma que se pediría al abrirla) y se espera un momento antes de
            // abrir, así casi siempre sale completo de una; si tarda más, abre igual y se completa al llegar
            val gen = ++opening
            a.lifecycleScope.launch {
                val job = async { runCatching { Api.details(card.type, card.id) }.getOrNull() }
                val quick = withTimeoutOrNull(WAIT_MS) { job.await() }
                if (gen != opening || a.isFinishing || a.isDestroyed) return@launch
                val p = CwPanel(a, card, {}, closed, {}, info, quick).also { it.build() }
                current = java.lang.ref.WeakReference(p)
                if (quick == null) p.arrived(withTimeoutOrNull(8_000) { job.await() })
            }
        }
        private var opening = 0
        private const val WAIT_MS = 450L

        /** Para el dispatchKeyEvent de la pantalla: true = la tecla era del panel. */
        fun key(a: Activity, e: KeyEvent): Boolean { val p = current?.get() ?: return false; if (p.a !== a) return false; return p.key(e) }
    }
}
