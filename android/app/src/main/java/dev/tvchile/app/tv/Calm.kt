package dev.tvchile.app.tv

import android.content.Context
import dev.tvchile.app.FrameWatch

/**
 * Primero la pantalla (01-01-2027, el usuario: «la app está ultrapegada, lenta en el catálogo»). Medido con el Catálogo en un
 * Android 9 emulado: al bajar por las filas, la app gastaba 3–4 veces más procesador abriendo imágenes que todavía no se
 * veían (fondos grandes de cada título por el que se pasaba, el comienzo de todas las filas) que dibujando. Y con el foco
 * quieto 0,8 s salía a buscar el video en todas las fuentes a la vez. En una TV box (4 núcleos lentos, 1–1,5 GB) eso le
 * quita el procesador a lo que se está moviendo.
 *
 * [device]: equipo débil (poca memoria) o que dibuja lento (lo aprende solo, FrameWatch.slowUi): ahí, mientras se navega, no
 * se prepara el video ni se abren fondos de antemano; eso parte al abrir la ficha.
 */
object Calm {
    @Volatile private var memo: Boolean? = null
    fun device(c: Context): Boolean = memo ?: (LiveLight.weakDevice(c) || FrameWatch.slowUi(c) || seenSlow(c)).also { memo = it }
    // Con esto puesto el equipo se mide mejor: sin recordarlo volvería a lo de antes y a trabarse, una apertura sí y otra no
    private fun seenSlow(c: Context) = System.currentTimeMillis() - c.getSharedPreferences("player", Context.MODE_PRIVATE).getLong("uiSlowAt", 0L) < 14 * 24 * 3600_000L
    /** Hace cuánto no se toca el control (ms). */
    fun restMs(): Long = FrameWatch.restMs()
    /** Solo para las pruebas (y al medir de nuevo el equipo). */
    internal fun forget() { memo = null }
}
