package dev.tvchile.app.tv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.media3.common.TrackSelectionParameters

// Modo liviano para TV lentas (1.9.170, pedido del usuario 16-11: «en ciertas TV lentas se pegan los canales… el
// audio igual entrecortado», no por internet). Algunas TV baratas dicen que su chip de video aguanta 1080p a 50/60
// imágenes por segundo pero no dan abasto: se atrasan, botan imágenes y el sonido se entrecorta. En modo liviano el
// En vivo de la TV no pasa de 720p ni de 30 imágenes por segundo (si el canal no trae otra calidad, se ve igual que
// antes: nunca deja un canal sin imagen) y no se abre la vista previa del recuadro de arriba (un 2.º video).
//
// Se enciende solo («Automático», lo normal):
//  - en equipos con poca memoria (Android los marca como «de poca RAM», o menos de ~1,7 GB), desde el principio;
//  - en cualquier equipo, si el video bota muchas imágenes seguidas (≥ 100 en un minuto): pasa a liviano en ese
//    momento y queda recordado en el equipo para las próximas veces.
// En Configuración se puede dejar «Siempre» o «Nunca». Las TV que andan bien no cambian en nada. 0 peticiones.
object LiveLight {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)

    /** "auto" | "on" | "off" (Configuración) */
    fun mode(ctx: Context): String = prefs(ctx).getString("lightMode", "auto") ?: "auto"
    fun setMode(ctx: Context, m: String) { prefs(ctx).edit().putString("lightMode", m).apply() }

    // 29-12 (rendimiento): la memoria total del equipo no cambia nunca: se pregunta UNA vez. Antes cada llamada era una
    // consulta al sistema (getMemoryInfo, otro proceso) y en la guía se hacía en CADA tecla (vista previa → modo liviano)
    @Volatile private var weak: Boolean? = null
    fun weakDevice(ctx: Context): Boolean {
        weak?.let { return it }
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        if (am.isLowRamDevice) return true.also { weak = it }
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return (mi.totalMem in 1 until 1_700_000_000L).also { weak = it }
    }
    /** Solo para las pruebas que simulan otro equipo. */
    internal fun forgetWeak() { weak = null; CatalogMotion.forget(); Calm.forget() }

    fun isOn(ctx: Context): Boolean = when (mode(ctx)) {
        "on" -> true
        "off" -> false
        else -> prefs(ctx).getBoolean("lightAuto", false) || weakDevice(ctx)
    }

    /** Tope de calidad del modo liviano (solo si está encendido) */
    fun cap(ctx: Context, b: TrackSelectionParameters.Builder): TrackSelectionParameters.Builder =
        if (isOn(ctx)) b.setMaxVideoSize(1280, 720).setMaxVideoFrameRate(30) else b

    // Imágenes botadas por el reproductor (las avisa de a 50): si en un minuto se botan 100 o más, el equipo no da abasto
    private var windowStart = 0L
    private var dropped = 0
    /** Devuelve true si recién ahora se encendió el modo liviano (para aplicarlo al reproductor que suena) */
    fun onDropped(ctx: Context, count: Int): Boolean {
        if (mode(ctx) != "auto" || isOn(ctx)) return false
        val now = SystemClock.elapsedRealtime()
        if (now - windowStart > 60_000L) { windowStart = now; dropped = 0 }
        dropped += count
        if (dropped < 100) return false
        prefs(ctx).edit().putBoolean("lightAuto", true).apply()
        dropped = 0
        return true
    }
}
