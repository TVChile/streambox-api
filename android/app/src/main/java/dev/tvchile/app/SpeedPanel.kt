package dev.tvchile.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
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
 *  - TV (1.9.515, demo «5A»; las seis tarjetas de la 1.9.513 no le gustaron): el número grande al centro con la velocidad
 *    anterior y la siguiente en gris a los lados y rayitas azules debajo; izquierda/derecha cambian al momento; OK o Atrás
 *    cierran.
 * Las medidas son las de las demos, llevadas al tamaño real de la pantalla (igual en cualquier celular o TV).
 */
@SuppressLint("ViewConstructor")
class SpeedPanel(ctx: Context, private val tv: Boolean, w: Int, h: Int, start: Float,
                 private val onSpeed: (Float) -> Unit, private val onClose: () -> Unit) : FrameLayout(ctx) {
    private val list = PlayerOptions.SPEEDS
    private val s = if (tv) minOf(w / 1000f, h / 563f) else minOf(w / 520f, h / 450f)
    internal var at = list.indexOf(start).let { if (it < 0) list.indexOf(1f) else it }; private set
    private fun u(v: Number) = Math.round(v.toFloat() * s)

    private var prev: TextView? = null
    private var next: TextView? = null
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
    private fun shape(color: Int, radius: Number) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() * s }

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

    // ---------- TV: el número grande, con la velocidad anterior y la siguiente en gris a los lados ----------
    private fun buildTv() {
        setBackgroundColor(0x99000000.toInt())
        setOnClickListener { onClose() } // con el dedo (celular en modo TV): tocar fuera
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true }
        box.addView(label("Velocidad", 20, true, 0xFFD6D6DA.toInt()))
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val grey = 0xFF9A9AA1.toInt()
        prev = label("", 46, true, grey).apply { gravity = Gravity.END; contentDescription = "Más lento"; setOnClickListener { step(-1) } }
        next = label("", 46, true, grey).apply { gravity = Gravity.START; contentDescription = "Más rápido"; setOnClickListener { step(1) } }
        number = label("", 116, true).apply { letterSpacing = -0.03f }
        row.addView(prev, LinearLayout.LayoutParams(u(160), -2))
        row.addView(number, LinearLayout.LayoutParams(u(380), -2))
        row.addView(next, LinearLayout.LayoutParams(u(160), -2))
        box.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = u(22); bottomMargin = u(24) })
        val line = LinearLayout(context)
        for (i in list.indices) line.addView(View(context).also { marks.add(it) }, LinearLayout.LayoutParams(u(44), u(5)).apply { if (i > 0) marginStart = u(8) })
        box.addView(line, LinearLayout.LayoutParams(-2, -2))
        addView(box, LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun paint() {
        val now = PlayerOptions.speedShort(list[at])
        // En la TV la «x» va más chica y gris (el número es lo que se lee de lejos)
        number?.text = if (!tv) now else SpannableString(now).apply {
            setSpan(RelativeSizeSpan(0.55f), now.length - 1, now.length, 0); setSpan(ForegroundColorSpan(0xFFD0D0D5.toInt()), now.length - 1, now.length, 0)
        }
        prev?.text = list.getOrNull(at - 1)?.let { PlayerOptions.speedShort(it) } ?: ""
        next?.text = list.getOrNull(at + 1)?.let { PlayerOptions.speedShort(it) } ?: ""
        marks.forEachIndexed { i, m -> m.background = shape(if (i <= at) 0xFF1E88E5.toInt() else 0xFF77777C.toInt(), 2) }
        minus?.alpha = if (at == 0) 0.35f else 1f
        plus?.alpha = if (at == list.lastIndex) 0.35f else 1f
    }

    /** Un paso a los lados: la velocidad cambia al momento (el video sigue detrás). */
    private fun step(d: Int) {
        val to = (at + d).coerceIn(0, list.lastIndex)
        if (to == at) return
        at = to
        onSpeed(list[at])
        paint()
    }

    /** Teclas del control (o de un teclado): las maneja todas menos Atrás, volumen y play/pausa. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) step(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) step(1)
            // Solo un OK apretado aquí: el que abrió el panel (o mantenido) no cuenta
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (down && e.repeatCount == 0) onClose()
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {}
            else -> return false
        }
        return true
    }

    companion object {
        const val TAG = "speedPanel"
        fun of(root: ViewGroup) = root.findViewWithTag<SpeedPanel>(TAG)
    }
}
