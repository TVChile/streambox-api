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
     * el primer fin de oración (no en «Sr.», «Dr.», «2.5»). Si la frase pasa de 220 letras, no se muestra nada.
     */
    private val BREAK = Regex(",|\\s(?=(?:mientras|cuando|pero|aunque|porque|donde|hasta|tras|para|con|y|e|o)\\s)", RegexOption.IGNORE_CASE)

    /** La frase cortada en el último punto natural antes de `visibleEnd` (coma o antes de una conjunción), con punto final. */
    // Palabras que no pueden quedar al final de una frase cortada (1.9.218: salía «…sin darse cuenta de.»)
    private val WEAK_END = setOf("de", "del", "a", "al", "la", "el", "los", "las", "lo", "un", "una", "unos", "unas", "en", "por",
        "con", "sin", "para", "que", "y", "e", "o", "u", "ni", "se", "su", "sus", "mi", "tu", "le", "les", "como", "muy", "más", "entre", "sobre", "hacia", "desde")

    fun shorten(s: String, visibleEnd: Int): String? {
        // El último corte que deja la frase terminando en una palabra con sentido (no «de», «la», «que»…)
        val cut = BREAK.findAll(s).map { it.range.first }.filter { it in 20 until visibleEnd }.toList().asReversed().firstOrNull { c ->
            val last = s.substring(0, c).trimEnd(' ', ',', ';', ':').substringAfterLast(' ').lowercase()
            last !in WEAK_END
        } ?: return null
        return s.substring(0, cut).trimEnd(' ', ',', ';', ':') + "."
    }

    fun firstSentence(full: String?): String? {
        val t = full?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        for (m in END.findAll(t)) {
            val end = m.range.first
            if (end < 12) continue
            if (m.value == "." && ABBR.containsMatchIn(t.substring(0, end))) continue
            return t.substring(0, end + 1).takeIf { it.length <= 220 }
        }
        return t.takeIf { it.length <= 220 }
    }

    fun show(a: Activity, root: ViewGroup, info: Info): View {
        val dm = a.resources.displayMetrics
        fun dp(v: Int) = (v * dm.density).toInt()
        val wide = dm.widthPixels > dp(700)
        // 1.9.212: demo «1 · Netflix clásico» elegida por el usuario. Todo medido como en la demo (pantalla de 432 de
        // alto) y escalado al alto real: `u` = un punto de la demo. Mínimos de letra: 16 sp en TV (gente mayor), 12 en
        // pantallas bajas (celular acostado en modo TV)
        val hDp = dm.heightPixels / dm.density
        val u = hDp / 432f
        val minSp = if (hDp >= 480) 16f else 10f
        fun px(v: Float) = (v * u * dm.density).toInt()
        val frame = FrameLayout(a).apply { tag = "pauseScreen" }
        // 1.9.212 (pedido del usuario con foto: «se ve todo muy grande», nombre y resumen cortados con «…», «no le gusta
        // el En pausa»): sombra desde la izquierda, columna angosta y nada cortado: lo que no cabe entero no se muestra
        frame.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(230, 0, 0, 0), Color.argb(140, 0, 0, 0), Color.argb(0, 0, 0, 0)))
        }, FrameLayout.LayoutParams((dm.widthPixels * 0.78f).toInt(), -1))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun text(s: String, demo: Float, color: Int, bold: Boolean = false, lines: Int = 1, min: Float = minSp) = TextView(a).apply {
            text = s; textSize = maxOf(demo * u, min); setTextColor(color); maxLines = lines; ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setShadowLayer(dp(3).toFloat(), 0f, 0f, Color.argb(140, 0, 0, 0)); setLineSpacing(0f, 1.2f)
        }
        fun lp(bottom: Float) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(bottom) }
        // Sin «Estás viendo» (pedido del usuario): el logo es el protagonista
        if (info.logo != null) col.addView(ImageView(a).apply {
            setImageBitmap(runCatching { dev.tvchile.app.tv.trimTransparent(info.logo) }.getOrDefault(info.logo))
            adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_START
            maxHeight = px(120f); maxWidth = px(400f) // el protagonista (pedido del usuario)
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = px(22f) })
        else col.addView(text(info.name, 26f, Color.WHITE, bold = true, lines = 2), lp(14f))
        // «T1:E2 Nombre» → «TEMPORADA 1 · EPISODIO 2» en blanco suave (el azul no le gustó al usuario) + el nombre en 2 líneas como mucho
        val m = info.episode?.let { Regex("""^T(\d+):E(\d+)\s*(.*)$""").find(it.trim()) }
        if (m != null) {
            col.addView(text("TEMPORADA ${m.groupValues[1]} · EPISODIO ${m.groupValues[2]}", 12f, Color.parseColor("#E6E6EA"), bold = true)
                .apply { letterSpacing = 0.1f }, lp(6f))
            m.groupValues[3].takeIf { it.isNotBlank() }?.let { col.addView(text(it, 27f, Color.WHITE, lines = 2, min = minSp + 6).apply { setTypeface(Typeface.DEFAULT_BOLD) }, lp(10f)) }
        } else info.episode?.let { col.addView(text(it, 27f, Color.WHITE, lines = 2, min = minSp + 6).apply { setTypeface(Typeface.DEFAULT_BOLD) }, lp(10f)) }
        // La primera frase del resumen, solo si cabe ENTERA en 2 líneas (si no, no se muestra: nunca con «…»)
        firstSentence(info.overview)?.let { s ->
            val d = text(s, 14f, Color.parseColor("#D8D8DC"), lines = 2, min = minSp + 2)
            col.addView(d, lp(10f))
            // Si no cabe entera, se corta en la última coma o antes de «mientras», «cuando», «pero», «y»… que alcance a
            // verse, terminando en punto (nunca «…»); si no hay dónde, se quita
            d.post {
                val l = d.layout ?: return@post
                if (l.lineCount == 0 || l.getEllipsisCount(l.lineCount - 1) == 0) return@post
                val end = l.getLineStart(l.lineCount - 1) + l.getEllipsisStart(l.lineCount - 1)
                shorten(s, end)?.let { d.text = it } ?: run { d.visibility = View.GONE }
            }
        }
        info.meta?.let { col.addView(text(it, 13f, Color.parseColor("#A8A8AE"))) }
        val colW = minOf(px(400f), dm.widthPixels - px(48f) - dp(24))
        frame.addView(col, FrameLayout.LayoutParams(colW, -2).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            marginStart = px(48f)
        })
        col.translationX = -dp(20).toFloat()
        col.animate().translationX(0f).setDuration(500).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))
        frame.alpha = 0f; frame.animate().alpha(1f).setDuration(600).start()
        return frame
    }
}
