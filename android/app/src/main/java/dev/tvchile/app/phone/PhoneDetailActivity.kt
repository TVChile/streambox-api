package dev.tvchile.app.phone

import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
    private val chips = ArrayList<TextView>()
    private var season: Api.Season? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_phone_detail)
        dev.tvchile.app.VideoStart.holdForImages(); dev.tvchile.app.Net.warmImageHosts()
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        list = findViewById(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.itemAnimator = null
        header = LayoutInflater.from(this).inflate(R.layout.phone_detail_header, list, false)
        // Fondo 16:9 un poco más alto (tope 320 dp en tablets o apaisado)
        val w = resources.displayMetrics.widthPixels
        header.findViewById<View>(R.id.backdropBox).apply { layoutParams = layoutParams.apply { height = minOf(w * 2 / 3, dp(320)) } }
        val type = intent.getStringExtra("type") ?: "movie"
        val id = intent.getStringExtra("id") ?: return finish()
        // 1.9.246 (pedido del usuario: «que abra rápido» y «que no cambie de fondo»): con la ficha ya en memoria se arma
        // todo en el mismo cuadro; si no, el fondo de Cinemeta empieza ya, salvo que la ficha guardada diga que fue
        // cambiado a mano (antes salía el de Cinemeta y después se cambiaba)
        Api.detailsCached(type, id)?.let { d -> tOrigen = "guardada"; detail = d; bind() } ?: CatalogUi.backdropOf(id)?.let { showBackdrop(it) }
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
            if (!::detail.isInitialized) {
                tNetAt = android.os.SystemClock.elapsedRealtime()
                try { val d = Api.details(type, id); tNet = android.os.SystemClock.elapsedRealtime() - tNetAt; if (isFinishing || isDestroyed) return@launch; detail = d; bind() } // 1.9.251: no armar una ficha ya cerrada
                catch (e: Exception) { Toast.makeText(this@PhoneDetailActivity, "No se pudo abrir. Revisa tu internet.", Toast.LENGTH_LONG).show(); finish(); return@launch }
            }
            PlayLauncher.prepareBest(this@PhoneDetailActivity, detail) /* video listo de fondo (Prep) */
        }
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

    private var backFailed = false

    private var shownBack: String? = null
    private fun showBackdrop(url: String) {
        if (isDestroyed || isFinishing) return // 1.9.229: la ficha ya se cerró (la app se cerraba al pedirle una imagen)
        if (url == shownBack) return
        shownBack = url
        // 1.9.193: un solo fondo (el de Cinemeta; el de la ficha solo si ese falla), en 1280 y leído a 1280x720
        Glide.with(this).load(CatalogUi.sized(url)).override(CatalogUi.BACK_W, CatalogUi.BACK_H).format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888).centerCrop()
            // 09-12 (el usuario: «busca los cuellos de botella al abrir fichas»): el fondo salía 1–4 s después de los datos
            // porque esperaba en la fila de Glide detrás de las imágenes de episodios y sugerencias; ahora va primero
            .priority(com.bumptech.glide.Priority.IMMEDIATE)
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL) // 1.9.235: queda ya achicado en el disco
            .transition(DrawableTransitionOptions.withCrossFade(250))
            .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean): Boolean {
                    backFailed = true
                    if (::detail.isInitialized) (detail.backdrop ?: detail.poster)?.takeIf { it != url }?.let { u -> window.decorView.post { showBackdrop(u) } } // 1.9.230: después, no dentro del aviso de Glide (la app se cerraba)
                    return false
                }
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
        // 1.9.193: el fondo de la ficha solo si el de Cinemeta no existe o falló (antes se cambiaba de uno a otro)
        if (CatalogUi.backdropOf(detail.id) == null || backFailed) (detail.backdrop ?: detail.poster)?.let { showBackdrop(it) }
        // 1.9.228: un fondo cambiado a mano en /mifuente manda sobre el de Cinemeta
        else if (detail.edited && detail.backPick != null && detail.backPick != CatalogUi.backdropOf(detail.id)) showBackdrop(detail.backPick!!)
        else if (shownBack == null) CatalogUi.backdropOf(detail.id)?.let { showBackdrop(it) } // 1.9.246: con la ficha ya en memoria
        val title = header.findViewById<TextView>(R.id.title); val logo = header.findViewById<ImageView>(R.id.logo)
        title.text = detail.title
        // El logo del título reemplaza al nombre escrito cuando está listo (si no carga, queda el nombre)
        detail.logo?.let { url ->
            Glide.with(this).load(url).apply { if (detail.logoDark) transform(dev.tvchile.app.tv.WhitenLogo()) } // 1.9.247: logo oscuro, aclarado
                .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean) = false
                override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                    logo.post { logo.visibility = View.VISIBLE; title.visibility = View.GONE }
                    return false
                }
            }).into(logo)
        }
        header.findViewById<TextView>(R.id.meta).text = CatalogUi.meta(detail.type, detail.year, detail, sep = "  ·  ")
        header.findViewById<TextView>(R.id.overview).apply {
            text = detail.overview ?: ""; visibility = if (detail.overview.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        val side = header.findViewById<TextView>(R.id.side)
        val credits = listOfNotNull(CatalogUi.credit("Reparto", detail.cast, 6), CatalogUi.credit("Dirección", detail.directors, 2))
        if (credits.isEmpty()) side.visibility = View.GONE
        else side.text = android.text.SpannableStringBuilder().apply { credits.forEachIndexed { i, c -> if (i > 0) append("\n"); append(c) } }
        buildButtons()
        buildSeasons()
        list.adapter = Adapter()
        if (!(detail.type == "series" && detail.seasons.isNotEmpty())) buildMore()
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
        header.findViewById<TextView>(R.id.overview).apply { text = nd.overview ?: ""; visibility = if (nd.overview.isNullOrEmpty()) View.GONE else View.VISIBLE }
        val cur = season?.number // se queda en la temporada que estaba mirando
        buildSeasons()
        nd.seasons.firstOrNull { it.number == cur }?.let { pick(it) }
        (list.adapter as? Adapter)?.refresh()
    }

    // "También te puede gustar" (películas): del inicio ya bajado, sin pedir nada
    private fun buildMore() {
        lifecycleScope.launch {
            // 1.9.269–270: secuelas, precuelas y parecidas de verdad, ya armadas en la ficha por la API
            val items = Api.related(detail).take(16)
                .ifEmpty { Api.relatedFallback(Api.homeCached(this@PhoneDetailActivity).orEmpty(), detail.id, detail.type, 16) }
            if (items.isEmpty() || isFinishing || isDestroyed) return@launch
            Api.prefetchDetails(items.take(12).map { it.type to it.id }) // 09-12: abren al instante
            val more = header.findViewById<RecyclerView>(R.id.more)
            more.layoutManager = LinearLayoutManager(this@PhoneDetailActivity, LinearLayoutManager.HORIZONTAL, false)
            more.adapter = CardsAdapter(items.map { searchCard(it) }) { c ->
                startActivity(android.content.Intent(this@PhoneDetailActivity, PhoneDetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id))
            }
            more.visibility = View.VISIBLE
            header.findViewById<View>(R.id.moreTitle).visibility = View.VISIBLE
        }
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
        // Secundarios, en una fila que se reparte el ancho
        val box = header.findViewById<LinearLayout>(R.id.actions); box.removeAllViews()
        box.isBaselineAligned = false // 1.9.231: con letra que se achica, los botones quedaban a distinta altura
        if (cw != null) {
            // 1.9.232 (pedido del usuario): «Reiniciar», como en la TV
            if (series) first?.let { f -> pill("Reiniciar") { PlayLauncher.playEpisode(this, detail, f.season, f.episode) } }
            else pill("Reiniciar") { PlayLauncher.playMovie(this, detail) }
        }
        detail.trailer?.let { url -> pill("Tráiler") { runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.onFailure { Toast.makeText(this, "No hay una app para ver el tráiler.", Toast.LENGTH_SHORT).show() } } }
        // «Mi lista» (1.9.231; 1.9.232, pedido del usuario: siempre solo el ícono, + o ✓, como en la TV)
        val inList = dev.tvchile.app.tv.MyList.has(this, detail.id)
        box.addView(android.widget.ImageView(this).apply {
            setImageResource(if (inList) R.drawable.ic_check else R.drawable.ic_add)
            setBackgroundResource(R.drawable.pm_btn_gray); scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(12), dp(12), dp(12)); contentDescription = "Mi lista"
            isClickable = true; isFocusable = true
            setOnClickListener {
                val on = dev.tvchile.app.tv.MyList.toggle(this@PhoneDetailActivity, dev.tvchile.app.tv.Api.Item(detail.id, detail.type, detail.title, detail.year, detail.poster))
                setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_add)
                Toast.makeText(this@PhoneDetailActivity, if (on) "Agregado a Mi lista" else "Quitado de Mi lista", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(10) }) // termina donde el botón de arriba
        box.visibility = if (box.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun pill(text: String, onClick: () -> Unit) {
        val tv = TextView(this).apply {
            this.text = text; textSize = 16f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.pm_btn_gray); setTextColor(0xFFFFFFFF.toInt()); maxLines = 1
            // 1.9.231: con letra grande el texto se achica un poco para caber en el botón (antes se cortaba)
            setPadding(dp(6), 0, dp(6), 0)
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 11, (16 * dev.tvchile.app.TextSize.factor(this@PhoneDetailActivity)).toInt(), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            isClickable = true; isFocusable = true; setOnClickListener { onClick() }
        }
        header.findViewById<LinearLayout>(R.id.actions).addView(tv, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(10) })
    }

    // ---------- Temporadas ----------
    private fun buildSeasons() {
        val bar = header.findViewById<LinearLayout>(R.id.seasonBar)
        bar.removeAllViews(); chips.clear()
        val series = detail.type == "series" && detail.seasons.isNotEmpty()
        header.findViewById<View>(R.id.episodesTitle).visibility = if (series) View.VISIBLE else View.GONE
        header.findViewById<View>(R.id.seasonScroll).visibility = if (series && detail.seasons.size > 1) View.VISIBLE else View.GONE
        if (!series) return
        for (s in detail.seasons) {
            val chip = TextView(this).apply {
                text = "Temporada ${s.number}"; textSize = 15f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8)); setBackgroundResource(R.drawable.pm_tab)
                isClickable = true; isFocusable = true; tag = s
                setOnClickListener { pick(s); (list.adapter as? Adapter)?.refresh() }
            }
            chips.add(chip)
            bar.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        // Se abre en la temporada del episodio en que se quedó (o la primera)
        val at = cw()?.optInt("season")
        pick(detail.seasons.firstOrNull { it.number == at } ?: detail.seasons.first())
    }

    private fun pick(s: Api.Season) {
        season = s
        for (c in chips) { val on = c.tag === s; c.isSelected = on; c.setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()) }
    }

    // La lista: posición 0 = la cabecera; después, los episodios de la temporada elegida
    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var eps: List<Api.Episode> = season?.episodes ?: emptyList()
        private var cw: JSONObject? = cw()

        fun refresh() { eps = season?.episodes ?: emptyList(); cw = cw(); notifyDataSetChanged() }

        inner class Head(v: View) : RecyclerView.ViewHolder(v)
        inner class Ep(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.thumb); val title: TextView = v.findViewById(R.id.epTitle)
            val sub: TextView = v.findViewById(R.id.epSub); val overview: TextView = v.findViewById(R.id.epOverview)
            val track: View = v.findViewById(R.id.epTrack); val bar: View = v.findViewById(R.id.epBar)
        }

        override fun getItemViewType(position: Int) = if (position == 0) 0 else 1
        override fun getItemCount() = 1 + eps.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 0) Head(header) else Ep(LayoutInflater.from(parent.context).inflate(R.layout.item_episode_row, parent, false).apply { findViewById<View>(R.id.thumbBox).clipToOutline = true })

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            if (h !is Ep) return
            val e = eps[position - 1]
            h.title.text = "${e.episode}. ${e.title}"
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
