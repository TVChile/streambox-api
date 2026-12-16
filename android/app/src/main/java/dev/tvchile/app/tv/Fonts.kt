package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import dev.tvchile.app.R

/**
 * La letra Inter de la guía de En vivo (recuadro de arriba, AHORA / A CONTINUACIÓN), leída UNA vez por proceso (16-12).
 * Antes cada apertura de En vivo la leía del archivo en el hilo de la pantalla y la primera medición de texto con ella
 * (armar sus tablas) también ahí: en la TV box de Entel, medio segundo en el reporte de trabas al volver a En vivo. Ahora
 * el arranque de fondo (Boot) la deja leída y ya usada una vez; la pantalla la toma lista. Misma letra, mismo dibujo.
 */
object Fonts {
    @Volatile private var bold: Typeface? = null
    @Volatile private var regular: Typeface? = null

    private fun load(c: Context, id: Int): Typeface? =
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(c.applicationContext, id) }.getOrNull()

    fun interBold(c: Context): Typeface? = bold ?: load(c, R.font.inter_bold)?.also { bold = it }
    fun interRegular(c: Context): Typeface? = regular ?: load(c, R.font.inter_regular)?.also { regular = it }

    /** Lo llama el arranque de fondo: las lee y mide un texto con cada una (y con la negrita del sistema del menú). */
    fun warm(c: Context) {
        val p = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
        val sample = "ESTÁS VIENDO EN VIVO AHORA A CONTINUACIÓN Búsqueda Catálogo Configuración 0123456789 áéíóúñ ¿?¡! a. m. p. m."
        for (t in listOfNotNull(interBold(c), interRegular(c), Typeface.DEFAULT_BOLD, Typeface.DEFAULT)) {
            p.typeface = t
            for (size in floatArrayOf(36f, 72f)) {
                p.textSize = size
                p.measureText(sample)
                android.text.StaticLayout.Builder.obtain(sample, 0, sample.length, p, 800).build()
            }
        }
    }
}
