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

    val SIZES = listOf("Chico" to 22f, "Normal" to 30f, "Grande" to 38f, "Muy grande" to 46f)
    val OPACITY = listOf("Nada" to 1f, "Poca" to 0.8f, "Media" to 0.6f, "Mucha" to 0.4f) // transparencia

    fun on(ctx: Context) = prefs(ctx).getBoolean("clockOn", true)
    fun setOn(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("clockOn", v).apply() }
    fun size(ctx: Context) = prefs(ctx).getInt("clockSize", 1).coerceIn(0, SIZES.size - 1)
    fun setSize(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockSize", i).apply() }
    fun opacity(ctx: Context) = prefs(ctx).getInt("clockAlpha", 0).coerceIn(0, OPACITY.size - 1)
    fun setOpacity(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockAlpha", i).apply() }

    /** Aplica tamaño y transparencia al reloj. */
    fun style(v: TextView) {
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, SIZES[size(v.context)].second)
        v.alpha = OPACITY[opacity(v.context)].second
    }

    /** Muestra el reloj (si está encendido) o lo esconde. */
    fun show(v: View, visible: Boolean) { v.visibility = if (visible && on(v.context)) View.VISIBLE else View.GONE }
}
