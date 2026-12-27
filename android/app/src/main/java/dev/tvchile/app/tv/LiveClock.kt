package dev.tvchile.app.tv

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.widget.TextView

// Reloj de En vivo (arriba a la derecha, 12 horas) a gusto (1.9.183, pedido del usuario 17-11: «que en configuración se
// pueda activar/desactivar el reloj, hacerlo más grande, más chico… más transparente»). Se elige en Configuración →
// Reloj y se guarda en el equipo (SharedPreferences `player`). Lo normal es como siempre: visible, 30 sp, sin
// transparencia. 0 peticiones.
object LiveClock {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)

    // 1.9.184: «Mediano» entre Normal y Grande (pedido del usuario)
    val SIZES = listOf("Chico" to 22f, "Normal" to 30f, "Mediano" to 34f, "Grande" to 38f, "Muy grande" to 46f)
    val OPACITY = listOf("Nada" to 1f, "Poca" to 0.8f, "Media" to 0.6f, "Mucha" to 0.4f) // transparencia

    fun on(ctx: Context) = prefs(ctx).getBoolean("clockOn", true)
    fun setOn(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("clockOn", v).apply() }
    // Se guarda el tamaño en sp (`clockSp`), no la posición en la lista: así agregar tamaños no cambia el elegido.
    // `clockSize` (posición, 1.9.183) se lee una vez si no hay `clockSp`.
    fun size(ctx: Context): Int {
        val p = prefs(ctx)
        val sp = if (p.contains("clockSp")) p.getFloat("clockSp", 30f)
            else listOf(22f, 30f, 38f, 46f).getOrElse(p.getInt("clockSize", 1)) { 30f }
        return SIZES.indexOfFirst { it.second == sp }.takeIf { it >= 0 } ?: 1
    }
    fun setSize(ctx: Context, i: Int) { prefs(ctx).edit().putFloat("clockSp", SIZES[i.coerceIn(0, SIZES.size - 1)].second).apply() }
    fun opacity(ctx: Context) = prefs(ctx).getInt("clockAlpha", 0).coerceIn(0, OPACITY.size - 1)
    fun setOpacity(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockAlpha", i).apply() }

    // Sombra (1.9.184, pedido del usuario: «poner mejor sombra para que contraste más»): Suave es la de siempre;
    // Fuerte y Muy fuerte, más oscura y más ancha; «Con fondo», un recuadro oscuro redondeado detrás de la hora
    val SHADOWS = listOf("Suave", "Fuerte", "Muy fuerte", "Con fondo")
    fun shadow(ctx: Context) = prefs(ctx).getInt("clockShadow", 0).coerceIn(0, SHADOWS.size - 1)
    fun setShadow(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockShadow", i).apply() }

    // Estilos del reloj (1.9.355, pedido del usuario 04-12). Los de la 1.9.354 no le gustaron («además no me gusta
    // que tengan a. m./p. m. chicos», «faltan estilos más premium»): eligió las demos A, C, G, I, J y K. En todos el
    // «a. m.» va del MISMO tamaño que la hora (no volver a achicarlo). Configuración → Reloj → Estilo
    // (`player`/`clockFace` desde la 1.9.527; las claves viejas `clockLook` y `clockStyle` ya no se usan).
    // - Limpio (1.9.527, 27-12, demo «A» elegida por el usuario: «odio el diseño del reloj, siento que le quita lo
    //   profesional a la app»): lo normal. Sin caja ni borde, la letra Inter de la guía en negrita.
    //   La clave nueva hace que todos los equipos partan con él; los demás estilos siguen en Configuración.
    // 1.9.356 (pedido del usuario: «sin dos colores»): la hora y el «a. m.» van siempre del MISMO color.
    // - Cristal: tarjeta oscura semitransparente con borde fino.
    // - Píldora celeste: el degradado celeste → azul del ícono de la app, letra blanca.
    // - Contorno: cápsula con borde blanco y un fondo apenas oscuro.
    // - Píldora blanca: píldora blanca con letra negra.
    // - Noche azul: píldora azul noche con borde celeste suave.
    // - Isla con ícono: píldora negra con un círculo celeste con un reloj, como el aviso «Sin internet».
    // - Clásico: el de antes («8:26 a. m.» sin fondo; la opción «Sombra» solo vale para este).
    // La letra crece con «Tamaño» y todo se aclara con «Transparencia». 0 peticiones.
    val STYLES = listOf("Limpio", "Cristal", "Píldora celeste", "Contorno", "Píldora blanca", "Noche azul", "Isla con ícono", "Clásico")
    const val CLEAN = 0; const val GLASS = 1; const val BLUE = 2; const val OUTLINE = 3; const val WHITE = 4; const val NIGHT = 5; const val ISLAND = 6; const val CLASSIC = 7
    fun styleOf(ctx: Context) = prefs(ctx).getInt("clockFace", CLEAN).coerceIn(0, STYLES.size - 1)
    fun setStyle(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockFace", i).apply() }

    private const val X = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE

    /** El texto del reloj según el estilo elegido. [time] = «8:26», [ampm] = «a. m.» (del mismo tamaño). */
    fun text(ctx: Context, time: CharSequence, ampm: String): CharSequence {
        val st = styleOf(ctx)
        if (st == CLASSIC || st == CLEAN) return StringBuilder(12).append(time).append(' ').append(ampm)
        val sb = android.text.SpannableStringBuilder(time)
        val end = sb.length
        val heavy = st != OUTLINE
        if (heavy) sb.setSpan(android.text.style.TypefaceSpan("sans-serif-medium"), 0, end, X)
        sb.append(' ').append(ampm)
        if (heavy && st != GLASS) sb.setSpan(android.text.style.TypefaceSpan("sans-serif-medium"), end + 1, sb.length, X)
        return sb
    }

    /** Círculo celeste con un reloj blanco (estilo «Isla con ícono»). */
    private fun islandIcon(c: Context, px: Int): android.graphics.drawable.Drawable {
        val circle = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF64C4FA.toInt(), 0xFF086EE1.toInt())).apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
        val clock = androidx.core.content.ContextCompat.getDrawable(c, dev.tvchile.app.R.drawable.ic_clock_live)!!
        val inset = (px * 0.23f).toInt()
        return android.graphics.drawable.LayerDrawable(arrayOf(circle, android.graphics.drawable.InsetDrawable(clock, inset)))
            .apply { setBounds(0, 0, px, px) }
    }

    /**
     * Aplica estilo, tamaño y transparencia al reloj. [inGuide]: con la guía abierta el reloj va sin fondo ni contorno
     * (solo la hora, sin sombra), sea cual sea el estilo (08-12, pedido del usuario).
     */
    fun style(v: TextView, inGuide: Boolean = false) {
        style0(v)
        if (!inGuide) { corner(v); return }
        v.background = null; v.elevation = 0f
        // 1.9.528 (27-12, pedido del usuario: «en la guía que se alinee en la fila de EN VIVO»): centrado en alto con la línea
        // «EN VIVO» / «ESTÁS VIENDO» (34 dp de alto desde los 16) y terminando donde terminan las filas de canales (16 dp)
        // y más sutil («acorde al diseño de la guía»): letra Inter normal (no negrita), blanca, de 26 sp
        // (1.9.529: en 19 sp y gris el usuario la vio «muy chico y poco legible»; en 28,5 negrita, poco sutil);
        // «Tamaño» la sigue agrandando
        v.setPadding(0, 0, 0, 0)
        v.setCompoundDrawables(null, null, null, null)
        v.typeface = Fonts.interRegular(v.context); v.letterSpacing = 0f
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, SIZES[size(v.context)].second * 26f / 30f)
        val d = v.resources.displayMetrics.density
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        v.measure(any, any)
        v.translationX = -6 * d; v.translationY = (33 - 6) * d - v.measuredHeight / 2f // márgenes del XML: 10 y 6 dp
        v.setShadowLayer(0f, 0f, 0f, 0)
        v.setTextColor(android.graphics.Color.WHITE)
    }

    // Con el canal a pantalla completa, en la esquina misma (1.9.530, pedido del usuario 27-12: «lo más esquinado posible,
    // lo más arriba a la derecha posible»; 1.9.531: «levemente más separado», de 4 a 10): 10 dp de lo que SE VE al borde de arriba y al de la derecha, en todos los
    // estilos y tamaños (sin caja se mide desde los números, no desde el aire de la letra). No separarlo más.
    private const val EDGE = 10f
    private fun corner(v: TextView) {
        val c = v.context
        val d = c.resources.displayMetrics.density
        val boxless = v.background == null
        var top = 0f
        if (boxless) {
            val r = android.graphics.Rect()
            v.paint.getTextBounds("0", 0, 1, r)
            top = v.paddingTop - v.paint.fontMetrics.ascent + r.top // r.top es negativo: alto del número sobre la línea base
        }
        v.translationX = (10 - EDGE) * d + (if (boxless) v.paddingRight else 0) // márgenes del XML: 10 y 6 dp
        v.translationY = (EDGE - 6) * d - top
    }

    private fun style0(v: TextView) {
        val c = v.context
        val d = c.resources.displayMetrics.density
        val sp = SIZES[size(c)].second
        val k = sp / 30f
        val st = styleOf(c)
        v.alpha = OPACITY[opacity(c)].second
        v.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END
        v.letterSpacing = 0f; v.translationX = 0f; v.translationY = 0f
        v.typeface = if (st == CLEAN) Fonts.interBold(c) else android.graphics.Typeface.DEFAULT
        v.setTextColor(if (st == WHITE) 0xFF0B0D10.toInt() else android.graphics.Color.WHITE)
        v.setCompoundDrawables(null, null, null, null)
        v.compoundDrawablePadding = 0
        if (android.os.Build.VERSION.SDK_INT >= 28) { v.outlineSpotShadowColor = android.graphics.Color.BLACK; v.outlineAmbientShadowColor = android.graphics.Color.BLACK }
        if (st == CLEAN) {
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.95f)
            v.letterSpacing = -0.01f
            v.elevation = 0f; v.background = null
            val m = (10 * d * k).toInt(); v.setPadding(m, m, m, m) // aire para la sombra: sin él se cortaba bajo la letra
            v.setShadowLayer(5 * d * k, 0f, d, 0xB3000000.toInt())
            return
        }
        if (st == CLASSIC) {
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            v.elevation = 0f
            when (shadow(c)) {
                1 -> v.setShadowLayer(12f, 0f, 2f, 0xE6000000.toInt())
                2 -> v.setShadowLayer(18f, 0f, 3f, 0xFF000000.toInt())
                3 -> v.setShadowLayer(6f, 0f, 1f, 0x99000000.toInt())
                else -> v.setShadowLayer(8f, 0f, 2f, 0x99000000.toInt()) // la de siempre
            }
            if (shadow(c) == 3) {
                v.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10 * d; setColor(0x99000000.toInt()) }
                v.setPadding((12 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
            } else { v.background = null; v.setPadding(0, 0, 0, 0) }
            return
        }
        // Medidas de las demos (pantalla de 1080 de alto = 540 dp), escaladas con el tamaño elegido
        fun px(dp: Float) = (dp * d * k).toInt()
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * when (st) { GLASS -> 0.93f; ISLAND -> 0.87f; else -> 0.9f })
        val bg = when (st) {
            BLUE -> android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF64C4FA.toInt(), 0xFF086EE1.toInt()))
            NIGHT -> android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xEB0E2040.toInt(), 0xEB060E1E.toInt())).apply { setStroke(px(1f).coerceAtLeast(1), 0x8C64C4FA.toInt()) }
            else -> android.graphics.drawable.GradientDrawable().apply {
                when (st) {
                    GLASS -> { setColor(0xAD0C0E12.toInt()); setStroke(px(0.75f).coerceAtLeast(1), 0x24FFFFFF) }
                    OUTLINE -> { setColor(0x61000000); setStroke(px(1.25f).coerceAtLeast(1), 0xE6FFFFFF.toInt()) }
                    WHITE -> setColor(0xF5FFFFFF.toInt())
                    else -> { setColor(0xEB08080A.toInt()); setStroke(px(0.75f).coerceAtLeast(1), 0x14FFFFFF) } // isla
                }
            }
        }
        bg.cornerRadius = if (st == GLASS) 10 * d * k else 100 * d * k
        v.background = bg
        // Sombra de la letra: solo donde el fondo deja ver la imagen o en el celeste (para que el blanco resalte)
        when (st) {
            BLUE -> v.setShadowLayer(3 * d * k, 0f, d * k, 0x59002A6E)
            OUTLINE -> v.setShadowLayer(5 * d * k, 0f, d * k, 0x66000000)
            else -> v.setShadowLayer(0f, 0f, 0f, 0)
        }
        v.elevation = 5 * d
        if (android.os.Build.VERSION.SDK_INT >= 28 && st == BLUE) { v.outlineSpotShadowColor = 0xFF086EE1.toInt(); v.outlineAmbientShadowColor = 0xFF086EE1.toInt() }
        if (android.os.Build.VERSION.SDK_INT >= 28 && st == NIGHT) { v.outlineSpotShadowColor = 0xFF64C4FA.toInt(); v.outlineAmbientShadowColor = 0xFF64C4FA.toInt() }
        when (st) {
            GLASS -> v.setPadding(px(13f), px(5f), px(13f), px(5f))
            ISLAND -> {
                v.setCompoundDrawables(islandIcon(c, px(31f)), null, null, null)
                v.compoundDrawablePadding = px(10f)
                v.setPadding(px(5f), px(4f), px(15f), px(4f))
            }
            else -> v.setPadding(px(15f), px(4f), px(15f), px(4f))
        }
    }

    /** Muestra el reloj (si está encendido) o lo esconde. */
    fun show(v: View, visible: Boolean) {
        v.visibility = if (visible && on(v.context)) View.VISIBLE else View.GONE
    }
}
