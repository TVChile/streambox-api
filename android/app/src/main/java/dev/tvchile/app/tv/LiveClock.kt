package dev.tvchile.app.tv

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.widget.TextView

// Reloj de En vivo (arriba a la derecha, 12 horas) a gusto (1.9.183, pedido del usuario 17-11: «que en configuración se
// pueda activar/desactivar el reloj, hacerlo más grande, más chico… más transparente»). Se elige en Configuración →
// Reloj y se guarda en el equipo (SharedPreferences `player`). Lo normal es como siempre: visible, 30 sp, sin
// transparencia. 0 peticiones.
object LiveClock {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)

    // 1.9.184: «Mediano» entre Normal y Grande (pedido del usuario)
    val SIZES = listOf("Chico" to 22f, "Normal" to 30f, "Mediano" to 34f, "Grande" to 38f, "Muy grande" to 46f)
    val OPACITY = listOf("Nada" to 1f, "Poca" to 0.8f, "Media" to 0.6f, "Mucha" to 0.4f) // transparencia

    fun on(ctx: Context) = prefs(ctx).getBoolean("clockOn", true)
    fun setOn(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("clockOn", v).apply() }
    // Se guarda el tamaño en sp (`clockSp`), no la posición en la lista: así agregar tamaños no cambia el elegido.
    // `clockSize` (posición, 1.9.183) se lee una vez si no hay `clockSp`.
    fun size(ctx: Context): Int {
        val p = prefs(ctx)
        val sp = if (p.contains("clockSp")) p.getFloat("clockSp", 30f)
            else listOf(22f, 30f, 38f, 46f).getOrElse(p.getInt("clockSize", 1)) { 30f }
        return SIZES.indexOfFirst { it.second == sp }.takeIf { it >= 0 } ?: 1
    }
    fun setSize(ctx: Context, i: Int) { prefs(ctx).edit().putFloat("clockSp", SIZES[i.coerceIn(0, SIZES.size - 1)].second).apply() }
    fun opacity(ctx: Context) = prefs(ctx).getInt("clockAlpha", 0).coerceIn(0, OPACITY.size - 1)
    fun setOpacity(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockAlpha", i).apply() }

    // Sombra (1.9.184, pedido del usuario: «poner mejor sombra para que contraste más»): Suave es la de siempre;
    // Fuerte y Muy fuerte, más oscura y más ancha; «Con fondo», un recuadro oscuro redondeado detrás de la hora
    val SHADOWS = listOf("Suave", "Fuerte", "Muy fuerte", "Con fondo")
    fun shadow(ctx: Context) = prefs(ctx).getInt("clockShadow", 0).coerceIn(0, SHADOWS.size - 1)
    fun setShadow(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockShadow", i).apply() }

    /** Aplica tamaño, transparencia y sombra al reloj. */
    fun style(v: TextView) {
        val c = v.context
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, SIZES[size(c)].second)
        v.alpha = OPACITY[opacity(c)].second
        val d = c.resources.displayMetrics.density
        when (shadow(c)) {
            1 -> v.setShadowLayer(12f, 0f, 2f, 0xE6000000.toInt())
            2 -> v.setShadowLayer(18f, 0f, 3f, 0xFF000000.toInt())
            3 -> v.setShadowLayer(6f, 0f, 1f, 0x99000000.toInt())
            else -> v.setShadowLayer(8f, 0f, 2f, 0x99000000.toInt()) // la de siempre
        }
        if (shadow(c) == 3) {
            v.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10 * d; setColor(0x99000000.toInt()) }
            v.setPadding((12 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
        } else { v.background = null; v.setPadding(0, 0, 0, 0) }
    }

    /** Muestra el reloj (si está encendido) o lo esconde. */
    fun show(v: View, visible: Boolean) { v.visibility = if (visible && on(v.context)) View.VISIBLE else View.GONE }
}
