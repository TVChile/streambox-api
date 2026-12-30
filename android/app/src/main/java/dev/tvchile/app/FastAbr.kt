package dev.tvchile.app

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.AdaptationCheckpoint
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.google.common.collect.ImmutableList
import java.util.concurrent.ConcurrentHashMap

/**
 * Elección de calidad de películas y series: SUBE, NUNCA BAJA mientras se ve (26-12, pedido del usuario: «la idea es que
 * no se tenga que bajar de calidad», «que no cambie de fuente ni de calidad; haz que la fuente no se pegue»).
 *
 * Parte con la calidad que el servidor viene entregando en esta casa (HostSpeed; así la imagen sale rápido), sube apenas
 * lo que llega alcanza para una mejor y desde ahí se queda. Que el video no se trabe lo resuelven las conexiones (Net.splits,
 * 3 para Vimeos, el adelanto y el colchón), no una imagen peor. Reemplaza lo de «como YouTube» del 16-12 (dejaba un trozo
 * lento y bajaba la calidad 45 s) y la bajada normal de Media3 con menos de 8 s cargados. 0 peticiones.
 */
@OptIn(UnstableApi::class)
class FastAbr private constructor(
    private val tg: TrackGroup, tracks: IntArray, type: Int, meter: BandwidthMeter,
    checkpoints: ImmutableList<AdaptationCheckpoint>, private val state: State,
) : AdaptiveTrackSelection(tg, tracks, type, meter, MIN_UP_MS.toLong(), MAX_DOWN_MS.toLong(), RETAIN_MS.toLong(),
    AdaptiveTrackSelection.DEFAULT_MAX_WIDTH_TO_DISCARD, AdaptiveTrackSelection.DEFAULT_MAX_HEIGHT_TO_DISCARD, FRACTION,
    AdaptiveTrackSelection.DEFAULT_BUFFERED_FRACTION_TO_LIVE_EDGE_FOR_QUALITY_INCREASE, checkpoints, Clock.DEFAULT) {

    companion object {
        // Los mismos de siempre para películas y series (1.9.206): sube con 5 s cargados
        const val MIN_UP_MS = 5_000
        const val MAX_DOWN_MS = 8_000
        const val RETAIN_MS = 25_000
        const val FRACTION = 0.7f
    }

    /** La mejor calidad ya elegida de cada pista: vale para todo el video (Media3 rehace las selecciones al cambiar de pistas). */
    class State {
        internal val floor = ConcurrentHashMap<TrackGroup, Int>()
        /** Parte en la calidad que MasterTrim dejó primera (la guardada). No al volver a la app: ahí se parte en la que se veía. */
        @Volatile var startFirst = true
    }

    class Factory(private val state: State) : AdaptiveTrackSelection.Factory(MIN_UP_MS, MAX_DOWN_MS, RETAIN_MS, FRACTION) {
        override fun createAdaptiveTrackSelection(
            group: TrackGroup, tracks: IntArray, type: Int, bandwidthMeter: BandwidthMeter,
            adaptationCheckpoints: ImmutableList<AdaptationCheckpoint>,
        ): AdaptiveTrackSelection = FastAbr(group, tracks, type, bandwidthMeter, adaptationCheckpoints, state)
    }

    // 30-12 (el usuario: «que parta lo más rápido posible, idealmente instantánea»): la PRIMERA calidad es la que MasterTrim
    // dejó primera en la lista principal (Media3 la numera «0»): la misma que el comienzo guardado (VideoStart) ya dejó en el
    // disco al abrir la ficha. Antes Media3 elegía por su cuenta, descontando lo que tarda en contestar el servidor (con
    // trozos cortos bajaba a la calidad de abajo) o mirando AVERAGE-BANDWIDTH (subía a la de arriba): el reproductor bajaba
    // la lista de OTRA calidad y sus trozos, y lo guardado no servía (medido con un servidor lejano simulado: ~2 s en vez de
    // ~0,3). Desde el 2.º trozo, lo de siempre: sube si alcanza, nunca baja
    private var firstPick = state.startFirst && state.floor[tg] == null
    private val planned: Int = (0 until tg.length).firstOrNull { tg.getFormat(it).id == "0" }?.let { tg.getFormat(it).bitrate } ?: -1

    // La que ya se está viendo (o una menor) siempre «alcanza»: Media3 toma la más alta que alcance, así que nunca baja
    override fun canSelectFormat(format: Format, trackBitrate: Int, effectiveBitrate: Long): Boolean =
        if (firstPick && planned > 0) trackBitrate <= planned
        else trackBitrate <= effectiveBitrate || trackBitrate <= (state.floor[tg] ?: 0)

    override fun updateSelectedTrack(playbackPositionUs: Long, bufferedDurationUs: Long, availableDurationUs: Long,
                                     queue: List<MediaChunk>, mediaChunkIterators: Array<out MediaChunkIterator>) {
        super.updateSelectedTrack(playbackPositionUs, bufferedDurationUs, availableDurationUs, queue, mediaChunkIterators)
        firstPick = false
        val b = selectedFormat.bitrate
        if (b > (state.floor[tg] ?: 0)) state.floor[tg] = b
    }
}
