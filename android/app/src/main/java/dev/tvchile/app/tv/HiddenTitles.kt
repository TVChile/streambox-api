package dev.tvchile.app.tv

import android.content.Context

// 14-12 (pedido del usuario: «Dexter no debe aparecer tampoco en Continuar viendo, pero al volver a mostrarlo debe
// recordar dónde estaba»): títulos que la API sacó por un rato. Llegan en /v1/edits (`hidden`, el mismo pedido de
// siempre: 0 peticiones nuevas) y se guardan en el equipo. Continuar viendo no los muestra, pero NO los borra: al
// volver a la API aparecen donde estaban.
object HiddenTitles {
    @Volatile private var set: Set<String>? = null
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("edits", Context.MODE_PRIVATE)

    fun get(ctx: Context): Set<String> =
        set ?: (prefs(ctx).getStringSet("hidden", null)?.toSet() ?: emptySet()).also { set = it }

    /** Guarda la lista que mandó la API. Devuelve los ids que entraron o salieron (para volver a pintar). */
    fun update(ctx: Context, ids: Set<String>): Set<String> {
        val before = get(ctx)
        if (before == ids) return emptySet()
        set = ids
        prefs(ctx).edit().putStringSet("hidden", HashSet(ids)).apply()
        return (before - ids) + (ids - before)
    }
}
