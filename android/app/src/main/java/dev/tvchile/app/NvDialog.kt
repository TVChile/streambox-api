package dev.tvchile.app

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// Cuadros de aviso con el diseño de la app (1.9.209, pedido del usuario 18-11 con foto: «estos popup con emoji son muy
// poco profesionales»; eligió la demo «A · tarjeta oscura»). Reemplaza los AlertDialog grises de Android: tarjeta oscura redondeada, título blanco en
// negrita, opciones grandes en píldoras (la enfocada en blanco con letra negra, como el resto de la TV; la elegida con
// borde azul) y botones de texto azul. Sin emojis. Sirve con el control y con el dedo.
class NvDialog private constructor(private val a: Activity, title: String) {
    private val dialog = Dialog(a)
    private val msg: TextView
    private val opts: LinearLayout
    private val btns: LinearLayout
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    init {
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(24), dp(28), dp(16))
            background = GradientDrawable().apply { setColor(Color.parseColor("#15181C")); cornerRadius = dp(18).toFloat() }
        }
        card.addView(TextView(a).apply {
            text = title; setTextColor(Color.WHITE); textSize = 22f; setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        msg = TextView(a).apply { setTextColor(Color.parseColor("#C8C8CC")); textSize = 17f; visibility = View.GONE; setLineSpacing(0f, 1.15f) }
        card.addView(msg, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        opts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        card.addView(ScrollView(a).apply { addView(opts); isVerticalScrollBarEnabled = false }, LinearLayout.LayoutParams(-1, -2).apply { weight = 1f })
        btns = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        card.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val w = a.resources.displayMetrics.widthPixels
        dialog.window?.setLayout(minOf(dp(600), w - dp(48)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun pill(fill: Int, focusedFill: Int, stroke: Int = 0): StateListDrawable = StateListDrawable().apply {
        fun d(c: Int, s: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(12).toFloat(); if (s != 0) setStroke(dp(2), s) }
        addState(intArrayOf(android.R.attr.state_focused), d(focusedFill, 0))
        // 02-12 (foto del usuario: al tocar «Grande» quedaba un bloque blanco sin letra): con el dedo, el toque es solo un
        // gris un poco más claro y la letra se ve igual; el blanco con letra negra es solo del foco del control de la TV
        addState(intArrayOf(android.R.attr.state_pressed), d(if (fill == Color.TRANSPARENT) Color.parseColor("#2A2F37") else Color.parseColor("#343A44"), stroke))
        addState(intArrayOf(), d(fill, stroke))
    }

    private fun focusText(t: TextView, normal: Int) {
        t.setOnFocusChangeListener { _, f -> t.setTextColor(if (f) Color.BLACK else normal) }
    }

    fun message(text: String) = apply { msg.text = text; msg.visibility = View.VISIBLE }

    /** Opciones en píldoras; `selected` lleva borde azul. Elegir una cierra el cuadro y llama a `pick`. */
    fun options(items: List<String>, selected: Int = -1, pick: (Int) -> Unit) = apply {
        items.forEachIndexed { i, s ->
            val sel = i == selected
            val normal = if (sel) Color.parseColor("#4FA8F7") else Color.WHITE
            opts.addView(TextView(a).apply {
                text = s; textSize = 18f; setTextColor(normal); isFocusable = true; isClickable = true
                if (sel) setTypeface(typeface, Typeface.BOLD)
                minHeight = dp(54); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(10))
                background = pill(Color.parseColor("#22262C"), Color.WHITE, if (sel) Color.parseColor("#1E88E5") else 0)
                focusText(this, normal)
                setOnClickListener { dialog.dismiss(); pick(i) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    /** Botón de texto abajo a la derecha; sin acción, solo cierra. */
    fun button(label: String, action: (() -> Unit)? = null) = apply { addButton(label, action) }

    private fun addButton(label: String, action: (() -> Unit)?): TextView {
        val blue = Color.parseColor("#4FA8F7")
        val b = TextView(a).apply {
            text = label; textSize = 17f; setTextColor(blue); setTypeface(typeface, Typeface.BOLD)
            isFocusable = true; isClickable = true; gravity = Gravity.CENTER
            minWidth = dp(110); minHeight = dp(46); setPadding(dp(18), 0, dp(18), 0)
            background = pill(Color.TRANSPARENT, Color.WHITE)
            focusText(this, blue)
            setOnClickListener { dialog.dismiss(); action?.invoke() }
        }
        btns.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        return b
    }

    /** Cambia los botones (lo usa «Buscar actualizaciones» al ofrecer «Más tarde» / «Instalar»); el foco va al último. */
    fun setButtons(vararg b: Pair<String, (() -> Unit)?>) {
        btns.removeAllViews()
        b.map { addButton(it.first, it.second) }.lastOrNull()?.requestFocus()
    }

    fun show() = apply {
        dialog.show()
        // El foco parte en la opción elegida (o la primera); sin opciones, en el último botón
        val first = (0 until opts.childCount).map { opts.getChildAt(it) }.firstOrNull { (it as TextView).typeface?.isBold == true }
            ?: opts.getChildAt(0) ?: btns.getChildAt(btns.childCount - 1)
        first?.requestFocus()
    }

    fun dismiss() = dialog.dismiss()
    val isShowing get() = dialog.isShowing

    companion object {
        fun build(a: Activity, title: String) = NvDialog(a, title)
    }
}
