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
    private var radius = dp(24f)
    private val fillShape = GradientDrawable().apply { cornerRadius = dp(24f); setColor(0xFFFFFFFF.toInt()) }
    private val baseShape = GradientDrawable().apply { cornerRadius = dp(24f); setColor(0xB3FFFFFF.toInt()) }
    private val fill = ClipDrawable(fillShape, Gravity.START, ClipDrawable.HORIZONTAL)
    private val playBg = LayerDrawable(arrayOf(baseShape, fill))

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
        // 15-12 (el usuario con foto de un celular acostado: «se ve mal en celular»): la tarjeta con la imagen medía más que
        // el alto de la pantalla (los botones quedaban cortados abajo) y dejaba ver los créditos por detrás. Si no cabe
        // holgada (celular, o celular en modo TV), va como Netflix en el celular: sin tarjeta ni imagen, abajo a la derecha
        // solo el capítulo y los dos botones
        val screenH = a.window.decorView.height.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
        compact(w * 9 / 16 + dp(150) > screenH * 0.7f)
        buttons.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        thumb.layoutParams = LinearLayout.LayoutParams(w.toInt(), (w * 9 / 16).toInt())
        title.maxWidth = if (isCompact) buttons.measuredWidth.coerceAtLeast(dp(220)) else w.toInt()
        if (isCompact) { Glide.with(a).clear(thumb); thumb.visibility = View.GONE }
        else if (!thumbUrl.isNullOrEmpty()) { thumb.visibility = View.VISIBLE; Glide.with(a).load(thumbUrl).centerCrop().let { r -> fallback?.let { f -> r.error(Glide.with(a).load(f).centerCrop()) } ?: r }.into(thumb) } else thumb.visibility = View.GONE
        title.text = line
        setPlayText("Siguiente episodio")
        setFill(0f)
        if (!shown) {
            view.alpha = 0f; view.translationY = dp(24f); view.visibility = View.VISIBLE
            view.animate().alpha(1f).translationY(0f).setDuration(260).withLayer().start()
        }
    }

    private var isCompact = false
    private val cardBg = view.background
    private fun compact(on: Boolean) {
        if (on == isCompact) return
        isCompact = on
        view.background = if (on) null else cardBg
        view.gravity = if (on) Gravity.END else Gravity.START
        view.setPadding(if (on) 0 else dp(14), if (on) 0 else dp(14), if (on) 0 else dp(14), if (on) 0 else dp(14))
        label.visibility = if (on) View.GONE else View.VISIBLE
        // Como Netflix en el celular (pedido del usuario 15-12): solo los dos botones, rectángulos con esquinas suaves;
        // «Siguiente episodio» gris claro que se llena de blanco hasta que parte
        title.visibility = if (on) View.GONE else View.VISIBLE
        radius = dp(if (on) 6f else 24f); fillShape.cornerRadius = radius; baseShape.cornerRadius = radius
        title.textSize = if (on) 15f else 18f
        title.gravity = if (on) Gravity.END else Gravity.START
        if (on) title.setShadowLayer(dp(6f), 0f, dp(1f), 0xCC000000.toInt()) else title.setShadowLayer(0f, 0f, 0f, 0)
        (title.layoutParams as LinearLayout.LayoutParams).width = if (on) -2 else -1
        (buttons.layoutParams as LinearLayout.LayoutParams).topMargin = dp(if (on) 10 else 14)
        for (b in listOf(play, credits)) { b.layoutParams = (b.layoutParams as LinearLayout.LayoutParams).apply { height = dp(if (on) 40 else 46) }; b.textSize = if (on) 15f else 16f }
        // «Ver créditos» primero y «Siguiente episodio» a la derecha, como Netflix en el celular
        buttons.removeAllViews()
        if (on) { buttons.addView(credits, LinearLayout.LayoutParams(-2, dp(40))); buttons.addView(play, LinearLayout.LayoutParams(-2, dp(40)).apply { marginStart = dp(10) }) }
        else { buttons.addView(play, LinearLayout.LayoutParams(-2, dp(46))); buttons.addView(credits, LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(10) }) }
        (view.layoutParams as? FrameLayout.LayoutParams)?.let { it.marginEnd = dp(if (on) 24 else 32); it.bottomMargin = dp(if (on) 28 else 40); view.layoutParams = it }
        paint()
    }

    fun hide() { view.animate().cancel(); view.visibility = View.GONE }
    fun setPlayText(t: String) { play.text = t }
    // «¿Sigues viendo?» se ve también en la versión compacta del celular (ahí la etiqueta va escondida)
    fun setPrompt(t: String) { label.text = t.uppercase(); label.visibility = View.VISIBLE; if (isCompact) label.setShadowLayer(dp(6f), 0f, dp(1f), 0xCC000000.toInt()) }
    fun resetLabel() { label.text = "SIGUIENTE EPISODIO"; if (isCompact) label.visibility = View.GONE }

    /** Cuánto se llenó el botón (0 a 1). */
    fun setFill(f: Float) { fill.level = (f.coerceIn(0f, 1f) * 10000).toInt() }

    fun focusPlay() = play.requestFocus()
    /** Izquierda/derecha entre los dos botones. */
    fun move(right: Boolean) { (if (right != isCompact) credits else play).requestFocus() } // compacta: «Ver créditos» va a la izquierda

    private fun paint() {
        credits.background = GradientDrawable().apply {
            cornerRadius = radius; setColor(if (credits.isFocused) 0xFFFFFFFF.toInt() else if (isCompact) 0x8C2B2B2B.toInt() else 0x33FFFFFF)
        }
        credits.setTextColor(if (credits.isFocused) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        // El de seguir, con anillo cuando tiene el foco (se ve de lejos)
        play.foreground = if (play.isFocused) GradientDrawable().apply { cornerRadius = radius; setStroke(dp(3), 0xFF1E88E5.toInt()) } else null
    }
}
