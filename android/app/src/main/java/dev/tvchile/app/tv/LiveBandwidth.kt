package dev.tvchile.app.tv

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

// Velocidad de internet compartida (1.9.163): antes cada reproductor (y cada cambio de canal desde la reserva) partía
// suponiendo 2,5 Mb/s; con internet lento elegía al principio una calidad muy alta (tarda más en arrancar) y con
// internet rápido arrancaba bajo y saltaba de calidad. Ahora todos los reproductores de En vivo usan UNA medición y
// lo medido se guarda en el equipo para la próxima vez que se abra la app. 0 peticiones.
@UnstableApi
object LiveBandwidth {
    @Volatile private var meter: DefaultBandwidthMeter? = null
    fun get(ctx: Context): DefaultBandwidthMeter = meter ?: synchronized(this) {
        meter ?: run {
            val saved = ctx.getSharedPreferences("player", Context.MODE_PRIVATE).getLong("bwEst", 2_500_000L)
            DefaultBandwidthMeter.Builder(ctx.applicationContext).setInitialBitrateEstimate(saved.coerceIn(800_000L, 30_000_000L)).build()
        }.also { meter = it }
    }
    fun save(ctx: Context) {
        val est = meter?.bitrateEstimate ?: return
        if (est > 0) ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putLong("bwEst", est).apply()
    }
}
