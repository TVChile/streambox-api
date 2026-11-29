package dev.tvchile.app

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bumptech.glide.Glide

/**
 * Fin de capítulo como Netflix (1.9.231, pedido del usuario). En los créditos aparece abajo a la derecha una tarjeta
 * con la imagen del capítulo siguiente, «SIGUIENTE EPISODIO», su número y nombre, y dos botones: «▶ Siguiente
 * episodio» (se va llenando de blanco hasta que parte solo) y «Ver créditos» (cierra la tarjeta). La imagen es la de
 * la ficha (ya viene en el play: 0 peticiones a la API; ~60 KB). La arma y la maneja PlayerActivity.
 */
class NextCard(private val a: Activity, root: ViewGroup) {
    private fun dp(v: Float) = (v * a.resources.displayMetrics.density)
    private fun dp(v: Int) = dp(v.toFloat()).toInt()

    private val thumb = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
        background = GradientDrawable().apply { cornerRadius = dp(8f); setColor(0xFF22262C.toInt()) } }
    private val label = TextView(a).apply { text = "SIGUIENTE EPISODIO"; textSize = 13f; letterSpacing = 0.12f; setTextColor(0xFFC8C8CC.toInt()); setTypeface(typeface, Typeface.BOLD) }
    private val title = TextView(a).apply { textSize = 18f; setTextColor(0xFFFFFFFF.toInt()); setTypeface(typeface, Typeface.BOLD); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val fill = ClipDrawable(GradientDrawable().apply { cornerRadius = dp(24f); setColor(0xFFFFFFFF.toInt()) }, Gravity.START, ClipDrawable.HORIZONTAL)
    private val playBg = LayerDrawable(arrayOf(GradientDrawable().apply { cornerRadius = dp(24f); setColor(0xB3FFFFFF.toInt()) }, fill))

    /** «▶ Siguiente episodio»: se llena de blanco hasta que parte. */
    val play = TextView(a).apply {
        text = "Siguiente episodio"; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFF000000.toInt())
        gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = playBg
        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_play, 0, 0, 0); compoundDrawablePadding = dp(8)
        compoundDrawableTintList = android.content.res.ColorStateList.valueOf(0xFF000000.toInt())
        setPadding(dp(18), 0, dp(20), 0)
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    }
    /** «Ver créditos»: cierra la tarjeta y sigue el capítulo. */
    val credits = TextView(a).apply {
        text = "Ver créditos"; textSize = 16f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
        isFocusable = true; isClickable = true; setPadding(dp(18), 0, dp(18), 0)
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    }

    private val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }

    val view = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = GradientDrawable().apply { cornerRadius = dp(14f); setColor(0xE6101216.toInt()) }
        addView(thumb)
        addView(label, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
        addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        buttons.addView(play, LinearLayout.LayoutParams(-2, dp(46)))
        buttons.addView(credits, LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(10) })
        addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
    }

    init {
        root.addView(view, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { marginEnd = dp(32); bottomMargin = dp(40) })
        val paint = View.OnFocusChangeListener { _, _ -> paint() }
        play.onFocusChangeListener = paint; credits.onFocusChangeListener = paint
        paint()
    }

    val shown get() = view.visibility == View.VISIBLE
    val creditsFocused get() = credits.isFocused

    /** Muestra la tarjeta con el capítulo siguiente. [w]: ancho de la imagen (el resto se ajusta). */
    fun show(thumbUrl: String?, line: String, fallback: String? = null) {
        // La imagen tan ancha como los botones (o el 24 % de la pantalla, lo que sea mayor)
        setPlayText("Siguiente episodio")
        buttons.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = maxOf((a.window.decorView.width.takeIf { it > 0 } ?: a.resources.displayMetrics.widthPixels) * 0.24f, buttons.measuredWidth.toFloat())
        thumb.layoutParams = LinearLayout.LayoutParams(w.toInt(), (w * 9 / 16).toInt())
        title.maxWidth = w.toInt()
        if (!thumbUrl.isNullOrEmpty()) { thumb.visibility = View.VISIBLE; Glide.with(a).load(thumbUrl).centerCrop().let { r -> fallback?.let { f -> r.error(Glide.with(a).load(f).centerCrop()) } ?: r }.into(thumb) } else thumb.visibility = View.GONE
        title.text = line
        setPlayText("Siguiente episodio")
        setFill(0f)
        if (!shown) {
            view.alpha = 0f; view.translationY = dp(24f); view.visibility = View.VISIBLE
            view.animate().alpha(1f).translationY(0f).setDuration(260).withLayer().start()
        }
    }

    fun hide() { view.animate().cancel(); view.visibility = View.GONE }
    fun setPlayText(t: String) { play.text = t }
    fun setPrompt(t: String) { label.text = t.uppercase() }
    fun resetLabel() { label.text = "SIGUIENTE EPISODIO" }

    /** Cuánto se llenó el botón (0 a 1). */
    fun setFill(f: Float) { fill.level = (f.coerceIn(0f, 1f) * 10000).toInt() }

    fun focusPlay() = play.requestFocus()
    /** Izquierda/derecha entre los dos botones. */
    fun move(right: Boolean) { (if (right) credits else play).requestFocus() }

    private fun paint() {
        credits.background = GradientDrawable().apply { cornerRadius = dp(24f); setColor(if (credits.isFocused) 0xFFFFFFFF.toInt() else 0x33FFFFFF) }
        credits.setTextColor(if (credits.isFocused) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        // El de seguir, con anillo cuando tiene el foco (se ve de lejos)
        play.foreground = if (play.isFocused) GradientDrawable().apply { cornerRadius = dp(24f); setStroke(dp(3), 0xFF1E88E5.toInt()) } else null
    }
}
