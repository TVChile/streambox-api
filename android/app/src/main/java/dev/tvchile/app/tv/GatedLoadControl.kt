package dev.tvchile.app.tv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

// Control de carga del reproductor en vivo con un freno para la RESERVA (1.9.114): mientras el canal espera en
// reserva (`limited`), se baja solo ~2 s (un trozo) y se para; al pasar a ser el principal se quita el freno y vuelve
// al búfer grande de siempre (no se achica: el usuario lo rechazó en la 1.9.26).
//
// OJO (1.9.116): HEREDA de DefaultLoadControl, no lo envuelve con `LoadControl by d`. Kotlin solo reenvía los
// métodos abstractos de una interfaz de Java: los `default` (onPrepared, onTracksSelected, shouldStartPlayback…)
// quedaban con la versión de la interfaz, que lanza un error → la 1.9.114 se cerraba al abrir.
@UnstableApi
class GatedLoadControl private constructor(val allocator: DefaultAllocator, minBufferMs: Int, maxBufferMs: Int, bufferForPlaybackMs: Int, bufferAfterRebufferMs: Int) :
    DefaultLoadControl(
        allocator,
        minBufferMs, maxBufferMs, bufferForPlaybackMs, bufferAfterRebufferMs,
        LIVE_BUFFER_BYTES, DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
        DEFAULT_BACK_BUFFER_DURATION_MS, DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
    ) {
    constructor(minBufferMs: Int, maxBufferMs: Int, bufferForPlaybackMs: Int, bufferAfterRebufferMs: Int) :
        this(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), minBufferMs, maxBufferMs, bufferForPlaybackMs, bufferAfterRebufferMs)

    init { synchronized(alive) { alive[this] = true } }

    companion object {
        // 14-12 (la TV box se cerró sin memoria tras 14 h en En vivo): cuántos reproductores de En vivo siguen vivos y
        // cuánto video tiene cada uno en memoria, para el reporte de memoria (los que ya se soltaron quedan en 0 MB)
        private val alive = java.util.WeakHashMap<GatedLoadControl, Boolean>()
        /** «3 (12+0+2 MB)»: reproductores de En vivo sin soltar y su video en memoria. */
        fun summary(): String {
            val list = synchronized(alive) { alive.keys.toList() }
            val mb = list.map { (it.allocator.totalBytesAllocated shr 20) }
            return "${list.size} (${mb.joinToString("+")} MB)"
        }
        // 1.9.174 (menos RAM): tope de memoria del búfer en vivo (antes ~140 MB por reproductor). En vivo el búfer real
        // es de ~20–30 s (no se puede bajar más allá del borde del vivo): con 32 MB no cambia nada de lo que se ve
        const val LIVE_BUFFER_BYTES = 32 * 1024 * 1024
    }
    @Volatile var limited = false
    // Cuánto video adelantado se permite con el freno puesto: ~2 s en reserva; en la vista previa de la guía, 6 s (va
    // reproduciendo y necesita un poco más para no cortarse; es la calidad más baja, pesa poco)
    @Volatile var limitUs = 2_000_000L

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (limited && parameters.bufferedDurationUs >= limitUs) return false
        return super.shouldContinueLoading(parameters)
    }
}
