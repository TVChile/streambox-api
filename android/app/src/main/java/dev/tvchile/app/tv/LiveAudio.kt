package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

// Nivel de sonido del canal en vivo que está sonando (0..1), para que las 3 barritas de "sonando" se muevan con el
// sonido real (pedido del usuario). Se calcula sobre el audio que ya decodifica el reproductor: no baja nada extra ni
// pide permisos (no usa el micrófono).
@OptIn(UnstableApi::class)
object LiveAudio : TeeAudioProcessor.AudioBufferSink {
    @Volatile var level = 0f
    @Volatile var updatedAt = 0L
    @Volatile private var encoding = C.ENCODING_INVALID

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) { this.encoding = encoding }

    override fun handleBuffer(buffer: ByteBuffer) {
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0.0; var n = 0
        when (encoding) {
            C.ENCODING_PCM_16BIT -> while (b.remaining() >= 2 && n < 4096) { val s = b.short / 32768.0; sum += s * s; n++ }
            C.ENCODING_PCM_FLOAT -> while (b.remaining() >= 4 && n < 4096) { val s = b.float.toDouble(); sum += s * s; n++ }
            else -> { level = 0.5f; updatedAt = SystemClock.uptimeMillis(); return } // audio que va directo al receptor
        }
        if (n == 0) return
        level = (sqrt(sum / n) * 4.5).coerceIn(0.0, 1.0).toFloat()
        updatedAt = SystemClock.uptimeMillis()
    }

    // Sin audio nuevo en 300 ms (pausa, corte), las barritas bajan
    fun current(): Float = if (SystemClock.uptimeMillis() - updatedAt > 300) 0f else level
}

// Igual que el del reproductor de películas, pero el audio pasa también por LiveAudio para medir el nivel
@OptIn(UnstableApi::class)
class LiveRenderersFactory(ctx: Context) : DefaultRenderersFactory(ctx) {
    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
    }
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(TeeAudioProcessor(LiveAudio)))
            .setEnableFloatOutput(false)
            .build()
}

// Las 3 barritas azules de "sonando": se mueven con el nivel de LiveAudio (cada una con su propio ritmo)
class EqView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E88E5.toInt() } // azul activo del menú
    private val heights = floatArrayOf(0.3f, 0.5f, 0.4f)
    private val weights = floatArrayOf(0.75f, 1.0f, 0.6f)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val lvl = LiveAudio.current()
        val t = SystemClock.uptimeMillis() / 1000.0
        val gap = width * 0.14f
        val bw = (width - gap * 2) / 3f
        for (i in 0..2) {
            // Cada barra sube con el sonido y oscila a su propio ritmo; en silencio quedan bajitas
            val wobble = (0.55 + 0.45 * kotlin.math.sin(t * (6.0 + i * 2.3) + i)).toFloat()
            val target = (0.18f + lvl * weights[i] * wobble).coerceIn(0.12f, 1f)
            heights[i] += (target - heights[i]) * 0.45f
            val h = height * heights[i]
            val x = i * (bw + gap)
            rect.set(x, height - h, x + bw, height.toFloat())
            canvas.drawRoundRect(rect, bw / 3f, bw / 3f, paint)
        }
        if (isShown) postInvalidateDelayed(60)
    }
}
