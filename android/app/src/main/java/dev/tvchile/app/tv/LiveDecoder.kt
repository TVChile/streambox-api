package dev.tvchile.app.tv

import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

// Decodificador de video del En vivo (1.9.173, pedido del usuario 16-11: «al tiempo después hay canales que andan
// medio pegaditos, al abrir la app al encender el dispositivo o al cambiar de canal»).
//
// Por qué pasaba: el reproductor pide el chip de video de la TV (hardware) y, si en ese momento está ocupado, en vez de
// fallar toma el decodificador por SOFTWARE (`setEnableDecoderFallback`). Pasa justo en esos dos momentos:
//  - al cambiar de canal desde la reserva, el anterior se suelta y el nuevo pide el chip enseguida: en muchas TV el
//    chip tarda un poco en quedar libre después de soltarlo;
//  - al encender la TV, el inicio del sistema (o la vista previa de la pantalla de inicio) todavía lo está usando.
// Por software, en una TV lenta, 1080p se pega y el sonido se entrecorta, y se quedaba así todo el rato (el mismo
// decodificador se reusa al cambiar de canal). Ahora, cuando el canal ya se ve, si el decodificador es por software y la
// TV tiene uno por hardware para ese video, se vuelve a pedir el de hardware (hasta 3 veces, esperando 0,7 / 1,5 / 3 s).
// Si igual no se puede, ese canal queda en 720p y 30 imágenes por segundo mientras se ve (sin guardarlo como «TV lenta»).
// 0 peticiones: solo se vuelve a abrir el decodificador (un instante sin imagen).
@OptIn(UnstableApi::class)
object LiveDecoder {
    private val hw = ConcurrentHashMap<String, Boolean>()   // tipo de video → ¿la TV tiene decodificador por hardware?
    private val soft = ConcurrentHashMap<String, Boolean>() // nombre del decodificador → ¿es por software?

    private fun softByName(n: String): Boolean {
        val l = n.lowercase()
        return l.startsWith("omx.google.") || l.startsWith("c2.android.") || l.startsWith("c2.google.") ||
            l.startsWith("ffmpeg") || l.startsWith("lib") || l.contains(".sw.") || l.endsWith(".sw")
    }

    /** ¿Este decodificador (por su nombre) es por software? */
    fun isSoftware(name: String, mime: String?): Boolean = soft.getOrPut(name) {
        if (softByName(name)) return@getOrPut true
        if (mime == null) return@getOrPut false
        try {
            MediaCodecUtil.getDecoderInfos(mime, false, false).firstOrNull { it.name == name }?.softwareOnly ?: false
        } catch (_: Throwable) { false }
    }

    /** ¿La TV tiene un decodificador por hardware para este tipo de video? */
    fun hasHardware(mime: String): Boolean = hw.getOrPut(mime) {
        try {
            MediaCodecUtil.getDecoderInfos(mime, false, false).any { !it.softwareOnly && !softByName(it.name) }
        } catch (_: Throwable) { false }
    }

    /** Espera antes de cada nuevo intento por hardware (1.º, 2.º, 3.º) */
    fun delayFor(attempt: Int): Long = when (attempt) { 1 -> 700L; 2 -> 1500L; else -> 3000L }
    const val MAX_TRIES = 3
}

// Hilos de prioridad baja para el trabajo de fondo del En vivo (imágenes de la guía, logos, pantallas de carga): en una
// TV lenta, recién encendida, competían con el video y el sonido por el procesador. El video y el sonido van primero.
object LowPriority {
    // 16-12: el hilo se arranca fuera del hilo de la pantalla (dev.tvchile.app.Bg: crearlo llegó a trabar la pantalla segundos)
    fun factory(name: String, prio: Int = Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_MORE_FAVORABLE): ThreadFactory =
        dev.tvchile.app.Bg.factory(name, prio)
    /** Un hilo para cálculos de fondo (pantallas de carga de todos los canales) */
    val single: ExecutorService by lazy { idle1(factory("tv-fondo", Process.THREAD_PRIORITY_BACKGROUND)) }

    /** Un hilo que se apaga solo tras un rato sin trabajo y vuelve a encenderse al llegar algo (1.9.183: no quedan hilos
     *  dormidos ocupando memoria; mismo orden y misma rapidez que un hilo fijo). 16-12: 10 min (antes 30 s): cada vuelta a
     *  encenderse era crear un hilo, y en la TV box de Entel eso trabó la pantalla; un hilo dormido casi no ocupa memoria */
    fun idle1(f: java.util.concurrent.ThreadFactory): ExecutorService =
        java.util.concurrent.ThreadPoolExecutor(1, 1, 600, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue(), f)
            .apply { allowCoreThreadTimeOut(true) }
}
