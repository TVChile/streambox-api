package dev.tvchile.app.tv

import android.content.Context

// 30-12 (el usuario: el Catálogo «sigue lento» en la TV box): opción de mover el Catálogo, la ficha y el banner AL INSTANTE
// (un cuadro por tecla, sin deslizar). 31-12 (el usuario: «prefiero movimientos suaves que al instante»): de fábrica,
// SUAVE en todos los equipos (lo liviano lo dan las filas como imagen, RowLayers); «Al instante» solo si se elige en
// Configuración → «Movimiento del Catálogo». Lo guardado como «auto» (1.9.588) cuenta como suave. 0 peticiones.
object CatalogMotion {
    const val SMOOTH = "smooth"; const val INSTANT = "instant"
    private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)

    fun mode(c: Context): String = if (prefs(c).getString("catMotion", SMOOTH) == INSTANT) INSTANT else SMOOTH
    fun set(c: Context, m: String) { prefs(c).edit().putString("catMotion", m).apply(); memo = null }

    @Volatile private var memo: Boolean? = null
    /** true = sin deslizar (un cuadro por tecla). Se pregunta una vez (se olvida al cambiarlo en Configuración). */
    fun instant(c: Context): Boolean = memo ?: (mode(c) == INSTANT).also { memo = it }

    /** Solo para las pruebas. */
    internal fun forget() { memo = null }
}
