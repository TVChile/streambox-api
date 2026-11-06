package dev.tvchile.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import dev.tvchile.app.tv.TvActivity

// "¿En qué dispositivo estás?" como en Nuvio (device.js): el usuario elige TV o celular/computador y la app abre la
// interfaz que corresponde. Se guarda en el equipo (SharedPreferences "tv", clave "uiMode": "tv" | "phone").
// Sin elegir nada, manda el lanzador (en TV abre TvActivity, en celular MainActivity).
object Device {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)
    fun mode(ctx: Context): String? = prefs(ctx).getString("uiMode", null)

    // Al abrir cada interfaz: si el usuario eligió la otra, se cambia a esa (sin bucles: cada una revisa lo contrario)
    fun redirectIfNeeded(a: Activity): Boolean {
        val m = mode(a)
        if (m == "tv" && a !is TvActivity) { go(a, TvActivity::class.java); return true }
        if (m == "phone" && a !is MainActivity) { go(a, MainActivity::class.java); return true }
        return false
    }

    fun showPicker(a: Activity) {
        // La última opción es temporal (prueba del canal de Mega): abre la captura sin cambiar el dispositivo.
        val opciones = arrayOf("📺  TV", "📱  Celular o tablet", "💻  Computador", "🛠️  Capturar señal de Mega (prueba)")
        AlertDialog.Builder(a)
            .setTitle("¿En qué dispositivo estás?")
            .setItems(opciones) { _, which ->
                if (which == 3) {
                    a.startActivity(Intent(a, MegaCaptureActivity::class.java))
                    return@setItems
                }
                val m = if (which == 0) "tv" else "phone"
                prefs(a).edit().putString("uiMode", m).apply()
                val target = if (m == "tv") TvActivity::class.java else MainActivity::class.java
                if (a.javaClass == target) a.recreate() else go(a, target)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun go(a: Activity, target: Class<out Activity>) {
        a.startActivity(Intent(a, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        a.finish()
    }
}
