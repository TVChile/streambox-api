package dev.tvchile.app.tv

import android.content.Context

// 30-12 (el usuario: «igual anda medio pegado el catálogo en la TV» → «sigue lento»): la TV box de Entel dibuja cada cuadro
// del Catálogo en ~47 ms (reportes `fluidez`: 66 % de los cuadros lentos, casi todo la tarjeta gráfica a 1920x1080). Cada
// paso con el control era una animación de ~10–15 cuadros que ahí sale a tirones y se atrasa respecto de las teclas. En
// las TV que dibujan lento (FrameWatch.slowUi, lo aprende solo) el Catálogo, la ficha y el banner se mueven AL INSTANTE:
// un cuadro por tecla, sin deslizar (como las plataformas en equipos lentos). En las demás, igual que siempre.
// Configuración → «Movimiento del Catálogo»: Automático (lo normal) / Suave / Al instante. 0 peticiones.
object CatalogMotion {
    const val AUTO = "auto"; const val SMOOTH = "smooth"; const val INSTANT = "instant"
    private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)

    fun mode(c: Context): String = prefs(c).getString("catMotion", AUTO) ?: AUTO
    fun set(c: Context, m: String) { prefs(c).edit().putString("catMotion", m).apply(); memo = null }

    @Volatile private var memo: Boolean? = null
    /** true = sin deslizar (un cuadro por tecla). Se pregunta una vez (se olvida al cambiarlo en Configuración). */
    fun instant(c: Context): Boolean = memo ?: when (mode(c)) {
        INSTANT -> true
        SMOOTH -> false
        else -> dev.tvchile.app.FrameWatch.slowUi(c)
    }.also { memo = it }

    /** Solo para las pruebas. */
    internal fun forget() { memo = null }
}
