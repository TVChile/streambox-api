package dev.tvchile.app

import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsManifest

/**
 * Adónde saltar para que el video parta al instante (15-12, REGLA 8 de AGENTS.md).
 *
 * Un salto fuera de lo cargado solo parte rápido si cae en una imagen completa: si cae en medio de un trozo HLS, el
 * reproductor tiene que bajar el trozo desde su comienzo y decodificar a escondidas hasta el segundo pedido (con un
 * trozo de 10 s, hasta 4 veces más datos antes de la primera imagen, y en una TV lenta 1–2 s más de procesador).
 * Además, con `SeekParameters` de Media3, si no hay imagen completa a menos de la tolerancia, el salto cae en
 * «pedido − tolerancia» (`SeekParameters.resolveSeekPositionUs`): un +10 s terminaba siendo +5 s.
 *
 * Aquí, en HLS: el comienzo de trozo (de la lista que tiene el reproductor) más cercano al punto pedido, a no más de la
 * tolerancia (como mucho 5 s y nunca más de la mitad del salto: +10 s nunca queda atrás de donde estaba); si no hay
 * ninguno, el punto exacto (nunca 5 s antes). En archivos (MP4/MKV) lo resuelve Media3 con sus imágenes completas y, si
 * cae en «pedido − tolerancia», PlayerActivity vuelve a saltar exacto. 0 peticiones.
 */
object SeekSnap {
    const val MAX_TOL_MS = 5_000L

    fun tolerance(cur: Long, target: Long): Long = minOf(MAX_TOL_MS, kotlin.math.abs(target - cur) / 2)

    /** El comienzo de trozo más cercano a `target` a no más de `tol` ms (`starts` ordenados), o null. */
    fun boundary(starts: LongArray, target: Long, tol: Long): Long? {
        if (starts.isEmpty() || tol <= 0) return null
        var lo = 0; var hi = starts.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) ushr 1; if (starts[mid] <= target) lo = mid else hi = mid - 1 }
        var best: Long? = null
        for (i in maxOf(0, lo - 1)..minOf(starts.size - 1, lo + 1)) {
            val d = kotlin.math.abs(starts[i] - target)
            if (d <= tol && (best == null || d < kotlin.math.abs(best - target))) best = starts[i]
        }
        return best
    }

    // Los comienzos de trozo (ms, en la posición del reproductor) de la lista que se está viendo; null si no es HLS o si
    // las cuentas no calzan con la duración (por si acaso: entonces se salta como siempre)
    private var lastPlaylist: Any? = null
    private var lastStarts: LongArray? = null

    fun hlsStarts(p: ExoPlayer): LongArray? {
        val m = p.currentManifest as? HlsManifest ?: return null
        val pl = m.mediaPlaylist
        if (pl === lastPlaylist) return lastStarts
        val segs = pl.segments
        val starts = if (segs.isEmpty()) null else LongArray(segs.size) { segs[it].relativeStartTimeUs / 1000 }
        val end = segs.lastOrNull()?.let { (it.relativeStartTimeUs + it.durationUs) / 1000 } ?: 0
        val dur = p.duration
        val ok = starts != null && pl.hasEndTag && (dur <= 0 || kotlin.math.abs(end - dur) < 3_000)
        lastPlaylist = pl
        lastStarts = if (ok) starts else null
        return lastStarts
    }
}
