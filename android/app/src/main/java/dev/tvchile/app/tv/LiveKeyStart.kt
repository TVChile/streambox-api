package dev.tvchile.app.tv

import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener

// Arranque de un canal en vivo directo en la primera imagen completa (1.9.94, pedido del usuario: TeleClásica
// demoraba mucho en iniciar).
//
// Algunos canales (TeleClásica) cortan el video en trozos de 8 s que NO empiezan con una imagen completa: la
// primera llega de 1 a 7 s después del inicio del trozo. El reproductor empieza en el inicio del trozo, así que
// se oía el sonido con la imagen quieta hasta que el reloj llegaba a esa imagen. Aquí, al aparecer la primera
// imagen, si va más de medio segundo adelante de donde está el reproductor, se salta directo a ella: ya está
// bajada (no se pide nada nuevo), y el video empieza a moverse al instante. En los canales bien armados (el trozo
// empieza con imagen completa) la diferencia es ~0 y no se hace nada.
//
// Consumo (REGLA 1): 0 peticiones nuevas (el salto cae dentro de lo ya bajado). Solo una vez por canal abierto.
class LiveKeyStart(private val p: ExoPlayer) : VideoFrameMetadataListener {
    @Volatile private var armed = false
    private val main = Handler(Looper.getMainLooper())

    init { p.setVideoFrameMetadataListener(this) }

    // Llamar cada vez que se empieza a reproducir un canal (o se vuelve al vivo)
    fun arm() { armed = true }

    // Se llama en el hilo del reproductor, justo antes de mostrar cada imagen; solo interesa la primera
    override fun onVideoFrameAboutToBeRendered(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
        if (!armed) return
        armed = false
        main.post { jump(presentationTimeUs) }
    }

    private fun jump(framePeriodUs: Long) {
        runCatching {
            if (!p.isCurrentMediaItemLive) return
            val tl = p.currentTimeline
            if (tl.isEmpty) return
            val period = tl.getPeriod(p.currentPeriodIndex, Timeline.Period())
            // Tiempo de la imagen en la ventana del vivo (la misma escala que currentPosition). Se redondea hacia
            // arriba para que el salto quede justo en la imagen completa (o un poco después), nunca antes
            val frameUs = framePeriodUs + period.positionInWindowUs
            val frameMs = (frameUs + 999) / 1000
            val ahead = frameMs - p.currentPosition
            if (ahead in 500..9_000) p.seekTo(frameMs)
        }
    }

    fun release() { armed = false; p.clearVideoFrameMetadataListener(this) }
}
