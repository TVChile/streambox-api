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
// duración · cuánto queda. Cualquier tecla la quita (play/pausa u OK siguen el video).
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
        val dm = a.resources.displayMetrics
        fun dp(v: Int) = (v * dm.density).toInt()
        val wide = dm.widthPixels > dp(700)
        // Pantallas bajas (celular acostado en modo TV, ~340 dp de alto): todo un 20 % más chico, para que no tape
        val k = (dm.heightPixels / dm.density / 540f).coerceIn(0.8f, 1f)
        val frame = FrameLayout(a).apply { tag = "pauseScreen" }
        // 1.9.212 (pedido del usuario con foto: «se ve todo muy grande», nombre y resumen cortados con «…», «no le gusta
        // el En pausa»; «mejora a full el diseño»): sombra suave desde la izquierda y desde abajo, columna angosta con
        // jerarquía clara (etiqueta chica → logo contenido → TEMPORADA · EPISODIO → nombre en 2 líneas → una frase →
        // datos) y nada cortado: lo que no cabe entero no se muestra. Sin «En pausa»
        frame.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(225, 0, 0, 0), Color.argb(150, 0, 0, 0), Color.argb(0, 0, 0, 0)))
        }, FrameLayout.LayoutParams((dm.widthPixels * 0.72f).toInt(), -1))
        frame.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(140, 0, 0, 0), Color.argb(0, 0, 0, 0)))
        }, FrameLayout.LayoutParams(-1, (dm.heightPixels * 0.35f).toInt()).apply { gravity = Gravity.BOTTOM })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun text(s: String, sp: Float, color: Int, bold: Boolean = false, lines: Int = 1) = TextView(a).apply {
            text = s; textSize = sp * k; setTextColor(color); maxLines = lines; ellipsize = android.text.TextUtils.TruncateAt.END
            if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setShadowLayer(dp(3).toFloat(), 0f, 0f, Color.argb(140, 0, 0, 0)); setLineSpacing(0f, 1.15f)
        }
        fun lp(bottom: Int) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) }
        col.addView(text("ESTÁS VIENDO", 16f, Color.parseColor("#A8A8AE"), bold = true).apply { letterSpacing = 0.12f }, lp(14))
        if (info.logo != null) col.addView(ImageView(a).apply {
            setImageBitmap(runCatching { dev.tvchile.app.tv.trimTransparent(info.logo) }.getOrDefault(info.logo))
            adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_START
            maxHeight = (dp(if (wide) 72 else 60) * k).toInt(); maxWidth = (dp(if (wide) 300 else 240) * k).toInt()
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(22) })
        else col.addView(text(info.name, if (wide) 30f else 26f, Color.WHITE, bold = true, lines = 2), lp(18))
        // «T1:E2 Nombre» → «TEMPORADA 1 · EPISODIO 2» + el nombre en 2 líneas como mucho
        val m = info.episode?.let { Regex("""^T(\d+):E(\d+)\s*(.*)$""").find(it.trim()) }
        if (m != null) {
            col.addView(text("TEMPORADA ${m.groupValues[1]} · EPISODIO ${m.groupValues[2]}", 16f, Color.parseColor("#4FA8F7"), bold = true)
                .apply { letterSpacing = 0.06f }, lp(6))
            m.groupValues[3].takeIf { it.isNotBlank() }?.let { col.addView(text(it, if (wide) 22f else 20f, Color.WHITE, bold = true, lines = 2), lp(10)) }
        } else info.episode?.let { col.addView(text(it, if (wide) 22f else 20f, Color.WHITE, bold = true, lines = 2), lp(10)) }
        // La primera frase del resumen, solo si cabe ENTERA en 3 líneas (si no, no se muestra: nunca con «…»)
        firstSentence(info.overview)?.let { s ->
            val d = text(s, 17f, Color.parseColor("#D8D8DC"), lines = 3)
            col.addView(d, lp(14))
            d.post { val l = d.layout; if (l != null && l.lineCount > 0 && l.getEllipsisCount(l.lineCount - 1) > 0) d.visibility = View.GONE }
        }
        info.meta?.let { col.addView(text(it, 16f, Color.parseColor("#A8A8AE"))) }
        val colW = (dm.widthPixels * 0.42f).toInt().coerceIn(dp(340), dp(540)).coerceAtMost(dm.widthPixels - dp(48))
        frame.addView(col, FrameLayout.LayoutParams(colW, -2).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            marginStart = dp(if (wide) 64 else 24)
        })
        col.translationX = -dp(20).toFloat()
        col.animate().translationX(0f).setDuration(500).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))
        frame.alpha = 0f; frame.animate().alpha(1f).setDuration(600).start()
        return frame
    }
}
