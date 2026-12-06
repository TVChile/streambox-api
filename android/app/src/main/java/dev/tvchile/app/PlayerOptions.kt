package dev.tvchile.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.media3.ui.AspectRatioFrameLayout

// 06-12 (pedido del usuario): opciones del reproductor de películas y series que se eligen en Configuración (TV y
// celular) y no en el reproductor: cómo se ve la imagen y la imagen sobre otras apps (PiP) al apretar Home.
// Todo en el equipo (SharedPreferences `player`): 0 peticiones.
object PlayerOptions {
    private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)

    // Imagen: «estirada» de fábrica (1.9.188, pedido del usuario: «debe por defecto siempre tener imagen: estirada»).
    // Clave nueva (`fit`): la vieja `imageMode` de antes de la 1.9.188 no se vuelve a leer
    val FITS = listOf("Completa", "Estirada", "Recortada")
    private val MODES = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT, // todo el cuadro (franjas si la pantalla tiene otra forma)
        AspectRatioFrameLayout.RESIZE_MODE_FILL, // llena la pantalla sin recortar (se ensancha un poco)
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM, // llena la pantalla recortando los bordes
    )
    fun fit(c: Context) = prefs(c).getInt("fit", 1).coerceIn(0, FITS.size - 1)
    fun setFit(c: Context, i: Int) = prefs(c).edit().putInt("fit", i).apply()
    fun resizeMode(c: Context) = MODES[fit(c)]

    // Imagen sobre otras apps al salir con Home. De fábrica (pedido del usuario 06-12): APAGADO en la interfaz de TV y
    // ENCENDIDO en la del celular; lo elegido a mano en Configuración manda. Solo si el equipo lo permite (Android 8+)
    fun pipSupported(c: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        c.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    fun pip(c: Context) = prefs(c).getBoolean("pip", !tvUi(c)) && pipSupported(c)
    // ¿Interfaz de TV? La elegida en Configuración (en DeX, TV salvo que se cambie) o, sin elegir, lo que dice el equipo
    private fun tvUi(c: Context) = Device.mode(c)?.let { it == "tv" }
        ?: ((c.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION)
    fun setPip(c: Context, on: Boolean) = prefs(c).edit().putBoolean("pip", on).apply()

    // Velocidad: se elige en el reproductor y vale para lo que se está viendo (como Netflix: al abrir otro título vuelve a 1x)
    val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f)
    fun speedName(s: Float) = (if (s == 1f) "1x (normal)" else (if (s % 1f == 0f) s.toInt().toString() else s.toString().replace('.', ',')) + "x")
    fun speedShort(s: Float) = if (s % 1f == 0f) "${s.toInt()}x" else s.toString().replace('.', ',') + "x"
}
