package dev.tvchile.app.tv

import kotlinx.coroutines.launch
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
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
    // Armadas una vez (1.9.277; antes en cada ficha, portada y póster grande)
    private val RX_META_POSTER = Regex("images\\.metahub\\.space/poster/(small|medium)/")
    private val RX_TMDB_SIZE = Regex("image\\.tmdb\\.org/t/p/w\\d+/")
    private val RX_ISO = Regex("^(\\d{4})-(\\d{2})-(\\d{2})")
    private val IMDB = Regex("^tt\\d+$")
    const val GOLD = 0xFFFFD54A.toInt()

    fun isImdb(id: String) = IMDB.matches(id)

    /** Fondo apaisado del título (solo ids de IMDb); los demás lo traen en su ficha. */
    // 1.9.193: los fondos de TMDB en 1280 (no el original, que puede ser 4K: ~2–5 veces más datos y mucho más
    // procesador al abrirlo, para verse igual en la TV)
    fun sized(url: String?): String? = url?.replace("/t/p/original/", "/t/p/w1280/")
    // Los fondos se leen a 1280x720 (el equipo los estira): ~3,7 MB cada uno en vez de ~8 MB a 1920x1080
    // 1.9.235 (TV box lentos): en equipos de poca memoria (LiveLight.weakDevice) a 960x540: ~2 MB y la mitad de trabajo
    // al leerlos y al hacer el fundido; detrás del degradado de la izquierda casi no se nota. Lo fija App.onCreate
    val BACK_W get() = BackSize.w
    val BACK_H get() = BackSize.h

    // ---------- Fondo al instante (1.9.214, pedido del usuario: «que la imagen de background cargue al instante») ----
    // El último fondo que se vio en la portada del Catálogo queda a mano: al abrir esa ficha se pone en el mismo cuadro
    // (sin esperar a Glide). Uno solo (~3,7 MB): no suma memoria, es la misma imagen que ya estaba en pantalla.
    @Volatile var lastBack: Pair<String, android.graphics.Bitmap>? = null
    // 1.9.229: se entrega una COPIA. La imagen es de Glide y de la pantalla del Catálogo: cuando esa pantalla la suelta,
    // Glide la reusa o la borra, y la ficha quedaba dibujando una imagen borrada (la app se cerraba a veces)
    fun handBack(url: String?): android.graphics.Bitmap? = lastBack?.takeIf { it.first == url && !it.second.isRecycled }?.second
        ?.let { b -> runCatching { b.copy(b.config ?: android.graphics.Bitmap.Config.ARGB_8888, false) }.getOrNull() }

    /** La pantalla de esta vista ya se cerró (no se le puede pedir nada más a Glide: la app se cerraba). */
    fun gone(v: View): Boolean {
        var c = v.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        return (c as? android.app.Activity)?.let { it.isDestroyed || it.isFinishing } ?: false
    }

    /** Deja bajado (al disco, ya del tamaño de la ficha) el fondo de un título: al abrirlo sale de ahí al instante. */
    fun preloadBack(ctx: android.content.Context, id: String) { preloadBackUrl(ctx, backdropOf(id) ?: return) }

    /** Lo mismo con la dirección del fondo. SIEMPRE la misma receta que al mostrarlo (Crossfade, fichas): si no, la
     *  versión ya achicada del disco no se usa y se decodifica una imagen grande de más (pasaba con BackPick hasta la 1.9.234). */
    // 12-12 (el usuario: «las imágenes tardan demasiado… los posters, un exceso»): lo que se deja listo de fondo (fichas
    // que todavía no se abren) va con prioridad BAJA: Glide atiende primero los pósters y fondos que están a la vista
    // 16-12 (el usuario: «los pósters se demoran en cargar»): en los equipos de poca memoria (16 MB para imágenes) cada
    // fondo que se dejaba listo de antemano (~2 MB: los 6 del banner que no se ven, el del título enfocado en las filas
    // a los 0,5 s) entraba a la memoria y sacaba de ahí los pósters: al volver a una fila se leían otra vez del disco,
    // uno por uno. Ahora lo que va con prioridad baja queda solo en el disco, ya achicado (sale en ~20–40 ms al
    // mostrarlo, sin internet); la memoria queda para lo que se ve. En los demás equipos, como antes
    fun preloadBackUrl(ctx: android.content.Context, u: String, low: Boolean = false) {
        val app = ctx.applicationContext
        val go = { r: ImgLane.Release? ->
            Glide.with(app).load(sized(u)).override(BACK_W, BACK_H).format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888)
                .centerCrop().diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
                .let { if (low) it.priority(com.bumptech.glide.Priority.LOW) else it }
                .let { if (low && BackSize.tight) it.skipMemoryCache(true) else it }
                .let { if (r != null) it.addListener(ImgLane.listener(r)) else it }.preload(BACK_W, BACK_H)
            Unit
        }
        // 16-12: lo de prioridad baja (fondos que todavía no se ven) va por el carril de lo de antemano (de a 2)
        if (low) ImgLane.run { r -> go(r) } else go(null)
    }

    /**
     * 1.9.246 (pedido del usuario: «que abra rápido las fichas»): deja lista la ficha de un título antes de abrirla
     * (foco quieto 0,5 s en la búsqueda o en «También te puede gustar»): sus datos (quedan en el equipo), el fondo ya
     * elegido bajado y achicado, y el logo bajado. Al abrirla sale todo junto al instante. 1 petición a la API por título
     * (0 si ya estaba guardada).
     */
    // 12-12: con [still] (el Catálogo: ¿sigue enfocado ese título?) el fondo y el logo solo se bajan si el foco sigue ahí
    // cuando llega la ficha (antes, cada título por el que se pasaba dejaba bajando un fondo grande que se adelantaba a
    // los pósters); y van con prioridad baja (primero lo que está a la vista)
    fun warm(ctx: android.content.Context, type: String, id: String, low: Boolean = false, still: () -> Boolean = { true }) {
        if (id.isEmpty() || id.startsWith("?")) return
        val app = ctx.applicationContext
        warmScope.launch {
            val d = runCatching { Api.ensureConfig(app); Api.details(type, id) }.getOrNull() ?: return@launch
            val go = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (!still()) return@withContext false
                val known = BackPick.known(app, d)
                if (known != null) preloadBackUrl(app, known, low) else BackPick.pick(app, d, low = low)
                true
            }
            if (go) listOfNotNull(d.logo, logoOf(d.id)).firstOrNull()?.let { u ->
                if (low) ImgLane.run { r -> runCatching { Glide.with(app).downloadOnly().load(u).priority(com.bumptech.glide.Priority.LOW).addListener(ImgLane.listener(r)).submit() }.onFailure { r() } }
                else runCatching { Glide.with(app).downloadOnly().load(u).submit() }
            }
        }
    }
    private val warmScope by lazy { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()) }

    fun backdropOf(id: String): String? = if (isImdb(id)) "https://images.metahub.space/background/medium/$id/img" else null

    /** El mismo póster en más calidad, para la portada grande del celular (780 px de ancho). */
    fun bigPoster(url: String?): String? = url
        ?.replace(RX_META_POSTER, "images.metahub.space/poster/large/")
        ?.replace(RX_TMDB_SIZE, "image.tmdb.org/t/p/w780/")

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
    /** «[IMDb] 7.6» de un capítulo (1.9.293), la misma etiqueta amarilla de la ficha; null si no tiene nota */
    fun imdb(rating: Double?): SpannableStringBuilder? {
        rating ?: return null
        val out = SpannableStringBuilder("IMDb")
        out.setSpan(ImdbBadgeSpan(), 0, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val b = out.length; out.append("\u2009\u2009${"%.1f".format(rating)}")
        out.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), b, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(StyleSpan(Typeface.BOLD), b, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return out
    }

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
     * Etiquetas de la ficha como Netflix (1.9.213, pedido del usuario: «haz etiquetas como Netflix, y añade más si
     * puedes»): año y duración en texto, la edad y LATINO en recuadros con borde blanco fino y sin relleno, la nota
     * de IMDb en su amarillo y, si es reciente, «Nuevo» en rojo. Solo lo seguro (la calidad, el sonido y los
     * subtítulos dependen de la fuente que gane al reproducir).
     */
    fun badges(d: Api.Details): CharSequence {
        val out = SpannableStringBuilder()
        fun gap() { if (out.isNotEmpty()) out.append("\u2003") }
        fun plain(t: String, color: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false) {
            gap(); val a = out.length; out.append(t)
            out.setSpan(ForegroundColorSpan(color), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) out.setSpan(StyleSpan(Typeface.BOLD), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        fun box(t: String, fill: Int = 0, ink: Int = 0xFFFFFFFF.toInt(), stroke: Int = 0xC8FFFFFF.toInt(), grow: Float = 1f) {
            gap(); val a = out.length; out.append(t)
            out.setSpan(BadgeSpan(t, fill = fill, ink = ink, stroke = stroke, grow = grow), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // Sin «Nuevo» (pedido del usuario)
        d.year?.let { plain(it.toString()) }
        d.age?.let { box(it) }
        if (d.type == "series") { val n = d.seasons.size; if (n > 0) plain(if (n == 1) "1 temporada" else "$n temporadas") }
        else d.runtime?.let { plain(runtime(it)) }
        // 1.9.232 (pedido del usuario: «la tipografía de IMDb del celular está genial, ponla igual en la TV»): la etiqueta
        // amarilla «IMDb» del celular (letra angosta y gruesa) y la nota al lado en blanco y negrita
        d.rating?.let {
            gap(); val a = out.length; out.append("IMDb")
            out.setSpan(ImdbBadgeSpan(), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val b = out.length; out.append("\u2009\u2009${"%.1f".format(it)}")
            out.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), b, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(StyleSpan(Typeface.BOLD), b, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // Sin [LATINO] (pedido del usuario: todo en la app es en latino)
        return out
    }

    /** Película estrenada hace menos de 60 días. */
    fun isNew(d: Api.Details): Boolean {
        val now = java.util.Calendar.getInstance()
        if (d.type == "series") return false // el año de la serie es el del estreno, no el de la última temporada
        val iso = d.released ?: return false
        val m = RX_ISO.find(iso) ?: return false
        val c = java.util.Calendar.getInstance().apply { set(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt()) }
        val days = (now.timeInMillis - c.timeInMillis) / 86_400_000L
        return days in 0..60
    }

    /**
     * Puesto en el Top 10 del inicio ya bajado (0 peticiones): «N.º 3 en Chile esta semana». 1.9.449 (el usuario: «que
     * el top10 tenga sustento»): el Top 10 sale del Top 10 oficial de Netflix en Chile (API, top10.js); antes era el
     * puesto en «Películas populares» (popularidad de IMDb en todo el mundo).
     */
    fun topRank(home: List<Api.Row>, d: Api.Details): Pair<Int, Boolean>? {
        val row = home.firstOrNull { it.id.startsWith("top10~") } ?: return null
        val i = row.items.indexOfFirst { it.id == d.id }
        return if (i in 0..9) Pair(i + 1, row.title.contains("Chile")) else null
    }

    /** Línea del Top 10: [TOP 10] N.º 3 en Chile esta semana */
    fun topLine(rank: Int, chile: Boolean): CharSequence {
        val out = SpannableStringBuilder("TOP 10")
        out.setSpan(BadgeSpan("TOP 10", fill = 0xFFE50914.toInt(), ink = 0xFFFFFFFF.toInt()), 0, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.append("\u2002")
        val a = out.length
        out.append(if (chile) "N.º $rank en Chile esta semana" else "N.º $rank del Top 10")
        out.setSpan(StyleSpan(Typeface.BOLD), a, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return out
    }

    /** Línea de géneros: «Animación • Familia • Drama» (series: «Drama • Crimen • AMC»). */
    fun factsLine(d: Api.Details): CharSequence {
        // 1.9.213 (Netflix): el año y la duración van en la línea de las etiquetas; aquí los géneros (y el canal)
        val out = SpannableStringBuilder(d.genres.take(3).joinToString(" • "))
        if (d.type == "series") d.studio.firstOrNull()?.let { st ->
            if (out.isNotEmpty()) out.append(" • ")
            val a = out.length; out.append(st)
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
        val m = RX_ISO.find(it) ?: return null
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
    // onShown (1.9.235): avisa cuando ya quedó a la vista el logo o, si ninguno cargó, el nombre escrito
    // dark (1.9.247): el primero de [urls] es un logo oscuro (la API lo marcó): se aclara (LogoTone)
    fun titleArt(logo: ImageView, title: TextView, urls: List<String>, reserve: Boolean = false, onShown: (() -> Unit)? = null, dark: Boolean = false, retry: Int = 0, current: () -> Boolean) {
        if (gone(logo)) return
        val list = urls.distinct()
        if (list.isEmpty()) { Glide.with(logo).clear(logo); logo.visibility = View.GONE; title.visibility = View.VISIBLE; logo.layoutParams = logo.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }; onShown?.invoke(); return }
        // Ficha (1.9.221, pedido del usuario): si hay logo, mientras llega NO se muestra el nombre escrito; se espera al
        // logo con su espacio guardado (el alto máximo del logo) y solo si ninguno carga queda el nombre
        if (reserve) {
            title.visibility = View.GONE; logo.visibility = View.INVISIBLE
            logo.layoutParams = logo.layoutParams.apply { height = logo.maxHeight.takeIf { it in 1..4000 } ?: ViewGroup.LayoutParams.WRAP_CONTENT }
        }
        // Tamaño fijo (el máximo del logo): la vista está oculta mientras carga y Glide no puede medirla
        // (en la 1.9.142 por eso el logo nunca aparecía en la ficha). Se le recorta el borde transparente, así empieza
        // justo donde empiezan los textos de abajo.
        val w = logo.maxWidth.takeIf { it in 1..4000 } ?: 800
        val h = logo.maxHeight.takeIf { it in 1..4000 } ?: 300
        val steps = if (dark) arrayOf(com.bumptech.glide.load.resource.bitmap.FitCenter(), TrimTransparent(), WhitenLogo())
            else arrayOf(com.bumptech.glide.load.resource.bitmap.FitCenter(), TrimTransparent())
        val token = Any(); logo.setTag(dev.tvchile.app.R.id.logo, token)
        Glide.with(logo).load(list[0]).override(w, h).transform(*steps).priority(com.bumptech.glide.Priority.IMMEDIATE) /* 09-12: el logo antes que las carátulas */
            .apply { if (retry > 0) signature(com.bumptech.glide.signature.ObjectKey("r$retry")) } // 14-12: pedido nuevo, no el pegado
            .listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                logo.post { if (current()) titleArt(logo, title, list.drop(1), reserve, onShown, false, 0, current) } // el de respaldo (Cinemeta) no está marcado
                return true
            }
            override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                logo.post { if (current()) { logo.visibility = View.VISIBLE; title.visibility = View.GONE; if (reserve) logo.layoutParams = logo.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }; onShown?.invoke() } }
                return false
            }
        }).into(logo)
        // 14-12 (el usuario: «a veces el logo demora mucho y tengo que salir y volver a entrar»): si en 6 s no llegó, se
        // pide de nuevo una vez; si tampoco, el de respaldo o el nombre escrito
        logo.postDelayed({
            if (logo.getTag(dev.tvchile.app.R.id.logo) !== token || !current() || logo.visibility == View.VISIBLE || gone(logo)) return@postDelayed
            if (retry < 1) titleArt(logo, title, list, reserve, onShown, dark, retry + 1, current)
            else titleArt(logo, title, list.drop(1), reserve, onShown, false, 0, current)
        }, 6000)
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
    // 29-12 (rendimiento): el pincel de las letras, la medida y los rectángulos se arman una vez (por tamaño de letra) y
    // se reusan; antes se creaban de nuevo en cada medición y en cada dibujo
    private var labelFor = -1f
    private var labelPaint: android.graphics.Paint? = null
    private fun label(p: android.graphics.Paint): android.graphics.Paint {
        labelPaint?.takeIf { labelFor == p.textSize }?.let { return it }
        return android.graphics.Paint(p).apply {
            typeface = face; textSize = p.textSize * 0.78f; color = 0xFF000000.toInt(); letterSpacing = -0.01f
            clearShadowLayer() // sin sombra (pedido del usuario: el TextView la pasa a la etiqueta y ensuciaba las letras)
            isFakeBoldText = android.os.Build.VERSION.SDK_INT < 28
        }.also { labelPaint = it; labelFor = p.textSize }
    }
    private fun padX(p: android.graphics.Paint) = p.textSize * 0.22f
    private val tmp = android.graphics.Rect()
    private val rect = android.graphics.RectF()
    private fun capH(p: android.graphics.Paint): Float { p.getTextBounds("H", 0, 1, tmp); return tmp.height().toFloat() }

    override fun getSize(paint: android.graphics.Paint, text: CharSequence?, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int =
        (label(paint).measureText("IMDb") + 2 * padX(paint)).roundToInt()

    override fun draw(canvas: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
        val tp = label(paint)
        val w = tp.measureText("IMDb") + 2 * padX(paint)
        val cap = capH(paint)
        val cy = y - cap / 2 // centro de las mayúsculas del texto de al lado
        val h = cap * 1.62f
        val r = paint.textSize * 0.12f
        rect.set(x, cy - h / 2, x + w, cy + h / 2)
        canvas.drawRoundRect(rect, r, r, bg)
        canvas.drawText("IMDb", x + padX(paint), cy + capH(tp) / 2, tp)
    }
}

// Etiqueta de texto de la ficha (1.9.213): [TE] blanca con letra negra, [LATINO] con borde fino. Sin sombra.
// Alto del recuadro de las etiquetas (veces la altura de una mayúscula); 1.7 = menos altas (pedido del usuario)
private const val BADGE_H = 1.7f

// person = true: un ícono de persona (audiencia) antes del texto, como en la edad (pedido del usuario)
class BadgeSpan(private val label: String, private val fill: Int, private val ink: Int, private val stroke: Int = 0, private val person: Boolean = false, private val grow: Float = 1f) : android.text.style.ReplacementSpan() {
    private fun iconW(p: android.graphics.Paint) = if (person) capH(tp(p)) * 1.05f + p.textSize * 0.16f else 0f
    // 29-12 (rendimiento): pinceles, medida y rectángulos armados una vez (el de las letras, por tamaño de letra) y reusados;
    // antes cada medición y cada dibujo creaba varios pinceles, una letra y rectángulos nuevos
    private var tpFor = -1f
    private var tpPaint: android.graphics.Paint? = null
    private fun tp(p: android.graphics.Paint): android.graphics.Paint {
        tpPaint?.takeIf { tpFor == p.textSize }?.let { return it }
        return android.graphics.Paint(p).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textSize = p.textSize * 0.76f * grow; color = ink; letterSpacing = 0.02f
            clearShadowLayer()
        }.also { tpPaint = it; tpFor = p.textSize }
    }
    private val fillPaint by lazy { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill } }
    private val strokePaint by lazy { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = stroke; style = android.graphics.Paint.Style.STROKE } }
    private val inkPaint by lazy { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = ink } }
    private val tmp = android.graphics.Rect()
    private val rect = android.graphics.RectF()
    private val head = android.graphics.RectF()
    // grow > 1 (1.9.221, IMDb): letra más grande con el MISMO tamaño de etiqueta (se le quita margen a los lados)
    private fun padX(p: android.graphics.Paint): Float {
        val base = p.textSize * 0.36f
        if (grow == 1f) return base
        val t = tp(p); val w1 = t.measureText(label) / grow
        return maxOf(p.textSize * 0.12f, base - (t.measureText(label) - w1) / 2) + p.textSize * 0.1f // un poco de aire a los lados (pedido del usuario)
    }
    private fun capH(p: android.graphics.Paint): Float { p.getTextBounds("H", 0, 1, tmp); return tmp.height().toFloat() }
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
        rect.set(x, cy - h / 2, x + w, cy + h / 2)
        if (fill != 0) canvas.drawRoundRect(rect, r, r, fillPaint)
        if (stroke != 0) {
            val sw = paint.textSize * 0.07f
            rect.inset(sw / 2, sw / 2)
            strokePaint.strokeWidth = sw
            canvas.drawRoundRect(rect, r, r, strokePaint)
        }
        var tx = x + padX(paint)
        if (person) {
            // Persona: cabeza redonda y hombros, del alto de las mayúsculas del texto
            val c = capH(t); val ip = inkPaint
            val top0 = cy - c / 2; val cx = tx + c * 0.52f
            canvas.drawCircle(cx, top0 + c * 0.24f, c * 0.24f, ip)
            head.set(cx - c * 0.48f, top0 + c * 0.56f, cx + c * 0.48f, top0 + c * 1.04f)
            canvas.drawRoundRect(head, c * 0.3f, c * 0.3f, ip)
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
        if (CatalogUi.gone(back)) return
        // 08-12: la portada pasa primera en la fila de Glide (antes esperaba detrás de los pósters de las filas)
        Glide.with(back).load(CatalogUi.sized(url)).override(CatalogUi.BACK_W, CatalogUi.BACK_H).format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888).centerCrop()
            .priority(com.bumptech.glide.Priority.IMMEDIATE)
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL).listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                if (current == url) { failed = true; front.post { front.animate().alpha(0f).setDuration(ms).start() } }
                return false
            }
            override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                (resource as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { CatalogUi.lastBack = url to it }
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
