package dev.tvchile.app

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// Cuadros de aviso de toda la app. 31-12 (pedido del usuario con fotos: «No me gusta ese tipo de diseño… en toda la app»;
// de varias demos eligió «D» para el celular y «H» para la TV). La forma de usarlo no cambió (build/message/options/button).
//  · Celular (D): tarjeta oscura con las opciones en filas con un círculo para marcar (el elegido azul) y el botón azul
//    «Listo», que aplica lo marcado. Un menú (sin opción elegida) va en filas con «›» y abre al tocar.
//    Sin opciones (preguntas), el último botón va azul y relleno.
//  · TV (H): panel de vidrio que sale desde la derecha a todo el alto, con un ícono por opción si lo hay; la enfocada en
//    una píldora blanca con letra negra (se ve de lejos), la elegida con ✓ azul. OK elige al tiro; Atrás cierra.
// Sin emojis ni AlertDialog. Sirve con el control y con el dedo.
class NvDialog private constructor(private val a: Activity, title: String) {
    private val dialog = Dialog(a)
    private val tv = isTvUi(a)
    private var scroll: ScrollView? = null
    private val panel = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val msg: TextView
    private val opts: LinearLayout
    private val bar: LinearLayout       // barra de avance (actualizar): oculta salvo `progress`
    private val barFill: View
    private val barPct: TextView
    private val btns: LinearLayout
    private val radio = ArrayList<View>() // celular: los círculos de cada opción
    private var marked = -1
    private var pickFn: ((Int) -> Unit)? = null
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    init {
        val titleV = TextView(a).apply { text = title; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) }
        msg = TextView(a).apply { setTextColor(Color.parseColor("#C8C8CC")); visibility = View.GONE; setLineSpacing(0f, 1.15f) }
        opts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        barFill = View(a).apply { background = GradientDrawable().apply { setColor(Color.parseColor("#1E88E5")); cornerRadius = dp(4).toFloat() } }
        barPct = TextView(a).apply { setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); textSize = if (tv) 30f else 22f }
        bar = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(barPct, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(8) })
            addView(FrameLayout(a).apply {
                background = GradientDrawable().apply { setColor(Color.parseColor("#2E333B")); cornerRadius = dp(4).toFloat() }
                addView(barFill, FrameLayout.LayoutParams(0, -1))
            }, LinearLayout.LayoutParams(-1, dp(if (tv) 10 else 8)))
        }
        btns = LinearLayout(a).apply { orientation = if (tv) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; gravity = Gravity.END }
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val w = a.resources.displayMetrics.widthPixels
        if (tv) {
            // Panel a la derecha, de borde a borde en alto, vidrio oscuro con el resto de la pantalla apagado
            panel.setPadding(dp(36), dp(48), dp(28), dp(32))
            panel.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF181B21"), Color.parseColor("#FF121418"))).apply {
                cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f, dp(22).toFloat(), dp(22).toFloat())
            }
            titleV.textSize = 28f
            msg.textSize = 18f
            panel.addView(titleV, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            panel.addView(msg, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            panel.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18); bottomMargin = dp(10) })
            scroll = ScrollView(a).apply { addView(opts); isFocusable = false; isVerticalScrollBarEnabled = false; clipToPadding = false; setPadding(0, dp(14), 0, dp(6)) }
            panel.addView(scroll,
                LinearLayout.LayoutParams(-1, 0).apply { weight = 1f })
            panel.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            dialog.setContentView(panel)
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.END or Gravity.FILL_VERTICAL)
                setLayout(maxOf(minOf((w * 0.36f).toInt(), dp(560)), minOf(dp(380), w)), ViewGroup.LayoutParams.MATCH_PARENT)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); setDimAmount(0.55f)
                setWindowAnimations(android.R.style.Animation_Translucent)
            }
        } else {
            panel.setPadding(dp(24), dp(22), dp(16), dp(12))
            panel.background = GradientDrawable().apply { setColor(Color.parseColor("#1B1E23")); cornerRadius = dp(22).toFloat() }
            titleV.textSize = 21f
            msg.textSize = 16f
            titleV.setPadding(0, 0, dp(8), 0); msg.setPadding(0, 0, dp(8), 0)
            panel.addView(titleV, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            panel.addView(msg, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            panel.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(10); marginEnd = dp(8) })
            panel.addView(ScrollView(a).apply { addView(opts); isFocusable = false; isVerticalScrollBarEnabled = false }, LinearLayout.LayoutParams(-1, -2).apply { weight = 1f })
            panel.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            dialog.setContentView(panel)
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setLayout(minOf(dp(440), w - dp(40)), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun shape(c: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(2), stroke) }

    // Fondo de una fila: en la TV la enfocada blanca; con el dedo solo un gris un poco más claro al tocar
    private fun rowBg(fill: Int = Color.TRANSPARENT, r: Int = if (tv) 16 else 12) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), shape(if (tv) Color.WHITE else Color.parseColor("#2A2F37"), r))
        addState(intArrayOf(android.R.attr.state_pressed), shape(Color.parseColor("#2A2F37"), r))
        addState(intArrayOf(), shape(fill, r))
    }

    fun message(text: String) = apply { msg.text = text; msg.visibility = View.VISIBLE }

    /** Barra de avance con el porcentaje en grande (0–100); con un número negativo se esconde. */
    fun progress(pct: Int) = apply {
        if (pct < 0) { bar.visibility = View.GONE; return@apply }
        val p = pct.coerceIn(0, 100)
        bar.visibility = View.VISIBLE
        barPct.text = "$p %"
        val track = barFill.parent as View
        fun fill() { barFill.layoutParams = barFill.layoutParams.apply { width = track.width * p / 100 }; barFill.requestLayout() }
        if (track.width > 0) fill() else track.post { fill() }
    }

    /** Opciones. Con `selected` (>= 0) es una elección: en el celular se marca y se aplica con «Listo»; en la TV, OK la
     *  elige. Sin `selected` es un menú: tocar abre. `icons` (opcional) pone un ícono a cada opción. */
    fun options(items: List<String>, selected: Int = -1, icons: List<Int>? = null, pick: (Int) -> Unit) = apply {
        val choice = selected >= 0
        marked = selected; pickFn = pick
        items.forEachIndexed { i, s ->
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                minimumHeight = dp(if (tv) 62 else 56)
                setPadding(dp(if (tv) 18 else 8), dp(6), dp(if (tv) 18 else 10), dp(6))
                background = rowBg()
            }
            val label = TextView(a).apply {
                text = s; textSize = if (tv) 20f else 17f; setTextColor(Color.WHITE)
                if (i == selected && tv) setTypeface(typeface, Typeface.BOLD)
            }
            var icon: ImageView? = null
            if (!tv && choice) {
                val r = View(a)
                radio.add(r)
                row.addView(r, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(16); marginStart = dp(4) })
            }
            icons?.getOrNull(i)?.let { res ->
                icon = ImageView(a).apply { setImageResource(res); imageTintList = ColorStateList.valueOf(Color.WHITE) }
                row.addView(icon, LinearLayout.LayoutParams(dp(if (tv) 30 else 24), dp(if (tv) 30 else 24)).apply { marginEnd = dp(16) })
            }
            row.addView(label, LinearLayout.LayoutParams(0, -2).apply { weight = 1f })
            // A la derecha: ✓ en la elegida (TV) o «›» en un menú
            val end = when {
                tv && i == selected -> ImageView(a).apply { setImageResource(R.drawable.ic_check); imageTintList = ColorStateList.valueOf(Color.parseColor("#1E88E5")) }
                !choice -> ImageView(a).apply { setImageResource(R.drawable.ic_chev_right); imageTintList = ColorStateList.valueOf(Color.parseColor("#8A8F98")) }
                else -> null
            }
            end?.let { row.addView(it, LinearLayout.LayoutParams(dp(if (tv) 26 else 22), dp(if (tv) 26 else 22)).apply { marginStart = dp(12) }) }
            if (tv) row.setOnFocusChangeListener { _, f ->
                val c = if (f) Color.BLACK else Color.WHITE
                label.setTextColor(c); icon?.imageTintList = ColorStateList.valueOf(c)
                if (!choice) (end as? ImageView)?.imageTintList = ColorStateList.valueOf(if (f) Color.BLACK else Color.parseColor("#8A8F98"))
            }
            row.setOnClickListener {
                if (!tv && choice) { marked = i; paintRadio() }
                else { dialog.dismiss(); pick(i) }
            }
            opts.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (tv) 6 else 2) })
        }
        if (!tv && choice) paintRadio()
    }

    private fun paintRadio() {
        val blue = Color.parseColor("#1E88E5")
        radio.forEachIndexed { i, r ->
            r.background = if (i == marked) android.graphics.drawable.LayerDrawable(arrayOf(
                shape(Color.TRANSPARENT, 11, blue),
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blue) })).apply { setLayerInset(1, dp(5), dp(5), dp(5), dp(5)) }
            else GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), Color.parseColor("#8A8F98")) }
        }
    }

    /** Botón abajo; sin acción, solo cierra. */
    fun button(label: String, action: (() -> Unit)? = null) = apply { addButton(label, action) }

    private fun addButton(label: String, action: (() -> Unit)?, primary: Boolean = false): View {
        val b = TextView(a).apply {
            // En una elección del celular, «Cerrar» al lado de «Listo» se lee raro: es «Cancelar»
            text = if (!tv && radio.isNotEmpty() && label == "Cerrar") "Cancelar" else label
            isFocusable = true; isClickable = true; gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { dialog.dismiss(); action?.invoke() }
        }
        if (tv) {
            b.textSize = 19f; b.setTextColor(Color.parseColor("#C8C8CC")); b.minHeight = dp(54)
            b.gravity = Gravity.CENTER_VERTICAL; b.setPadding(dp(18), 0, dp(18), 0)
            b.background = rowBg(Color.parseColor("#14FFFFFF"))
            b.setOnFocusChangeListener { _, f -> b.setTextColor(if (f) Color.BLACK else Color.parseColor("#C8C8CC")) }
            btns.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        } else {
            b.textSize = 16f; b.minHeight = dp(46); b.minWidth = dp(96); b.setPadding(dp(20), 0, dp(20), 0)
            if (primary) {
                b.setTextColor(Color.WHITE)
                b.background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), shape(Color.parseColor("#1669BF"), 23))
                    addState(intArrayOf(android.R.attr.state_focused), shape(Color.parseColor("#4FA8F7"), 23))
                    addState(intArrayOf(), shape(Color.parseColor("#1E88E5"), 23))
                }
            } else {
                b.setTextColor(Color.parseColor("#C8C8CC")); b.background = rowBg(r = 23)
            }
            btns.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        }
        return b
    }

    /** Cambia los botones (lo usa «Buscar actualizaciones» al ofrecer «Más tarde» / «Instalar»); el foco va al último. */
    fun setButtons(vararg b: Pair<String, (() -> Unit)?>) {
        btns.removeAllViews()
        if (tv) { b.reversed().map { addButton(it.first, it.second) }.firstOrNull()?.requestFocus(); return } // TV: lo principal arriba
        b.mapIndexed { i, p -> addButton(p.first, p.second, primary = i == b.size - 1 && b.size > 1) }.lastOrNull()?.requestFocus()
    }

    fun show() = apply {
        if (!tv) {
            if (radio.isNotEmpty()) addButton("Listo", { pickFn?.invoke(marked.coerceAtLeast(0)) }, primary = true)
            else if (opts.childCount == 0 && btns.childCount > 1) {
                // Pregunta con varios botones: el último (lo que se pide hacer) va azul y relleno
                val last = btns.getChildAt(btns.childCount - 1) as TextView
                btns.removeView(last)
                addButton(last.text.toString(), null, primary = true).setOnClickListener { last.performClick() }
            }
        } else {
            if (btns.childCount > 1 && opts.childCount == 0) {
                // TV: el botón que hace algo va primero, arriba (es el que queda enfocado)
                val last = btns.getChildAt(btns.childCount - 1); btns.removeView(last); btns.addView(last, 0)
            }
            if (opts.childCount == 0) {
                // Solo un aviso (sin lista): todo junto al medio del panel, los botones bajo el texto
                scroll?.visibility = View.GONE
                panel.gravity = Gravity.CENTER_VERTICAL
                (btns.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(30)
            }
        }
        dialog.show()
        trackDialog(a, dialog)
        // El foco parte en la opción elegida (o la primera); sin opciones, en el botón principal
        val first = opts.getChildAt(marked.coerceAtLeast(0))
            ?: (if (tv) btns.getChildAt(0) else btns.getChildAt(btns.childCount - 1))
        first?.requestFocus()
        first?.post { if (dialog.isShowing && !first.isFocused) first.requestFocus() }
    }

    fun dismiss() = dialog.dismiss()
    val isShowing get() = dialog.isShowing

    companion object {
        fun build(a: Activity, title: String) = NvDialog(a, title)

        // ¿La pantalla es de la interfaz de TV? (las de `tv/`, Familia de la TV y el reproductor en modo TV)
        fun isTvUi(a: Activity): Boolean {
            val n = a.javaClass.name
            if (n.contains(".tv.") || n.endsWith("TvActivity")) return true
            if (a is PlayerActivity) return PlayerOptions.tvUi(a) == true
            return false
        }
    }
}

// Cuadros abiertos encima de una pantalla (este y el selector de temporada): el reproductor los cierra al pasar a la
// ventana flotante, donde solo va el video. Referencias débiles: no dejan viva ninguna pantalla
private val openDialogs = ArrayList<java.lang.ref.WeakReference<Dialog>>()
fun trackDialog(a: Activity, d: Dialog) {
    d.setOwnerActivity(a)
    openDialogs.removeAll { it.get()?.isShowing != true }
    openDialogs.add(java.lang.ref.WeakReference(d))
}
fun dismissOpenDialogs(a: Activity) {
    openDialogs.mapNotNull { it.get() }.filter { it.isShowing && it.ownerActivity === a }.forEach { runCatching { it.dismiss() } }
    openDialogs.removeAll { it.get()?.isShowing != true }
}
