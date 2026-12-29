package dev.tvchile.app

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * El video de siempre, pero con [hold] junta datos sin abrir el decodificador (29-12, el relevo de la imagen: la copia nueva se
 * arma mientras la película sigue, y hay TV que solo pueden tener un decodificador de video abierto a la vez).
 */
@OptIn(UnstableApi::class)
class HeldVideoRenderer(ctx: Context, factory: MediaCodecAdapter.Factory, selector: MediaCodecSelector, joinMs: Long, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener, dropped: Int) :
    MediaCodecVideoRenderer(ctx, factory, selector, joinMs, fallback, handler, listener, dropped) {
    @Volatile var hold = true
    override fun shouldInitCodec(codecInfo: MediaCodecInfo): Boolean = !hold && super.shouldInitCodec(codecInfo)
}
