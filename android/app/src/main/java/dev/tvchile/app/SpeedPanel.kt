package dev.tvchile.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Velocidad del video, de 0,5x a 2x (1.9.513, demos elegidas por el usuario 27-12: «en celular la F y en TV algo como G»;
 * el cuadro gris con la lista no le gustó). Va encima del video, sin ventana:
 *  - Celular: la velocidad en grande al centro con − y + a los lados (cambia al momento, el video sigue); X o tocar
 *    fuera cierra.
 *  - TV: seis tarjetas; izquierda/derecha marcan (blanca), OK la pone y cierra, Atrás cierra. La que está puesta, si no
 *    es la marcada, lleva el borde azul.
 * Las medidas son las de las demos, llevadas al tamaño real de la pantalla (igual en cualquier celular o TV).
 */
@SuppressLint("ViewConstructor")
class SpeedPanel(ctx: Context, private val tv: Boolean, w: Int, h: Int, start: Float,
                 private val onSpeed: (Float) -> Unit, private val onClose: () -> Unit) : FrameLayout(ctx) {
    private val list = PlayerOptions.SPEEDS
    private val s = if (tv) minOf(w / 1000f, h / 563f) else minOf(w / 520f, h / 450f)
    private var chosen = list.indexOf(start).let { if (it < 0) list.indexOf(1f) else it }
    internal var at = chosen; private set
    private fun u(v: Number) = Math.round(v.toFloat() * s)

    private val cards = ArrayList<LinearLayout>()
    private var number: TextView? = null
    private var minus: View? = null
    private var plus: View? = null
    private val marks = ArrayList<View>()

    init {
        tag = TAG; isClickable = true
        if (tv) buildTv() else buildPhone()
        paint()
    }

    private fun label(t: String, size: Number, bold: Boolean, color: Int = -1) = TextView(context).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat() * s); setTextColor(color); includeFontPadding = false
        gravity = Gravity.CENTER; maxLines = 1; if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun shape(color: Int, radius: Number, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat() * s; if (stroke != 0) setStroke(u(3), stroke)
    }

    // ---------- Celular: número grande con − y + ----------
    private fun buildPhone() {
        setBackgroundColor(0xB8000000.toInt())
        setOnClickListener { onClose() } // tocar fuera
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true; setPadding(u(8), u(14), u(8), u(14)) }
        box.addView(label("Velocidad", 18, true, 0xFFD0D0D5.toInt()))
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        fun round(sign: String, desc: String, d: Int) = label(sign, 38, false).apply {
            background = shape(0x33FFFFFF, 999); contentDescription = desc
            setOnClickListener { step(d) }
        }
        minus = round("−", "Más lento", -1); plus = round("+", "Más rápido", 1)
        number = label("", 88, true).apply { letterSpacing = -0.03f }
        row.addView(minus, LinearLayout.LayoutParams(u(64), u(64)))
        row.addView(number, LinearLayout.LayoutParams(u(300), -2))
        row.addView(plus, LinearLayout.LayoutParams(u(64), u(64)))
        box.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = u(14); bottomMargin = u(12) })
        // Rayitas: cuánto se lleva; tocar una va directo a esa velocidad
        val line = LinearLayout(context)
        for (i in list.indices) {
            val m = View(context); marks.add(m)
            val hit = FrameLayout(context).apply {
                contentDescription = PlayerOptions.speedName(list[i])
                addView(m, LayoutParams(u(34), u(4), Gravity.CENTER)); setOnClickListener { step(i - at) }
            }
            line.addView(hit, LinearLayout.LayoutParams(u(41), u(40)))
        }
        box.addView(line, LinearLayout.LayoutParams(-2, -2))
        addView(box, LayoutParams(-2, -2, Gravity.CENTER))
        val d = resources.displayMetrics.density
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_close); contentDescription = "Cerrar"; scaleType = ImageView.ScaleType.FIT_CENTER
            val p = (12 * d).toInt(); setPadding(p, p, p, p); setOnClickListener { onClose() }
        }, LayoutParams((52 * d).toInt(), (52 * d).toInt(), Gravity.TOP or Gravity.END).apply { topMargin = (14 * d).toInt(); marginEnd = (24 * d).toInt() })
    }

    // ---------- TV: tarjetas ----------
    private fun buildTv() {
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xF5000000.toInt(), 0xCC000000.toInt(), 0x99000000.toInt()))
        addView(label("Velocidad", 30, true), LayoutParams(-2, -2).apply { leftMargin = u(56); topMargin = u(54) })
        val row = LinearLayout(context)
        list.forEachIndexed { i, v ->
            val c = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true
                contentDescription = PlayerOptions.speedName(v)
                addView(label(PlayerOptions.speedShort(v), 37, true))
                addView(label(NAMES[i], 18, false), LinearLayout.LayoutParams(-2, -2).apply { topMargin = u(8) })
                setOnClickListener { at = i; ok() } // con el dedo (celular en modo TV)
            }
            cards.add(c)
            row.addView(c, LinearLayout.LayoutParams(u(134), u(126)).apply { if (i > 0) marginStart = u(16) })
        }
        addView(row, LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun paint() {
        cards.forEachIndexed { i, c ->
            val on = i == at
            c.background = shape(if (on) -1 else 0x24FFFFFF, 12, if (i == chosen && !on) 0xFF1E88E5.toInt() else 0)
            (c.getChildAt(0) as TextView).setTextColor(if (on) 0xFF000000.toInt() else -1)
            (c.getChildAt(1) as TextView).setTextColor(if (on) 0xFF3A3A3E.toInt() else 0xFFC8C8CC.toInt())
        }
        number?.text = PlayerOptions.speedShort(list[at])
        marks.forEachIndexed { i, m -> m.background = shape(if (i <= at) 0xFF1E88E5.toInt() else 0xFF77777C.toInt(), 2) }
        minus?.alpha = if (at == 0) 0.35f else 1f
        plus?.alpha = if (at == list.lastIndex) 0.35f else 1f
    }

    /** Un paso a los lados. En el celular la velocidad cambia al momento; en la TV, al apretar OK. */
    private fun step(d: Int) {
        val to = (at + d).coerceIn(0, list.lastIndex)
        if (to == at) return
        at = to
        if (!tv) { chosen = at; onSpeed(list[at]) }
        paint()
    }
    private fun ok() {
        if (chosen != at) { chosen = at; onSpeed(list[at]) }
        onClose()
    }

    /** Teclas del control (o de un teclado): las maneja todas menos Atrás, volumen y play/pausa. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) step(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) step(1)
            // Solo un OK apretado aquí: el que abrió el panel (o mantenido) no cuenta
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (down && e.repeatCount == 0) ok()
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {}
            else -> return false
        }
        return true
    }

    companion object {
        const val TAG = "speedPanel"
        private val NAMES = listOf("Muy lenta", "Lenta", "Normal", "Un poco más", "Rápida", "El doble")
        fun of(root: ViewGroup) = root.findViewWithTag<SpeedPanel>(TAG)
    }
}
