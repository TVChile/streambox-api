package dev.tvchile.app.tv

import android.text.StaticLayout
import android.text.TextPaint

/**
 * La sinopsis hasta un fin de frase (o un corte natural) que quepa en [max] líneas; nunca con «…» (pedido del usuario). Si
 * no hay un corte bueno, no va. Se mide aquí mismo: el texto no salta después de dibujarse. La usan el banner y los datos
 * del título enfocado del Catálogo de la TV (30-12; antes vivía dentro de TvBanner).
 */
object OverviewFit {
    private val SPACES = Regex("\\s+")
    // Una frase que empieza así, cortada en una coma, queda sin sentido («Tras romper el sauce… que le gusta.»): no va
    private val SUBORD = Regex("^(tras|a medida|cuando|mientras|despu[eé]s|luego|si|aunque|al|en est[ae]|con|para)\\s", RegexOption.IGNORE_CASE)

    /** [short]: basta la primera frase (el banner); si no, todas las frases enteras que quepan. */
    fun fit(text: String?, paint: TextPaint, width: Int, max: Int, short: Boolean = false): String {
        if (max == 0 || width <= 0) return ""
        val full = text?.trim()?.replace(SPACES, " ").orEmpty()
        if (full.isEmpty()) return ""
        fun layout(t: String) = StaticLayout.Builder.obtain(t, 0, t.length, paint, width).build()
        if (short) dev.tvchile.app.PauseScreen.firstSentence(full)?.let { if (layout(it).lineCount <= max) return it }
        val l = layout(full)
        if (l.lineCount <= max) return full
        val end = l.getLineEnd(max - 1)
        return SentenceFit.cut(full, end) ?: full.takeUnless { SUBORD.containsMatchIn(it) }?.let { dev.tvchile.app.PauseScreen.shorten(it, end - 1) } ?: ""
    }
}
