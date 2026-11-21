package dev.tvchile.app.tv

import android.widget.TextView

// Descripciones largas de la guía (pedido del usuario 10-11): si no caben en las líneas del recuadro, en vez de
// cortarlas a mitad de frase con «…», se cortan en el ÚLTIMO PUNTO que alcanza a verse (p. ej. «…de la factura
// energética.»). Si ningún fin de oración cabe (o quedaría muy corto), se deja como antes, con «…».
object SentenceFit {
    // Fin de oración: . ! ? … seguido de espacio o del final (no corta «2.5» ni «www.algo»)
    private val END = Regex("[.!?…](?=\\s|$)")
    private const val MIN_CHARS = 25 // un corte que deja menos que esto no sirve: mejor el «…» de siempre

    fun set(tv: TextView, text: CharSequence?) {
        val full = text?.toString().orEmpty()
        tv.text = full
        if (full.isEmpty()) return
        tv.post { fit(tv, full, retry = true) }
    }

    // Abreviaturas que terminan en punto sin terminar la frase (1.9.240, pedido del usuario con foto: la sinopsis de
    // «Santa Cláusula 2» terminaba en «…la búsqueda de la perfecta Sra.»)
    private val ABBR = setOf("sr", "sra", "srta", "sres", "sras", "dr", "dra", "dres", "lic", "ing", "prof", "profa", "gral",
        "cap", "cnel", "tte", "sgto", "sto", "sta", "st", "mr", "mrs", "ms", "jr", "vs", "nro", "num", "pag", "aprox", "av",
        "avda", "dpto", "depto", "uu", "ee", "fig", "vol", "cia", "hnos", "ud", "uds", "vd", "vds", "dna", "mons", "pbro")

    /**
     * Posiciones de los fines de frase de verdad: «.», «!» o «?» seguidos del final o de un espacio y una mayúscula
     * (o «¿», «¡», comillas, número). No cuenta: un punto después de una abreviatura («Sra.», «EE.UU.») o de una
     * inicial («J. R. R.»), ni los puntos suspensivos («noviembre... y»): cortar ahí deja la frase colgando.
     */
    internal fun ends(full: String): List<Int> = END.findAll(full).mapNotNull { m ->
        val i = m.range.first
        if (m.value == "…" || (i > 0 && full[i - 1] == '.') || (i + 1 < full.length && full[i + 1] == '.')) return@mapNotNull null
        val after = full.substring(i + 1).trimStart()
        if (after.isNotEmpty()) {
            val c = after[0]
            if (!(c.isUpperCase() || c.isDigit() || c in "¿¡«\"“'(—-")) return@mapNotNull null
        }
        if (m.value == ".") {
            val word = full.substring(0, i).takeLastWhile { it.isLetter() }
            val norm = java.text.Normalizer.normalize(word.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            if (norm in ABBR) return@mapNotNull null
            if (word.length == 1 && word[0].isUpperCase()) return@mapNotNull null // inicial: «J. R. R. Tolkien»
        }
        i
    }.toList()

    // Lo que se ve: el texto hasta donde empieza el «…» de la última línea visible
    internal fun cut(full: String, visibleEnd: Int): String? {
        if (visibleEnd >= full.length) return null
        val last = ends(full).filter { it < visibleEnd }.lastOrNull() ?: return null
        return if (last + 1 >= MIN_CHARS) full.substring(0, last + 1) else null
    }

    private fun fit(tv: TextView, full: String, retry: Boolean) {
        if (tv.text.toString() != full) return // ya se cambió por otro
        val l = tv.layout ?: run { if (retry) tv.post { fit(tv, full, false) }; return }
        if (l.lineCount == 0) return
        val line = minOf(tv.maxLines, l.lineCount) - 1
        val ell = l.getEllipsisCount(line)
        val visibleEnd = if (ell > 0) l.getLineStart(line) + l.getEllipsisStart(line) else l.getLineEnd(line)
        if (ell == 0 && l.lineCount <= tv.maxLines) return // cabe entero
        // 1.9.213: si ningún punto cabe, se corta en una coma o antes de «mientras/cuando/pero/y…» con punto final
        // (como la pantalla de pausa); solo si tampoco hay dónde, queda el «…» de siempre
        (cut(full, visibleEnd) ?: dev.tvchile.app.PauseScreen.shorten(full, visibleEnd))?.let { tv.text = it }
    }
}
