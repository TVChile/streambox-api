package dev.tvchile.app.tv

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

// Modo túnel (1.9.182, pedido del usuario 17-11: «que el reproductor consuma mucho menos recursos»; opción para probar,
// APAGADA de fábrica). El video y el sonido van directo al chip de la TV y la app casi no los toca (así lo hacen las
// apps de las grandes plataformas en Android TV): menos procesador. Pero algunas TV lo tienen mal hecho (pantalla
// negra o sin sonido), y con él la TV no avisa las imágenes botadas (el modo liviano automático no se entera). Por eso
// se enciende a mano en Configuración → Imagen y reproductor. Solo vale con la pantalla de video «surface» (En vivo de
// la TV y películas): la vista previa chica del recuadro no tiene sonido, así que nunca usa túnel. 0 peticiones.
@UnstableApi
object Tunnel {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
    fun isOn(ctx: Context): Boolean = prefs(ctx).getBoolean("tunnel", false)
    fun set(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("tunnel", on).apply() }

    /** Pide el modo túnel al reproductor si está encendido (si la TV no puede, la librería sigue como siempre). */
    fun apply(ctx: Context, p: ExoPlayer) {
        if (!isOn(ctx)) return
        val ts = p.trackSelector as? DefaultTrackSelector ?: return
        ts.parameters = ts.buildUponParameters().setTunnelingEnabled(true).build()
    }
}
