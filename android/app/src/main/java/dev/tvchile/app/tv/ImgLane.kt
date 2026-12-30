package dev.tvchile.app.tv

import android.os.Handler
import android.os.Looper
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target

/**
 * 16-12 (el usuario: «demoran demasiado en cargar los logos de canales, los pósters, las imágenes del carrusel»): carril
 * aparte para las imágenes que se dejan listas DE ANTEMANO (prioridad baja: la franja de todos los canales, los pósters de
 * las filas de abajo, los fondos del banner que no se ven, la ficha del título enfocado). Antes se encolaban de una vez en
 * Glide (en En vivo, las ~70 de la franja en un instante): la prioridad ordena la fila, pero una descarga ya empezada
 * ocupa uno de los 8 cupos hasta terminar, así que lo que estaba EN PANTALLA esperaba a que se liberara uno. Y al volver de
 * una suspensión, con las conexiones muertas, cada una podía quedar hasta 8 s esperando. Ahora van de a 2 como mucho: lo
 * que se ve siempre encuentra un cupo libre. Las mismas imágenes, con la misma receta; solo cambia cuándo parten.
 * 0 peticiones nuevas.
 */
object ImgLane {
    private const val MAX = 2
    private const val SAFETY_MS = 20_000L // por si una nunca avisa (se libera su cupo igual)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<(Release) -> Unit>()
    private var running = 0

    /** Avisar que una imagen del carril terminó (bien o mal): libera su cupo. Llamarlo más de una vez no hace nada. */
    class Release internal constructor() {
        @Volatile private var done = false
        // 29-12: la espera de seguridad se quita al terminar (antes quedaba 20 s en la fila del hilo de la pantalla por
        // CADA imagen: con la franja de todos los canales, decenas de tareas pendientes a la vez)
        internal val safety = Runnable { this() }
        operator fun invoke() {
            if (done) return
            done = true
            main.removeCallbacks(safety)
            main.post { running = (running - 1).coerceAtLeast(0); pump() }
        }
    }

    /** Escucha de Glide que libera el cupo al terminar (no cambia lo que hace Glide). */
    fun <T : Any> listener(r: Release) = object : RequestListener<T> {
        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<T>, isFirstResource: Boolean): Boolean { r(); return false }
        override fun onResourceReady(resource: T, model: Any, target: Target<T>?, dataSource: DataSource, isFirstResource: Boolean): Boolean { r(); return false }
    }

    /** Pone una carga de antemano en el carril; [job] arma el pedido a Glide y le agrega `listener(r)`. */
    fun run(job: (Release) -> Unit) {
        if (Looper.myLooper() === Looper.getMainLooper()) { queue.addLast(job); pump() }
        else main.post { queue.addLast(job); pump() }
    }

    /** Solo para las pruebas: cada prueba parte con el carril vacío (Robolectric vacía la fila del hilo entre pruebas). */
    internal fun resetForTests() { queue.clear(); running = 0 }

    /** Cuántas esperan su turno (para los reportes). */
    fun waiting(): Int = queue.size

    private fun pump() {
        while (running < MAX) {
            val j = queue.removeFirstOrNull() ?: return
            running++
            val r = Release()
            main.postDelayed(r.safety, SAFETY_MS)
            try { j(r) } catch (_: Throwable) { r() }
        }
    }
}
