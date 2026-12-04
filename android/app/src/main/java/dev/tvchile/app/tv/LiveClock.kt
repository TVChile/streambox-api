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

    // Estilos del reloj (1.9.354, pedido del usuario 04-12: «mejorar el aspecto del reloj, premium», eligió la demo
    // «4 · esquina sombreada» y después «podrías dejar varios estilos de reloj a elegir»). Configuración → Reloj →
    // Estilo (`player`/`clockStyle`); lo normal es la esquina sombreada. Tamaño, transparencia y sombra valen en todos.
    // - Esquina sombreada: hora semigruesa un 12 % más grande y «A. M.» chico, en mayúsculas y algo transparente; detrás,
    //   la esquina de arriba a la derecha se oscurece apenas (`CornerShade`) para que se lea sobre imágenes claras.
    // - Fino: hora delgada y más grande (como Apple TV), «a. m.» chico al lado.
    // - Hora y fecha: como Fino y debajo «Jueves 4 de diciembre».
    // - En píldora: la hora en una píldora oscura, como el aviso «Sin internet».
    // - Clásico: el de antes («8:26 a. m.», todo igual).
    // 0 peticiones.
    val STYLES = listOf("Esquina sombreada", "Fino", "Hora y fecha", "En píldora", "Clásico")
    const val CORNER = 0; const val THIN = 1; const val DATE = 2; const val PILL = 3; const val CLASSIC = 4
    fun styleOf(ctx: Context) = prefs(ctx).getInt("clockStyle", CORNER).coerceIn(0, STYLES.size - 1)
    fun setStyle(ctx: Context, i: Int) { prefs(ctx).edit().putInt("clockStyle", i).apply() }

    private const val AMPM_COLOR = 0xC8FFFFFF.toInt()
    private val DAYS = arrayOf("Domingo", "Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado")
    private val MONTHS = arrayOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto",
        "septiembre", "octubre", "noviembre", "diciembre")
    private const val X = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE

    /** El texto del reloj según el estilo elegido. [time] = «8:26», [ampm] = «a. m.». */
    fun text(ctx: Context, time: CharSequence, ampm: String, cal: java.util.Calendar = java.util.Calendar.getInstance()): CharSequence {
        val st = styleOf(ctx)
        if (st == CLASSIC) return StringBuilder(12).append(time).append(' ').append(ampm)
        val sb = android.text.SpannableStringBuilder(time)
        val end = sb.length
        val (face, big) = when (st) { THIN, DATE -> "sans-serif-light" to 1.18f; PILL -> "sans-serif" to 1f; else -> "sans-serif-medium" to 1.12f }
        sb.setSpan(android.text.style.TypefaceSpan(face), 0, end, X)
        if (big != 1f) sb.setSpan(android.text.style.RelativeSizeSpan(big), 0, end, X)
        sb.append(' ')
        val a = sb.length
        sb.append(if (st == CORNER) ampm.uppercase() else ampm)
        sb.setSpan(android.text.style.RelativeSizeSpan(if (st == PILL) 0.46f else 0.44f), a, sb.length, X)
        sb.setSpan(android.text.style.TypefaceSpan("sans-serif-medium"), a, sb.length, X)
        sb.setSpan(android.text.style.ForegroundColorSpan(if (st == PILL) 0xFFC2C6D0.toInt() else AMPM_COLOR), a, sb.length, X)
        if (st == DATE) {
            sb.append('\n')
            val d = sb.length
            sb.append(DAYS[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]).append(' ')
                .append(cal.get(java.util.Calendar.DAY_OF_MONTH).toString()).append(" de ").append(MONTHS[cal.get(java.util.Calendar.MONTH)])
            sb.setSpan(android.text.style.RelativeSizeSpan(0.4f), d, sb.length, X)
            sb.setSpan(android.text.style.TypefaceSpan("sans-serif-medium"), d, sb.length, X)
            sb.setSpan(android.text.style.ForegroundColorSpan(0xFFF0F0F3.toInt()), d, sb.length, X)
        }
        return sb
    }

    /** Oscurecido suave de la esquina de arriba a la derecha: elipse desde la esquina, de 55 % de negro a nada en curva
     *  coseno (12 pasos: sin borde que se note, como `SoftScrim`). */
    class CornerShade : android.graphics.drawable.Drawable() {
        private companion object {
            val STOPS = FloatArray(13) { it * 0.72f / 12 }
            val COLORS = IntArray(13) { i -> (0.55 * 0.5 * (1 + Math.cos(Math.PI * i / 12)) * 255).toInt().coerceIn(0, 255) shl 24 }
        }
        private val paint = android.graphics.Paint().apply { isDither = true }
        override fun onBoundsChange(b: android.graphics.Rect) {
            val w = b.width().toFloat(); val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val g = android.graphics.RadialGradient(0f, 0f, 1f, COLORS, STOPS, android.graphics.Shader.TileMode.CLAMP)
            // Como en la demo: la elipse pasa por la esquina más lejana (radios = lados × √2)
            g.setLocalMatrix(android.graphics.Matrix().apply { setScale(w * 1.4142f, h * 1.4142f); postTranslate(b.right.toFloat(), b.top.toFloat()) })
            paint.shader = g
        }
        override fun draw(c: android.graphics.Canvas) { c.drawRect(bounds, paint) }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun shadeOf(v: View): View? = (v.parent as? android.view.ViewGroup)?.findViewById(dev.tvchile.app.R.id.liveClockShade)

    /** Aplica tamaño, transparencia y sombra al reloj. */
    fun style(v: TextView) {
        val c = v.context
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, SIZES[size(c)].second)
        v.alpha = OPACITY[opacity(c)].second
        val st = styleOf(c)
        v.letterSpacing = if (st == CLASSIC) 0f else -0.01f
        v.gravity = android.view.Gravity.END
        v.setLineSpacing(0f, if (st == DATE) 0.92f else 1f)
        shadeOf(v)?.let { s ->
            if (s.background !is CornerShade) s.background = CornerShade()
            // La esquina crece con el tamaño de la hora (450 x 210 dp con «Normal») y se aclara con su transparencia
            val k = SIZES[size(c)].second / 30f
            val dd = c.resources.displayMetrics.density
            s.layoutParams = s.layoutParams.apply { width = (450 * dd * k).toInt(); height = (210 * dd * k).toInt() }
            s.alpha = v.alpha
        }
        val d = c.resources.displayMetrics.density
        when (shadow(c)) {
            1 -> v.setShadowLayer(12f, 0f, 2f, 0xE6000000.toInt())
            2 -> v.setShadowLayer(18f, 0f, 3f, 0xFF000000.toInt())
            3 -> v.setShadowLayer(6f, 0f, 1f, 0x99000000.toInt())
            else -> if (st == THIN || st == DATE) v.setShadowLayer(8f, 0f, 2f, 0xF0000000.toInt()) // la letra delgada necesita más
                else v.setShadowLayer(8f, 0f, 2f, 0x99000000.toInt()) // la de siempre
        }
        if (st == PILL) {
            // Píldora oscura con borde fino, como el aviso «Sin internet»; la letra crece con el tamaño elegido
            val k = SIZES[size(c)].second / 30f
            v.setShadowLayer(0f, 0f, 0f, 0)
            v.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 100 * d; setColor(0xD908080A.toInt()); setStroke(d.toInt().coerceAtLeast(1), 0x14FFFFFF)
            }
            v.setPadding((14 * d * k).toInt(), (5 * d * k).toInt(), (14 * d * k).toInt(), (6 * d * k).toInt())
        } else if (shadow(c) == 3) {
            v.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10 * d; setColor(0x99000000.toInt()) }
            v.setPadding((12 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
        } else { v.background = null; v.setPadding(0, 0, 0, 0) }
    }

    /** Muestra el reloj (si está encendido) o lo esconde. */
    fun show(v: View, visible: Boolean) {
        val vis = visible && on(v.context)
        v.visibility = if (vis) View.VISIBLE else View.GONE
        // La esquina sombreada va con la hora (no con «Con fondo», que ya trae su recuadro)
        shade(v)
    }

    /** La esquina sombreada solo sobre el video: con la guía abierta (fondo negro) no hace falta y apagaría el texto. */
    fun shade(v: View) {
        val guideOpen = (v.parent as? android.view.ViewGroup)?.findViewById<View>(dev.tvchile.app.R.id.guide)?.visibility == View.VISIBLE
        shadeOf(v)?.visibility = if (v.visibility == View.VISIBLE && !guideOpen && shadow(v.context) != 3 && styleOf(v.context) == CORNER) View.VISIBLE else View.GONE
    }
}
