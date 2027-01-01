package dev.tvchile.app.tv

import android.view.animation.Interpolator
import kotlin.math.exp

/**
 * Movimiento del Catálogo de la TV (30-12, el usuario: «se sigue notando lenta, poco fluida… bajar superrápido seguro se
 * pegaría o se vería feo»). Antes cada paso era una animación aparte (190 ms) y con la flecha mantenida la lista saltaba de
 * fila en fila, sin movimiento. Ahora es un resorte sin rebote que se puede redirigir en cualquier momento: si llega otro
 * paso mientras algo se desliza, sigue desde la velocidad que traía. Con la flecha mantenida las filas corren parejo y al
 * soltar frenan suave.
 *
 * Es solo la curva: la mueve el propio RecyclerView (smoothScrollBy), que arma de antemano lo que viene entre un cuadro y
 * otro. [u]: velocidad inicial en «distancias por segundo» (0 = parte quieto); nunca más de [omega], así no se pasa.
 */
class Spring(private val omega: Float, u: Float) : Interpolator {
    private val u = u.coerceIn(0f, omega)
    private val sec = SETTLE / omega
    val ms = (sec * 1000).toInt()
    private val end = raw(sec)

    private fun raw(t: Float) = 1f - (1f + (omega - u) * t) * exp(-omega * t)
    override fun getInterpolation(x: Float) = if (x >= 1f) 1f else raw(x * sec) / end

    /** Velocidad a los [t] segundos de haber partido, en distancias por segundo. */
    fun speed(t: Float) = if (t >= sec) 0f else (omega * (1f + (omega - u) * t) - (omega - u)) * exp(-omega * t) / end

    companion object {
        private const val SETTLE = 5.2f // 01-01-2027: sin la cola final (antes 6,5: el último tercio no se veía moverse, pero se dibujaba igual)
        /** Con qué fuerza parte un paso suelto (parte de la velocidad máxima): responde al tiro, sin arrancar de golpe. */
        const val KICK = 0.5f
    }
}
