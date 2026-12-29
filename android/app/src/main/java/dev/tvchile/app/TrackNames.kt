package dev.tvchile.app

import androidx.media3.common.Format
import java.util.Locale

/**
 * Nombres y orden de los subtítulos (28-12, el usuario: «NetMirror no aparece con todos los subtítulos»). NetMirror trae
 * ~35: el latino se llama «Spanish» a secas (el de España, «European Spanish») y salía como «España»; «English [CC]» trae el
 * código «en.[CC]» y salía como «Subtítulos 7»; el indonesio salía como «Malayo» (Media3 lo pasa a «ms-ind»).
 */
object TrackNames {
    private val EUROPEAN = Regex("""european|castil|castell|españa|espana|spain|es-es|ib[ée]ric""", RegexOption.IGNORE_CASE)
    private val LATIN = Regex("""lat|419|m[ée]x|es-mx|es-us|am[ée]rica""", RegexOption.IGNORE_CASE)
    private val BRAZIL = Regex("""\bbr\b|brasil|brazil""", RegexOption.IGNORE_CASE)
    // Media3 pasa algunos idiomas a su «idioma madre»: se vuelve al que dice de verdad qué es
    private val ALIAS = mapOf("ms-ind" to "id", "hbs-hrv" to "hr", "hbs-srp" to "sr", "hbs-bos" to "bs", "no-nob" to "no", "no-nno" to "nn", "zh-cmn" to "zh")

    /**
     * Un grupo de subtítulos de verdad. En los videos .ts cuya lista no dice nada de subtítulos, Media3 agrega siempre una pista
     * CEA-608 sin idioma ni nombre, por si la hubiera: salía como «Subtítulos 1» y no mostraba nada (29-12, foto de Miraculous).
     */
    fun isText(g: androidx.media3.common.Tracks.Group) = g.type == androidx.media3.common.C.TRACK_TYPE_TEXT && (0 until g.length).any { !isPhantom(g.getTrackFormat(it)) }
    fun isPhantom(f: Format) = f.language.isNullOrBlank() && f.label.isNullOrBlank() && listOf(f.sampleMimeType, f.codecs).any { it?.contains("cea-608") == true || it?.contains("cea-708") == true }

    /** «en.[cc]» → «en»; «ms-ind» → «id». */
    fun code(lang: String): String = lang.substringBefore(".[").let { ALIAS[it] ?: it }

    fun isEuropean(f: Format): Boolean = EUROPEAN.containsMatchIn("${f.language.orEmpty()} ${f.label.orEmpty()}") &&
        Regex("^(es|spa)", RegexOption.IGNORE_CASE).containsMatchIn(f.language ?: "es")

    /** La región de un subtítulo. [hasEuropean]: el video trae además uno «de España» (entonces el español a secas es el latino). */
    fun subRegion(iso: String, code: String, hasEuropean: Boolean): String? = when (iso) {
        "es" -> if (EUROPEAN.containsMatchIn(code)) "España" else if (LATIN.containsMatchIn(code) || hasEuropean) "Latinoamérica" else null
        "pt" -> if (BRAZIL.containsMatchIn(code)) "Brasil" else null
        "en" -> if (code.startsWith("en-gb") || code.contains("british")) "Reino Unido" else null
        "zh" -> if (code.contains("hant") || code.contains("traditional")) "tradicional" else if (code.contains("hans") || code.contains("simplified")) "simplificado" else null
        "fr" -> if (code.startsWith("fr-ca") || code.contains("canad")) "Canadá" else null
        else -> null
    }

    fun order(name: String?): Int = when {
        name == null -> 5
        name.startsWith("Español (Lat") -> 0
        name.startsWith("Español (Esp") -> 2
        name.startsWith("Español") -> 1
        name.startsWith("Inglés") -> 3
        else -> 4
    }

    // Sin tildes para el orden alfabético («Árabe» antes que «Búlgaro»)
    fun sortKey(name: String?): String = java.text.Normalizer.normalize(name.orEmpty().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD).replace(ACC, "")
    private val ACC = Regex("[\\u0300-\\u036f]")
}
