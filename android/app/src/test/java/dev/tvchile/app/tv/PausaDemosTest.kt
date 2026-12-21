package dev.tvchile.app.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// Demos de la pantalla de pausa (21-12, pedido del usuario con foto de «El Mago de Oz»: «le falta la descripción, hazlo
// más bonito, que se adapte mejor a TV y celulares, muestra demos de más diseños»). No es una prueba: dibuja cada diseño
// en la TV y en un celular acostado y deja los PNG. Solo corre con -Pcapturas=<carpeta>.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PausaDemosTest {
    private val out by lazy { File(System.getProperty("capturas")!!).apply { mkdirs() } }

    @Before fun solo() { assumeTrue(System.getProperty("capturas") != null) }

    class T(val type: String, val name: String, val season: Int, val episode: Int, val epName: String?, val logo: String,
            val back: String, val poster: String, val overview: String, val year: Int, val age: String, val runtime: Int,
            val rating: Double, val genres: List<String>, val posMin: Int)

    private val oz = T("movie", "El mago de Oz", 0, 0, null,
        "https://image.tmdb.org/t/p/w500/48DB3bkp5NCcaDj8Ra6GTb9Oxcy.png",
        "https://image.tmdb.org/t/p/w1280/wJcVHjcW3lv8bCHKuL4G48XXhrD.jpg",
        "https://image.tmdb.org/t/p/w500/ymUY2iIm8IuSYuIX1SsABgPyB48.jpg",
        "Dorothy Gale es arrastrada de una granja en Kansas a una tierra mágica de Oz en un tornado y se embarca en una búsqueda con sus nuevos amigos para ver al Mago que puede ayudarla a volver a casa en Kansas y ayudar a sus amigos también.",
        1939, "TE", 101, 8.1, listOf("Aventura", "Fantasía", "Familia"), 5)
    private val bb = T("series", "Breaking Bad", 1, 2, "El gato en la bolsa",
        "https://image.tmdb.org/t/p/w500/bM2bNffZlZ2UxZqwHaxr5VS3UUI.png",
        "https://episodes.metahub.space/tt0903747/1/2/w780.jpg",
        "https://images.metahub.space/poster/medium/tt0903747/img",
        "Luego del fracaso de su primer negocio de drogas, Walt y Jesse deben deshacerse de dos cadáveres. Skyler sospecha que su marido no está involucrado en nada bueno.",
        2008, "+18", 48, 7.6, listOf("Drama", "Crimen"), 17)

    private val imgs = HashMap<String, Bitmap?>()
    private fun bmp(u: String) = imgs.getOrPut(u) { runCatching { java.net.URL(u).openStream().use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull() }

    // ---------- Medidas: todo se diseña en «dp de TV» (960x540) y se escala a la pantalla real ----------
    class Sz(a: Activity) {
        val dm = a.resources.displayMetrics
        val wDp = dm.widthPixels / dm.density
        val hDp = dm.heightPixels / dm.density
        val s = min(wDp / 960f, hDp / 540f)
        val tv = hDp >= 480f
        fun px(v: Float) = (v * s * dm.density).toInt()
        fun dp(v: Float) = (v * dm.density).toInt()
        /** Letra: la de la TV escalada, con mínimos de legibilidad (TV 16 sp, celular 13 sp para lo chico). */
        fun sp(tvSp: Float, phoneMin: Float, tvMin: Float = 16f) = max(tvSp * s, if (tv) tvMin else phoneMin)
    }

    private fun text(a: Activity, z: Sz, s: CharSequence, size: Float, color: Int, bold: Boolean = false, lines: Int = 1,
                     font: Typeface? = null, center: Boolean = false) = TextView(a).apply {
        text = s; textSize = size; setTextColor(color); maxLines = lines; ellipsize = android.text.TextUtils.TruncateAt.END
        includeFontPadding = false
        typeface = font ?: if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
        setShadowLayer(z.dp(4f).toFloat(), 0f, z.dp(1f).toFloat(), Color.argb(150, 0, 0, 0)); setLineSpacing(0f, 1.18f)
        if (center) gravity = Gravity.CENTER_HORIZONTAL
    }

    /** La descripción entera si cabe en `lines`; si no, hasta el último fin de frase que cabe; si no, un corte natural; si no, nada. */
    private fun fit(tv: TextView, full: String, lines: Int) {
        tv.maxLines = lines; tv.text = full
        tv.post {
            val l = tv.layout ?: return@post
            if (l.lineCount == 0) return@post
            val line = min(lines, l.lineCount) - 1
            if (l.getEllipsisCount(line) == 0 && l.lineCount <= lines) return@post
            val end = l.getLineStart(line) + l.getEllipsisStart(line)
            val c = SentenceFit.cut(full, end) ?: dev.tvchile.app.PauseScreen.shorten(full, end)
            if (c != null) tv.text = c else tv.visibility = View.GONE
        }
    }

    /** El logo ocupa siempre más o menos la misma superficie (uno cuadrado no se ve gigante y uno ancho no se ve chico). */
    private fun logo(a: Activity, z: Sz, t: T, area: Float, maxW: Float, maxH: Float, gravity: Int = Gravity.START): View {
        val b = bmp(t.logo)?.let { runCatching { trimTransparent(it) }.getOrDefault(it) }
            ?: return text(a, z, t.name, z.sp(40f, 24f), Color.WHITE, lines = 2, font = Typeface.DEFAULT_BOLD)
        val r = b.width.toFloat() / b.height
        var w = sqrt(area * r); var h = w / r
        if (h > maxH) { h = maxH; w = h * r }
        if (w > maxW) { w = maxW; h = w / r }
        return ImageView(a).apply { setImageBitmap(b); scaleType = ImageView.ScaleType.FIT_XY }
            .also { it.layoutParams = LinearLayout.LayoutParams(z.px(w), z.px(h)).apply { this.gravity = gravity } }
    }

    private fun badges(t: T, withRuntime: Boolean = true, withRating: Boolean = true): CharSequence {
        val o = SpannableStringBuilder()
        fun gap() { if (o.isNotEmpty()) o.append("\u2003") }
        gap(); o.append(t.year.toString())
        gap(); val a = o.length; o.append(t.age); o.setSpan(BadgeSpan(t.age, fill = 0, ink = Color.WHITE, stroke = 0xC8FFFFFF.toInt()), a, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (withRuntime) { gap(); o.append(CatalogUi.runtime(t.runtime)) }
        if (withRating) {
            gap(); val b = o.length; o.append("IMDb"); o.setSpan(ImdbBadgeSpan(), b, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val c = o.length; o.append("\u2009\u2009${"%.1f".format(t.rating)}")
            o.setSpan(ForegroundColorSpan(Color.WHITE), c, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            o.setSpan(StyleSpan(Typeface.BOLD), c, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return o
    }

    private fun left(t: T) = "Quedan " + CatalogUi.runtime(t.runtime - t.posMin)
    private fun epLabel(t: T) = "TEMPORADA ${t.season} · EPISODIO ${t.episode}"

    /** Barra de avance fina y redondeada (azul de la app sobre blanco tenue). */
    private fun bar(a: Activity, z: Sz, t: T, wTv: Float?, hTv: Float = 4f): View {
        val f = t.posMin.toFloat() / t.runtime
        return FrameLayout(a).apply {
            background = GradientDrawable().apply { cornerRadius = 99f; setColor(Color.argb(70, 255, 255, 255)) }
            addView(View(a).apply { background = GradientDrawable().apply { cornerRadius = 99f; setColor(Color.parseColor("#1E88E5")) } },
                FrameLayout.LayoutParams(0, -1).also { lp -> post { lp.width = (width * f).toInt().coerceAtLeast(height); requestLayout() } })
            layoutParams = LinearLayout.LayoutParams(if (wTv == null) -1 else z.px(wTv), max(z.dp(3f), z.px(hTv)))
        }
    }

    private fun vlp(bottom: Float, z: Sz, w: Int = -1) = LinearLayout.LayoutParams(w, -2).apply { bottomMargin = z.px(bottom) }

    // ===================== Diseños =====================

    // A · Clásico mejorado: lo de hoy, más ordenado. Columna a la izquierda al medio, logo por superficie, datos con
    // etiquetas, la descripción en 3 líneas y abajo la barra de avance con lo que queda.
    private fun designA(a: Activity, root: FrameLayout, t: T) {
        val z = Sz(a)
        root.addView(View(a).apply { setBackgroundColor(Color.argb(45, 0, 0, 0)) }, -1, -1)
        root.addView(View(a).apply { background = SoftScrim.create(k = 1.45, top = 0.94) }, FrameLayout.LayoutParams((z.dm.widthPixels * 0.82f).toInt(), -1))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val lg = logo(a, z, t, 30000f, 380f, 130f); (lg.layoutParams as LinearLayout.LayoutParams).bottomMargin = z.px(22f); col.addView(lg)
        if (t.epName != null) {
            col.addView(text(a, z, epLabel(t), z.sp(14f, 12f), Color.parseColor("#E6E6EA"), bold = true).apply { letterSpacing = 0.1f }, vlp(6f, z))
            col.addView(text(a, z, t.epName, z.sp(30f, 20f, 24f), Color.WHITE, lines = 2, font = Typeface.DEFAULT_BOLD), vlp(12f, z))
        }
        col.addView(text(a, z, badges(t), z.sp(17f, 13f), Color.parseColor("#E6E6EA")), vlp(14f, z))
        col.addView(text(a, z, "", z.sp(19f, 14f, 18f), Color.parseColor("#D8D8DC"), lines = 3).also { fit(it, t.overview, 3) }, vlp(18f, z))
        col.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(bar(a, z, t, 200f))
            addView(text(a, z, left(t), z.sp(15f, 13f), Color.parseColor("#C8C8CC")), LinearLayout.LayoutParams(-2, -2).apply { marginStart = z.px(14f) })
        })
        root.addView(col, FrameLayout.LayoutParams(min(z.px(470f), (z.dm.widthPixels * 0.55f).toInt()), -2).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START; marginStart = z.px(64f)
        })
    }

    // B · Abajo, como Disney+: todo abajo a la izquierda sobre una sombra desde abajo; los géneros arriba de la
    // descripción y una barra de avance de lado a lado con «Vas en…» y «Quedan…».
    private fun designB(a: Activity, root: FrameLayout, t: T) {
        val z = Sz(a)
        root.addView(View(a).apply { background = SoftScrim.create(k = 1.3, top = 0.7) }, FrameLayout.LayoutParams((z.dm.widthPixels * 0.75f).toInt(), -1))
        root.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Color.argb(235, 0, 0, 0), Color.argb(150, 0, 0, 0), Color.argb(0, 0, 0, 0)))
        }, FrameLayout.LayoutParams(-1, (z.dm.heightPixels * 0.7f).toInt(), Gravity.BOTTOM))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val lg = logo(a, z, t, 24000f, 340f, 110f); (lg.layoutParams as LinearLayout.LayoutParams).bottomMargin = z.px(18f); col.addView(lg)
        if (t.epName != null) col.addView(text(a, z, "T${t.season}:E${t.episode}  ·  ${t.epName}", z.sp(24f, 17f, 22f), Color.WHITE, font = Typeface.DEFAULT_BOLD), vlp(10f, z))
        col.addView(text(a, z, badges(t).let { SpannableStringBuilder(it).append("\u2003").append(t.genres.joinToString(" • ")) }, z.sp(16f, 13f), Color.parseColor("#E6E6EA")), vlp(12f, z))
        col.addView(text(a, z, "", z.sp(18f, 14f), Color.parseColor("#D8D8DC"), lines = 2).also { fit(it, t.overview, 2) }, vlp(22f, z, min(z.px(620f), (z.dm.widthPixels * 0.62f).toInt())))
        col.addView(bar(a, z, t, null, 5f).apply { (layoutParams as LinearLayout.LayoutParams).bottomMargin = z.px(8f) })
        col.addView(FrameLayout(a).apply {
            addView(text(a, z, "Vas en ${CatalogUi.runtime(t.posMin)}", z.sp(15f, 13f), Color.parseColor("#C8C8CC")))
            addView(text(a, z, left(t), z.sp(15f, 13f), Color.parseColor("#C8C8CC")), FrameLayout.LayoutParams(-2, -2, Gravity.END))
        })
        root.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = z.px(64f); marginEnd = z.px(64f); bottomMargin = z.px(44f)
        })
    }

    // C · Al centro, de cine: la imagen se oscurece entera (más en los bordes) y todo va centrado, como una portada.
    private fun designC(a: Activity, root: FrameLayout, t: T) {
        val z = Sz(a)
        root.addView(View(a).apply { setBackgroundColor(Color.argb(120, 0, 0, 0)) }, -1, -1)
        root.addView(View(a).apply {
            background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = max(z.dm.widthPixels, z.dm.heightPixels) * 0.62f
                colors = intArrayOf(Color.argb(60, 0, 0, 0), Color.argb(150, 0, 0, 0), Color.argb(230, 0, 0, 0))
            }
        }, -1, -1)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val lg = logo(a, z, t, 34000f, 440f, 140f, Gravity.CENTER_HORIZONTAL); (lg.layoutParams as LinearLayout.LayoutParams).bottomMargin = z.px(22f); col.addView(lg)
        if (t.epName != null) {
            col.addView(text(a, z, epLabel(t), z.sp(14f, 12f), Color.parseColor("#E6E6EA"), bold = true, center = true).apply { letterSpacing = 0.1f }, vlp(6f, z))
            col.addView(text(a, z, t.epName, z.sp(28f, 19f, 24f), Color.WHITE, font = Typeface.DEFAULT_BOLD, center = true), vlp(12f, z))
        }
        col.addView(text(a, z, badges(t), z.sp(17f, 13f), Color.parseColor("#E6E6EA"), center = true), vlp(14f, z))
        col.addView(text(a, z, "", z.sp(19f, 14f, 18f), Color.parseColor("#D8D8DC"), lines = 3, center = true).also { fit(it, t.overview, 3) }, vlp(22f, z))
        col.addView(bar(a, z, t, 300f).apply { (layoutParams as LinearLayout.LayoutParams).apply { bottomMargin = z.px(10f); gravity = Gravity.CENTER_HORIZONTAL } })
        col.addView(text(a, z, left(t), z.sp(15f, 13f), Color.parseColor("#C8C8CC"), center = true))
        root.addView(col, FrameLayout.LayoutParams(min(z.px(660f), (z.dm.widthPixels * 0.78f).toInt()), -2, Gravity.CENTER))
    }

    // D · Tarjeta de vidrio: una tarjeta oscura y translúcida con bordes redondeados a la izquierda; adentro todo
    // ordenado, con una línea fina que separa la barra de avance.
    private fun designD(a: Activity, root: FrameLayout, t: T) {
        val z = Sz(a)
        root.addView(View(a).apply { setBackgroundColor(Color.argb(70, 0, 0, 0)) }, -1, -1)
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = z.px(26f).toFloat(); setColor(Color.argb(205, 14, 16, 20)); setStroke(max(1, z.dp(1f)), Color.argb(40, 255, 255, 255))
            }
            val p = z.px(34f); setPadding(p, p, p, z.px(28f))
        }
        val lg = logo(a, z, t, 22000f, 330f, 100f); (lg.layoutParams as LinearLayout.LayoutParams).bottomMargin = z.px(20f); card.addView(lg)
        if (t.epName != null) {
            card.addView(text(a, z, epLabel(t), z.sp(13f, 12f), Color.parseColor("#9FC9F5"), bold = true).apply { letterSpacing = 0.1f }, vlp(6f, z))
            card.addView(text(a, z, t.epName, z.sp(26f, 18f, 22f), Color.WHITE, lines = 2, font = Typeface.DEFAULT_BOLD), vlp(12f, z))
        }
        card.addView(text(a, z, badges(t), z.sp(16f, 13f), Color.parseColor("#E6E6EA")), vlp(8f, z))
        card.addView(text(a, z, t.genres.joinToString(" • "), z.sp(15f, 13f), Color.parseColor("#A8A8AE")), vlp(14f, z))
        card.addView(text(a, z, "", z.sp(18f, 14f), Color.parseColor("#D8D8DC"), lines = 4).also { fit(it, t.overview, 4) }, vlp(18f, z))
        card.addView(View(a).apply { setBackgroundColor(Color.argb(30, 255, 255, 255)) }, LinearLayout.LayoutParams(-1, max(1, z.dp(1f))).apply { bottomMargin = z.px(16f) })
        card.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(bar(a, z, t, null).apply { layoutParams = LinearLayout.LayoutParams(0, max(z.dp(3f), z.px(4f)), 1f) })
            addView(text(a, z, left(t), z.sp(15f, 13f), Color.parseColor("#C8C8CC")), LinearLayout.LayoutParams(-2, -2).apply { marginStart = z.px(14f) })
        })
        root.addView(card, FrameLayout.LayoutParams(min(z.px(500f), (z.dm.widthPixels * 0.56f).toInt()), -2).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START; marginStart = z.px(56f)
        })
    }

    // E · Póster y datos: el póster del título a la izquierda (como Apple TV) y al lado el logo, los datos, la
    // descripción y el avance.
    private fun designE(a: Activity, root: FrameLayout, t: T) {
        val z = Sz(a)
        root.addView(View(a).apply { setBackgroundColor(Color.argb(45, 0, 0, 0)) }, -1, -1)
        root.addView(View(a).apply { background = SoftScrim.create(k = 1.45, top = 0.95) }, FrameLayout.LayoutParams((z.dm.widthPixels * 0.9f).toInt(), -1))
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val ph = z.px(300f)
        row.addView(ImageView(a).apply {
            setImageBitmap(bmp(t.poster)); scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, z.px(14f).toFloat()) }
            }
            clipToOutline = true; elevation = z.px(12f).toFloat()
        }, LinearLayout.LayoutParams(ph * 2 / 3, ph).apply { marginEnd = z.px(36f) })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val lg = logo(a, z, t, 18000f, 300f, 90f); (lg.layoutParams as LinearLayout.LayoutParams).bottomMargin = z.px(18f); col.addView(lg)
        if (t.epName != null) {
            col.addView(text(a, z, epLabel(t), z.sp(13f, 12f), Color.parseColor("#E6E6EA"), bold = true).apply { letterSpacing = 0.1f }, vlp(6f, z))
            col.addView(text(a, z, t.epName, z.sp(26f, 18f, 22f), Color.WHITE, font = Typeface.DEFAULT_BOLD), vlp(10f, z))
        }
        col.addView(text(a, z, badges(t), z.sp(16f, 13f), Color.parseColor("#E6E6EA")), vlp(8f, z))
        col.addView(text(a, z, t.genres.joinToString(" • "), z.sp(15f, 13f), Color.parseColor("#A8A8AE")), vlp(14f, z))
        col.addView(text(a, z, "", z.sp(18f, 14f), Color.parseColor("#D8D8DC"), lines = 3).also { fit(it, t.overview, 3) }, vlp(18f, z))
        col.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(bar(a, z, t, 180f))
            addView(text(a, z, left(t), z.sp(15f, 13f), Color.parseColor("#C8C8CC")), LinearLayout.LayoutParams(-2, -2).apply { marginStart = z.px(14f) })
        })
        row.addView(col, LinearLayout.LayoutParams(min(z.px(440f), (z.dm.widthPixels * 0.5f).toInt()), -2))
        root.addView(row, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START; marginStart = z.px(64f) })
    }

    // ===================== Captura =====================

    private fun captura(file: String, t: T, design: (Activity, FrameLayout, T) -> Unit) {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get()
        val root = FrameLayout(a).also { a.setContentView(it); it.setBackgroundColor(Color.BLACK) }
        root.addView(ImageView(a).apply { setImageBitmap(bmp(t.back)); scaleType = ImageView.ScaleType.CENTER_CROP }, -1, -1)
        design(a, root, t)
        val loop = shadowOf(Looper.getMainLooper())
        repeat(8) { loop.idleFor(java.time.Duration.ofMillis(100)); a.window.decorView.viewTreeObserver.dispatchOnPreDraw() }
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        repeat(2) {
            var done = false
            PixelCopy.request(a.window, bmp, { done = true }, Handler(Looper.getMainLooper()))
            val until = System.currentTimeMillis() + 10_000
            while (!done && System.currentTimeMillis() < until) { loop.idle(); Thread.sleep(20) }
            loop.idleFor(java.time.Duration.ofMillis(300))
        }
        File(out, "$file.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val designs = mapOf("A" to ::designA, "B" to ::designB, "C" to ::designC, "D" to ::designD, "E" to ::designE)
    private fun todas(screen: String) {
        for ((k, d) in designs) for ((n, t) in listOf("pelicula" to oz, "serie" to bb)) captura("$k-$screen-$n", t, d)
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tv() = todas("tv")

    // El celular de la foto del usuario (2000x900)
    @Config(sdk = [35], qualifiers = "w762dp-h343dp-land-xxhdpi")
    @Test fun celular() = todas("cel")
}
