package dev.tvchile.app

import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

// Películas y series (1.9.249, el usuario: «sigue pegándose un montón»; en los reportes, «Hunter × Hunter» en 1080p a
// 5 Mb/s desde un servidor que entrega ~4 Mb/s y sin calidad más baja: el reproductor seguía apenas juntaba 6 s, se le
// acababan en 4–5 s y se volvía a trabar, 6 veces en un minuto). Cuánto se junta antes de seguir tras una trabada sube
// si se traba seguido (lo fija PlayerActivity: 6 s → 15 s → 30 s): menos trabadas, en vez de una cada pocos segundos.
// Con internet que sí alcanza no cambia nada (no se traba). Hereda de DefaultLoadControl (no se envuelve: ver CLAUDE.md).
class RebufferLoadControl(
    minBufferMs: Int, maxBufferMs: Int, bufferForPlaybackMs: Int, private val baseRebufferMs: Int,
    private val targetBytes: Int, backBufferMs: Int,
    // 18-12: tope de memoria cuando UNA pista se queda sin nada (ver shouldContinueLoading)
    private val hungryBytes: Int = targetBytes,
) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    minBufferMs, maxBufferMs, bufferForPlaybackMs, baseRebufferMs,
    targetBytes, false, backBufferMs, true,
) {
    /** Lo que hay que juntar tras una trabada (µs); nunca menos que lo normal. */
    @Volatile var rebufferGoalUs = baseRebufferMs * 1000L

    // 12-12 (el usuario: «Nuve+ se pega mucho»; reportes: parte y a los 1–3 s se pega 13–47 s): al PARTIR, si el video
    // llega más lento de lo que pide, se junta más antes de empezar (lo fija PlayerActivity); 0 = lo normal
    @Volatile var startGoalUs = 0L

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        // 26-12 (reporte de «Cars», 13 Mb/s: 120 trabadas de 15 ms seguidas con 22 ms cargados): con el tope de memoria lleno
        // de UNA pista y la otra casi vacía se partía igual y se volvía a parar en el acto, una y otra vez. Mientras se
        // pueda seguir bajando la que falta (hungryBytes), se espera a tener al menos 1 s de las dos
        if (parameters.bufferedDurationUs < MIN_START_US && allocator.totalBytesAllocated in targetBytes until hungryBytes) return false
        if (!parameters.rebuffering && startGoalUs > 0 && parameters.bufferedDurationUs < startGoalUs && allocator.totalBytesAllocated < targetBytes) return false
        if (parameters.rebuffering && rebufferGoalUs > baseRebufferMs * 1000L) {
            // Lo que hay en memoria también tiene tope (targetBytes): si ya no cabe más, se sigue igual
            return parameters.bufferedDurationUs >= rebufferGoalUs || allocator.totalBytesAllocated >= targetBytes
        }
        return super.shouldStartPlayback(parameters)
    }

    // 18-12 (el usuario con Avengers: Doomsday en MP4 desde Telegram: «inicia con la imagen congelada, sin audio, la
    // barra no avanza; al adelantar carga el frame nuevo pero queda congelado»): si en el archivo el sonido va lejos de
    // la imagen, el reproductor llenaba el tope de memoria (16 MB en Telegram) con imagen antes de llegar al sonido y,
    // con el tope lleno, DefaultLoadControl dejaba de bajar: sin sonido el reloj no avanza y nunca se vacía nada (quedaba
    // trabado para siempre, sin pedir nada a la red). Ahora, si a una pista le queda casi nada (lo cargado se mide por la
    // pista más atrasada), se sigue bajando hasta un tope mayor (hungryBytes); con todas las pistas al día, lo de siempre.
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (super.shouldContinueLoading(parameters)) return true
        return parameters.bufferedDurationUs < HUNGRY_US && allocator.totalBytesAllocated < hungryBytes
    }

    private companion object { const val HUNGRY_US = 3_000_000L; const val MIN_START_US = 1_000_000L }
}
