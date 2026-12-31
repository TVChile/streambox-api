package dev.tvchile.app

import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

/**
 * Un trozo HLS que se baja por partes UNA sola vez para todos los que lo piden (31-12, el usuario: «CineCalidad y otras fuentes
 * igual haz que carguen ultrarrápido sin pegarse»). Lo mismo que [WholeStream] hace con Vidara, para los servidores que sí
 * entregan por partes (Vimeos, Filemoon, dropcdn, NetMirror, UFOLoad…).
 *
 * Antes, si el reproductor llegaba a un trozo que ya venía en camino (el siguiente, el adelanto al disco o la ficha), esperaba a
 * que llegara ENTERO: con trozos de 10–12 s (2 MB) se quedaba detenido con casi todo el trozo ya en el equipo. Ahora lee las
 * partes a medida que llegan. Se corta solo cuando nadie lo necesita. 0 pedidos nuevos.
 */
@UnstableApi
internal class SegShare private constructor(private val url: String, make: () -> Pair<List<Future<ByteArray>>, Long>) {
    private val task = FutureTask { make() }
    private var users = 0 // con candado `live`
    val parts: List<Future<ByteArray>> get() = task.get().first
    val size: Long get() = task.get().second

    companion object {
        private val live = HashMap<String, SegShare>()
        /** ¿Este trozo viene en camino ahora? */
        fun active(url: String): Boolean = synchronized(live) { live.containsKey(url) }

        /** Se suma a la bajada de ese trozo o la empieza con [make]. Siempre se termina con [release]. */
        fun join(url: String, make: () -> Pair<List<Future<ByteArray>>, Long>): SegShare {
            repeat(3) {
                val s = synchronized(live) { live.getOrPut(url) { SegShare(url, make) }.also { it.users++ } }
                s.task.run() // si otro ya la empezó, no hace nada y se espera abajo
                try { s.task.get(); return s } catch (e: InterruptedException) {
                    s.release(); Thread.currentThread().interrupt(); throw InterruptedIOException()
                } catch (e: ExecutionException) {
                    synchronized(live) { if (live[url] === s) live.remove(url) }
                    s.release()
                    // El que la había empezado se fue (un salto, se cerró): la sigue este
                    if (e.cause is InterruptedIOException && e.cause !is java.net.SocketTimeoutException && !Thread.currentThread().isInterrupted) return@repeat
                    throw e.cause as? IOException ?: IOException(e.cause)
                } catch (e: java.util.concurrent.CancellationException) { s.release() }
            }
            throw IOException("el trozo no se pudo bajar")
        }
    }

    fun release() {
        val last = synchronized(live) { (--users <= 0).also { if (it && live[url] === this) live.remove(url) } }
        if (last && task.isDone) runCatching { task.get().first.forEach { if (!it.isDone) it.cancel(true) } }
    }
}
