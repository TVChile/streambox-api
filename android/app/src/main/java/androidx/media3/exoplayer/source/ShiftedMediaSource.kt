package androidx.media3.exoplayer.source

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Allocator

/** Un video o sonido corrido [offsetUs] en el tiempo: lo que en él va en t sale en t + offsetUs. Va en este paquete porque
 *  TimeOffsetMediaPeriod (lo que Media3 usa por dentro en MergingMediaSource) no se ve desde afuera. */
@OptIn(UnstableApi::class)
class ShiftedMediaSource(source: MediaSource, private val offsetUs: Long) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        TimeOffsetMediaPeriod(super.createPeriod(id, allocator, startPositionUs - offsetUs), offsetUs)
    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as TimeOffsetMediaPeriod).wrappedMediaPeriod)
}
