package dev.tvchile.app.phone

import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import dev.tvchile.app.R
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.CatalogUi
import dev.tvchile.app.tv.ContinueWatching
import dev.tvchile.app.tv.PlayLauncher
import kotlinx.coroutines.launch
import org.json.JSONObject

// Ficha del celular (1.9.142, diseño tipo plataformas de pago): fondo grande que se funde con el negro, logo del
// título (o su nombre), datos con la nota en dorado, botón blanco grande de Reproducir / Continuar a todo el ancho
// con la barra de dónde quedó, sinopsis, reparto y, en las series, las temporadas y los episodios con imagen.
// Es una sola lista: los episodios se van armando al deslizar (una temporada de 200 capítulos ya no se arma entera
// ni baja 200 imágenes de golpe). Consumo: la misma ficha de siempre (0 si ya estaba en memoria).
class PhoneDetailActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) } // 1.9.231: tamaño de letra
    private lateinit var detail: Api.Details
    // 29-11 (pedido del usuario): la imagen de un capítulo que no tiene la suya = el fondo de la serie
    private val epFallback: String? get() = CatalogUi.sized(detail.backPick ?: CatalogUi.backdropOf(detail.id) ?: detail.backdrop)
    private lateinit var header: View
    private lateinit var list: RecyclerView
    private var season: Api.Season? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) softOpen()
        setContentView(R.layout.activity_phone_detail)
        dev.tvchile.app.VideoStart.holdForImages(); dev.tvchile.app.Net.warmImageHosts()
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        list = findViewById(R.id.list)
        list.layoutManager = androidx.recyclerview.widget.GridLayoutManager(this, 3).apply {
            spanSizeLookup = object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if ((list.adapter as? Adapter)?.isPoster(position) == true) 1 else 3
            }
        }
        list.itemAnimator = null
        header = LayoutInflater.from(this).inflate(R.layout.phone_detail_header, list, false)
        // 15-12 (demo «B»): la imagen grande desde arriba, detrás de la hora (~1,07 veces el ancho, como mucho 56 % del alto)
        val m = resources.displayMetrics
        header.findViewById<View>(R.id.backdropBox).apply { layoutParams = layoutParams.apply { height = minOf((m.widthPixels * 1.07f).toInt(), (m.heightPixels * 0.56f).toInt()) } }
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.back)) { v, ins ->
            val top = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            (v.layoutParams as ViewGroup.MarginLayoutParams).topMargin = top + dp(8)
            findViewById<View>(R.id.topFade).apply { layoutParams = layoutParams.apply { height = top + dp(64) } }
            v.requestLayout(); ins
        }
        val fade = findViewById<View>(R.id.topFade)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                // Aparece cuando la imagen grande ya se fue hacia arriba
                val off = rv.computeVerticalScrollOffset(); val start = header.findViewById<View>(R.id.backdropBox).height * 0.6f
                fade.alpha = ((off - start) / (resources.displayMetrics.density * 120f)).coerceIn(0f, 1f)
            }
        })
        val type = intent.getStringExtra("type") ?: "movie"
        val id = intent.getStringExtra("id") ?: return finish()
        // 1.9.246 (pedido del usuario: «que abra rápido» y «que no cambie de fondo»): con la ficha ya en memoria se arma
        // todo en el mismo cuadro; si no, el fondo de Cinemeta empieza ya, salvo que la ficha guardada diga que fue
        // cambiado a mano (antes salía el de Cinemeta y después se cambiaba)
        // 15-12: sin la ficha no se adelanta el fondo de Cinemeta (la imagen buena es la carátula sin texto de la ficha:
        // así no se muestra una y después otra)
        Api.detailsCached(type, id)?.let { d -> tOrigen = "guardada"; detail = d; bind() }
        // 21-11 (pedido del usuario: «cambios de metadatos de inmediato, sin cerrar la app»): ¿cambió en /mifuente? Si la
        // ficha ya se mostró con lo guardado, se vuelve a armar con lo nuevo (solo pasa justo después de un cambio)
        lifecycleScope.launch {
            Api.ensureConfig(this@PhoneDetailActivity)
            if (id in Api.editsCheck(this@PhoneDetailActivity) && ::detail.isInitialized && !isFinishing && !isDestroyed) recreate()
        }
        lifecycleScope.launch {
            Api.ensureConfig(this@PhoneDetailActivity)
            // 21-11 («tarda mucho en abrir las fichas»): primero los datos de la ficha y después la preparación del video
            // (antes partía la preparación y la ficha salía detrás de ella)
            // 29-12: el enlace del video se empieza a buscar YA, a la vez que la ficha (Prep no repite lo que ya va; el
            // comienzo del video lo agrega prepareBest al llegar los datos)
            PlayLauncher.prepareQuick(this@PhoneDetailActivity, type, id, precache = false)
            if (!::detail.isInitialized) {
                tNetAt = android.os.SystemClock.elapsedRealtime()
                try { val d = Api.details(type, id); tNet = android.os.SystemClock.elapsedRealtime() - tNetAt; if (isFinishing || isDestroyed) return@launch; detail = d; bind() } // 1.9.251: no armar una ficha ya cerrada
                catch (e: Exception) { Toast.makeText(this@PhoneDetailActivity, dev.tvchile.app.tv.Api.openError(this@PhoneDetailActivity), Toast.LENGTH_LONG).show(); finish(); return@launch }
            }
            PlayLauncher.prepareBest(this@PhoneDetailActivity, detail) /* video listo de fondo (Prep) */
        }
    }

    // 30-12 (como Netflix): la ficha sube suave sobre lo que se estaba viendo y al volver baja (antes, el salto del sistema)
    private fun softOpen() {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.pm_page_in, R.anim.pm_page_stay)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.pm_page_stay, R.anim.pm_page_out)
        } else @Suppress("DEPRECATION") overridePendingTransition(R.anim.pm_page_in, R.anim.pm_page_stay)
    }
    override fun finish() {
        super.finish()
        if (android.os.Build.VERSION.SDK_INT < 34) @Suppress("DEPRECATION") overridePendingTransition(R.anim.pm_page_stay, R.anim.pm_page_out)
    }

    // Al volver del reproductor: el botón ("Continuar…") y el avance de los episodios pueden haber cambiado
    override fun onResume() {
        super.onResume()
        if (!::detail.isInitialized) return
        buildButtons()
        (list.adapter as? Adapter)?.refresh()
    }


    // ---------- Reporte de tiempos (1.9.253, pedido del usuario: «cuánto se demora en abrir cada ficha») ----------
    // Desde que se abre la ficha hasta tener sus datos y hasta ver el fondo; de dónde salieron los datos (memoria/equipo
    // o internet). Se anota una vez, al tener los dos o al dejar la ficha
    private val tOpen = android.os.SystemClock.elapsedRealtime()
    private var tData = -1L
    private var tBack = -1L
    private var tOrigen = "internet"
    private var tDone = false
    private var tNetAt = 0L
    private var tNet = -1L // 21-11: cuánto tardó la red en traer la ficha (para separarlo de lo que tarda la app)
    private fun fichaTiming(force: Boolean = false) {
        if (tDone || (!force && (tData < 0 || tBack < 0))) return
        if (tData < 0 && tBack < 0) return
        tDone = true
        val ev = org.json.JSONObject().put("datos", tData).put("fondo", tBack).put("origen", tOrigen).put("redMs", tNet).put("antesDeRed", if (tNetAt > 0) tNetAt - tOpen else -1)
            .put("id", intent.getStringExtra("id")).put("titulo", if (::detail.isInitialized) detail.title.take(80) else "")
            .put("pantalla", "celular")
        dev.tvchile.app.TimingReport.add(this, "ficha", ev)
    }

    override fun onStop() {
        super.onStop()
        fichaTiming(force = true)
    }

    // 15-12 (el usuario con foto: «muy largas, que se paren al primer punto»): bajo los botones va solo la primera frase de
    // la sinopsis (como Netflix); la entera sigue en «Detalles». Sin un fin de frase claro, entera
    private fun shortOverview(full: String?): String {
        val t = full?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() && it != "null" } ?: return ""
        val end = dev.tvchile.app.tv.SentenceFit.ends(t).firstOrNull { it >= 12 } ?: return t
        return t.substring(0, end + 1)
    }

    private var shownBack: String? = null
    // 15-12 (el usuario con foto de Final Space: «la imagen se ve cortada y no aparece el logo sino el título en texto»):
    // la ficha usaba el fondo ancho (1280x720) recortado a un recuadro casi cuadrado. Ahora primero la carátula vertical
    // SIN texto (key art de TMDB, `keyArt` de la API) en un recuadro más alto; si no hay o falla, el fondo cambiado a
    // mano, el elegido, el de la ficha, el de Cinemeta y por último el póster. Se lee al tamaño del recuadro
    private fun showBackdrop() {
        if (isDestroyed || isFinishing) return // 1.9.229: la ficha ya se cerró (la app se cerraba al pedirle una imagen)
        val urls = listOfNotNull(detail.keyArt, detail.backPick?.let { CatalogUi.sized(it) }, detail.backdrop?.let { CatalogUi.sized(it) },
            CatalogUi.backdropOf(detail.id), detail.poster).filter { it.isNotBlank() }.distinct()
        if (urls.isEmpty() || urls.first() == shownBack) return
        shownBack = urls.first()
        val m = resources.displayMetrics
        // 15-12 (el usuario con fotos): la carátula vertical entera (2:3), sin recortarla, como en el carrusel
        if (detail.keyArt != null) header.findViewById<View>(R.id.backdropBox).apply {
            layoutParams = layoutParams.apply { height = minOf((m.widthPixels * 1.5f).toInt(), (m.heightPixels * 0.72f).toInt()) }
        }
        fun req(u: String) = Glide.with(this).load(u).format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888).transform(SmartCrop()) // 15-12: recorta donde está lo importante
            // 09-12 (el usuario: «busca los cuellos de botella al abrir fichas»): el fondo va primero en la fila de Glide
            .priority(com.bumptech.glide.Priority.IMMEDIATE)
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL) // 1.9.235: queda ya achicado en el disco
        var r = req(urls.last())
        for (u in urls.dropLast(1).asReversed()) r = req(u).error(r)
        r.transition(DrawableTransitionOptions.withCrossFade(250))
            .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean) = false
                override fun onResourceReady(resource: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean {
                    dev.tvchile.app.VideoStart.imagesDone()
                    if (tBack < 0) { tBack = android.os.SystemClock.elapsedRealtime() - tOpen; window.decorView.post { fichaTiming() } }
                    return false
                }
            })
            .into(header.findViewById<ImageView>(R.id.backdrop))
    }

    private fun cw(): JSONObject? = ContinueWatching.load(this).firstOrNull { it.optString("id") == detail.id }

    private fun bind() {
        if (tData < 0) { tData = android.os.SystemClock.elapsedRealtime() - tOpen; fichaTiming() }
        findViewById<View>(R.id.loading).visibility = View.GONE
        showBackdrop()
        val title = header.findViewById<TextView>(R.id.title); val logo = header.findViewById<ImageView>(R.id.logo)
        title.text = detail.title; findViewById<TextView>(R.id.topTitle).text = detail.title
        // El logo del título reemplaza al nombre escrito cuando está listo. 15-12: si el de la ficha no está o falla, el
        // de Cinemeta (antes quedaba el nombre escrito, como en Final Space); si ninguno carga, el nombre
        CatalogUi.titleArt(logo, title, listOfNotNull(detail.logo, CatalogUi.logoOf(detail.id)), reserve = true, dark = detail.logoDark) { !isFinishing && !isDestroyed }
        header.findViewById<TextView>(R.id.meta).text = CatalogUi.badges(detail)
        header.findViewById<TextView>(R.id.genres).apply { text = detail.genres.take(3).joinToString("  •  "); visibility = if (detail.genres.isEmpty()) View.GONE else View.VISIBLE }
        // 29-12 (demo «como Apple TV»): cuándo llega el próximo capítulo
        header.findViewById<TextView>(R.id.soonLine).apply { val s = detail.soonNow(); text = s?.line ?: ""; visibility = if (s == null) View.GONE else View.VISIBLE }
        header.findViewById<TextView>(R.id.overview).apply {
            text = shortOverview(detail.overview); visibility = if (detail.overview.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        buildButtons()
        buildSeasons()
        list.adapter = Adapter()
        tab = if (detail.type == "series" && detail.seasons.isNotEmpty()) Tab.EPISODES else Tab.SIMILAR
        buildTabs()
        loadSimilar()
        if (detail.pend && !retranslateAsked) { retranslateAsked = true; retranslate() }
    }

    // 12-12 (el usuario mandó la ficha de «WWE King and Queen of the Ring» con la sinopsis en inglés): la API la estaba
    // traduciendo al latino de fondo (`pend`). A los 6 s se pide otra vez (1 pedido, solo en estas fichas) y se cambian
    // solo los textos, sin rearmar la pantalla
    private var retranslateAsked = false
    private fun retranslate() = lifecycleScope.launch {
        kotlinx.coroutines.delay(6_000)
        val type = intent.getStringExtra("type") ?: return@launch
        val id = intent.getStringExtra("id") ?: return@launch
        if (isFinishing || isDestroyed) return@launch
        val nd = Api.refreshPending(type, id) ?: return@launch
        if (isFinishing || isDestroyed || (nd.overview == detail.overview && nd.title == detail.title && nd.seasons == detail.seasons)) return@launch
        detail = nd
        header.findViewById<TextView>(R.id.title).text = nd.title
        header.findViewById<TextView>(R.id.overview).apply { text = shortOverview(nd.overview); visibility = if (nd.overview.isNullOrEmpty()) View.GONE else View.VISIBLE }
        val cur = season?.number // se queda en la temporada que estaba mirando
        buildSeasons()
        nd.seasons.firstOrNull { it.number == cur }?.let { pick(it) }
        if (tab == Tab.DETAILS) (list.adapter as? Adapter)?.refresh()
        (list.adapter as? Adapter)?.refresh()
    }

    // ---------- Pestañas (15-12, demo «B»): Episodios (series) · Similares · Detalles ----------
    private enum class Tab(val label: String) { EPISODES("Episodios"), SIMILAR("Similares"), DETAILS("Detalles") }
    private var tab = Tab.EPISODES
    private var similar: List<Card> = emptyList()

    private fun tabs() = listOfNotNull(
        Tab.EPISODES.takeIf { detail.type == "series" && detail.seasons.isNotEmpty() },
        Tab.SIMILAR.takeIf { similar.isNotEmpty() },
        Tab.DETAILS,
    )

    private fun buildTabs() {
        val row = header.findViewById<LinearLayout>(R.id.tabsRow); row.removeAllViews()
        for (t in tabs()) {
            val on = t == tab
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; isClickable = true; isFocusable = true
                setOnClickListener { if (tab != t) { tab = t; buildTabs(); (list.adapter as? Adapter)?.refresh() } }
            }
            box.addView(View(this).apply { setBackgroundColor(if (on) getColor(R.color.nv_accent2) else 0) }, LinearLayout.LayoutParams(-1, dp(4)))
            box.addView(TextView(this).apply {
                text = t.label; textSize = 17f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFFA8A8AE.toInt()); setPadding(0, dp(12), 0, dp(4))
            }, LinearLayout.LayoutParams(-2, -2))
            row.addView(box, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(26) })
        }
        header.findViewById<View>(R.id.seasonBtn).visibility = if (tab == Tab.EPISODES && season != null) View.VISIBLE else View.GONE
    }

    // Similares: secuelas, precuelas y parecidas de verdad, ya armadas en la ficha por la API (1.9.269–270)
    private fun loadSimilar() {
        lifecycleScope.launch {
            val items = Api.related(detail).take(18)
                .ifEmpty { Api.relatedFallback(Api.homeCached(this@PhoneDetailActivity).orEmpty(), detail.id, detail.type, 18) }
            if (items.isEmpty() || isFinishing || isDestroyed) return@launch
            Api.prefetchDetails(items.take(12).map { it.type to it.id }) // 09-12: abren al instante
            similar = items.map { searchCard(it) }
            buildTabs()
            if (tab == Tab.SIMILAR) (list.adapter as? Adapter)?.refresh()
        }
    }

    // Detalles: para qué público es y la ficha técnica (lo mismo que DETALLES de la TV)
    private fun detailsView(): View {
        fun tv(t: CharSequence, sp: Float, color: Int) = TextView(this).apply { text = t; textSize = sp; setTextColor(color); setLineSpacing(0f, 1.25f) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(8)) }
        // 15-12: arriba bajo los botones va solo la primera frase; aquí la sinopsis entera si se cortó
        detail.overview?.trim()?.takeIf { it.isNotEmpty() && shortOverview(it).length < it.replace(Regex("\\s+"), " ").length }?.let {
            box.addView(tv(it, 16f, 0xFFE6E6EA.toInt()), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        detail.age?.let { a ->
            val sb = android.text.SpannableStringBuilder(a)
            sb.setSpan(dev.tvchile.app.tv.BadgeSpan(a, fill = 0, ink = 0xFFFFFFFF.toInt(), stroke = 0xC8FFFFFF.toInt()), 0, a.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("\u2002\u2002").append(CatalogUi.ageText(a) ?: "")
            box.addView(tv(sb, 16f, 0xFFE6E6EA.toInt()), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        val series = detail.type == "series"
        val rows = listOfNotNull(
            (if (series) "Creación" else "Dirección").let { k -> (if (series) detail.creators else detail.directors).takeIf { it.isNotEmpty() }?.let { k to it.take(3).joinToString(", ") } },
            detail.cast.takeIf { it.isNotEmpty() }?.let { "Elenco" to it.take(6).joinToString(", ") },
            detail.studio.takeIf { it.isNotEmpty() }?.let { (if (series) "Canal" else "Estudio") to it.joinToString(", ") },
            CatalogUi.date(detail.released)?.let { "Estreno" to it },
            if (series) detail.seasons.size.takeIf { it > 0 }?.let { n -> "Temporadas" to "$n" + (detail.episodeCount?.let { " · $it episodios" } ?: "") }
            else detail.runtime?.let { "Duración" to CatalogUi.runtime(it) },
            detail.genres.takeIf { it.isNotEmpty() }?.let { "Géneros" to it.joinToString(", ") },
            detail.status?.let { "Estado" to it },
            detail.countries.takeIf { it.isNotEmpty() }?.let { "País" to it.joinToString(", ") },
            detail.language?.let { l -> "Idioma original" to l + (detail.originalTitle?.takeIf { it != detail.title }?.let { " · $it" } ?: "") },
            "Audio" to (dev.tvchile.app.tv.OriginalAudio.label(detail.id) ?: "Español (Latinoamérica)"),
        )
        for ((k, v) in rows) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(tv(k, 15f, 0xFFA8A8AE.toInt()), LinearLayout.LayoutParams(dp(128), -2))
            r.addView(tv(v, 15f, 0xFFF2F2F4.toInt()), LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        return box
    }

    // ---------- Botones ----------
    private fun buildButtons() {
        val cw = cw()
        val pos = cw?.optDouble("pos", 0.0) ?: 0.0
        val dur = cw?.optDouble("dur", 0.0) ?: 0.0
        val series = detail.type == "series"
        val first = detail.seasons.firstOrNull()?.episodes?.firstOrNull()
        // Principal: seguir donde quedó o empezar
        header.findViewById<TextView>(R.id.playText).text = when {
            cw != null && series -> "Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}"
            cw != null -> "Continuar"
            else -> "Reproducir"
        }
        header.findViewById<View>(R.id.play).apply {
            visibility = if (series && first == null) View.GONE else View.VISIBLE
            setOnClickListener { PlayLauncher.playBest(this@PhoneDetailActivity, detail) }
        }
        val left = CatalogUi.remaining(pos, dur)
        header.findViewById<View>(R.id.resumeBox).visibility = if (cw != null && dur > 0) View.VISIBLE else View.GONE
        if (cw != null && dur > 0) {
            header.findViewById<View>(R.id.resumeBar).apply { pivotX = 0f; scaleX = (pos / dur).toFloat().coerceIn(0.03f, 1f) }
            header.findViewById<TextView>(R.id.resumeText).text = left ?: ""
        }
        // 15-12 (demo «B»): íconos con su nombre debajo, repartidos a lo ancho: Mi lista · Tráiler · Reiniciar
        val box = header.findViewById<LinearLayout>(R.id.actions); box.removeAllViews()
        val inList = dev.tvchile.app.tv.MyList.has(this, detail.id)
        lateinit var listIcon: ImageView
        listIcon = action(if (inList) R.drawable.ic_check else R.drawable.ic_add, "Mi lista") {
            val on = dev.tvchile.app.tv.MyList.toggle(this, dev.tvchile.app.tv.Api.Item(detail.id, detail.type, detail.title, detail.year, detail.poster))
            listIcon.setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_add)
            Toast.makeText(this, if (on) "Agregado a Mi lista" else "Quitado de Mi lista", Toast.LENGTH_SHORT).show()
        }
        // El tráiler con el mismo ícono de la TV (pedido del usuario)
        detail.trailer?.let { url -> action(R.drawable.ic_trailer, "Tráiler") { runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.onFailure { Toast.makeText(this, "No hay una app para ver el tráiler.", Toast.LENGTH_SHORT).show() } } }
        if (cw != null) {
            // 1.9.232 (pedido del usuario): «Reiniciar», como en la TV
            if (series) first?.let { f -> action(R.drawable.ic_restart, "Reiniciar") { PlayLauncher.playEpisode(this, detail, f.season, f.episode) } }
            else action(R.drawable.ic_restart, "Reiniciar") { PlayLauncher.playMovie(this, detail) }
        }
    }

    private fun action(icon: Int, label: String, onClick: () -> Unit): ImageView {
        val iv = ImageView(this).apply { setImageResource(icon); contentDescription = null }
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; contentDescription = label
            isClickable = true; isFocusable = true; setPadding(0, dp(6), 0, dp(6))
            val tv = android.util.TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true); setBackgroundResource(tv.resourceId)
            setOnClickListener { onClick() }
        }
        item.addView(iv, LinearLayout.LayoutParams(dp(30), dp(30)))
        item.addView(TextView(this).apply { text = label; textSize = 14f; setTextColor(0xFFC8C8CC.toInt()); gravity = Gravity.CENTER; maxLines = 1 },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        header.findViewById<LinearLayout>(R.id.actions).addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        return iv
    }

    // ---------- Temporadas ----------
    private fun buildSeasons() {
        val series = detail.type == "series" && detail.seasons.isNotEmpty()
        val btn = header.findViewById<TextView>(R.id.seasonBtn)
        if (!series) { season = null; btn.visibility = View.GONE; return }
        btn.setOnClickListener {
            if (detail.seasons.size < 2) return@setOnClickListener
            val names = detail.seasons.map { seasonName(it) }
            // 15-12: como Netflix (pantalla oscura con la lista centrada y una X abajo), no el cuadro de opciones
            SeasonPicker.show(this, names, detail.seasons.indexOf(season)) { i ->
                pick(detail.seasons[i]); (list.adapter as? Adapter)?.refresh()
            }
        }
        // Se abre en la temporada del episodio en que se quedó (o la primera)
        val at = cw()?.optInt("season")
        pick(detail.seasons.firstOrNull { it.number == at } ?: detail.seasons.first())
    }

    private fun seasonName(s: Api.Season) = if (s.number == 0) "Especiales" else "Temporada ${s.number}"

    private fun pick(s: Api.Season) {
        season = s
        header.findViewById<TextView>(R.id.seasonBtn).apply {
            text = seasonName(s); val many = detail.seasons.size > 1; chevronDown(many)
            // 16-12: con una sola temporada no es un botón (no hay nada que elegir): solo el nombre, sin el recuadro gris
            setBackgroundResource(if (many) R.drawable.pm_season_btn else 0)
            setPadding(if (many) dp(16) else 0, 0, if (many) dp(16) else 0, 0)
            textSize = if (many) 16f else 18f
            isClickable = many; isFocusable = many
        }
    }

    // La lista: posición 0 = la cabecera; después, lo de la pestaña marcada (los episodios de la temporada elegida, las
    // carátulas similares de a 3 por fila o los detalles)
    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var eps: List<Api.Episode> = emptyList()
        private var soon: Api.Soon? = null // «PRÓXIMAMENTE», al final de la última temporada
        private var cw: JSONObject? = null
        private var shown = Tab.EPISODES
        init { load() }

        private fun load() { shown = tab; eps = if (tab == Tab.EPISODES) season?.episodes ?: emptyList() else emptyList(); cw = cw()
            soon = detail.soonNow()?.takeIf { eps.isNotEmpty() && season!!.number > 0 && season!!.number == detail.seasons.maxOf { s -> s.number } } }
        fun refresh() { load(); header.findViewById<View>(R.id.seasonBtn).visibility = if (tab == Tab.EPISODES && season != null) View.VISIBLE else View.GONE; notifyDataSetChanged() }
        fun isPoster(position: Int) = position > 0 && shown == Tab.SIMILAR

        inner class Head(v: View) : RecyclerView.ViewHolder(v)
        inner class Plain(v: View) : RecyclerView.ViewHolder(v)
        inner class Poster(v: View) : RecyclerView.ViewHolder(v) { val img: ImageView = v.findViewById(R.id.poster); val name: TextView = v.findViewById(R.id.posterName) }
        inner class Ep(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.thumb); val title: TextView = v.findViewById(R.id.epTitle)
            val sub: TextView = v.findViewById(R.id.epSub); val overview: TextView = v.findViewById(R.id.epOverview)
            val track: View = v.findViewById(R.id.epTrack); val bar: View = v.findViewById(R.id.epBar)
        }

        override fun getItemViewType(position: Int) = when {
            position == 0 -> 0
            shown == Tab.EPISODES -> if (position > eps.size) 4 else 1
            shown == Tab.SIMILAR -> 2
            else -> 3
        }
        override fun getItemCount() = 1 + when (shown) { Tab.EPISODES -> eps.size + (if (soon != null) 1 else 0); Tab.SIMILAR -> similar.size; Tab.DETAILS -> 1 }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = when (viewType) {
            0 -> Head(header)
            1, 4 -> Ep(LayoutInflater.from(parent.context).inflate(R.layout.item_episode_row, parent, false).apply { findViewById<View>(R.id.thumbBox).clipToOutline = true })
            2 -> {
                // 3 carátulas por fila, con 16 dp a los lados y 8 entre ellas
                val v = LayoutInflater.from(parent.context).inflate(R.layout.item_poster, parent, false).apply { clipToOutline = true }
                val w = (parent.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
                val c = (w - dp(32) - dp(16)) / 3
                v.layoutParams = RecyclerView.LayoutParams(c, c * 3 / 2)
                Poster(v)
            }
            else -> Plain(FrameLayout(parent.context).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) })
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            when (h) {
                is Plain -> { val f = h.itemView as FrameLayout; f.removeAllViews(); f.addView(detailsView()) }
                is Poster -> {
                    val i = position - 1; val c = similar[i]
                    val lp = h.itemView.layoutParams as RecyclerView.LayoutParams
                    val w = list.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                    val span = w / 3; val cell = lp.width; val col = i % 3
                    lp.leftMargin = dp(16) + col * (cell + dp(8)) - col * span
                    lp.topMargin = dp(4); lp.bottomMargin = dp(8)
                    h.itemView.layoutParams = lp
                    h.name.text = c.title
                    h.img.loadPoster(h.name, posterFit(c.image, lp.height), posterFit(c.alt, lp.height), cell, lp.height)
                    h.itemView.foreground = null; if (h.itemView.stateListAnimator == null) h.itemView.pressable()
                    h.itemView.setOnLongClickListener { QuickSheet.open(this@PhoneDetailActivity, c); true }
                    h.itemView.setOnClickListener {
                        startActivity(android.content.Intent(this@PhoneDetailActivity, PhoneDetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id))
                    }
                }
                is Ep -> eps.getOrNull(position - 1)?.let { bindEp(h, it) } ?: soon?.let { bindSoon(h, it) }
            }
        }

        private fun bindSoon(h: Ep, s: Api.Soon) {
            h.itemView.findViewById<View>(R.id.epKick).visibility = View.VISIBLE
            h.itemView.findViewById<View>(R.id.epPlay).visibility = View.GONE
            h.title.text = s.title
            h.sub.text = s.day; h.sub.setTextColor(0xFFC8C8CC.toInt()); h.sub.typeface = android.graphics.Typeface.DEFAULT; h.sub.visibility = View.VISIBLE
            h.overview.visibility = View.GONE; h.track.visibility = View.GONE
            h.thumb.loadFade(epFallback, null)
            h.itemView.isClickable = false; h.itemView.isFocusable = false; h.itemView.background = null
        }

        private fun bindEp(h: Ep, e: Api.Episode) {
            h.title.text = "${e.episode}. ${e.title}"
            // 16-12: la sinopsis del capítulo entera (como Netflix), no cortada con «…» a las 3 líneas
            h.overview.text = e.overview ?: ""; h.overview.visibility = if (e.overview.isNullOrEmpty()) View.GONE else View.VISIBLE
            h.thumb.loadFade(e.thumbnail, epFallback) // 29-11: sin foto del capítulo, el fondo de la serie
            // El episodio en que se quedó: barra de avance y cuánto falta
            val c = cw?.takeIf { it.optInt("season") == e.season && it.optInt("episode") == e.episode }
            val pos = c?.optDouble("pos", 0.0) ?: 0.0; val dur = c?.optDouble("dur", 0.0) ?: 0.0
            val on = c != null && dur > 0
            h.track.visibility = if (on) View.VISIBLE else View.GONE
            if (on) { h.bar.pivotX = 0f; h.bar.scaleX = (pos / dur).toFloat().coerceIn(0.03f, 1f) }
            // 1.9.293 (pedido del usuario): la nota de IMDb del capítulo, y si se estaba viendo, cuánto falta
            val left = if (on) CatalogUi.remaining(pos, dur) ?: "Lo estabas viendo" else null
            val sub = CatalogUi.imdb(e.rating)?.apply { left?.let { append("   ·   ").append(it) } } ?: left
            h.sub.visibility = if (sub != null) View.VISIBLE else View.GONE
            h.sub.text = sub ?: ""
            h.itemView.setOnClickListener { PlayLauncher.playEpisode(this@PhoneDetailActivity, detail, e.season, e.episode, if (on) pos else 0.0) }
        }
    }
}
