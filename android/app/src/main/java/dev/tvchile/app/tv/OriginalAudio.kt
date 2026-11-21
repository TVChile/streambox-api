package dev.tvchile.app.tv

/**
 * Títulos cuyo audio es el idioma original, no latino (21-11, pedido del usuario: «Mr. Bean, como es comedia muda,
 * está en inglés, su idioma original; la pista dice "Español Latinoamérica" pero no es así»). Casi todo lo que entregan
 * las fuentes es latino, así que una pista sin idioma se llama «Español (Latinoamérica)»; en estos, «Inglés (idioma
 * original)». Para agregar otro: su id de IMDb y el idioma. 0 peticiones.
 */
object OriginalAudio {
    private val TITLES = mapOf(
        "tt0096657" to "Inglés", // Mr. Bean (serie, 1990)
    )

    /** El idioma original si este título va sin doblaje (busca el id dentro de la ruta o el id). */
    fun of(idOrPath: String?): String? {
        idOrPath ?: return null
        return TITLES.entries.firstOrNull { idOrPath.contains(it.key) }?.value
    }

    fun label(idOrPath: String?): String? = of(idOrPath)?.let { "$it (idioma original)" }
}
