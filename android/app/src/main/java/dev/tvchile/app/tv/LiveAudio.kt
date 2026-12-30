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
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

// Nivel de sonido del canal en vivo que está sonando (0..1), para que las 3 barritas de "sonando" se muevan con el
// sonido real (pedido del usuario). Se calcula sobre el audio que ya decodifica el reproductor: no baja nada extra ni
// pide permisos (no usa el micrófono).
@OptIn(UnstableApi::class)
object LiveAudio : TeeAudioProcessor.AudioBufferSink {
    // Tres bandas (graves, medios, agudos), 0..1, con ganancia automática: así las barritas usan todo su alto con
    // cualquier canal, esté fuerte o bajito (pedido del usuario: que se muevan más)
    val bands = FloatArray(3)
    @Volatile var updatedAt = 0L
    @Volatile private var encoding = C.ENCODING_INVALID
    @Volatile private var channels = 2
    private var lpLow = 0.0; private var lpHigh = 0.0
    private val peak = doubleArrayOf(0.02, 0.02, 0.02)

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.encoding = encoding; channels = channelCount.coerceAtLeast(1); lpLow = 0.0; lpHigh = 0.0
    }

    // Solo mide mientras las barritas se ven (guía abierta): con la guía cerrada no gasta nada
    @Volatile var active = true

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!active) return
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val step = channels
        val e = DoubleArray(3); var n = 0
        while (n < 2048) {
            val x = when (encoding) {
                C.ENCODING_PCM_16BIT -> { if (b.remaining() < 2 * step) break; val v = b.short / 32768.0; repeat(step - 1) { b.short }; v }
                C.ENCODING_PCM_FLOAT -> { if (b.remaining() < 4 * step) break; val v = b.float.toDouble(); repeat(step - 1) { b.float }; v }
                else -> { for (i in 0..2) bands[i] = 0.6f; updatedAt = SystemClock.uptimeMillis(); return } // va directo al receptor
            }
            // Filtros simples: graves (bajo ~300 Hz), agudos (sobre ~3 kHz) y medios (el resto)
            lpLow += 0.04 * (x - lpLow)
            lpHigh += 0.45 * (x - lpHigh)
            val low = lpLow; val high = x - lpHigh; val mid = lpHigh - lpLow
            e[0] += low * low; e[1] += mid * mid; e[2] += high * high; n++
        }
        if (n == 0) return
        for (i in 0..2) {
            val rms = sqrt(e[i] / n)
            // Ganancia automática: el pico sube rápido y baja lento
            peak[i] = if (rms > peak[i]) rms else maxOf(0.004, peak[i] * 0.995)
            bands[i] = (rms / peak[i]).coerceIn(0.0, 1.0).toFloat()
        }
        updatedAt = SystemClock.uptimeMillis()
    }

    // Sin audio nuevo en 300 ms (pausa, corte), las barritas bajan
    fun band(i: Int): Float = if (SystemClock.uptimeMillis() - updatedAt > 300) 0f else bands[i]
}

// Volumen por canal (pedido del usuario, 09-11: hay canales que suenan más fuerte o más bajo que otros). En /tv se
// elige de 25 a 300 % (columna `volume`); la app multiplica el sonido ya decodificado por ese factor, así se puede
// BAJAR y también AMPLIFICAR (el volumen del reproductor solo llega a 100 %). Al amplificar, lo que se pasa del máximo
// se recorta suave (sin chasquidos). 0 peticiones: es solo una cuenta sobre el audio que ya suena.
@OptIn(UnstableApi::class)
class LiveGain(private val meter: Boolean = true) : BaseAudioProcessor() {
    // Volumen puesto en /tv (factor). 1.9.180: sin «Volumen parejo» (pedido del usuario 17-11: «quita lo de medir
    // volumen… que se ahorre esos recursos»): solo se aplica el volumen de /tv; en 100 % el sonido pasa sin tocarse
    @Volatile var gain = 1f
    @Volatile private var jump = true

    // Volumen del canal que va a sonar (de /tv). Al cambiar de canal se aplica al instante; `smooth` (el mismo canal con
    // otro volumen puesto en /tv) se acerca suave (~2 s)
    fun setChannel(pct: Int, smooth: Boolean = false) {
        gain = factor(pct)
        if (!smooth) jump = true
    }

    private var applied = 1f
    private var chans = 0; private var rate = 0

    // Solo PCM de 16 bits (lo que entrega el reproductor en vivo); el sonido que va directo al receptor (Dolby) no se toca
    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        chans = f.channelCount; rate = f.sampleRate
        if (meter) LiveAudio.flush(rate, chans, C.ENCODING_PCM_16BIT)
        return f
    }

    override fun onFlush() { if (meter && chans > 0) LiveAudio.flush(rate, chans, C.ENCODING_PCM_16BIT) }
    override fun onReset() { chans = 0; rate = 0 }

    override fun queueInput(input: ByteBuffer) {
        val n = input.remaining()
        if (n == 0) return
        val out = replaceOutputBuffer(n)
        val want = gain
        if (jump) { applied = want; jump = false }
        else if (applied != want) {
            val frames = if (chans > 0) n / (2 * chans) else 0
            val step = if (rate > 0) (frames.toFloat() / (rate * 2f)).coerceAtMost(1f) else 1f
            applied += (want - applied) * step
            if (kotlin.math.abs(applied - want) < 0.002f) applied = want
        }
        val g = applied
        if (g == 1f) { out.put(input) }
        else {
            // De a bloque (un arreglo) en vez de muestra por muestra (1.9.180: menos procesador, mismo sonido)
            val count = n / 2
            if (pcm.size < count) pcm = ShortArray(count)
            val a = pcm
            input.order(ByteOrder.nativeOrder()).asShortBuffer().get(a, 0, count)
            input.position(input.position() + count * 2)
            for (i in 0 until count) a[i] = clip(a[i] * g)
            out.order(ByteOrder.nativeOrder()).asShortBuffer().put(a, 0, count)
            out.position(out.position() + count * 2)
            if (input.hasRemaining()) out.put(input)
        }
        out.flip()
        // Las barritas (1.9.182): se miden aquí mismo, sobre lo que ya salió, solo con la guía abierta. Antes el
        // sonido pasaba además por un 2.º paso (TeeAudioProcessor) que lo copiaba entero otra vez, siempre
        if (meter && LiveAudio.active) LiveAudio.handleBuffer(out)
    }
    private var pcm = ShortArray(0)

    companion object {
        // Volumen del canal (en %) como factor; 100 = sin cambio
        fun factor(pct: Int) = pct.coerceIn(25, 300) / 100f
        // Hasta el 80 % del máximo, tal cual; de ahí arriba se curva suave hasta el tope (sin cortes bruscos)
        private const val KNEE = 26214f; private const val MAX = 32767f
        fun clip(v: Float): Short {
            val a = kotlin.math.abs(v)
            if (a <= KNEE) return v.toInt().toShort()
            val over = (a - KNEE) / (MAX - KNEE)
            val y = KNEE + (MAX - KNEE) * (over / (1f + over))
            return (if (v < 0) -y else y).toInt().toShort()
        }
    }
}

// Igual que el del reproductor de películas, pero el audio pasa por LiveGain, que aplica el volumen del canal y mide
// el nivel para las barritas (cada reproductor tiene el suyo: `gain`)
@OptIn(UnstableApi::class)
class LiveRenderersFactory(ctx: Context, val gain: LiveGain = LiveGain()) : DefaultRenderersFactory(ctx) {
    init {
        // 1.9.183: FFmpeg (librería de sonido de reserva, ~1,4 MB nativa + su memoria) solo si este equipo NO trae sus
        // propios decodificadores de los sonidos de los canales; casi todas las TV y celulares los traen, así que en
        // ellos no se carga nunca. Antes se cargaba siempre al abrir el primer canal.
        setExtensionRendererMode(if (platformAudioOk) EXTENSION_RENDERER_MODE_OFF else EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
    }
    companion object {
        // AAC (casi todos), AC3/E-AC3 (Dolby, canales de cable) y MPEG capa 2 (algunos canales en TS). Se revisa una vez.
        // 05-12: NUNCA espera la lista de decodificadores (en el TV box la 1.ª lectura tardó 7,5 s con la pantalla
        // congelada). Si todavía no está, se agrega la pieza de FFmpeg igual: va envuelta (FfmpegGate) y para los sonidos
        // que el equipo sabe tocar responde «no» sin cargar su librería, así que el resultado es el mismo
        private var known: Boolean? = null
        val platformAudioOk: Boolean get() {
            known?.let { return it }
            val names = dev.tvchile.app.Codecs.allReady ?: return false
            return listOf("audio/mp4a-latm", "audio/ac3", "audio/eac3", "audio/mpeg-l2").all { it in names }.also { known = it }
        }
    }
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(gain)) // volumen y barritas en una sola pasada (1.9.182)
            .setEnableFloatOutput(false)
            .build()

    // 22-11: si igual se usa FFmpeg (equipo sin algún decodificador, o películas con volumen de canal), solo para el
    // sonido que el equipo no sabe tocar
    override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
        enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: android.os.Handler,
        eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        dev.tvchile.app.FfmpegGate.wrap(out)
    }
}

// Las 3 barritas azules de "sonando" (graves, medios, agudos): suben rápido con el golpe del sonido y bajan suave,
// a 30 cuadros por segundo (1.9.53; antes 60), azul sólido y puntas redondas (pedido del usuario: movimiento "más premium", sin degradado)
class EqView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E88E5.toInt() } // azul activo, sólido (sin degradado)
    private val heights = floatArrayOf(0.2f, 0.2f, 0.2f)
    private val order = intArrayOf(1, 0, 2) // barra del medio = graves (la más alta), como los ecualizadores
    private val rect = RectF()
    private var last = 0L

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 16f else (now - last).coerceIn(1, 100).toFloat()
        last = now
        val gap = width * 0.16f
        val bw = (width - gap * 2) / 3f
        for (i in 0..2) {
            val lvl = LiveAudio.band(order[i])
            // Exagerado: curva que levanta los niveles medios; mínimo 15 % para que nunca desaparezcan
            val target = 0.15f + 0.85f * Math.pow(lvl.toDouble(), 0.6).toFloat()
            // Sube rápido (ataque) y baja más lento (caída), sin saltos aunque el equipo dibuje más o menos cuadros
            val k = if (target > heights[i]) 1f - Math.pow(0.55, dt / 16.0).toFloat() else 1f - Math.pow(0.86, dt / 16.0).toFloat()
            heights[i] += (target - heights[i]) * k
            val h = height * heights[i]
            val x = i * (bw + gap)
            rect.set(x, height - h, x + bw, height.toFloat())
            canvas.drawRoundRect(rect, bw / 2f, bw / 2f, paint)
        }
        // 30 cuadros por segundo (1.9.53, rendimiento): a 60 obligaba a redibujar la guía entera el doble de veces.
        // En la TV la mueve el reloj único de la guía (`driven`, 1.9.180): junto con el fondo borroso, en el mismo cuadro
        // 29-12: quietas (sin sonido y ya abajo) no se redibujan 30 veces por segundo: se mira 4 veces por segundo si
        // empezó a sonar (en el celular la fila del canal que suena se redibujaba sin parar aunque no hubiera sonido)
        if (isShown && !driven) postInvalidateDelayed(if (idle()) 250 else 33)
    }

    /** La mueve otro (el reloj de la guía de la TV) en vez de pedirse cuadros sola. */
    var driven = false

    /** Quieta: sin sonido y las barritas ya abajo (no hace falta redibujarla). */
    fun idle(): Boolean = (0..2).all { LiveAudio.band(it) == 0f && heights[it] < 0.16f }
}
