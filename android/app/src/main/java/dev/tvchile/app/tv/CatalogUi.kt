package dev.tvchile.app.tv

import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import kotlin.math.roundToInt

// Piezas comunes del Catálogo (TV y celular), diseño 1.9.142: textos de datos, imágenes grandes y el fundido de fondos.
// Nada de aquí le pide algo a la API: las imágenes salen de images.metahub.space / image.tmdb.org (REGLA 1).
object CatalogUi {
    private val IMDB = Regex("^tt\\d+$")
    const val GOLD = 0xFFFFD54A.toInt()

    fun isImdb(id: String) = IMDB.matches(id)

    /** Fondo apaisado del título (solo ids de IMDb); los demás lo traen en su ficha. */
    // 1.9.193: los fondos de TMDB en 1280 (no el original, que puede ser 4K: ~2–5 veces más datos y mucho más
    // procesador al abrirlo, para verse igual en la TV)
    fun sized(url: String?): String? = url?.replace("/t/p/original/", "/t/p/w1280/")
    // Los fondos se leen a 1280x720 (el equipo los estira): ~3,7 MB cada uno en vez de ~8 MB a 1920x1080
    const val BACK_W = 1280
    const val BACK_H = 720

    fun backdropOf(id: String): String? = if (isImdb(id)) "https://images.metahub.space/background/medium/$id/img" else null

    /** El mismo póster en más calidad, para la portada grande del celular (780 px de ancho). */
    fun bigPoster(url: String?): String? = url
        ?.replace(Regex("images\\.metahub\\.space/poster/(small|medium)/"), "images.metahub.space/poster/large/")
        ?.replace(Regex("image\\.tmdb\\.org/t/p/w\\d+/"), "image.tmdb.org/t/p/w780/")

    fun kind(type: String) = if (type == "series") "Serie" else "Película"

    /** 145 → "2 h 25 min" */
    fun runtime(min: Int) = if (min >= 60) "${min / 60} h" + (if (min % 60 > 0) " ${min % 60} min" else "") else "$min min"

    /** "Quedan 43 min" (o null si no se sabe o ya casi termina) */
    fun remaining(pos: Double, dur: Double): String? {
        if (dur <= 0 || pos <= 0) return null
        val m = ((dur - pos) / 60).roundToInt()
        return if (m < 1) null else "Quedan ${runtime(m)}"
    }

    /** Logo del título (la imagen con el nombre) de Cinemeta, para ids de IMDb: lo hay para casi todo y no gasta la API. */
    fun logoOf(id: String): String? = if (isImdb(id)) "https://images.metahub.space/logo/medium/$id/img" else null

    /**
     * Línea de datos, corta (1.9.143): 2026   ·   2 h 37 min   ·   [IMDb] 6.9 (series: «5 temporadas»). El tipo y los
     * géneros van en otra línea ([tags]), así no queda una tira larga de datos.
     */
    fun meta(type: String, year: Int?, d: Api.Details?, sep: String = "   ·   "): CharSequence {
        val out = SpannableStringBuilder()
        fun add(s: CharSequence) { if (out.isNotEmpty()) out.append(sep); out.append(s) }
        (d?.year ?: year)?.let { add(it.toString()) }
        if (d != null) {
            if (type == "series") { val n = d.seasons.size; if (n > 0) add(if (n == 1) "1 temporada" else "$n temporadas") }
            else d.runtime?.let { add(runtime(it)) }
            // La nota es la de IMDb (viene de Cinemeta): se dice de dónde es, con su etiqueta amarilla
            d.rating?.let {
                if (out.isNotEmpty()) out.append(sep)
                val a = out.length
                out.append("IMDb")
                out.setSpan(ImdbBadgeSpan(), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val b = out.length
                out.append("\u2009\u2009${"%.1f".format(it)}") // dos espacios finos: pegado a la etiqueta
                out.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), b, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(Typeface.BOLD), b, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return out
    }

    // ---------- Ficha 1.9.213 (demos «A · Película» y «B · Serie» elegidas por el usuario, estilo Disney+) ----------

    /**
     * Etiquetas de la ficha, como las de Disney+ (1.9.213, pedido del usuario con fotos: «se ve mucho peor nuestra
     * copia, sobre todo esas etiquetas»): todas iguales, recuadro gris translúcido con letra blanca, sin colores ni
     * bordes: [+18] [IMDb 9.5] [LATINO]. Solo lo seguro (la calidad y el sonido dependen de la fuente).
     */
    fun badges(d: Api.Details): CharSequence {
        val out = SpannableStringBuilder()
        fun badge(text: String, fill: Int = 0x3DFFFFFF, ink: Int = 0xFFFFFFFF.toInt()) {
            if (out.isNotEmpty()) out.append("\u2002")
            val a = out.length; out.append(text)
            out.setSpan(BadgeSpan(text, fill = fill, ink = ink), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        d.age?.let { a ->
            if (out.isNotEmpty()) out.append("\u2002")
            val st = out.length; out.append(a)
            out.setSpan(BadgeSpan(a, fill = 0x3DFFFFFF, ink = 0xFFFFFFFF.toInt()), st, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) // sin ícono de persona (al usuario no le gustó)
        }
        // IMDb en su amarillo con letra negra (pedido del usuario), misma forma que las demás
        d.rating?.let { badge("IMDb ${"%.1f".format(it)}", fill = 0xFFF5C518.toInt(), ink = 0xFF000000.toInt()) }
        badge("LATINO")
        return out
    }

    /** Línea de datos: «1994 · 1 h 29 min · Animación, Familia, Drama» (series: «2008 · 5 temporadas · Drama, Crimen · AMC»). */
    fun factsLine(d: Api.Details): CharSequence {
        val parts = ArrayList<String>()
        d.year?.let { parts += it.toString() }
        if (d.type == "series") { val n = d.seasons.size; if (n > 0) parts += if (n == 1) "1 temporada" else "$n temporadas" }
        else d.runtime?.let { parts += runtime(it) }
        if (d.genres.isNotEmpty()) parts += d.genres.take(3).joinToString(", ")
        val out = SpannableStringBuilder(parts.joinToString(" • "))
        if (d.type == "series") d.studio.firstOrNull()?.let { st ->
            out.append(" • "); val a = out.length; out.append(st)
            out.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(StyleSpan(Typeface.BOLD), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    /** «TE» → «Apto para todo público»; «+13» → «Para mayores de 13 años». */
    fun ageText(age: String?): String? = when {
        age == null -> null
        age == "TE" -> "Apto para todo público"
        else -> age.filter { it.isDigit() }.takeIf { it.isNotEmpty() }?.let { "Para mayores de $it años" }
    }

    /** «15 de junio de 1994» */
    fun date(iso: String?): String? = iso?.let {
        val m = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(it) ?: return null
        val meses = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
        "${m.groupValues[3].toInt()} de ${meses[m.groupValues[2].toInt() - 1]} de ${m.groupValues[1]}"
    }

    /** Segunda línea: Película  •  Ciencia ficción  •  Misterio  •  Acción */
    fun tags(type: String, d: Api.Details?, genres: Int = 3): String =
        (listOf(kind(type)) + (d?.genres?.take(genres) ?: emptyList())).joinToString("   •   ")

    /**
     * Pone el nombre del título como imagen (su logo) en [logo] y deja [title] escrito solo si no hay logo. Prueba las
     * direcciones en orden (el logo en latino de la ficha y, si no hay o falla, el de Cinemeta). [current] dice si
     * la pantalla sigue mostrando ese título (si el foco ya se fue a otro, no se toca nada).
     */
    fun titleArt(logo: ImageView, title: TextView, urls: List<String>, current: () -> Boolean) {
        val list = urls.distinct()
        if (list.isEmpty()) { Glide.with(logo).clear(logo); logo.visibility = View.GONE; title.visibility = View.VISIBLE; return }
        // Tamaño fijo (el máximo del logo): la vista está oculta mientras carga y Glide no puede medirla
        // (en la 1.9.142 por eso el logo nunca aparecía en la ficha). Se le recorta el borde transparente, así empieza
        // justo donde empiezan los textos de abajo.
        val w = logo.maxWidth.takeIf { it in 1..4000 } ?: 800
        val h = logo.maxHeight.takeIf { it in 1..4000 } ?: 300
        Glide.with(logo).load(list[0]).override(w, h).transform(com.bumptech.glide.load.resource.bitmap.FitCenter(), TrimTransparent()).listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                logo.post { if (current()) titleArt(logo, title, list.drop(1), current) }
                return true
            }
            override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                logo.post { if (current()) { logo.visibility = View.VISIBLE; title.visibility = View.GONE } }
                return false
            }
        }).into(logo)
    }

    /**
     * "También te puede gustar": otros títulos del inicio ya bajado (no pide nada). Primero los de las filas donde
     * está este título, después los demás de su mismo tipo; sin repetir y sin él mismo.
     */
    fun similar(home: List<Api.Row>, id: String, type: String, max: Int): List<Api.Item> {
        val (own, rest) = home.partition { r -> r.items.any { it.id == id } }
        return (own + rest).flatMap { it.items }.filter { it.id != id && it.type == type && it.poster != null }.distinctBy { it.id }.take(max)
    }

    /** "Reparto: A, B, C" con la etiqueta en blanco y los nombres en gris claro. */
    fun credit(label: String, names: List<String>, max: Int): CharSequence? {
        if (names.isEmpty()) return null
        val out = SpannableStringBuilder("$label: ")
        out.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), 0, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(StyleSpan(Typeface.BOLD), 0, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.append(names.take(max).joinToString(", "))
        return out
    }
}

// Etiqueta "IMDb" (1.9.213, pedido del usuario: «el IMDb con fondo amarillo está bien pero se ve muy hechizo»): como
// el logo real de IMDb: amarillo #F5C518, esquinas apenas redondeadas, letras negras gruesas y angostas, centrada en
// la altura de las MAYÚSCULAS del texto de al lado (antes quedaba más alta y ancha que el texto, con letra común).
// Sin sombra ni en el recuadro ni en las letras (pedido del usuario: «te dije sin sombra, que el texto no tenga sombra»).
class ImdbBadgeSpan : android.text.style.ReplacementSpan() {
    private val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5C518.toInt() }
    private val face: Typeface by lazy {
        val base = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, 900, false) else base
    }
    private fun label(p: android.graphics.Paint) = android.graphics.Paint(p).apply {
        typeface = face; textSize = p.textSize * 0.78f; color = 0xFF000000.toInt(); letterSpacing = -0.01f
        clearShadowLayer() // sin sombra (pedido del usuario: el TextView la pasa a la etiqueta y ensuciaba las letras)
        isFakeBoldText = android.os.Build.VERSION.SDK_INT < 28
    }
    private fun padX(p: android.graphics.Paint) = p.textSize * 0.22f
    private fun capH(p: android.graphics.Paint): Float { val r = android.graphics.Rect(); p.getTextBounds("H", 0, 1, r); return r.height().toFloat() }

    override fun getSize(paint: android.graphics.Paint, text: CharSequence?, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int =
        (label(paint).measureText("IMDb") + 2 * padX(paint)).roundToInt()

    override fun draw(canvas: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
        val tp = label(paint)
        val w = tp.measureText("IMDb") + 2 * padX(paint)
        val cap = capH(paint)
        val cy = y - cap / 2 // centro de las mayúsculas del texto de al lado
        val h = cap * 1.62f
        val r = paint.textSize * 0.12f
        val rect = android.graphics.RectF(x, cy - h / 2, x + w, cy + h / 2)
        canvas.drawRoundRect(rect, r, r, bg)
        canvas.drawText("IMDb", x + padX(paint), cy + capH(tp) / 2, tp)
    }
}

// Etiqueta de texto de la ficha (1.9.213): [TE] blanca con letra negra, [LATINO] con borde fino. Sin sombra.
// Alto del recuadro de las etiquetas (veces la altura de una mayúscula); 1.7 = menos altas (pedido del usuario)
private const val BADGE_H = 1.7f

// person = true: un ícono de persona (audiencia) antes del texto, como en la edad (pedido del usuario)
class BadgeSpan(private val label: String, private val fill: Int, private val ink: Int, private val stroke: Int = 0, private val person: Boolean = false) : android.text.style.ReplacementSpan() {
    private fun iconW(p: android.graphics.Paint) = if (person) capH(tp(p)) * 1.05f + p.textSize * 0.16f else 0f
    private fun tp(p: android.graphics.Paint) = android.graphics.Paint(p).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textSize = p.textSize * 0.76f; color = ink; letterSpacing = 0.02f
        clearShadowLayer()
    }
    private fun padX(p: android.graphics.Paint) = p.textSize * 0.36f
    private fun capH(p: android.graphics.Paint): Float { val r = android.graphics.Rect(); p.getTextBounds("H", 0, 1, r); return r.height().toFloat() }
    override fun getSize(paint: android.graphics.Paint, text: CharSequence?, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int {
        // La línea crece lo necesario para que el recuadro entre entero (antes se cortaba arriba y abajo)
        if (fm != null) {
            paint.getFontMetricsInt(fm)
            val cap = capH(paint); val h = cap * BADGE_H
            val top = (-cap / 2 - h / 2).toInt() - 2; val bottom = (-cap / 2 + h / 2).toInt() + 2
            fm.ascent = minOf(fm.ascent, top); fm.top = minOf(fm.top, top)
            fm.descent = maxOf(fm.descent, bottom); fm.bottom = maxOf(fm.bottom, bottom)
        }
        return (tp(paint).measureText(label) + 2 * padX(paint) + iconW(paint)).roundToInt()
    }
    override fun draw(canvas: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
        val t = tp(paint)
        val w = t.measureText(label) + 2 * padX(paint) + iconW(paint)
        val cy = y - capH(paint) / 2
        val h = capH(paint) * BADGE_H
        val r = h * 0.26f // redondeado, sin llegar a píldora (pedido del usuario)
        val rect = android.graphics.RectF(x, cy - h / 2, x + w, cy + h / 2)
        if (fill != 0) canvas.drawRoundRect(rect, r, r, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        if (stroke != 0) {
            val sw = paint.textSize * 0.07f
            rect.inset(sw / 2, sw / 2)
            canvas.drawRoundRect(rect, r, r, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = stroke; style = android.graphics.Paint.Style.STROKE; strokeWidth = sw })
        }
        var tx = x + padX(paint)
        if (person) {
            // Persona: cabeza redonda y hombros, del alto de las mayúsculas del texto
            val c = capH(t); val ip = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = ink }
            val top0 = cy - c / 2; val cx = tx + c * 0.52f
            canvas.drawCircle(cx, top0 + c * 0.24f, c * 0.24f, ip)
            canvas.drawRoundRect(android.graphics.RectF(cx - c * 0.48f, top0 + c * 0.56f, cx + c * 0.48f, top0 + c * 1.04f), c * 0.3f, c * 0.3f, ip)
            tx += iconW(paint)
        }
        canvas.drawText(label, tx, cy + capH(t) / 2, t)
    }
}

// Dos imágenes una sobre otra que se turnan: la nueva aparece con fundido sobre la anterior (nunca parpadea a negro
// entre un título y otro). La imagen se decodifica al tamaño de la vista (Glide), no al de la descarga.
class Crossfade(private val a: ImageView, private val b: ImageView, private val ms: Long = 320) {
    private var front = a
    private var current: String? = null
    private var failed = false // el fondo actual no cargó

    /** 1.9.193 (pedido del usuario: «a veces carga un background y luego carga otro»): el fondo de la ficha solo si el
     *  de Cinemeta (el que ya se está mostrando) no existe o falló; así nunca cambia de una imagen a otra. */
    fun fallback(url: String?) { if (current == null || failed) show(url) }

    init { a.alpha = 0f; b.alpha = 0f }

    fun show(url: String?) {
        if (url == current) return
        current = url
        failed = false
        if (url == null) { front.animate().alpha(0f).setDuration(ms).start(); return }
        val back = if (front === a) b else a
        Glide.with(back).load(CatalogUi.sized(url)).override(CatalogUi.BACK_W, CatalogUi.BACK_H).format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888).centerCrop().listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                if (current == url) { failed = true; front.post { front.animate().alpha(0f).setDuration(ms).start() } }
                return false
            }
            override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                back.post {
                    if (current != url) return@post
                    back.animate().alpha(1f).setDuration(ms).start()
                    if (front !== back) front.animate().alpha(0f).setDuration(ms).start()
                    front = back
                }
                return false
            }
        }).into(back)
    }
}
