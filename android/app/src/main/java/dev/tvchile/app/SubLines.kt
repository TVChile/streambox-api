package dev.tvchile.app

import android.text.SpannableStringBuilder
import androidx.media3.common.text.Cue

/**
 * 29-12 (el usuario con fotos de «La princesa encantada»: las dos líneas del subtítulo dibujadas una encima de la otra):
 * muchos subtítulos (Netflix) traen cada LÍNEA como un texto aparte, con su propia altura. Aquí no se respeta la altura
 * del archivo (todo va abajo), así que los textos de un mismo momento se juntan en UNO solo, de arriba hacia abajo.
 */
object SubLines {
    fun join(cues: List<Cue>): List<Cue> {
        val (img, txt) = cues.partition { it.bitmap != null } // imágenes (PGS): tal cual
        val lines = ordered(txt).mapNotNull { it.text?.takeIf { t -> t.isNotBlank() } }.distinctBy { it.toString().trim() }
        return if (lines.isEmpty()) img else img + one(lines)
    }

    fun one(lines: List<CharSequence>): Cue {
        val sb = SpannableStringBuilder()
        lines.forEachIndexed { i, t -> if (i > 0) sb.append('\n'); sb.append(t) }
        return Cue.Builder().setText(sb).build()
    }

    // Los que no dicen altura Media3 los numera −1, −2, −3… en el orden del archivo: ese orden ya es el de lectura
    private fun ordered(c: List<Cue>): List<Cue> {
        val auto = c.withIndex().all { (i, x) -> x.line == Cue.DIMEN_UNSET || (x.lineType == Cue.LINE_TYPE_NUMBER && x.line == -1f - i) }
        if (auto || c.any { it.line == Cue.DIMEN_UNSET } || c.map { it.lineType }.distinct().size > 1) return c
        return c.sortedBy { it.line }
    }
}
