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

    // Configuración (menú lateral de la TV y barra inferior del celular): el dispositivo y la prueba de VidRift
    fun showSettings(a: Activity) {
        val player = a.getSharedPreferences("player", Context.MODE_PRIVATE)
        val vr = player.getBoolean("vrFirst", false)
        val lv = player.getBoolean("levelOn", true)
        val opciones = arrayOf("📺  ¿En qué dispositivo estás?", "🎬  Probar VidRift primero: " + if (vr) "SÍ (tocar para apagar)" else "NO (tocar para encender)",
            "🔊  Volumen parejo en En vivo: " + if (lv) "SÍ (tocar para apagar)" else "NO (tocar para encender)",
            "🐢  Modo liviano para TV lenta: " + lightLabel(a),
            "⬇️  Buscar actualizaciones (versión ${BuildConfig.VERSION_NAME})")
        AlertDialog.Builder(a)
            .setTitle("Configuración")
            .setItems(opciones) { _, which ->
                if (which == 0) showPicker(a)
                else if (which == 4) Updater.checkNow(a) // 1.9.172: revisar a mano si hay una versión nueva
                else if (which == 3) showLight(a)
                else if (which == 2) {
                    // Volumen parejo (11-11): la app mide cada canal y los deja a todos al mismo volumen; apagado,
                    // vuelve el volumen puesto en /tv
                    player.edit().putBoolean("levelOn", !lv).apply()
                    dev.tvchile.app.tv.LiveLevel.enabled = !lv
                    android.widget.Toast.makeText(a, if (!lv) "Listo: todos los canales a un volumen parejo" else "Listo: cada canal con su volumen de siempre", android.widget.Toast.LENGTH_LONG).show()
                }
                else {
                    // Solo en este equipo: las películas y series se piden primero a VidRift (audio latino + inglés);
                    // si no lo tiene en latino, sigue con Nuve+ como siempre
                    player.edit().putBoolean("vrFirst", !vr).apply()
                    android.widget.Toast.makeText(a, if (!vr) "Listo: VidRift va primero en este equipo" else "Listo: VidRift vuelve a su lugar", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    // Modo liviano para TV lentas (1.9.170): Automático (lo normal), Siempre o Nunca
    private fun lightLabel(a: Activity): String {
        val on = dev.tvchile.app.tv.LiveLight.isOn(a)
        return when (dev.tvchile.app.tv.LiveLight.mode(a)) {
            "on" -> "SIEMPRE"
            "off" -> "NUNCA"
            else -> if (on) "AUTOMÁTICO (encendido en esta TV)" else "AUTOMÁTICO (apagado en esta TV)"
        }
    }
    private fun showLight(a: Activity) {
        val opciones = arrayOf("Automático (recomendado): se enciende solo si esta TV no da abasto",
            "Siempre: los canales en vivo hasta 720p, más livianos", "Nunca: siempre la mejor calidad")
        val modes = arrayOf("auto", "on", "off")
        AlertDialog.Builder(a)
            .setTitle("Modo liviano para TV lenta")
            .setSingleChoiceItems(opciones, modes.indexOf(dev.tvchile.app.tv.LiveLight.mode(a)).coerceAtLeast(0)) { d, which ->
                dev.tvchile.app.tv.LiveLight.setMode(a, modes[which])
                // Elegir «Automático» de nuevo vuelve a medir desde cero en esta TV
                if (which == 0) a.getSharedPreferences("player", Context.MODE_PRIVATE).edit().remove("lightAuto").apply()
                android.widget.Toast.makeText(a, "Listo: se aplica al volver a abrir En vivo", android.widget.Toast.LENGTH_LONG).show()
                d.dismiss()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    fun showPicker(a: Activity) {
        val opciones = arrayOf("📺  TV", "📱  Celular o tablet", "💻  Computador")
        AlertDialog.Builder(a)
            .setTitle("¿En qué dispositivo estás?")
            .setItems(opciones) { _, which ->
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
