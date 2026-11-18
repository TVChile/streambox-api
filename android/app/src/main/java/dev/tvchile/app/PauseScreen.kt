package dev.tvchile.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// Pantalla de pausa estilo Netflix, en grande (1.9.211, pedido del usuario 18-11: eligió la demo «Pausa A · Netflix»
// y la quiso más grande; la 1.ª versión le quedó «muy grande» y se achicó un poco). Si el video queda en pausa 5 s sin tocar nada, los controles se van, la imagen se oscurece
// hacia la izquierda y aparece «Estás viendo», el logo del título (o su nombre), el episodio, la primera frase
// del resumen (el entero le pareció mucho) y el año ·
// duración · cuánto queda; abajo a la derecha, «En pausa». Cualquier tecla la quita (play/pausa u OK siguen el video).
// 0 peticiones: el logo sale del caché de la ficha y el resumen viene en el pedido.
object PauseScreen {
    class Info(val logo: Bitmap?, val name: String, val episode: String?, val meta: String?, val overview: String? = null)

    private val END = Regex("[.!?…](?=\\s|$)")
    private val ABBR = Regex("(?i)(?:^|\\s)(?:sr|sra|srta|dr|dra|st|mr|mrs|ms|vs|etc|jr)$")

    /**
     * La primera frase del resumen (pedido del usuario: «¿existe una descripción corta?» → «sí, agrégala»): corta en
     * el primer fin de oración (no en «Sr.», «Dr.», «2.5»). Si la frase pasa de 150 letras, no se muestra nada.
     */
    fun firstSentence(full: String?): String? {
        val t = full?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        for (m in END.findAll(t)) {
            val end = m.range.first
            if (end < 12) continue
            if (m.value == "." && ABBR.containsMatchIn(t.substring(0, end))) continue
            return t.substring(0, end + 1).takeIf { it.length <= 150 }
        }
        return t.takeIf { it.length <= 150 }
    }

    fun show(a: Activity, root: ViewGroup, info: Info): View {
        fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
        val wide = a.resources.displayMetrics.widthPixels > dp(700)
        val frame = FrameLayout(a).apply { tag = "pauseScreen" }
        // Oscuro a la izquierda (donde va el texto), casi nada a la derecha
        frame.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(235, 0, 0, 0), Color.argb(170, 0, 0, 0), Color.argb(40, 0, 0, 0)))
        }, FrameLayout.LayoutParams(-1, -1))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun text(s: String, sp: Float, color: Int, bold: Boolean = false, lines: Int = 2) = TextView(a).apply {
            text = s; textSize = sp; setTextColor(color); maxLines = lines; ellipsize = android.text.TextUtils.TruncateAt.END
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setShadowLayer(dp(4).toFloat(), 0f, 0f, Color.argb(160, 0, 0, 0)); setLineSpacing(0f, 1.18f)
        }
        col.addView(text("Estás viendo", if (wide) 19f else 16f, Color.parseColor("#C8C8CC")),
            LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(16) })
        if (info.logo != null) col.addView(ImageView(a).apply {
            setImageBitmap(runCatching { dev.tvchile.app.tv.trimTransparent(info.logo) }.getOrDefault(info.logo)); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_START
        }, LinearLayout.LayoutParams(-2, dp(if (wide) 96 else 70)).apply { bottomMargin = dp(20) })
        else col.addView(text(info.name, if (wide) 38f else 28f, Color.WHITE, bold = true),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })
        info.episode?.let { col.addView(text(it, if (wide) 26f else 20f, Color.WHITE, bold = true, lines = 1),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }) }
        firstSentence(info.overview)?.let { col.addView(text(it, if (wide) 19f else 16f, Color.parseColor("#E6E6EA"), lines = 2),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }) }
        info.meta?.let { col.addView(text(it, if (wide) 17f else 15f, Color.parseColor("#C8C8CC"), lines = 1)) }
        frame.addView(col, FrameLayout.LayoutParams(if (wide) (a.resources.displayMetrics.widthPixels * 0.48f).toInt() else -1, -2).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            marginStart = dp(if (wide) 72 else 24); marginEnd = dp(24)
        })
        frame.addView(text("En pausa", if (wide) 22f else 18f, Color.parseColor("#E6E6EA"), lines = 1).apply { letterSpacing = 0.04f },
            FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.BOTTOM or Gravity.END; marginEnd = dp(if (wide) 64 else 24); bottomMargin = dp(if (wide) 48 else 24) })
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))
        frame.alpha = 0f; frame.animate().alpha(1f).setDuration(600).start()
        return frame
    }
}
