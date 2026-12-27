package dev.tvchile.app.tv

import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Degradado negro → transparente de izquierda a derecha SIN corte visible (1.9.226, pedido del usuario con foto:
 * «se nota mucho el degradado cuando va acabando, muy brusco, debe ser más sutil»). El de XML tenía solo 3 puntos
 * en línea recta: el ojo veía una raya donde cambiaba la pendiente y donde terminaba. Aquí la curva es un coseno
 * (pendiente cero al principio y al final: se apaga muy despacio) con 32 puntos y tramado contra los escalones.
 */
object SoftScrim {
    /**
     * k > 1 mantiene más tiempo el negro sobre el texto antes de empezar a aclarar.
     * top < 1 deja el negro con algo de transparencia (14-12); en el primer [edge] del ancho pasa suave del negro
     * total a ese valor, así no se ve una raya donde empieza la imagen (a la izquierda la pantalla es negra).
     */
    fun create(k: Double = 1.3, steps: Int = 32, top: Double = 1.0, edge: Double = 0.06): ShapeDrawable {
        val colors = IntArray(steps + 1)
        val pos = FloatArray(steps + 1)
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val curve = 0.5 * (1 + cos(PI * t.pow(k)))
            val e = if (top < 1.0 && t < edge) 0.5 * (1 + cos(PI * t / edge)) else 0.0
            val a = curve * (top + (1 - top) * e)
            colors[i] = ((a * 255).roundToInt().coerceIn(0, 255) shl 24)
            pos[i] = t.toFloat()
        }
        return ShapeDrawable(RectShape()).apply {
            paint.isDither = true
            shaderFactory = object : ShapeDrawable.ShaderFactory() {
                override fun resize(width: Int, height: Int): Shader =
                    LinearGradient(0f, 0f, width.toFloat(), 0f, colors, pos, Shader.TileMode.CLAMP)
            }
        }
    }

    /**
     * Un solo degradado largo de negro a nada, sin que se note dónde empieza ni dónde termina (1.9.515, el usuario: «se ve
     * mal el degradado, muy poco sutil»): curva coseno elevada a [p]. De izquierda a derecha o, con [up], de abajo arriba.
     */
    fun soft(p: Double, up: Boolean = false, steps: Int = 40): ShapeDrawable {
        val colors = IntArray(steps + 1) { i -> ((0.5 * (1 + cos(PI * i / steps))).pow(p) * 255).roundToInt().coerceIn(0, 255) shl 24 }
        return ShapeDrawable(RectShape()).apply {
            paint.isDither = true
            shaderFactory = object : ShapeDrawable.ShaderFactory() {
                override fun resize(width: Int, height: Int): Shader =
                    if (up) LinearGradient(0f, height.toFloat(), 0f, 0f, colors, null, Shader.TileMode.CLAMP)
                    else LinearGradient(0f, 0f, width.toFloat(), 0f, colors, null, Shader.TileMode.CLAMP)
            }
        }
    }
}
