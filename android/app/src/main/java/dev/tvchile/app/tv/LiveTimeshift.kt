package dev.tvchile.app.tv

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Pausar y retroceder en En vivo de la TV (1.9.300, pedido del usuario: «¿se podrá integrar el catchup?» → «hazlo así,
 * los dos»). Barra de abajo con el programa, cuánto se va atrasado del vivo y los botones «Desde el principio», «−30 s»,
 * «Pausa/Seguir», «+30 s», «En vivo» y, en los canales simulados, «Capítulos anteriores». Solo sale en los canales que
 * lo permiten (se abre con Play/Pausa, Retroceder o Adelantar del control; sin recuadro en la fila de recientes:
 * el usuario no lo pidió, 1.9.301): los simulados (sim:, todo es video guardado) y los de verdad cuyo servidor guarda 2 min o más
 * (`LiveActivity.tsState`). Abajo a la izquierda queda un aviso chico «Diferido −3:20» / «En pausa» mientras no se está
 * en el vivo. La lógica (qué es posible, cómo se salta) la pone `LiveActivity`; esto solo dibuja y maneja las teclas.
 * 0 peticiones.
 */
class LiveTimeshift(private val a: Activity, root: FrameLayout, under: View, private val cb: Callbacks) {
    class State(val title: String, val paused: Boolean, val behindMs: Long, val sim: Boolean,
                val posMs: Long, val durMs: Long, val rewindMs: Long, val canFromStart: Boolean)

    interface Callbacks {
        fun state(): State?
        fun pauseToggle()
        fun back()
        fun fwd()
        fun fromStart()
        fun live()
        fun pasts(): List<SimChannel.Past>?
        fun pickPast(p: SimChannel.Past)
    }

    private val ui = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
    private fun pill(c: Int, r: Int = 24) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(c) }

    private val panel = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
        setPadding(dp(26), dp(20), dp(26), dp(22))
        background = pill(0xF20E0E0E.toInt(), 14)
    }
    private val title = TextView(a).apply { textSize = 24f; setTextColor(0xFFFFFFFF.toInt()); setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val status = TextView(a).apply { textSize = 18f; setTextColor(0xFFE6E6EA.toInt()); setTypeface(typeface, Typeface.BOLD) }
    private val left = TextView(a).apply { textSize = 17f; setTextColor(0xFFC4C4C4.toInt()) }
    private val right = TextView(a).apply { textSize = 17f; setTextColor(0xFFC4C4C4.toInt()) }
    private val track = FrameLayout(a).apply { background = pill(0xFF3A3A3A.toInt(), 3) }
    private val fill = View(a).apply { background = pill(0xFFFFFFFF.toInt(), 3) }
    private val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
    private val btnScroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(buttons) }
    private val badge = TextView(a).apply {
        textSize = 18f; setTextColor(0xFFFFFFFF.toInt()); setTypeface(typeface, Typeface.BOLD); visibility = View.GONE
        setPadding(dp(16), dp(8), dp(16), dp(8)); background = pill(0xB3000000.toInt(), 18)
    }

    private enum class Act { START, BACK, PAUSE, FWD, LIVE, PAST }
    private var acts: List<Act> = emptyList()
    private var pasts: List<SimChannel.Past> = emptyList()
    private var pastMode = false
    private var sel = 0
    var shown = false; private set

    init {
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(status, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
        panel.addView(top)
        val bar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(left, LinearLayout.LayoutParams(dp(92), -2))
        track.addView(fill, FrameLayout.LayoutParams(0, -1))
        bar.addView(track, LinearLayout.LayoutParams(0, dp(6), 1f))
        bar.addView(right, LinearLayout.LayoutParams(dp(92), -2).also { right.gravity = Gravity.END })
        panel.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        panel.addView(btnScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        // Debajo de la guía (la guía la tapa si se abre)
        val at = root.indexOfChild(under).coerceAtLeast(0)
        root.addView(badge, at, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(24); bottomMargin = dp(20) })
        root.addView(panel, at, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = dp(48); rightMargin = dp(48); bottomMargin = dp(10) })
    }

    // Se esconde sola a los 8 s sin tocar nada, salvo en pausa (queda a la vista mientras siga en pausa)
    private val hide: Runnable = object : Runnable { override fun run() { if (cb.state()?.paused == true) ui.postDelayed(this, 8000) else close() } }
    private fun touch() { ui.removeCallbacks(hide); ui.postDelayed(hide, 8000) }

    private val tick = object : Runnable {
        override fun run() {
            ui.removeCallbacks(this)
            val st = cb.state()
            paint(st)
            if (shown || (st != null && (st.behindMs > 5000 || st.paused))) ui.postDelayed(this, 500)
        }
    }

    /** Vuelve a pintar (y sigue pintando mientras haga falta): llamarlo tras un salto o al cambiar de canal. */
    fun refresh() { ui.removeCallbacks(tick); ui.post(tick) }

    fun open(focusPause: Boolean = true) {
        val st = cb.state() ?: return
        shown = true; pastMode = false
        build(st)
        sel = if (focusPause) acts.indexOf(Act.PAUSE).coerceAtLeast(0) else 0
        style()
        panel.animate().cancel(); panel.alpha = 0f; panel.translationY = dp(30).toFloat(); panel.visibility = View.VISIBLE
        panel.animate().alpha(1f).translationY(0f).setDuration(260).withLayer().start()
        touch(); refresh()
    }

    fun close() {
        if (!shown) return
        shown = false; pastMode = false
        ui.removeCallbacks(hide)
        panel.animate().cancel()
        panel.animate().alpha(0f).translationY(dp(30).toFloat()).setDuration(200).withLayer().withEndAction { panel.visibility = View.GONE }.start()
        refresh()
    }

    /** Al cambiar de canal: fuera la barra y el aviso. */
    fun reset() { shown = false; pastMode = false; ui.removeCallbacks(hide); panel.animate().cancel(); panel.visibility = View.GONE; badge.visibility = View.GONE; ui.removeCallbacks(tick) }

    private fun build(st: State) {
        acts = buildList {
            if (st.canFromStart) add(Act.START)
            add(Act.BACK); add(Act.PAUSE); add(Act.FWD); add(Act.LIVE)
            if (st.sim) add(Act.PAST)
        }
        buttons.removeAllViews()
        for (x in acts) buttons.addView(button(label(x, st)), LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(10) })
    }

    private fun label(x: Act, st: State) = when (x) {
        Act.START -> "Desde el principio"
        Act.BACK -> "−30 s"
        Act.PAUSE -> if (st.paused) "Seguir" else "Pausa"
        Act.FWD -> "+30 s"
        Act.LIVE -> "En vivo"
        Act.PAST -> "Capítulos anteriores"
    }

    private fun button(t: String) = TextView(a).apply {
        text = t; textSize = 18f; gravity = Gravity.CENTER; setPadding(dp(22), 0, dp(22), 0); includeFontPadding = false
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun style() {
        for (i in 0 until buttons.childCount) (buttons.getChildAt(i) as TextView).apply {
            val on = i == sel
            background = pill(if (on) 0xFFFFFFFF.toInt() else 0xFF2A2A2A.toInt())
            setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        }
        buttons.getChildAt(sel)?.let { v -> btnScroll.post { btnScroll.smoothScrollTo((v.left - dp(40)).coerceAtLeast(0), 0) } }
    }

    private fun paint(st: State?) {
        if (st == null) { badge.visibility = View.GONE; if (shown) close(); return }
        val live = st.behindMs < 5000 && !st.paused
        // Aviso chico mientras no se está en el vivo (con la barra a la vista ya lo dice ella)
        badge.visibility = if (!shown && !live) View.VISIBLE else View.GONE
        badge.text = if (st.paused) "En pausa · −${fmt(st.behindMs)}" else "Diferido · −${fmt(st.behindMs)}"
        if (!shown) return
        title.text = st.title
        status.text = when {
            st.paused -> "En pausa · −${fmt(st.behindMs)}"
            live -> "● EN VIVO"
            else -> "Diferido · −${fmt(st.behindMs)}"
        }
        status.setTextColor(if (live) 0xFFFF5252.toInt() else 0xFFE6E6EA.toInt())
        val frac: Float
        if (st.sim) {
            // Capítulo: dónde va y cuánto dura
            left.text = fmt(st.posMs); right.text = fmt(st.durMs)
            frac = if (st.durMs > 0) st.posMs.toFloat() / st.durMs else 0f
        } else {
            // Canal de verdad: lo que guarda el servidor, del más atrás posible (izquierda) al vivo (derecha)
            left.text = "−" + fmt(st.rewindMs); right.text = "Vivo"
            frac = if (st.rewindMs > 0) 1f - st.behindMs.toFloat() / st.rewindMs else 1f
        }
        val w = track.width
        if (w > 0) fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = (w * frac.coerceIn(0f, 1f)).toInt() }
        else track.post { paint(st) }
        if (!pastMode) {
            val want = acts.map { label(it, st) }
            val have = (0 until buttons.childCount).map { (buttons.getChildAt(it) as TextView).text.toString() }
            val wantActs = buildList { if (st.canFromStart) add(Act.START); add(Act.BACK); add(Act.PAUSE); add(Act.FWD); add(Act.LIVE); if (st.sim) add(Act.PAST) }
            if (wantActs != acts) { val cur = acts.getOrNull(sel); build(st); sel = acts.indexOf(cur).coerceAtLeast(0); style() }
            else if (want != have) for (i in want.indices) (buttons.getChildAt(i) as TextView).text = want[i]
        }
    }

    private fun showPasts() {
        val list = cb.pasts() ?: return
        if (list.isEmpty()) return
        pasts = list; pastMode = true
        buttons.removeAllViews()
        val now = System.currentTimeMillis()
        for (p in list) {
            val ago = now - p.startedAt
            buttons.addView(button("E${p.item.e} · ${p.item.title}  ·  " + if (ago < 60_000) "ahora" else "hace ${fmtAgo(ago)}"),
                LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(10) })
        }
        sel = list.size - 1 // el que va ahora (los anteriores, a la izquierda)
        style()
    }

    private fun backToButtons() { pastMode = false; cb.state()?.let { build(it) }; sel = acts.indexOf(Act.PAST).coerceAtLeast(0); style() }

    private fun activate() {
        if (pastMode) { pasts.getOrNull(sel)?.let { cb.pickPast(it) }; backToButtons(); refresh(); return }
        when (acts.getOrNull(sel)) {
            Act.START -> cb.fromStart()
            Act.BACK -> cb.back()
            Act.PAUSE -> cb.pauseToggle()
            Act.FWD -> cb.fwd()
            Act.LIVE -> { cb.live(); close() }
            Act.PAST -> { showPasts(); return }
            null -> {}
        }
        refresh()
    }

    /** Teclas con la barra a la vista: true si se usó. */
    fun key(e: KeyEvent): Boolean {
        if (!shown) return false
        val down = e.action == KeyEvent.ACTION_DOWN
        touch()
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (down && sel > 0) { sel--; style() }; return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down && sel < buttons.childCount - 1) { sel++; style() }; return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { if (e.action == KeyEvent.ACTION_UP) activate(); return true }
            KeyEvent.KEYCODE_BACK -> { if (e.action == KeyEvent.ACTION_UP) { if (pastMode) backToButtons() else close() }; return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) close(); return true }
        }
        return false
    }

    companion object {
        fun fmt(ms: Long): String {
            val s = (ms.coerceAtLeast(0) / 1000).toInt()
            val h = s / 3600; val m = (s / 60) % 60; val ss = s % 60
            return if (h > 0) "$h:${if (m < 10) "0" else ""}$m:${if (ss < 10) "0" else ""}$ss" else "$m:${if (ss < 10) "0" else ""}$ss"
        }
        fun fmtAgo(ms: Long): String {
            val m = (ms / 60_000).toInt()
            return if (m < 60) "$m min" else { val h = m / 60; val r = m % 60; if (r == 0) "$h h" else "$h h $r min" }
        }
    }
}
