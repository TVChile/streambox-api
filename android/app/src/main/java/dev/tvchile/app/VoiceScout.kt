package dev.tvchile.app

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lo que ya está sonando, convertido en «voz» (SubSync) mientras pasa hacia los parlantes: no cambia el sonido ni baja nada.
 * Es lo único que se escucha en Nuve+, torrents y Telegram, y lo que mantiene calzado el subtítulo durante la película.
 */
@OptIn(UnstableApi::class)
class VoiceTap : BaseAudioProcessor() {
    private class Seg(val rate: Int, val talk: VoiceNet.Talk?) { val v = FloatList(); val base = ArrayList<Double>(); @Volatile var frames = 0L; @Volatile var exact = false }
    private val segs = ArrayList<Seg>()
    private var voice: SubSync.Voice? = null
    private var chans = 0
    private var hz = 0
    @Volatile private var cur: Seg? = null
    /** Con un subtítulo por calzar, lo que suena pasa además por VoiceNet (en su propio hilo: el sonido no espera). */
    @Volatile var deep = false
    private var net: java.util.concurrent.ExecutorService? = null
    fun release() { deep = false; net?.shutdownNow(); net = null }

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        chans = f.channelCount; hz = f.sampleRate
        return f
    }
    override fun onFlush() {
        val s = Seg(hz.takeIf { it > 0 } ?: return, if (deep && VoiceNet.ready) VoiceNet.Talk(hz, chans) else null); cur = s
        voice = SubSync.Voice(hz, chans) { x -> s.v.add(x) }
        synchronized(segs) { segs.removeAll { it.v.size < 250 }; segs += s; while (segs.size > 24) segs.removeAt(0) }
    }
    override fun queueInput(input: ByteBuffer) {
        val n = input.remaining(); if (n == 0) return
        if (deep && VoiceNet.ready && cur?.talk == null) onFlush()
        val s = cur
        if (s != null && chans > 0) {
            s.talk?.let { t -> val c = ShortArray(n / 2); input.order(ByteOrder.nativeOrder()).asShortBuffer().get(c); runCatching { (net ?: java.util.concurrent.Executors.newSingleThreadExecutor(Bg.factory("subs-voz", VoiceScout.PRIO)).also { x -> net = x }).execute { t.add(java.nio.ShortBuffer.wrap(c)) } } }
            voice?.add(input.order(ByteOrder.nativeOrder()).asShortBuffer()); s.frames += n / (2 * chans) }
        val o = replaceOutputBuffer(n); o.put(input); o.flip()
    }

    /** Cada tanto, con el video andando: a qué segundo del video corresponde lo que pasó por aquí. */
    fun mark(posMs: Long) {
        val s = cur ?: return
        if (s.exact || s.frames <= 0 || s.base.size >= 40) return
        // Lo que entró aquí suena un poco después (la cola de salida del equipo): se descuenta como en SkipIntro
        s.base += posMs + LAT_MS - s.frames * 1000.0 / s.rate
    }
    /**
     * Lo que ya pasó por aquí termina en el segundo [endUs] del video. Lo dice la entrada del sonido ([sink]): exacto. 29-12
     * (Happy Feet): estimado con la posición y una demora fija, en el celular quedaba 0,36 s corrido.
     */
    private fun sync(endUs: Long) {
        val s = cur ?: return
        if (s.frames <= 0 || (s.exact && s.base.size >= 40)) return
        if (!s.exact) { s.base.clear(); s.exact = true }
        s.base += endUs / 1000.0 - s.frames * 1000.0 / s.rate
    }
    /** La salida de sonido del reproductor, avisando a qué segundo del video corresponde lo que entra. */
    fun sink(to: AudioSink): AudioSink = object : androidx.media3.exoplayer.audio.ForwardingAudioSink(to) {
        private var offset = 0L; private var bytesPerSec = 0L; private var size = 0; private var fresh = true
        override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offset = outputStreamOffsetUs; super.setOutputStreamOffsetUs(outputStreamOffsetUs) }
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            bytesPerSec = if (inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW && inputFormat.pcmEncoding == C.ENCODING_PCM_16BIT) inputFormat.sampleRate * 2L * inputFormat.channelCount else 0L
            fresh = true; super.configure(inputFormat, specifiedBufferSize, outputChannels)
        }
        override fun flush() { fresh = true; super.flush() }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (fresh) size = buffer.remaining()
            fresh = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            if (fresh && bytesPerSec > 0) sync(presentationTimeUs - offset + size * 1_000_000L / bytesPerSec)
            return fresh
        }
    }
    fun forget() { synchronized(segs) { segs.clear() }; cur = null }

    /** Los tramos escuchados entre [from] y [to] (s), de más de 14 s. */
    fun windows(from: Double = 0.0, to: Double = 1e9): List<SubSync.Win> = synchronized(segs) { segs.toList() }.mapNotNull { s ->
        val b = s.base.toList().sorted().takeIf { it.size >= 3 }?.let { it[it.size / 2] / 1000 } ?: return@mapNotNull null
        val all = s.v.copy(); val step = SubSync.HOP_MS / 1000.0
        val i = ((from - b) / step).toInt().coerceIn(0, all.size); val j = ((to - b) / step).toInt().coerceIn(i, all.size)
        if ((j - i) * step < 14) null else SubSync.Win(b + i * step, all.copyOfRange(i, j), s.talk?.hops(all.size)?.copyOfRange(i, j))
    }
    private class FloatList { private var a = FloatArray(1024); @Volatile var size = 0; private set
        @Synchronized fun add(x: Float) { if (size == a.size) a = a.copyOf(size * 2); a[size] = x; size++ }
        @Synchronized fun copy(): FloatArray = a.copyOf(size) }
    private companion object { const val LAT_MS = 250.0 }
}

/**
 * Escucha tramos del video repartidos por toda la película sin que suenen ni se vean: un reproductor aparte, solo con el
 * sonido, cuya «salida» es [Ear] y avanza tan rápido como llegan los datos (15 s en menos de 1 s). Le cede internet al que se está
 * viendo: mientras [allow] diga que no, espera. [plan]: (desde, largo) en ms, en el orden en que conviene escucharlos.
 */
@OptIn(UnstableApi::class)
class VoiceScout(private val ctx: Context, private val item: MediaItem, private val sources: MediaSource.Factory, private var plan: List<Pair<Long, Long>>,
    private val lowest: Boolean, private val onWin: (SubSync.Win) -> Unit, private val onEnd: () -> Unit, private val direct: VoiceDirect? = null, private val cleanup: () -> Unit = {}) {
    private val ui = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var thread: HandlerThread? = null
    private var at = 0
    private var ended = false
    private val limit = Runnable { end() }

    fun start() {
        if (plan.isEmpty()) return end()
        val d = direct ?: return listen()
        ui.postDelayed(limit, MAX_MS)
        // Lo que no se pueda sacar directo del trozo lo escucha el reproductor escondido
        d.start({ w -> ui.post { if (!ended) onWin(w) } }) { miss -> ui.post { if (!ended) { plan = miss.map { plan[it] }; if (plan.isEmpty()) end() else listen() } } }
    }
    private fun listen() {
        val ear = Ear { gen, win -> ui.post { if (!ended && gen == at) { ui.removeCallbacks(stuck); ui.postDelayed(stuck, STUCK_MS); onWin(win); step() } } }.also { this.ear = it }
        val th = HandlerThread("subs-voces", PRIO).also { it.start(); thread = it }
        val r = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink = ear
            override fun buildVideoRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener, allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>) {}
            override fun buildTextRenderers(context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {}
            override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, enableDecoderFallback: Boolean,
                audioSink: AudioSink, eventHandler: Handler, eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener, out: ArrayList<Renderer>) {
                super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
                FfmpegGate.wrap(out)
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(ctx, r).setMediaSourceFactory(sources).setPlaybackLooper(th.looper)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(4_000, 4_000, 250, 500) /* solo lo que se va a escuchar; con 1–2 s, un trozo cuyo sonido termina antes de lo que dice la lista lo dejaba trabado */.setTargetBufferBytes(12 * 1024 * 1024).build()).build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setPreferredAudioLanguages("es-419", "es").setForceLowestBitrate(lowest)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { why = "${error.errorCodeName} ${error.cause?.javaClass?.simpleName}"; if (errors++ < 2 && at < plan.size - 1) { step(); p.prepare() } else end() }
            override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_ENDED) ear.finish() }
        })
        player = p
        ear.expect(0, plan[0].second)
        p.setMediaItem(item, plan[0].first)
        p.playWhenReady = true
        p.prepare()
        ui.removeCallbacks(limit); ui.postDelayed(limit, MAX_MS)
        ui.postDelayed(stuck, STUCK_MS)
    }
    // Un pedazo que no llega en 30 s: se prueba el siguiente
    private val stuck: Runnable = object : Runnable { override fun run() { if (ended) return; skipped++; step(); player?.prepare(); if (!ended) ui.postDelayed(this, STUCK_MS) } }
    private var skipped = 0
    private var why: String? = null
    fun state() = (direct?.let { it.state() + " · " } ?: "") + if (player == null) "sin reproductor" else "pedazo ${at + 1}, saltados $skipped, errores $errors${why?.let { " ($it)" } ?: ""}, ${player?.let { "estado ${it.playbackState} en ${it.currentPosition / 1000} s, cargado ${(it.bufferedPosition - it.currentPosition) / 1000} s" } ?: "cerrado"}"
    private var errors = 0
    private var ear: Ear? = null

    private fun step() {
        at++
        val n = plan.getOrNull(at) ?: return end()
        ear?.expect(at, n.second)
        player?.seekTo(n.first)
    }
    private fun end() { if (ended) return; stop(); onEnd() }
    fun stop() {
        if (ended) return
        ended = true; ui.removeCallbacks(limit); ui.removeCallbacks(stuck)
        direct?.stop(); player?.release(); player = null
        thread?.quitSafely(); thread = null
        cleanup()
    }

    /** Una salida de sonido que no suena: mide la voz y dice que ya «tocó» todo lo que recibió. */
    private class Ear(private val done: (Int, SubSync.Win) -> Unit) : AudioSink {
        private var fmt: Format? = null
        private var voice: SubSync.Voice? = null
        private var talk: VoiceNet.Talk? = null
        private var v = ArrayList<Float>()
        private var start = -1L
        private var end = AudioSink.CURRENT_POSITION_NOT_SET
        private var offset = 0L
        private var toEnd = false
        private var params = PlaybackParameters.DEFAULT
        @Volatile private var gen = 0
        @Volatile private var want = 0
        private var sent = -1
        private var genSeen = -1

        fun expect(g: Int, ms: Long) { want = (ms / SubSync.HOP_MS).toInt(); gen = g }
        fun finish() { synchronized(this) { if (v.size * SubSync.HOP_MS >= 8_000) send() } }
        private fun send() { if (sent == gen) return; sent = gen; done(gen, SubSync.Win((start - offset) / 1e6, v.toFloatArray(), talk?.hops(v.size))) }

        override fun setListener(listener: AudioSink.Listener) {}
        override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getFormatSupport(format: Format) = if (format.sampleMimeType == MimeTypes.AUDIO_RAW && format.pcmEncoding == C.ENCODING_PCM_16BIT)
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getCurrentPositionUs(sourceEnded: Boolean) = end
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) { fmt = inputFormat; clear() }
        override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offset = outputStreamOffsetUs }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val f = fmt ?: return true
            synchronized(this) {
                val frames = buffer.remaining() / (2 * f.channelCount)
                if (genSeen != gen) { genSeen = gen; clear() }
                if (start < 0) { start = presentationTimeUs; voice = SubSync.Voice(f.sampleRate, f.channelCount) { v.add(it) }; talk = if (VoiceNet.ready) VoiceNet.Talk(f.sampleRate, f.channelCount) else null }
                if (sent != gen) buffer.order(ByteOrder.nativeOrder()).asShortBuffer().let { voice?.add(it); talk?.add(it) }
                end = presentationTimeUs + frames * 1_000_000L / f.sampleRate
                buffer.position(buffer.limit())
                if (v.size >= want && want > 0) send()
            }
            return true
        }
        private fun clear() { v = ArrayList(); start = -1; voice = null; talk = null }
        override fun flush() { synchronized(this) { clear(); end = AudioSink.CURRENT_POSITION_NOT_SET; toEnd = false } }
        override fun reset() = flush()
        override fun playToEndOfStream() { toEnd = true }
        override fun isEnded() = toEnd
        override fun hasPendingData() = end != AudioSink.CURRENT_POSITION_NOT_SET && !toEnd
        override fun play() {}
        override fun pause() {}
        override fun handleDiscontinuity() {}
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { params = playbackParameters }
        override fun getPlaybackParameters(): PlaybackParameters = params
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
        override fun getSkipSilenceEnabled() = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) {}
        override fun getAudioAttributes(): AudioAttributes? = null
        override fun setAudioSessionId(audioSessionId: Int) {}
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
        override fun getAudioTrackBufferSizeUs() = 0L
        override fun enableTunnelingV21() {}
        override fun disableTunneling() {}
        override fun setVolume(volume: Float) {}
    }

    companion object {
        // 29-12 (reporte «calce» del celular: 7 s bajados y sin avanzar en 23 s; el usuario: «se corrigió, pero tardó harto»): con
        // prioridad «de fondo» Android le da a un hilo un pedacito de los núcleos lentos mientras se ve un video (y sus hilos
        // hijos, los que bajan y decodifican, la heredan). Algo menos que lo normal, pero sin caer en ese grupo
        const val PRIO = 4
        private const val STUCK_MS = 30_000L
        private const val MAX_MS = 15 * 60_000L

        /**
         * Pedazos de ~15 s: 8 repartidos por toda la película y otros 8 entremedio por si hacen falta (casi siempre bastan 6 o
         * 7). [segs]: los trozos de la lista (desde, largo): se toman trozos enteros, así no se baja nada que no se escuche.
         */
        /** Los mismos lugares de [spread], como parte del total. */
        val PLACES = doubleArrayOf(0.3, 0.75).flatMap { x -> intArrayOf(4, 1, 6, 3, 0, 5, 2, 7).map { i -> 0.03 + 0.92 * (i + x) / 8 } }
        fun spread(durMs: Long, segs: List<Pair<Long, Long>> = emptyList()): List<Pair<Long, Long>> {
            if (durMs < 300_000) return emptyList()
            return PLACES.map { (it * durMs).toLong() }.map { at ->
                val j = segs.indexOfFirst { it.first + it.second > at }; if (j < 0) return@map at to 15_000L
                var len = 0L; var k = j; while (k < segs.size && len < 14_000) len += segs[k++].second
                // Un poco adentro por los dos lados: justo en el borde el reproductor pediría también el trozo vecino
                segs[j].first + 20 to minOf(len - 150, 16_000)
            }
        }

        /** Los pedidos esperan mientras [allow] diga que no (el video que se ve va primero). */
        fun gate(up: DataSource.Factory, allow: () -> Boolean): DataSource.Factory = DataSource.Factory {
            val d = up.createDataSource()
            object : DataSource by d {
                override fun open(dataSpec: DataSpec): Long { hold(); return d.open(dataSpec) }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int { hold(); return d.read(buffer, offset, length) }
                override fun getResponseHeaders() = d.responseHeaders
                private fun hold() { while (!allow()) try { Thread.sleep(150) } catch (e: InterruptedException) { throw java.io.InterruptedIOException() } }
            }
        }
    }
}
