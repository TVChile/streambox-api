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
 * los dos»). Desde el 30-11 con el diseño «A · tres botones grandes» (el usuario: la de antes era difícil para un adulto
 * mayor): estado en palabras («ATRASADO 1 MIN», «Estás viendo lo que pasó hace 1 minuto»), «Volver 30 segundos atrás»,
 * «Pausar/Seguir», «En vivo» y, en los canales simulados, «Capítulos». Solo sale en los canales que
 * lo permiten (se abre con Play/Pausa, Retroceder o Adelantar del control; sin recuadro en la fila de recientes:
 * el usuario no lo pidió, 1.9.301): los simulados (sim:, todo es video guardado) y los de verdad cuyo servidor guarda 2 min o más
 * (`LiveActivity.tsState`). Abajo a la izquierda queda un aviso chico «Diferido −3:20» / «En pausa» mientras no se está
 * en el vivo. La lógica (qué es posible, cómo se salta) la pone `LiveActivity`; esto solo dibuja y maneja las teclas.
 * 0 peticiones.
 */
class LiveTimeshift(private val a: Activity, root: FrameLayout, under: View, private val cb: Callbacks) {
    // `user`: el atraso es VOLUNTARIO (el usuario pausó o retrocedió). Un atraso por buffering (sin tocar nada) tiene
    // user=false y NO muestra el aviso «Atrasado» (04-12, pedido del usuario: «jamás debe aparecer si no he retrocedido»)
    class State(val title: String, val paused: Boolean, val behindMs: Long, val sim: Boolean,
                val posMs: Long, val durMs: Long, val rewindMs: Long, val canFromStart: Boolean, val user: Boolean = false)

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

    // Diseño «A · tres botones grandes» (30-11, elegido por el usuario: «a un adulto mayor le es difícil la interfaz»):
    // sombra desde abajo, etiqueta de estado (amarilla atrasado/pausa, roja en vivo) + nombre, una frase simple y botones
    // grandes con ícono y explicación. Sin «Diferido», «−3:20» ni barra de tiempo.
    private val panel = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
        setPadding(dp(48), dp(70), dp(48), dp(30))
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xEB000000.toInt(), 0xBF000000.toInt(), 0x00000000)).apply { gradientType = GradientDrawable.LINEAR_GRADIENT }
    }
    private val tag = TextView(a).apply {
        textSize = 17f; setTypeface(typeface, Typeface.BOLD); includeFontPadding = false
        setPadding(dp(13), dp(5), dp(13), dp(5))
    }
    private val title = TextView(a).apply { textSize = 23f; setTextColor(0xFFFFFFFF.toInt()); setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val sentence = TextView(a).apply { textSize = 18f; setTextColor(0xFFE6E6EA.toInt()); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
    private val btnScroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(buttons, -1, -2) }
    private val badge = TextView(a).apply {
        textSize = 20f; setTextColor(0xFF111111.toInt()); setTypeface(typeface, Typeface.BOLD); visibility = View.GONE
        setPadding(dp(16), dp(8), dp(16), dp(8)); background = pill(0xFFF5B400.toInt(), 10)
    }

    private enum class Act { BACK, PAUSE, LIVE, PAST }
    private var acts: List<Act> = emptyList()
    private var pasts: List<SimChannel.Past> = emptyList()
    private var pastMode = false
    private var sel = 0
    var shown = false; private set

    init {
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(tag, LinearLayout.LayoutParams(-2, -2))
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        panel.addView(top)
        panel.addView(sentence, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        panel.addView(btnScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        // Debajo de la guía (la guía la tapa si se abre)
        val at = root.indexOfChild(under).coerceAtLeast(0)
        root.addView(badge, at, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { leftMargin = dp(30); topMargin = dp(24) })
        root.addView(panel, at, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    // Se esconde sola a los 10 s sin tocar nada, salvo en pausa (queda a la vista mientras siga en pausa)
    private val hide: Runnable = object : Runnable { override fun run() { if (cb.state()?.paused == true) ui.postDelayed(this, 10000) else close() } }
    private fun touch() { ui.removeCallbacks(hide); ui.postDelayed(hide, 10000) }

    private val tick = object : Runnable {
        override fun run() {
            ui.removeCallbacks(this)
            val st = cb.state()
            paint(st)
            if (shown || (st != null && (st.paused || (st.user && st.behindMs > 5000)))) ui.postDelayed(this, 500)
        }
    }

    /** Vuelve a pintar (y sigue pintando mientras haga falta): llamarlo tras un salto o al cambiar de canal. */
    fun refresh() { ui.removeCallbacks(tick); ui.post(tick) }

    fun open(focusPause: Boolean = true) {
        val st = cb.state() ?: return
        // Ya abierta (pausar/seguir o atrasar con la barra a la vista, 30-11): no se vuelve a armar ni a animar; solo se
        // repintan los textos y se reinicia el tiempo para esconderse. Desde la lista de capítulos vuelve a los botones.
        if (shown) {
            if (pastMode) { pastMode = false; val cur = acts.getOrNull(sel); build(st); sel = acts.indexOf(cur).coerceAtLeast(0); style() }
            touch(); refresh(); return
        }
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

    private fun wanted(st: State) = buildList { add(Act.BACK); add(Act.PAUSE); add(Act.LIVE); if (st.sim) add(Act.PAST) }

    private fun build(st: State) {
        acts = wanted(st)
        buttons.removeAllViews()
        acts.forEachIndexed { i, x ->
            val (big, small) = label(x, st)
            buttons.addView(Big(x).also { it.set(big, small) }, LinearLayout.LayoutParams(0, dp(84), 1f).apply { if (i > 0) marginStart = dp(18) })
        }
    }

    private fun label(x: Act, st: State): Pair<String, String> = when (x) {
        Act.BACK -> "Volver" to "30 segundos atrás"
        Act.PAUSE -> if (st.paused) "Seguir" to "Continuar viendo" else "Pausar" to "Detener la imagen"
        Act.LIVE -> "En vivo" to "Volver a lo de ahora"
        Act.PAST -> "Capítulos" to "Ver los anteriores"
    }

    /** Botón grande: ícono a la izquierda, nombre y explicación. Enfocado: blanco con letra negra. */
    private inner class Big(val act: Act) : LinearLayout(a) {
        val icon = Icon(act)
        val t1 = TextView(a).apply { textSize = 22f; setTypeface(typeface, Typeface.BOLD); includeFontPadding = false; maxLines = 1 }
        val t2 = TextView(a).apply { textSize = 16f; includeFontPadding = false; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), 0, dp(16), 0)
            addView(icon, LayoutParams(dp(40), dp(40)))
            val col = LinearLayout(a).apply { orientation = VERTICAL }
            col.addView(t1); col.addView(t2, LayoutParams(-2, -2).apply { topMargin = dp(5) })
            addView(col, LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
        }
        fun set(big: String, small: String) { if (t1.text != big) t1.text = big; if (t2.text != small) t2.text = small; icon.paused = big == "Seguir"; icon.invalidate() }
        fun on(v: Boolean) {
            background = pill(if (v) 0xFFFFFFFF.toInt() else 0xEB3C4048.toInt(), 14)
            val c = if (v) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            t1.setTextColor(c); t2.setTextColor(if (v) 0xFF333333.toInt() else 0xFFD9D9DE.toInt())
            icon.color = c; icon.invalidate()
        }
    }

    /** Íconos dibujados (sin emojis ni imágenes): flecha circular con «30», pausa/seguir, punto rojo, lista. */
    private inner class Icon(val act: Act) : View(a) {
        var color = 0xFFFFFFFF.toInt(); var paused = false
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val u = w / 24f
            p.color = color; p.style = android.graphics.Paint.Style.FILL
            when (act) {
                Act.BACK -> {
                    p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 2.2f * u; p.strokeCap = android.graphics.Paint.Cap.ROUND
                    c.drawArc(3.5f * u, 4.5f * u, 20.5f * u, 21.5f * u, -80f, 300f, false, p)
                    p.style = android.graphics.Paint.Style.FILL
                    val tri = android.graphics.Path().apply { moveTo(13.5f * u, 1f * u); lineTo(13.5f * u, 8.5f * u); lineTo(8.5f * u, 4.75f * u); close() }
                    c.drawPath(tri, p)
                    p.textSize = 7.5f * u; p.textAlign = android.graphics.Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD
                    c.drawText("30", 12f * u, 16f * u, p)
                }
                Act.PAUSE -> if (paused) {
                    val tri = android.graphics.Path().apply { moveTo(6f * u, 3.5f * u); lineTo(20f * u, 12f * u); lineTo(6f * u, 20.5f * u); close() }
                    c.drawPath(tri, p)
                } else {
                    c.drawRoundRect(5f * u, 4f * u, 10f * u, 20f * u, u, u, p); c.drawRoundRect(14f * u, 4f * u, 19f * u, 20f * u, u, u, p)
                }
                Act.LIVE -> { p.color = 0xFFE53935.toInt(); c.drawCircle(w / 2, h / 2, 7.5f * u, p) }
                Act.PAST -> for (k in 0 until 3) {
                    val y = (6f + k * 6f) * u
                    c.drawCircle(4.5f * u, y, 1.6f * u, p); c.drawRoundRect(8.5f * u, y - 1.2f * u, 21f * u, y + 1.2f * u, u, u, p)
                }
            }
        }
    }

    private fun style() {
        for (i in 0 until buttons.childCount) when (val v = buttons.getChildAt(i)) {
            is Big -> v.on(i == sel)
            is TextView -> {
                val on = i == sel
                v.background = pill(if (on) 0xFFFFFFFF.toInt() else 0xEB3C4048.toInt(), 14)
                v.setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            }
        }
        buttons.getChildAt(sel)?.let { v -> btnScroll.post { btnScroll.smoothScrollTo((v.left - dp(40)).coerceAtLeast(0), 0) } }
    }

    private fun paint(st: State?) {
        if (st == null) { badge.visibility = View.GONE; if (shown) close(); return }
        val live = st.behindMs < 5000 && !st.paused
        // Aviso mientras no se está en el vivo (con la barra a la vista ya lo dice ella). Solo si el atraso es voluntario
        // (pausa o retroceso): un atraso por buffering no lo muestra (04-12, pedido del usuario)
        badge.visibility = if (!shown && !live && (st.paused || st.user)) View.VISIBLE else View.GONE
        badge.text = if (st.paused) "En pausa" else "Atrasado ${human(st.behindMs)}"
        if (!shown) return
        title.text = st.title
        tag.text = when { st.paused -> "EN PAUSA"; live -> "EN VIVO"; else -> "ATRASADO " + short(st.behindMs) }
        tag.background = pill(if (live) 0xFFE53935.toInt() else 0xFFF5B400.toInt(), 30)
        tag.setTextColor(if (live) 0xFFFFFFFF.toInt() else 0xFF111111.toInt())
        sentence.text = when {
            st.paused && st.behindMs >= 5000 -> "Pausado. Vas ${human(st.behindMs)} atrasado."
            st.paused -> "Pausado. Elige «Seguir» para continuar."
            live -> "Estás viendo lo que pasa ahora."
            else -> "Estás viendo lo que pasó hace ${human(st.behindMs)}."
        }
        if (!pastMode) {
            if (wanted(st) != acts) { val cur = acts.getOrNull(sel); build(st); sel = acts.indexOf(cur).coerceAtLeast(0); style() }
            else for (i in acts.indices) (buttons.getChildAt(i) as? Big)?.let { b -> val (x, y) = label(acts[i], st); b.set(x, y) }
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
            buttons.addView(TextView(a).apply {
                text = "E${p.item.e} · ${p.item.title}  ·  " + if (ago < 60_000) "ahora" else "hace ${fmtAgo(ago)}"
                textSize = 20f; gravity = Gravity.CENTER; setPadding(dp(22), 0, dp(22), 0); includeFontPadding = false
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(-2, dp(64)).apply { marginEnd = dp(14) })
        }
        sel = list.size - 1 // el que va ahora (los anteriores, a la izquierda)
        style()
    }

    private fun backToButtons() { pastMode = false; cb.state()?.let { build(it) }; sel = acts.indexOf(Act.PAST).coerceAtLeast(0); style() }

    private fun activate() {
        if (pastMode) { pasts.getOrNull(sel)?.let { cb.pickPast(it) }; backToButtons(); refresh(); return }
        when (acts.getOrNull(sel)) {
            Act.BACK -> cb.back()
            Act.PAUSE -> cb.pauseToggle()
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
        /** «20 segundos», «1 minuto», «1 minuto y 30 segundos», «12 minutos» (de a 10 s, sin números raros). */
        fun human(ms: Long): String {
            val t = ((ms.coerceAtLeast(0) + 5000) / 10_000 * 10).toInt() // redondeado a 10 s
            val m = t / 60; val s = t % 60
            if (m == 0) return if (t <= 10) "unos segundos" else "$t segundos"
            val mm = if (m == 1) "1 minuto" else "$m minutos"
            return if (s == 0 || m >= 5) mm else "$mm y $s segundos"
        }
        /** Para la etiqueta: «30 S», «1 MIN», «1 MIN 30 S». */
        fun short(ms: Long): String {
            val t = ((ms.coerceAtLeast(0) + 5000) / 10_000 * 10).toInt()
            val m = t / 60; val s = t % 60
            return when { m == 0 -> "${t.coerceAtLeast(10)} S"; s == 0 || m >= 5 -> "$m MIN"; else -> "$m MIN $s S" }
        }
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
