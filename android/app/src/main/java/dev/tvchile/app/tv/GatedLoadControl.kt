package dev.tvchile.app.tv

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

// Control de carga del reproductor en vivo con un freno para la RESERVA (1.9.114): mientras el canal espera en
// reserva (`limited`), se baja solo ~2 s (un trozo) y se para; al pasar a ser el principal se quita el freno y
// vuelve al búfer grande de siempre (no se achica: el usuario lo rechazó en la 1.9.26). Todo lo demás, igual que
// DefaultLoadControl.
@UnstableApi
class GatedLoadControl(private val d: DefaultLoadControl) : LoadControl by d {
    @Volatile var limited = false

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (limited && parameters.bufferedDurationUs >= 2_000_000L) return false
        return d.shouldContinueLoading(parameters)
    }
}
