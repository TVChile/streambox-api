package dev.tvchile.app

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Pantalla de pausa: si el video queda en pausa 5 s sin tocar nada, los controles se van y aparecen el logo del
// título, el capítulo, los datos, la descripción y cuánto queda. Cualquier tecla la quita (play/pausa u OK siguen).
// 21-12 (pedido del usuario con foto de «El mago de Oz»: «le falta la descripción, hazlo más bonito y que se adapte
// mejor a TV y celulares»; eligió la demo «A · Clásico mejorado» de 5, PausaDemosTest): la descripción ya no se
// pierde si la primera frase es larga (se muestra lo que cabe en 3 líneas, cortado en un fin de frase o una coma), el
// logo ocupa siempre más o menos la misma superficie, la edad va al lado del año como en la ficha, abajo una barra de
// avance con «Quedan 1 h 36 min», y todo está medido en «dp de TV» (960x540) y se escala a la pantalla real.
// 0 peticiones: el logo sale del caché de la ficha y lo demás viene en el pedido.
object PauseScreen {
    /**
     * `episode`: «T1:E2 Nombre» (o null en películas); `badges`: año, edad, duración y nota ([badges]); `progress`:
     * lo visto de 0 a 1 (o < 0 si no se sabe); `left`: «Quedan 1 h 36 min».
     */
    class Info(val logo: Bitmap?, val name: String, val episode: String?, val badges: CharSequence?, val overview: String? = null,
               val progress: Float = -1f, val left: String? = null)

    /** «1939  [TE]  1 h 41 min  [IMDb] 8.1», con las mismas etiquetas que la ficha. */
    fun badges(year: Int, age: String?, minutes: Int, rating: Double?): CharSequence? {
        val o = SpannableStringBuilder()
        fun gap() { if (o.isNotEmpty()) o.append("\u2003") }
        if (year > 0) { gap(); o.append(year.toString()) }
        age?.takeIf { it.isNotBlank() }?.let {
            gap(); val a = o.length; o.append(it)
            o.setSpan(dev.tvchile.app.tv.BadgeSpan(it, fill = 0, ink = Color.WHITE, stroke = 0xC8FFFFFF.toInt()), a, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (minutes > 0) { gap(); o.append(dev.tvchile.app.tv.CatalogUi.runtime(minutes)) }
        rating?.takeIf { it > 0 }?.let {
            gap(); val b = o.length; o.append("IMDb")
            o.setSpan(dev.tvchile.app.tv.ImdbBadgeSpan(), b, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val c = o.length; o.append("\u2009\u2009${"%.1f".format(it)}")
            o.setSpan(ForegroundColorSpan(Color.WHITE), c, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            o.setSpan(StyleSpan(Typeface.BOLD), c, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return o.takeIf { it.isNotEmpty() }
    }


    /**
     * La primera frase del resumen (pedido del usuario: «¿existe una descripción corta?» → «sí, agrégala»): corta en
     * el primer fin de oración (no en «Sr.», «Dr.», «2.5»). Si la frase pasa de 220 letras, no se muestra nada.
     */
    private val BREAK = Regex(",|\\s(?=(?:mientras|cuando|pero|aunque|porque|donde|hasta|tras|para|con|y|e|o)\\s)", RegexOption.IGNORE_CASE)

    /** La frase cortada en el último punto natural antes de `visibleEnd` (coma o antes de una conjunción), con punto final. */
    // Palabras que no pueden quedar al final de una frase cortada (1.9.218: salía «…sin darse cuenta de.»)
    private val WEAK_END = setOf("de", "del", "a", "al", "la", "el", "los", "las", "lo", "un", "una", "unos", "unas", "en", "por",
        "con", "sin", "para", "que", "y", "e", "o", "u", "ni", "se", "su", "sus", "mi", "tu", "le", "les", "como", "muy", "más", "entre", "sobre", "hacia", "desde")

    private val OPEN_CLAUSE = setOf("que", "quien", "quienes", "donde", "cuando", "pero", "y", "aunque")

    fun shorten(s: String, visibleEnd: Int): String? {
        // El último corte que deja la frase terminando en una palabra con sentido (no «de», «la», «que»…)
        val cut = BREAK.findAll(s).map { it.range.first }.filter { it in 20 until visibleEnd }.toList().asReversed().firstOrNull { c ->
            val word = s.substring(0, c).trimEnd(' ', ',', ';', ':').substringAfterLast(' ')
            // 21-12: no separar dos nombres unidos por «y»/«e»/«o» («…de drogas, Walt.» de «Walt y Jesse deben…»)
            val names = s[c] == ' ' && word.firstOrNull()?.isUpperCase() == true &&
                s.substring(c + 1).substringBefore(' ').lowercase() in setOf("y", "e", "o")
            // 30-12: no cortar dentro de un inciso («…John Nolan que, después de un incidente que cambia su vida.»): la
            // coma de antes venía de «que,», y la frase de «que» sigue después del corte
            val before = s.substring(0, c).substringBeforeLast(',', "").trimEnd().substringAfterLast(' ').lowercase()
            word.lowercase() !in WEAK_END && !names && before !in OPEN_CLAUSE
        } ?: return null
        return s.substring(0, cut).trimEnd(' ', ',', ';', ':') + "."
    }

    fun firstSentence(full: String?): String? {
        val t = full?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        // 1.9.240: los mismos fines de frase que la ficha (sin «Sra.», «EE.UU.», iniciales ni puntos suspensivos)
        for (end in dev.tvchile.app.tv.SentenceFit.ends(t)) {
            if (end < 12) continue
            return t.substring(0, end + 1).takeIf { it.length <= 220 }
        }
        return t.takeIf { it.length <= 220 }
    }

    /** Barra de avance fina y redondeada (azul de la app sobre blanco tenue). */
    private class Bar(c: Context, private val f: Float) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val r = h / 2
            p.color = Color.argb(70, 255, 255, 255); c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, p)
            p.color = 0xFF1E88E5.toInt(); c.drawRoundRect(0f, 0f, max(h, width * f.coerceIn(0f, 1f)), h, r, r, p)
        }
    }

    /**
     * La descripción entera si cabe en `lines`; si no, hasta el último fin de frase que alcanza a verse; si no, en una
     * coma o antes de «mientras», «cuando», «pero», «y»… con punto final; si tampoco, no se muestra (nunca «…»).
     */
    private fun fit(tv: TextView, full: String, lines: Int) {
        tv.maxLines = lines; tv.text = full
        tv.post {
            val l = tv.layout ?: return@post
            if (l.lineCount == 0) return@post
            val line = min(lines, l.lineCount) - 1
            if (l.getEllipsisCount(line) == 0 && l.lineCount <= lines) return@post
            val end = l.getLineStart(line) + l.getEllipsisStart(line)
            val c = dev.tvchile.app.tv.SentenceFit.cut(full, end) ?: shorten(full, end)
            if (c != null) tv.text = c else tv.visibility = View.GONE
        }
    }

    fun show(a: Activity, root: ViewGroup, info: Info): View {
        val dm = a.resources.displayMetrics
        val wDp = dm.widthPixels / dm.density
        val hDp = dm.heightPixels / dm.density
        // Diseñado en «dp de TV» (960x540) y escalado por lo más justo, el alto o el ancho: en la TV 1, en un celular
        // acostado (762x343) ~0,64. Mínimos de letra para que se lea de lejos (TV 16 sp, celular 13–15)
        val s = min(wDp / 960f, hDp / 540f)
        val tv = min(wDp, hDp) >= 480f
        val portrait = hDp > wDp
        fun px(v: Float) = (v * s * dm.density).roundToInt()
        fun dp(v: Float) = (v * dm.density).roundToInt()
        fun sp(tvSp: Float, phoneMin: Float, tvMin: Float = 16f) = max(tvSp * s, if (tv) tvMin else phoneMin)
        val frame = FrameLayout(a).apply { tag = "pauseScreen" }
        // Un velo suave en toda la imagen y la sombra desde la izquierda (curva suave, sin raya donde termina)
        frame.addView(View(a).apply { setBackgroundColor(Color.argb(if (portrait) 130 else 45, 0, 0, 0)) }, -1, -1)
        frame.addView(View(a).apply { background = dev.tvchile.app.tv.SoftScrim.create(k = 1.45, top = 0.94) },
            FrameLayout.LayoutParams(if (portrait) -1 else (dm.widthPixels * 0.82f).toInt(), -1))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun text(t: CharSequence, size: Float, color: Int, lines: Int = 1, face: Typeface? = null) = TextView(a).apply {
            text = t; textSize = size; setTextColor(color); maxLines = lines; ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false; typeface = face ?: Typeface.DEFAULT
            setShadowLayer(dp(4f).toFloat(), 0f, dp(1f).toFloat(), Color.argb(150, 0, 0, 0)); setLineSpacing(0f, 1.18f)
        }
        fun lp(bottom: Float) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(bottom) }
        val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        // El logo ocupa siempre más o menos la misma superficie: uno cuadrado no se ve gigante ni uno ancho, chico
        val logo = info.logo?.let { runCatching { dev.tvchile.app.tv.trimTransparent(it) }.getOrDefault(it) }
        if (logo != null && logo.width > 0 && logo.height > 0) {
            val r = logo.width.toFloat() / logo.height
            var w = sqrt(30_000f * r); var h = w / r
            if (h > 130f) { h = 130f; w = h * r }
            if (w > 380f) { w = 380f; h = w / r }
            col.addView(ImageView(a).apply { setImageBitmap(logo); scaleType = ImageView.ScaleType.FIT_CENTER },
                LinearLayout.LayoutParams(px(w), px(h)).apply { bottomMargin = px(22f) })
        } else col.addView(text(info.name, sp(40f, 24f), Color.WHITE, lines = 2, face = Typeface.DEFAULT_BOLD), lp(16f))
        // «T1:E2 Nombre» → «TEMPORADA 1 · EPISODIO 2» y el nombre del capítulo en grande (2 líneas como mucho)
        val m = info.episode?.let { Regex("""^T(\d+):E(\d+)\s*(.*)$""").find(it.trim()) }
        val epName = if (m != null) {
            col.addView(text("TEMPORADA ${m.groupValues[1]} · EPISODIO ${m.groupValues[2]}", sp(14f, 13f), Color.parseColor("#E6E6EA"), face = medium)
                .apply { letterSpacing = 0.1f }, lp(6f))
            m.groupValues[3]
        } else info.episode
        epName?.takeIf { it.isNotBlank() }?.let { col.addView(text(it, sp(30f, 20f, 24f), Color.WHITE, lines = 2, face = Typeface.DEFAULT_BOLD), lp(12f)) }
        info.badges?.let { col.addView(text(it, sp(17f, 13f), Color.parseColor("#E6E6EA")), lp(14f)) }
        info.overview?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() && it != "null" }?.let { o ->
            col.addView(text("", sp(19f, 15f, 18f), Color.parseColor("#D8D8DC"), lines = 3).also { fit(it, o, 3) }, lp(18f))
        }
        if (info.progress >= 0f || info.left != null) col.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (info.progress >= 0f) addView(Bar(a, info.progress), LinearLayout.LayoutParams(px(200f), max(dp(3f), px(4f))).apply { marginEnd = px(14f) })
            info.left?.let { addView(text(it, sp(15f, 13f), Color.parseColor("#C8C8CC"))) }
        })
        val margin = if (portrait) dp(24f) else px(64f)
        val colW = if (portrait) dm.widthPixels - 2 * margin else min(px(470f), (dm.widthPixels * 0.55f).toInt())
        frame.addView(col, FrameLayout.LayoutParams(colW, -2).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            marginStart = margin
        })
        // Si con letra grande no cabe en el alto, el bloque entero se achica (nunca se corta arriba o abajo)
        col.post {
            val room = frame.height - 2 * dp(16f)
            if (col.height > room && room > 0) {
                val f = room.toFloat() / col.height
                col.pivotX = 0f; col.pivotY = col.height / 2f; col.scaleX = f; col.scaleY = f
            }
        }
        col.translationX = -dp(20f).toFloat()
        col.animate().translationX(0f).setDuration(500).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))
        frame.alpha = 0f; frame.animate().alpha(1f).setDuration(600).withLayer().start()
        return frame
    }
}
