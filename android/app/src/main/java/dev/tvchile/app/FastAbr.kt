package dev.tvchile.app

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.chunk.Chunk
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.AdaptationCheckpoint
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.google.common.collect.ImmutableList

/**
 * Elección de calidad «como YouTube» para películas y series (16-12, pedido del usuario: «que precarguen hacia delante
 * igual que YouTube, que funcione todo tan bien como YouTube»).
 *
 * Los reportes de trabadas: muchas películas partían y a los 1–6 s se pegaban 6–30 s (Lilo y Stitch, Zootopia 2, Toy
 * Story 5, Jackie Chan, Futurama, One Piece…). Media3 elige la calidad de cada trozo ANTES de bajarlo y, una vez
 * empezado, lo baja entero aunque vaya lentísimo: un trozo de 10 s de 1080p (3 MB) con un servidor que da 1,7 Mb/s tarda
 * ~14 s y el video queda parado esperándolo, aunque haya una calidad menor que sí alcanza. YouTube (y hls.js, Shaka) hacen
 * lo contrario: si el trozo en curso no va a llegar a tiempo, lo dejan y siguen con una calidad menor.
 *
 * Aquí, mientras baja un trozo de video que no es el de menor calidad, se mide cuánto le llega a ese trozo. Si lo que le
 * falta va a tardar más que el video que queda por delante (+2 s) y hay una calidad menor que alcanza, se deja (Media3
 * pega lo que ya bajó con el trozo nuevo: «splice») y por 45 s no se eligen calidades por encima de lo que llega. Después,
 * la elección normal (sube sola cuando el internet da). Con internet que alcanza no cambia nada: nunca deja un trozo si
 * hay más de 6 s por delante. Como mucho 1 cada 6 s y 3 en 2 min (no queda saltando). 0 peticiones (al revés: menos
 * datos tirados en trozos que no llegaban a tiempo).
 */
@OptIn(UnstableApi::class)
class FastAbr private constructor(
    group: TrackGroup, tracks: IntArray, type: Int, meter: BandwidthMeter,
    checkpoints: ImmutableList<AdaptationCheckpoint>, private val state: State,
) : AdaptiveTrackSelection(group, tracks, type, meter, MIN_UP_MS.toLong(), MAX_DOWN_MS.toLong(), RETAIN_MS.toLong(),
    AdaptiveTrackSelection.DEFAULT_MAX_WIDTH_TO_DISCARD, AdaptiveTrackSelection.DEFAULT_MAX_HEIGHT_TO_DISCARD, FRACTION,
    AdaptiveTrackSelection.DEFAULT_BUFFERED_FRACTION_TO_LIVE_EDGE_FOR_QUALITY_INCREASE, checkpoints, Clock.DEFAULT) {

    companion object {
        // Los mismos de siempre para películas y series (1.9.206): sube con 5 s cargados, baja solo con menos de 8 s
        const val MIN_UP_MS = 5_000
        const val MAX_DOWN_MS = 8_000
        const val RETAIN_MS = 25_000
        const val FRACTION = 0.7f
        private const val MEASURE_MS = 1_500L // tiempo mínimo midiendo el trozo antes de decidir
        private const val AHEAD_OK_MS = 6_000L // con más video por delante, el trozo termina tranquilo
        private const val CAP_MS = 45_000L
        private const val GAP_MS = 6_000L
        private const val WINDOW_MS = 120_000L
        private const val MAX_IN_WINDOW = 3
    }

    /** Lo que comparten las selecciones de un mismo reproductor (Media3 las vuelve a crear al cambiar de pistas). */
    class State {
        @Volatile var capBps = Long.MAX_VALUE
        @Volatile var capUntil = 0L
        @Volatile var abandoned = 0
        private val recent = ArrayDeque<Long>()

        fun cap(now: Long): Long = if (now < capUntil) capBps else Long.MAX_VALUE

        @Synchronized fun allow(now: Long): Boolean {
            while (recent.isNotEmpty() && now - recent.first() > WINDOW_MS) recent.removeFirst()
            if (recent.size >= MAX_IN_WINDOW || (recent.isNotEmpty() && now - recent.last() < GAP_MS)) return false
            recent.addLast(now)
            return true
        }
    }

    class Factory(private val state: State) : AdaptiveTrackSelection.Factory(MIN_UP_MS, MAX_DOWN_MS, RETAIN_MS, FRACTION) {
        override fun createAdaptiveTrackSelection(
            group: TrackGroup, tracks: IntArray, type: Int, bandwidthMeter: BandwidthMeter,
            adaptationCheckpoints: ImmutableList<AdaptationCheckpoint>,
        ): AdaptiveTrackSelection = FastAbr(group, tracks, type, bandwidthMeter, adaptationCheckpoints, state)
    }

    private var seen: Chunk? = null
    private var seenAt = 0L
    private var seenBytes = 0L

    override fun canSelectFormat(format: Format, trackBitrate: Int, effectiveBitrate: Long): Boolean =
        trackBitrate <= effectiveBitrate && trackBitrate <= state.cap(SystemClock.elapsedRealtime())

    override fun shouldCancelChunkLoad(playbackPositionUs: Long, loadingChunk: Chunk, queue: List<MediaChunk>): Boolean {
        if (loadingChunk !is MediaChunk) return false
        val idx = indexOf(loadingChunk.trackFormat)
        if (idx == C.INDEX_UNSET || idx >= length() - 1) return false // ya es la menor calidad: nada que ganar
        val now = SystemClock.elapsedRealtime()
        if (loadingChunk !== seen) { seen = loadingChunk; seenAt = now; seenBytes = loadingChunk.bytesLoaded(); return false }
        val elapsed = now - seenAt
        if (elapsed < MEASURE_MS) return false
        val loaded = loadingChunk.bytesLoaded()
        val bps = (loaded - seenBytes) * 8_000.0 / elapsed // lo que le llega a ESTE trozo
        val durUs = loadingChunk.endTimeUs - loadingChunk.startTimeUs
        if (durUs <= 0) return false
        val fmt = loadingChunk.trackFormat
        // La lista dice el máximo (BANDWIDTH); un trozo real pesa ~80 % de eso
        val fmtBps = if (fmt.averageBitrate > 0) fmt.averageBitrate.toDouble() else fmt.bitrate * 0.8
        if (fmtBps <= 0) return false
        val expected = fmtBps / 8 * durUs / 1e6
        if (loaded >= expected) return false
        val leftMs = (expected - loaded) * 8_000.0 / maxOf(bps, 1.0)
        val aheadMs = (loadingChunk.startTimeUs + durUs * (loaded / expected) - playbackPositionUs) / 1_000.0
        if (aheadMs > AHEAD_OK_MS || leftMs < aheadMs + 2_000) return false
        // La calidad menor que alcanza (la más alta ≤ 80 % de lo que llega); si ninguna, la menor de todas
        var lower = length() - 1
        for (i in idx + 1 until length()) if (getFormat(i).bitrate <= bps * 0.8) { lower = i; break }
        val lowBps = getFormat(lower).bitrate.toDouble().coerceAtLeast(1.0)
        // Solo vale la pena si su trozo entero llega antes (con margen) que lo que falta de este
        val lowMs = lowBps * 0.8 / 8 * durUs / 1e6 * 8_000.0 / maxOf(bps, 1.0)
        if (lowMs > leftMs * 0.8) return false
        if (!state.allow(now)) return false
        state.capBps = maxOf(lowBps.toLong(), (bps * 0.8).toLong())
        state.capUntil = now + CAP_MS
        state.abandoned++
        seen = null
        return true
    }
}
