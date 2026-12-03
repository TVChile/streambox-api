package dev.tvchile.app.tv

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

// Modo túnel (1.9.182: opción de prueba; 1.9.185, pedido del usuario 17-11: ENCENDIDO DE FÁBRICA en la TV). El video y
// el sonido van directo al chip de la TV y la app casi no los toca (así lo hacen las apps de las grandes plataformas
// en Android TV): menos procesador. Solo en la interfaz de TV (en el celular no se usa) y solo con la pantalla de video
// «surface» (En vivo de la TV y películas; la vista previa chica del recuadro no tiene sonido, nunca usa túnel).
// Protección: algunas TV lo tienen mal hecho y queda la pantalla negra. Si un canal con video llega a sonar con túnel
// pero no muestra ninguna imagen en 5 s, ese canal se abre sin túnel (se recuerda en el equipo); si pasa en 3 canales
// distintos, la TV queda sin túnel para todo (`tunnelBroken`). Se apaga a mano en Configuración. 0 peticiones.
@UnstableApi
object Tunnel {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
    fun isOn(ctx: Context): Boolean = prefs(ctx).getBoolean("tunnel", true)
    fun set(ctx: Context, on: Boolean) {
        val e = prefs(ctx).edit().putBoolean("tunnel", on)
        if (on) e.remove("tunnelBroken").remove("tunnelOff") // encenderlo a mano vuelve a probar en todos los canales
        e.apply()
    }
    private fun isTv(ctx: Context): Boolean = !dev.tvchile.app.Device.isDex(ctx) && (ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).getString("uiMode", null)?.let { it == "tv" }
        ?: ((ctx.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION))

    /** ¿Usar túnel para esta dirección? (encendido, en la TV, la TV no lo tiene roto y el canal no falló con él) */
    fun want(ctx: Context, url: String?): Boolean {
        if (!isOn(ctx) || !isTv(ctx)) return false
        val p = prefs(ctx)
        if (p.getBoolean("tunnelBroken", false)) return false
        return url == null || url.hashCode().toString() !in (p.getStringSet("tunnelOff", emptySet()) ?: emptySet())
    }

    /** Este canal no mostró imagen con túnel: se abre sin túnel desde ahora (y con 3 canales así, la TV entera). */
    fun failed(ctx: Context, url: String) {
        val p = prefs(ctx)
        val set = (p.getStringSet("tunnelOff", emptySet()) ?: emptySet()) + url.hashCode().toString()
        p.edit().putStringSet("tunnelOff", set).apply { if (set.size >= 3) putBoolean("tunnelBroken", true) }.apply()
    }

    /** Enciende o apaga el túnel en el reproductor (solo si cambia). */
    fun setFor(p: ExoPlayer, on: Boolean) {
        val ts = p.trackSelector as? DefaultTrackSelector ?: return
        if (ts.parameters.tunnelingEnabled == on) return
        ts.parameters = ts.buildUponParameters().setTunnelingEnabled(on).build()
    }
    fun active(p: ExoPlayer): Boolean = (p.trackSelector as? DefaultTrackSelector)?.parameters?.tunnelingEnabled == true

    /** Películas (PlayerActivity): el túnel si corresponde. */
    fun apply(ctx: Context, p: ExoPlayer) = setFor(p, want(ctx, null))
}
