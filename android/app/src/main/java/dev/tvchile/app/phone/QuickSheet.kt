package dev.tvchile.app.phone

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import dev.tvchile.app.R
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.CatalogUi
import dev.tvchile.app.tv.ContinueWatching
import dev.tvchile.app.tv.MyList
import dev.tvchile.app.tv.OverviewFit
import dev.tvchile.app.tv.PlayLauncher
import kotlinx.coroutines.launch

/**
 * Hoja rápida de un título en el celular, como Netflix (30-12, pedido del usuario: «haz lo más parecido a Netflix, no solo
 * en diseño sino de experiencia»): manteniendo el dedo en una carátula (inicio, búsqueda, Mi lista, Similares) sube desde
 * abajo con la carátula, el nombre, los datos, la sinopsis, «Reproducir», «Mi lista» e «Información». Se cierra
 * arrastrándola hacia abajo, tocando fuera, con la X o con Atrás.
 * Consumo: 0 peticiones si la ficha ya estaba guardada; si no, la misma que se pediría al abrirla (1 pedido).
 */
class QuickSheet private constructor(private val a: ComponentActivity, private val card: Card, private val changed: () -> Unit) {
    private val root = FrameLayout(a)
    private val scrim = View(a)
    private val sheet = Sheet(a)
    private var gone = false
    private var details: Api.Details? = Api.detailsCached(card.type, card.id)
    private val back = object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { close() } }

    private lateinit var name: TextView
    private lateinit var meta: TextView
    private lateinit var text: TextView
    private lateinit var playText: TextView

    /** La hoja se arrastra hacia abajo desde cualquier parte; un toque sigue siendo un toque (los botones). */
    private inner class Sheet(ctx: Context) : LinearLayout(ctx) {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var y0 = 0f
        private var dragging = false
        private var speed: VelocityTracker? = null
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { y0 = e.rawY; dragging = false }
            if (e.actionMasked == MotionEvent.ACTION_MOVE && e.rawY - y0 > slop) { dragging = true; y0 = e.rawY; return true }
            return false
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val v = speed ?: VelocityTracker.obtain().also { speed = it }
            v.addMovement(MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) })
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> y0 = e.rawY
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && e.rawY - y0 > slop) { dragging = true; y0 = e.rawY }
                    if (dragging) { translationY = (e.rawY - y0).coerceAtLeast(0f); scrim.alpha = 1f - translationY / height.coerceAtLeast(1) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.computeCurrentVelocity(1000)
                    if (dragging && (translationY > height * 0.3f || v.yVelocity > a.dp(900))) close()
                    else { animate().translationY(0f).setDuration(200).setInterpolator(EASE).start(); scrim.animate().alpha(1f).setDuration(200).start() }
                    v.recycle(); speed = null; dragging = false
                }
            }
            return true
        }
    }

    private fun label(size: Float, color: Int, bold: Boolean = false, lines: Int = 1) = TextView(a).apply {
        textSize = size; setTextColor(color); maxLines = lines; includeFontPadding = false; if (bold) setTypeface(typeface, Typeface.BOLD)
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun build() {
        val content = a.findViewById<ViewGroup>(android.R.id.content)
        root.isClickable = true
        scrim.setBackgroundColor(0xB3000000.toInt()); scrim.setOnClickListener { close() }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        val r = a.dp(16).toFloat(); val pad = a.dp(16)
        sheet.orientation = LinearLayout.VERTICAL
        sheet.background = GradientDrawable().apply { setColor(0xFF1B1E23.toInt()); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        sheet.setPadding(pad, a.dp(10), pad, a.dp(18))
        // En una tablet o acostado no ocupa todo el ancho
        val w = minOf(a.resources.displayMetrics.widthPixels, a.dp(560))
        root.addView(sheet, FrameLayout.LayoutParams(w, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        sheet.addView(View(a).apply { background = GradientDrawable().apply { setColor(0xFF5A5D64.toInt()); cornerRadius = a.dp(2).toFloat() } },
            LinearLayout.LayoutParams(a.dp(40), a.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(14) })

        // Carátula a la izquierda; nombre, datos y sinopsis a la derecha
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val pw = a.dp(104); val ph = pw * 3 / 2
        val art = ImageView(a).apply {
            background = GradientDrawable().apply { setColor(0xFF22262C.toInt()); cornerRadius = a.dp(8).toFloat() }; clipToOutline = true; scaleType = ImageView.ScaleType.CENTER_CROP
        }
        art.loadFade(posterFit(card.image, ph), posterFit(card.alt, ph), null, pw, ph)
        head.addView(art, LinearLayout.LayoutParams(pw, ph))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        name = label(20f, Color.WHITE, bold = true, lines = 2)
        top.addView(name, LinearLayout.LayoutParams(0, -2, 1f).apply { topMargin = a.dp(4) })
        top.addView(ImageView(a).apply {
            setImageResource(R.drawable.ic_close); setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8)); contentDescription = "Cerrar"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF33373E.toInt()) }
            setColorFilter(Color.WHITE); setOnClickListener { close() }; pressable()
        }, LinearLayout.LayoutParams(a.dp(34), a.dp(34)).apply { leftMargin = a.dp(10) })
        col.addView(top)
        meta = label(15f, Color.WHITE)
        col.addView(meta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(8) })
        text = label(15f, 0xFFD6D6DA.toInt(), lines = LINES).apply { setLineSpacing(0f, 1.18f) }
        col.addView(text, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(8) })
        head.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = a.dp(14) })
        sheet.addView(head)

        // Reproducir (blanco, a todo el ancho) y debajo «Mi lista» e «Información»
        val play = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setBackgroundResource(R.drawable.pm_btn_white_rect); isClickable = true; pressable()
            setOnClickListener { play() }
        }
        play.addView(ImageView(a).apply { setImageResource(R.drawable.ic_play); drawable.mutate().setTint(Color.BLACK) }, LinearLayout.LayoutParams(a.dp(26), a.dp(26)))
        playText = label(17f, Color.BLACK, bold = true)
        play.addView(playText, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = a.dp(6) })
        sheet.addView(play, LinearLayout.LayoutParams(-1, a.dp(48)).apply { topMargin = a.dp(18) })

        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun action(icon: Int, t: String, act: (ImageView) -> Unit) {
            val v = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true; contentDescription = t; pressable() }
            val iv = ImageView(a).apply { setImageResource(icon); setColorFilter(Color.WHITE) }
            v.addView(iv, LinearLayout.LayoutParams(a.dp(28), a.dp(28)))
            v.addView(label(14f, 0xFFE6E6EA.toInt()).apply { text = t }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = a.dp(5) })
            v.setOnClickListener { act(iv) }
            row.addView(v, LinearLayout.LayoutParams(0, a.dp(64), 1f))
        }
        action(if (MyList.has(a, card.id)) R.drawable.ic_check else R.drawable.ic_add, "Mi lista") { iv ->
            val on = MyList.toggle(a, Api.Item(card.id, card.type, card.title, card.year, card.alt ?: card.image))
            iv.setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_add)
            iv.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            changed()
        }
        action(R.drawable.ic_info, if (card.type == "series") "Episodios e info" else "Información") { close(); openDetail() }
        sheet.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(14) })

        fill(w - 2 * pad - pw - a.dp(14))
        content.addView(root, FrameLayout.LayoutParams(-1, -1))
        a.onBackPressedDispatcher.addCallback(back)

        // Sube desde abajo
        scrim.alpha = 0f
        sheet.translationY = a.resources.displayMetrics.heightPixels * 0.5f
        sheet.animate().translationY(0f).setDuration(300).setInterpolator(EASE).start()
        scrim.animate().alpha(1f).setDuration(220).start()

        if (details == null) a.lifecycleScope.launch {
            val d = runCatching { Api.details(card.type, card.id) }.getOrNull() ?: return@launch
            if (!gone) { details = d; fill(w - 2 * pad - pw - a.dp(14)) }
        }
        // El video se empieza a preparar ya: «Reproducir» parte al instante (como al abrir la ficha; nunca Nuve+)
        PlayLauncher.prepareQuick(a, card.type, card.id, precache = false)
    }

    private fun fill(width: Int) {
        val d = details
        name.text = d?.title?.takeIf { it.isNotBlank() } ?: card.title
        meta.text = if (d != null) CatalogUi.badges(d) else CatalogUi.meta(card.type, card.year, null).let { if (it.isEmpty()) CatalogUi.kind(card.type) else it }
        text.text = OverviewFit.fit(d?.overview, text.paint, width, LINES)
        text.visibility = if (text.text.isEmpty()) View.GONE else View.VISIBLE
        val cw = ContinueWatching.load(a).firstOrNull { it.optString("id") == card.id }
        playText.text = when { cw == null -> "Reproducir"; card.type == "series" -> "Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}"; else -> "Continuar" }
    }

    private fun play() {
        close()
        val act = a
        act.lifecycleScope.launch {
            val d = details ?: runCatching { Api.details(card.type, card.id) }.getOrNull()
            if (act.isFinishing || act.isDestroyed) return@launch
            if (d == null || !PlayLauncher.playBest(act, d)) openDetail()
        }
    }

    private fun openDetail() { a.startActivity(Intent(a, PhoneDetailActivity::class.java).putExtra("type", card.type).putExtra("id", card.id)) }

    fun close() {
        if (gone) return
        gone = true
        if (current?.get() === this) current = null
        back.remove()
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(200).setInterpolator(android.view.animation.AccelerateInterpolator(1.2f)).start()
        scrim.animate().alpha(0f).setDuration(200).withEndAction { (root.parent as? ViewGroup)?.removeView(root) }.start()
    }

    companion object {
        private const val LINES = 5
        private val EASE = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        // Débil: una pantalla cerrada con la hoja abierta no queda viva por esto (FugasTest)
        private var current: java.lang.ref.WeakReference<QuickSheet>? = null

        fun open(a: ComponentActivity, card: Card, changed: () -> Unit = {}) {
            if (card.id.isEmpty() || card.id.startsWith("?") || a.isFinishing || a.isDestroyed) return
            current?.get()?.close()
            current = java.lang.ref.WeakReference(QuickSheet(a, card, changed).also { it.build() })
        }
    }
}
