package dev.tvchile.app.tv

import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.FragmentActivity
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
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.dp
import dev.tvchile.app.phone.loadFade
import kotlinx.coroutines.launch
import org.json.JSONObject

// Ficha de la TV (1.9.142, 2.ª versión; pedido del usuario: la primera le pareció «igual que antes y toda amontonada»).
// Tiene dos niveles, como las plataformas de pago:
//  1) La portada, limpia y con aire: el fondo a pantalla completa, el logo grande, UNA línea de datos (tipo, año,
//     duración o temporadas, nota de IMDb con su etiqueta, géneros), la sinopsis corta y pocos botones grandes (el
//     enfocado en blanco) con la barra de dónde quedó. Abajo solo se asoma el título de lo que sigue.
//  2) Al bajar con el control (o con el botón «Episodios», o tocando lo que se asoma), la portada se va y quedan solas
//     las temporadas y los episodios en tarjetas grandes; en las películas, «También te puede gustar». Arriba o Atrás
//     vuelven a la portada.
// Con el control el foco nunca salta a un lugar raro: cada nivel deja enfocar solo lo suyo y el cambio de nivel se hace
// aquí a mano (dispatchKeyEvent). Consumo: la misma ficha de siempre (1 petición; 0 si ya estaba en memoria por
// haberla visto en la portada del inicio); «También te puede gustar» sale del inicio ya bajado (0).
class DetailActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private lateinit var detail: Api.Details
    // 29-11 (pedido del usuario): la imagen de un capítulo que no tiene la suya = el fondo de la serie (el elegido)
    private val epFallback: String? get() = CatalogUi.sized(BackPick.chosen(this, detail.id) ?: detail.backPick ?: CatalogUi.backdropOf(detail.id) ?: detail.backdrop)
    private lateinit var page1: ViewGroup
    private lateinit var page2: ViewGroup
    private lateinit var actions: LinearLayout
    private lateinit var strip: RecyclerView
    private val chips = ArrayList<TextView>()
    private var season: Api.Season? = null
    private var roomy = false     // pantalla alta (TV 16:9): caben más líneas y tarjetas más grandes
    private var level = 0         // 0 = portada, 1 = episodios / sugerencias
    private var hasPage2 = false
    // 1.9.213: pestañas de la portada (EPISODIOS · SUGERENCIAS · DETALLES) y lo que muestra el nivel 2
    private enum class Tab(val label: String) { EPISODES("EPISODIOS"), MORE("SUGERENCIAS"), DETAILS("DETALLES") }
    private val tabViews = ArrayList<Pair<Tab, View>>()
    private var tab = Tab.MORE
    private var similar: List<Api.Item>? = null
    private val calm by lazy { Calm.device(this) } // TV box lenta: primero la pantalla
    private var stopped = false
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_detail)
        if (savedInstanceState == null) depth // cuenta esta apertura para el efecto de profundidad
        dev.tvchile.app.VideoStart.holdForImages(); dev.tvchile.app.Net.warmImageHosts()
        TvSidebar.composeLayer(findViewById(R.id.backLayer)) // 1.9.273: fondo + degradados compuestos una vez
        window.setBackgroundDrawable(null) // 1.9.235: la pantalla ya es negra entera; así no se pinta 2 veces el negro en cada cuadro (gráficas débiles)
        // 1.9.221 (pedido del usuario con foto de Disney+): la ficha va SIN menú lateral, a pantalla completa; Atrás vuelve
        TvSidebar.fullscreen(this)
        roomy = resources.displayMetrics.heightPixels >= dp(620)
        // Solo se oscurece la parte izquierda del fondo (donde va el texto); el resto se ve vivo
        // 1.9.224 (pedido del usuario: «que la imagen no empiece en la parte del degradado que es negro»): el fondo
        // empieza más a la derecha (28 % del ancho; a la izquierda, negro) y el degradado arranca en su borde
        val w = resources.displayMetrics.widthPixels
        // 14-12 (pedido del usuario: «que haya poco negro»): la imagen va de borde a borde (antes empezaba al 28 %)
        val start = 0
        findViewById<View>(R.id.backdrop).apply { layoutParams = (layoutParams as ViewGroup.MarginLayoutParams).apply { marginStart = start } }
        // 1.9.226 (pedido del usuario: el final del degradado se veía brusco): curva suave y más larga (hasta el 95 %)
        findViewById<View>(R.id.scrimLeft).apply {
            layoutParams = (layoutParams as ViewGroup.MarginLayoutParams).apply { marginStart = start; width = (DetailBackLayer.LEFT * w).toInt() - start }
            background = DetailBackLayer.leftScrim() // 14-12 (pedidos del usuario): el negro con transparencia (68 %) desde el borde: sin franja negra ni línea
        }
        page1 = findViewById(R.id.page1); page2 = findViewById(R.id.page2)
        actions = findViewById(R.id.actions); strip = findViewById(R.id.strip)
        // Lo que se asoma abajo no se puede enfocar hasta bajar a él (si no, una tarjeta quedaba marcada sin estar elegida)
        page2.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        strip.isFocusable = false
        // 1.9.213: ya no se asoma nada abajo; en su lugar van las pestañas
        page1.setPadding(page1.paddingLeft, page1.paddingTop, page1.paddingRight, dp(if (roomy) 40 else 26))
        strip.layoutManager = AnchorLayoutManager(this, LinearLayoutManager.HORIZONTAL).apply { behind = dp(if (roomy) 440 else 370) * 2 }
        strip.itemAnimator = null
        // Carátulas menos pegadas entre sí (pedido del usuario): 8 dp más de aire a cada lado
        strip.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(o: android.graphics.Rect, v: View, p: RecyclerView, st: RecyclerView.State) { o.left = dp(8); o.right = dp(8) }
        })
        // Atrás desde los episodios vuelve a la portada; desde la portada, sale de la ficha
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (level == 1) go(0) else { isEnabled = false; onBackPressedDispatcher.onBackPressed() } }
        })
        // 1.9.215 (pedido del usuario): mientras llega la ficha no se muestra nada encima del fondo (sin esqueleto ni
        // ruedita); el fondo ya sale al instante
        findViewById<View>(R.id.loading).visibility = View.GONE
        // El fondo guarda el foco mientras tanto (si no, el menú lateral se abría solo)
        findViewById<View>(R.id.backdrop).apply {
            isFocusable = true; if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false; requestFocus()
        }
        val type = intent.getStringExtra("type") ?: "movie"
        val id = intent.getStringExtra("id") ?: return finish()
        // 1.9.246 (pedido del usuario: «no quiero que cambien de fondo» y «que abra rápido»): el fondo ya NO se adelanta
        // con lo guardado en el equipo (si la API traía otro, se cambiaba); sale con la ficha, que casi siempre ya está
        // en memoria o en el equipo (Api.details): en el mismo cuadro, sin esperar a internet
        Api.detailsCached(type, id)?.let { d -> tOrigen = "guardada"; detail = d; bind() }
        // 21-11 (pedido del usuario: «cambios de metadatos de inmediato, sin cerrar la app»): ¿cambió en /mifuente? Si la
        // ficha ya se mostró con lo guardado, se vuelve a armar con lo nuevo (solo pasa justo después de un cambio)
        lifecycleScope.launch {
            Api.ensureConfig(this@DetailActivity)
            if (id in Api.editsCheck(this@DetailActivity) && ::detail.isInitialized && !isFinishing && !isDestroyed) recreate()
        }
        lifecycleScope.launch {
            Api.ensureConfig(this@DetailActivity)
            // 21-11 («tarda mucho en abrir las fichas»): primero los datos de la ficha y después la preparación del video
            // (antes partía la preparación y la ficha salía detrás de ella)
            if (!calm) PlayLauncher.prepareQuick(this@DetailActivity, type, id, precache = false) // 29-12: el enlace, a la vez que la ficha
            if (!::detail.isInitialized) {
                tNetAt = android.os.SystemClock.elapsedRealtime()
                try { val d = Api.details(type, id); tNet = android.os.SystemClock.elapsedRealtime() - tNetAt; if (isFinishing || isDestroyed) return@launch; detail = d; bind() } // 1.9.251: no armar una ficha ya cerrada
                catch (e: Exception) { Toast.makeText(this@DetailActivity, dev.tvchile.app.tv.Api.openError(this@DetailActivity), Toast.LENGTH_LONG).show(); finish(); return@launch }
            }
            // 01-01-2027 («optimiza a full las fichas»): sacar el video de varias fuentes a la vez copaba los 4 núcleos de una TV box justo
            // mientras la ficha aparecía: en un equipo lento parte recién con la ficha ya puesta y el control quieto
            if (calm) { kotlinx.coroutines.delay(900); while (Calm.restMs() < 500) kotlinx.coroutines.delay(200); if (isFinishing || isDestroyed || stopped) return@launch }
            PlayLauncher.prepareBest(this@DetailActivity, detail) /* video listo de fondo (Prep) */
        }
    }

    // Al volver del reproductor: el botón ("Continuar…") y el avance de los episodios pueden haber cambiado
    // 07-12 (pedido del usuario: «haz liviana las fichas, sin cambiar su diseño»): solo si cambió lo visto o «Mi lista»;
    // antes, al abrir la ficha, bind() armaba botones y episodios y onResume los volvía a armar enseguida (doble trabajo,
    // con todas las imágenes de los episodios pedidas de nuevo), y también al volver de cualquier otra pantalla
    private var resumeKey: String? = null
    private fun stateKey() = (cw()?.let { "${it.optInt("season")}:${it.optInt("episode")}:${it.optDouble("pos", 0.0)}:${it.optDouble("dur", 0.0)}" } ?: "-") + "|" + MyList.has(this, detail.id)
    override fun onResume() {
        super.onResume()
        if (!::detail.isInitialized) return
        val k = stateKey()
        if (k == resumeKey) return
        resumeKey = k
        buildButtons(false)
        if (strip.adapter is EpisodesAdapter) season?.let { showSeason(it, false) }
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
    private var tBackAsked = 0L; private var tBackReady = 0L; private var tBackUrl: String? = null; private var tBackDe: String? = null
    private fun fichaTiming(force: Boolean = false) {
        if (tDone || (!force && (tData < 0 || tBack < 0))) return
        if (tData < 0 && tBack < 0) return
        tDone = true
        val ev = org.json.JSONObject().put("datos", tData).put("fondo", tBack).put("origen", tOrigen).put("redMs", tNet).put("antesDeRed", if (tNetAt > 0) tNetAt - tOpen else -1)
            // 16-12: de dónde salió el fondo (memoria, disco o internet) y, si fue internet, en qué se fue el tiempo
            // (cola de Glide, conectar, respuesta, bajada, leerlo). Pedido después de cuántos ms de abrir la ficha
            .apply { tBackDe?.let { put("fondoDe", it); put("fondoPedido", tBackAsked - tOpen); dev.tvchile.app.ImgStat.describe(this, "fondo", tBackUrl, tBackAsked, tBackReady) } }
            .put("id", intent.getStringExtra("id")).put("titulo", if (::detail.isInitialized) detail.title.take(80) else "")
            .put("pantalla", "tv")
        dev.tvchile.app.TimingReport.add(this, "ficha", ev)
    }

    override fun onStart() { super.onStart(); stopped = false }
    override fun onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null) }
    override fun onStop() {
        super.onStop(); stopped = true
        fichaTiming(force = true)
    }

    private var backFailed = false

    private var shownBack: String? = null
    private var pickGaveUp = false
    private var backReady: String? = null // el fondo que ya se ve (llegó de Glide)
    private var backRetries = 0

    private fun showBackdrop(url: String) {
        if (isDestroyed || isFinishing) return // 1.9.229: la ficha ya se cerró (la app se cerraba al pedirle una imagen)
        shownBack = url
        // 1.9.214: si es el mismo fondo que estaba en la portada del Catálogo, se pone ya (0 ms); Glide igual sigue
        // (lo encuentra en memoria) para que el resto funcione como siempre
        val iv = findViewById<ImageView>(R.id.backdrop)
        CatalogUi.handBack(url)?.let { iv.setImageBitmap(it) }
        val handed = iv.drawable != null
        if (!handed) backLayer.clear()
        if (handed) backDepth()
        if (tBack < 0) { tBackAsked = android.os.SystemClock.elapsedRealtime(); tBackUrl = CatalogUi.sized(url) }
        // 1.9.193: un solo fondo (el de Cinemeta; el de la ficha solo si ese falla), en 1280 y leído a 1280x720
        Glide.with(this).load(CatalogUi.sized(url)).override(CatalogUi.BACK_W, CatalogUi.BACK_H).format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888).centerCrop()
            // 09-12 (el usuario: «busca los cuellos de botella al abrir fichas»): el fondo salía 1–4 s después de los datos
            // porque esperaba en la fila de Glide detrás de las imágenes de episodios y sugerencias; ahora va primero
            .priority(com.bumptech.glide.Priority.IMMEDIATE)
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL) // queda ya achicado en el disco: la próxima vez sale al instante
            .apply { if (handed) placeholder(iv.drawable) else transition(DrawableTransitionOptions.withCrossFade(180)) }
            // 14-12: un pedido que se quedó pegado se repite como uno nuevo (otra llave: no se junta con el pegado)
            .apply { if (backRetries > 0) signature(com.bumptech.glide.signature.ObjectKey("r$backRetries")) }
            // 07-12 (el usuario: «no me gusta que la ficha primero muestra un background de muy baja calidad y después
            // cambia»): sin la versión chica provisoria (la del 22-11). El fondo sale UNA vez, ya nítido: de la memoria al
            // instante (el foco quieto 0,5 s y el clic lo dejan bajado y achicado con esta misma receta: CatalogUi.warm /
            // preloadBackUrl) y si no, con un fundido corto desde el negro. De paso, una imagen menos que leer por ficha
            .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean): Boolean {
                    backFailed = true
                    if (::detail.isInitialized) (detail.backdrop ?: detail.poster)?.takeIf { it != url }?.let { u -> window.decorView.post { showBackdrop(u) } } // 1.9.230: después, no dentro del aviso de Glide (la app se cerraba)
                    return false
                }
                override fun onResourceReady(resource: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?, dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean {
                    if (tBack < 0) {
                        tBackReady = android.os.SystemClock.elapsedRealtime(); tBack = tBackReady - tOpen
                        tBackDe = if (handed) "mano" else dev.tvchile.app.ImgStat.source(dataSource)
                        window.decorView.post { fichaTiming() }
                    }
                    backReady = url
                    bakeBack((resource as? android.graphics.drawable.BitmapDrawable)?.bitmap, if (handed || dataSource == DataSource.MEMORY_CACHE) 0L else 200L)
                    dev.tvchile.app.VideoStart.imagesDone()
                    window.decorView.post { backDepth() } // la profundidad parte cuando el fondo de verdad aparece
                    return false
                }
            })
            .into(findViewById<ImageView>(R.id.backdrop))
        // 14-12: si en 6 s no llegó (pedido pegado), se pide de nuevo, hasta 2 veces; antes había que salir y volver a entrar
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed || shownBack != url || backReady == url || backFailed || backRetries >= 2) return@postDelayed
            backRetries++; showBackdrop(url)
        }, BACK_RETRY_MS)
    }

    // 30-12: el fondo y sus degradados pasan a ser una sola imagen (DetailBackLayer); se pone cuando terminó el fundido
    private val backLayer: DetailBackLayer get() = findViewById(R.id.backLayer)
    private var bakeJob: kotlinx.coroutines.Job? = null
    private fun bakeBack(src: android.graphics.Bitmap?, fadeMs: Long) {
        bakeJob?.cancel()
        if (src == null) { window.decorView.post { backLayer.clear() }; return }
        val dm = resources.displayMetrics; val at = android.os.SystemClock.uptimeMillis() + fadeMs
        bakeJob = lifecycleScope.launch {
            val w = backLayer.width.takeIf { it > 0 } ?: dm.widthPixels; val h = backLayer.height.takeIf { it > 0 } ?: dm.heightPixels
            val b = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { DetailBackLayer.bake(applicationContext, src, w, h) }
            kotlinx.coroutines.delay((at - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0))
            if (b != null) backLayer.show(b) else backLayer.clear()
        }
    }

    private fun cw(): JSONObject? = ContinueWatching.load(this).firstOrNull { it.optString("id") == detail.id }
    private val isSeries get() = detail.type == "series" && detail.seasons.isNotEmpty()

    private fun bind() {
        if (tData < 0) { tData = android.os.SystemClock.elapsedRealtime() - tOpen; fichaTiming() }
        findViewById<View>(R.id.loading).visibility = View.GONE
        hideSkeleton()
        findViewById<View>(R.id.backdrop).isFocusable = false
        page1.visibility = View.VISIBLE
        pageDepth()
        // 1.9.193: el fondo de la ficha solo si el de Cinemeta no existe o falló (antes se cambiaba de uno a otro)
        if (backFailed) (detail.backdrop ?: detail.poster)?.let { showBackdrop(it) }
        // 1.9.224 (pedido del usuario: «que sea siempre el elegido»): el fondo se pone recién cuando se sabe cuál es
        // (guardado, compartido por otro equipo o elegido ahora en ~0,3 s); nunca se muestra otro antes
        BackPick.known(this, detail)?.let { showBackdrop(it) } // 1.9.246: el definitivo, en el mismo cuadro
        BackPick.pick(this, detail) { u -> if (!isFinishing && !backFailed && !pickGaveUp && u != shownBack) showBackdrop(u) }
        // 14-12 (el usuario: «a veces se demora mucho el fondo y tengo que salir y volver a entrar»): si la elección no
        // llega en 2 s, va el fondo de siempre y lo que se elija después ya no lo cambia (queda para la próxima vez)
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed || shownBack != null) return@postDelayed
            pickGaveUp = true
            (CatalogUi.backdropOf(detail.id) ?: detail.backdrop ?: detail.poster)?.let { showBackdrop(it) }
        }, PICK_WAIT_MS)

        // Nombre: el logo del título (el de la ficha, en latino, o el de Cinemeta); si no hay, queda el nombre escrito
        val title = findViewById<TextView>(R.id.title); val logo = findViewById<ImageView>(R.id.logo)
        title.text = detail.title
        if (!roomy) { title.textSize = 38f; logo.maxHeight = dp(96); logo.maxWidth = dp(380) }
        CatalogUi.titleArt(logo, title, listOfNotNull(detail.logo, CatalogUi.logoOf(detail.id)), reserve = true, dark = detail.logoDark && detail.logo != null) { !isFinishing }
        findViewById<TextView>(R.id.meta).text = CatalogUi.badges(detail)
        findViewById<TextView>(R.id.tags).text = CatalogUi.factsLine(detail)
        // 29-12 (demo «como Apple TV»): cuándo llega el próximo capítulo
        findViewById<TextView>(R.id.soonLine).apply { val s = detail.soonNow(); text = s?.line ?: ""; visibility = if (s == null) View.GONE else View.VISIBLE }
        findViewById<TextView>(R.id.overview).apply {
            visibility = if (detail.overview.isNullOrEmpty()) View.GONE else View.VISIBLE
            // 1.9.219 (pedido del usuario: «cortar en una coma es más peligroso»): primero una frase ENTERA (hasta su
            // punto) en 2 líneas; si no, una frase entera en 3 líneas; solo si tampoco, un corte natural (coma o antes
            // de «mientras/para/y…») en 3 líneas; si tampoco, no se muestra aquí (está entera en DETALLES). Nunca «…»
            fitOverview(this, detail.overview ?: "")
        }
        // Debajo de los botones: quién la dirigió y el estudio (series: quién la creó)
        val side = findViewById<TextView>(R.id.side)
        val who = if (detail.type == "series") CatalogUi.credit("Creación", detail.creators, 2) else CatalogUi.credit("Dirección", detail.directors, 2)
        val credit = (who?.let { android.text.SpannableStringBuilder(it) } ?: android.text.SpannableStringBuilder()).apply {
            if (detail.type != "series") detail.studio.firstOrNull()?.let { st ->
                if (isNotEmpty()) append(" · ")
                val a = length; append(st)
                setSpan(android.text.style.ForegroundColorSpan(0xFFFFFFFF.toInt()), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        side.text = credit
        // Sin la línea «Dirección: …» bajo los botones (pedido del usuario): esos datos están en la pestaña DETALLES
        side.visibility = View.GONE

        resumeKey = stateKey()
        buildButtons(true)
        buildTabs()
        disneySizes()
        if (isSeries) buildSeasons()
        loadSimilar()
        if (detail.pend && !retranslateAsked) { retranslateAsked = true; retranslate() }
    }

    // 12-12 (el usuario mandó una ficha con la sinopsis en inglés): la API la estaba traduciendo al latino de fondo
    // (`pend`). A los 6 s se pide otra vez (1 pedido, solo en estas fichas) y se cambian el nombre y la sinopsis, sin
    // rearmar la pantalla ni mover el foco (lo demás, como los capítulos, sale ya traducido al volver a mostrarse)
    private var retranslateAsked = false
    private fun retranslate() = lifecycleScope.launch {
        kotlinx.coroutines.delay(6_000)
        val type = intent.getStringExtra("type") ?: return@launch
        val id = intent.getStringExtra("id") ?: return@launch
        if (isFinishing || isDestroyed) return@launch
        val nd = Api.refreshPending(type, id) ?: return@launch
        if (isFinishing || isDestroyed || (nd.overview == detail.overview && nd.title == detail.title && nd.seasons == detail.seasons)) return@launch
        detail = nd
        findViewById<TextView>(R.id.title).text = nd.title
        findViewById<TextView>(R.id.overview).apply {
            visibility = if (nd.overview.isNullOrEmpty()) View.GONE else View.VISIBLE
            fitOverview(this, nd.overview ?: "")
        }
    }

    // ---------- Botones de la portada ----------
    private fun buildButtons(focus: Boolean) {
        val hadFocus = focus || actions.hasFocus()
        actions.removeAllViews()
        val cw = cw()
        val pos = cw?.optDouble("pos", 0.0) ?: 0.0
        val dur = cw?.optDouble("dur", 0.0) ?: 0.0
        if (detail.type == "series") {
            val first = detail.seasons.firstOrNull()?.episodes?.firstOrNull()
            if (cw != null) {
                pill("Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}", R.drawable.ic_play) { PlayLauncher.playEpisode(this, detail, cw.optInt("season"), cw.optInt("episode"), pos) }
                pill("Reiniciar", 0) { PlayLauncher.playEpisode(this, detail, cw.optInt("season"), cw.optInt("episode")) } // el mismo episodio desde el comienzo (como Disney+)
            }
            else if (first != null) pill("Ver ahora", R.drawable.ic_play) { PlayLauncher.playEpisode(this, detail, first.season, first.episode) }
            // Sin botón «Episodios»: ya está la pestaña EPISODIOS abajo (pedido del usuario)
        } else {
            if (cw != null) pill("Continuar", R.drawable.ic_play) { PlayLauncher.playMovie(this, detail, pos) }
            pill(if (cw != null) "Reiniciar" else "Ver ahora", if (cw != null) 0 else R.drawable.ic_play) { PlayLauncher.playMovie(this, detail) }
        }
        detail.trailer?.let { url -> pill(if (actions.childCount >= 2) "" else "Tráiler", if (actions.childCount >= 2) R.drawable.ic_trailer else 0, desc = "Tráiler") { runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.onFailure { Toast.makeText(this, "No hay una app para ver el tráiler.", Toast.LENGTH_LONG).show() } } }
        // «Mi lista» (1.9.231): botón redondo con + (agregar) o ✓ (ya está); cambia ahí mismo sin perder el foco
        pill("", if (MyList.has(this, detail.id)) R.drawable.ic_check else R.drawable.ic_add, desc = "Mi lista") {
            val on = MyList.toggle(this, Api.Item(detail.id, detail.type, detail.title, detail.year, detail.poster))
            (0 until actions.childCount).map { actions.getChildAt(it) }.firstOrNull { it.contentDescription == "Mi lista" }
                ?.let { (it.tag as? Pill)?.icon?.setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_add) }
            Toast.makeText(this, if (on) "Agregado a Mi lista" else "Quitado de Mi lista", Toast.LENGTH_SHORT).show()
        }
        // Dónde quedó: barra y cuánto falta, debajo de los botones
        val on = cw != null && dur > 0 // 1.9.221: la línea de lo que falta va ARRIBA de los botones, como Disney+
        findViewById<View>(R.id.resumeBox).visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            findViewById<View>(R.id.resumeBar).apply { pivotX = 0f; scaleX = (pos / dur).toFloat().coerceIn(0.03f, 1f) }
            findViewById<TextView>(R.id.resume).text = CatalogUi.remaining(pos, dur)?.removePrefix("Quedan ")?.let { "$it restantes" } ?: ""
        }
        if (tabViews.isNotEmpty()) disneySizes()
        if (hadFocus && level == 0) actions.getChildAt(0)?.requestFocus()
    }

    // Botones grandes. El blanco es SIEMPRE uno solo y se ve de lejos: el enfocado (con el control) o, si ninguno
    // tiene el foco (con el dedo, o mientras el foco está en otra parte), el principal: Reproducir / Continuar
    // (1.9.143: en la 1.9.142, sin foco, todos quedaban grises y la ficha se veía apagada). Los demás, vidrio gris.
    private fun pill(text: String, icon: Int, desc: String = text, onClick: () -> Unit) {
        // 1.9.213 (estilo Disney+): en mayúsculas con letras separadas, un poco más bajos
        val ic = if (icon != 0) ImageView(this).apply { setImageResource(icon); layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) } } else null
        val label = TextView(this).apply { this.text = text.uppercase(); textSize = 16f; letterSpacing = 0.12f; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt()); includeFontPadding = false }
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(if (ic != null) 26 else 30), 0, dp(30), 0)
            isClickable = true; isFocusable = true; contentDescription = desc
            // Sin el recuadro gris de foco de Android (se veía como un borde oscuro y descuadraba la distancia)
            if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
            ic?.let { addView(it) }; if (text.isNotEmpty()) addView(label)
            setOnClickListener { onClick() }
            tag = Pill(label, ic, text.isEmpty())
        }
        b.setOnFocusChangeListener { _, h ->
            // Sin agrandar el enfocado (como Disney+): así los botones quedan siempre a la misma distancia
            actions.post { paintButtons() }
        }
        actions.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(14) })
        paintButtons()
    }

    private class Pill(val label: TextView, val icon: ImageView?, val iconOnly: Boolean = false) { var white: Boolean? = null }

    private fun paintButtons() {
        val focused = (0 until actions.childCount).map { actions.getChildAt(it) }.firstOrNull { it.isFocused }
        // 13-12 (el usuario: «al enfocar sugerencias se enfoca pero el botón Continuar sigue blanco como enfocado»): si el
        // foco está en otra parte (pestañas, sugerencias, episodios) ningún botón va blanco; el principal en blanco solo
        // cuando no hay foco en ningún lado (con el dedo)
        val elsewhere = focused == null && window.decorView.findFocus() != null
        for (i in 0 until actions.childCount) {
            val b = actions.getChildAt(i); val p = b.tag as? Pill ?: continue
            val white = if (focused != null) b === focused else !elsewhere && i == 0
            if (p.white == white) continue; p.white = white // 30-12: solo se repintan los que cambian
            b.setBackgroundResource(if (white) R.drawable.nv_btn_primary else if (p.iconOnly) R.drawable.pm_btn_tv_icon else R.drawable.pm_btn_tv_ghost)
            p.label.setTextColor(if (white) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            p.icon?.setColorFilter(if (white) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        }
    }

    // ---------- Nivel 2: temporadas y episodios (series) ----------
    private fun buildSeasons() {
        val bar = findViewById<LinearLayout>(R.id.seasonBar); bar.removeAllViews(); chips.clear()
        for (s in detail.seasons) {
            val chip = TextView(this).apply {
                text = "Temporada ${s.number}"; textSize = 17f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(18), dp(7), dp(18), dp(7)); setBackgroundResource(R.drawable.pm_tab)
                isClickable = true; isFocusable = true; tag = s
                setOnClickListener { showSeason(s, true) }
                // Con el control, al pasar por una temporada ya se ven sus episodios (sin tener que apretar OK)
                // 01-01-2027: el botón se marca al tiro y los episodios se arman al detenerse en él (pasando rápido por 8
                // temporadas se armaban las 8, con todas sus imágenes)
                setOnFocusChangeListener { _, h -> if (h) { ui.removeCallbacks(seasonRun); if (season !== s) { seasonNext = s; markSeason(s); ui.postDelayed(seasonRun, SEASON_MS) } else { seasonNext = null; markSeason(s) } } }
            }
            chips.add(chip)
            bar.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        }
        findViewById<View>(R.id.seasonScroll).visibility = if (detail.seasons.size > 1) View.VISIBLE else View.INVISIBLE
        // Se abre en la temporada del episodio en que se quedó (o la primera)
        val at = cw()?.optInt("season")
        showSeason(detail.seasons.firstOrNull { it.number == at } ?: detail.seasons.first(), true)
        showPage2()
    }

    // 06-12: cierre repetido en los reportes (1.9.263 → 1.9.358, «Observer … was not registered» al volver del
    // reproductor): al cambiar la lista de episodios, el episodio enfocado desaparece, el foco cae en el botón de otra
    // temporada y su escucha llamaba a showSeason DENTRO de showSeason; el adaptador viejo se soltaba dos veces y la app
    // se cerraba. Ahora una llamada que llega mientras otra está a la mitad se hace en el cuadro siguiente.
    private var seasonNext: Api.Season? = null
    private val seasonRun = Runnable { flushSeason() }
    /** La temporada marcada que aún no se armaba (true = se armó recién: sus tarjetas salen en el cuadro siguiente). */
    private fun flushSeason(): Boolean { ui.removeCallbacks(seasonRun); val s = seasonNext ?: return false; seasonNext = null; if (season === s || isFinishing || isDestroyed) return false; showSeason(s, true); return true }
    private fun markSeason(s: Api.Season) { for (c in chips) { val on = c.tag === s; if (c.isSelected != on) c.isSelected = on; c.setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()) } }
    private var inShowSeason = false
    private fun showSeason(s: Api.Season, reposition: Boolean) {
        if (inShowSeason) { window.decorView.post { if (!isFinishing && !isDestroyed && season !== s) showSeason(s, reposition) }; return }
        inShowSeason = true
        try { showSeasonNow(s, reposition) } finally { inShowSeason = false }
    }

    private fun showSeasonNow(s: Api.Season, reposition: Boolean) {
        season = s; markSeason(s)
        findViewById<TextView>(R.id.sectionTitle).text = if (detail.seasons.size > 1) "Episodios" else "Episodios  ·  ${s.episodes.size}"
        val cw = cw()?.takeIf { it.optInt("season") == s.number }
        val current = cw?.optInt("episode") ?: -1
        val dur = cw?.optDouble("dur", 0.0) ?: 0.0
        val progress = if (cw != null && dur > 0) (cw.optDouble("pos", 0.0) / dur).toFloat() else 0f
        val keep = if (reposition) null else strip.layoutManager?.onSaveInstanceState()
        val focused = if (reposition) -1 else strip.focusedChild?.let { strip.getChildAdapterPosition(it) } ?: -1
        val soon = detail.soonNow()?.takeIf { s.number > 0 && s.number == detail.seasons.maxOf { x -> x.number } }
        // 01-01-2027: cambiar de temporada usa las mismas tarjetas (antes un adaptador nuevo botaba todas y las armaba desde el XML:
        // la pantalla quedaba detenida al pasar por cada temporada)
        val same = epAd?.takeIf { it === strip.adapter }
        val ad = epAd ?: EpisodesAdapter().also { epAd = it; strip.recycledViewPool.setMaxRecycledViews(0, 10) }
        ad.set(s.episodes, current, progress, soon)
        if (same == null) strip.adapter = ad
        // 10-12 («sigue faltando fluidez en TV box lentas»): las tarjetas de episodio que van apareciendo al ir a la derecha
        // se dejan armadas de antemano, de a una con la pantalla libre (antes se armaban desde el XML en plena flecha)
        if (same == null && s.episodes.size > 3) android.os.Looper.myQueue().addIdleHandler(object : android.os.MessageQueue.IdleHandler {
            override fun queueIdle(): Boolean {
                if (isFinishing || isDestroyed || strip.adapter !== ad || strip.recycledViewPool.getRecycledViewCount(0) >= 4) return false
                strip.recycledViewPool.putRecycledView(ad.createViewHolder(strip, 0))
                return true
            }
        })
        if (keep != null) { if (same == null) strip.layoutManager?.onRestoreInstanceState(keep) }
        else s.episodes.indexOfFirst { it.episode == current }.let { if (it < 0 && same != null) 0 else it }.takeIf { it > 0 || (it == 0 && same != null) }?.let { (strip.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(it, 0) }
        if (focused >= 0) strip.post { strip.findViewHolderForAdapterPosition(focused)?.itemView?.requestFocus() }
    }

    // ---------- Medidas de Disney+ (1.9.213, pedido del usuario con fotos de la ficha de Disney+: «no se parece en
    // nada») ----------
    // Todo medido en sus fotos (alto 751) y llevado al alto real de esta pantalla: el logo arranca al 20 % del alto y
    // mide un 18 %, las etiquetas, los datos y la sinopsis son chicos, los botones bajos y las pestañas van al final
    // con una raya fina de lado a lado. Mínimos de letra para que se lea de lejos.
    // 1.9.213: un 25 % más grande que la foto (el usuario: «todo es como muy chico»)
    // Demos de espacios (01-01, pedido del usuario: «está como muy cerca todo»). Solo para capturas; de fábrica "".
    private val lk get() = DetailLook.params()
    private fun g(px: Float) = u(px) * lk.gap
    private fun u(px: Float) = px * resources.displayMetrics.heightPixels / resources.displayMetrics.density / 600f
    private fun sp(px: Float, min: Float) = maxOf(u(px), min)
    private var stripListener = false
    private fun disneySizes() {
        val wDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        // El bloque (logo → botones) centrado de arriba a abajo en el espacio sobre las pestañas (pedido del usuario)
        findViewById<View>(R.id.topSpacer).visibility = View.VISIBLE
        page1.setPadding((resources.displayMetrics.widthPixels * 0.094).toInt(), /* sin menú: el bloque a ~9 % del borde, como Disney+ */ dp(u(24f).toInt()), dp(48), peekPx() + dp(u(24f).toInt())) // aire entre la raya y las carátulas; el bloque de abajo más abajo (pedido del usuario)
        // Sin menú (1.9.221): lo de abajo (títulos, tarjetas y DETALLES) empieza en la misma línea que el texto
        val left = (resources.displayMetrics.widthPixels * 0.094).toInt()
        (page2.getChildAt(0)).let { it.setPadding(left, it.paddingTop, it.paddingRight, it.paddingBottom) }
        findViewById<View>(R.id.detailsPanel).let { it.setPadding(left, it.paddingTop, it.paddingRight, it.paddingBottom) }
        // Las tarjetas empiezan donde empieza la línea (pedido del usuario): relleno = borde − (aire de 8 dp + margen de la tarjeta)
        if (!stripListener) { stripListener = true; strip.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val rv = v as androidx.recyclerview.widget.RecyclerView
            val first = rv.getChildAt(0) ?: return@addOnLayoutChangeListener
            val lp = first.layoutParams as ViewGroup.MarginLayoutParams
            val want = left - dp(8) - lp.leftMargin
            val wantR = dp(48) - dp(8) - lp.rightMargin // y la última termina donde termina la línea
            // Nada asoma fuera de la línea: ni el episodio anterior a la izquierda ni más allá de donde termina a la derecha
            // (solo lo que se asoma en la portada; abiertos los episodios no se corta nada: el usuario los vio cortados)
            (if (level == 0) android.graphics.Rect(left, 0, rv.width - dp(48), rv.height) else null).let { if (rv.clipBounds != it) rv.clipBounds = it }
            if (rv.paddingLeft != want || rv.paddingRight != wantR) rv.post {
                val keep = (rv.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                rv.setPadding(want, rv.paddingTop, wantR, rv.paddingBottom)
                if (keep >= 0) (rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(keep, 0)
            }
        } }
        // Espacio de abajo (entre los botones y las pestañas) respecto del de arriba: solo cambia en las demos
        findViewById<View>(R.id.tabs).let { t -> (t.parent as ViewGroup).let { p -> p.getChildAt(p.indexOfChild(t) - 1) } }
            ?.let { sp -> (sp.layoutParams as LinearLayout.LayoutParams).let { if (it.weight != lk.tabs) { it.weight = lk.tabs; sp.layoutParams = it } } }
        findViewById<ImageView>(R.id.logo).apply { maxHeight = dp(u(135f * lk.logo).toInt()); maxWidth = dp(u(300f * lk.logo).toInt()) }
        findViewById<TextView>(R.id.title).textSize = sp(44f, 22f)
        findViewById<TextView>(R.id.meta).apply { textSize = sp(17f, 13f); (layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(g(22f).toInt()) }
        // Pegada a las etiquetas y en blanco puro (pedido del usuario)
        findViewById<TextView>(R.id.tags).apply { textSize = sp(15f, 13f); setTextColor(0xFFFFFFFF.toInt()); (layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(g(7f).toInt()) }
        findViewById<TextView>(R.id.soonLine).apply { textSize = sp(16f, 13f); (layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(u(12f).toInt()) }
        findViewById<TextView>(R.id.overview).apply {
            textSize = sp(lk.ov, 15f); setLineSpacing(0f, lk.line)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) // un poco más gruesa (pedido del usuario)
            layoutParams = layoutParams.apply { width = dp(minOf(u(lk.ovW), wDp * 0.55f).toInt()) }
            (layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(g(20f).toInt())
        }
        val resumeOn = findViewById<View>(R.id.resumeBox).visibility == View.VISIBLE
        (findViewById<View>(R.id.resumeBox).layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(g(30f).toInt()) // harto aire arriba y abajo (pedido del usuario)
        (actions.layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(g(if (resumeOn) 26f else 22f).toInt())
        for (i in 0 until actions.childCount) actions.getChildAt(i).let { b ->
            b.layoutParams = (b.layoutParams as LinearLayout.LayoutParams).apply { height = dp(u(lk.btn).toInt()) /* ni tan altos ni tan bajos (pedido del usuario) */; marginEnd = dp(u(16f).toInt()) }
            if ((b.tag as? Pill)?.iconOnly == true) {
                // Botón redondo solo con icono (tráiler, como Disney+): tan ancho como alto
                b.layoutParams = (b.layoutParams as LinearLayout.LayoutParams).apply { width = dp(u(lk.btn).toInt()) }
                b.setPadding(0, 0, 0, 0)
                (b.tag as Pill).icon?.layoutParams = LinearLayout.LayoutParams(dp(u(24f).toInt()), dp(u(24f).toInt()))
                return@let
            }
            b.setPadding(dp(u(22f).toInt()), 0, dp(u(24f).toInt()), 0) // menos anchos (pedido del usuario, 1.9.221)
            ((b.tag as? Pill)?.label)?.textSize = sp(16.5f, 14f) // un poco más grande (pedido del usuario)
            // El ▶ grande (pedido del usuario: «el play de Continuar debe ser mucho más grande»)
            (b.tag as? Pill)?.icon?.layoutParams = LinearLayout.LayoutParams(dp(u(31f).toInt()), dp(u(31f).toInt())).apply { marginEnd = dp(u(9f).toInt()) }
        }
        findViewById<TextView>(R.id.side).apply { textSize = sp(15f, 13f); (layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(u(14f).toInt()) }
        findViewById<TextView>(R.id.resume).textSize = sp(15f, 13f)
        for ((_, v) in tabViews) (v as TextView).apply {
            textSize = sp(15f, 13f); setPadding(0, 0, 0, dp(u(16f).toInt()))
            (layoutParams as ViewGroup.MarginLayoutParams).marginEnd = dp(u(40f).toInt())
        }
    }

    private fun fitOverview(tv: TextView, full: String) {
        tv.maxLines = 3; tv.ellipsize = android.text.TextUtils.TruncateAt.END; tv.text = full
        if (full.isEmpty()) return
        tv.post { tv.post {
            if (tv.text.toString() != full) return@post
            val l = tv.layout ?: return@post
            if (l.lineCount == 0) return@post
            fun visibleEnd(lines: Int): Int {
                if (l.lineCount <= lines - 1) return full.length
                val ln = minOf(lines, l.lineCount) - 1
                val ell = l.getEllipsisCount(ln)
                return if (ell > 0) l.getLineStart(ln) + l.getEllipsisStart(ln) else l.getLineEnd(ln)
            }
            val fitsWhole = l.lineCount <= 3 && l.getEllipsisCount(minOf(3, l.lineCount) - 1) == 0
            val e2 = visibleEnd(2); val e3 = visibleEnd(3)
            val pick: Pair<String, Int>? = when {
                fitsWhole && l.lineCount <= 2 -> full to 2
                SentenceFit.cut(full, e2) != null && e2 < full.length -> SentenceFit.cut(full, e2)!! to 2
                fitsWhole -> full to 3
                SentenceFit.cut(full, e3) != null -> SentenceFit.cut(full, e3)!! to 3
                else -> dev.tvchile.app.PauseScreen.shorten(full, e3)?.let { it to 3 }
            }
            if (pick == null) { tv.visibility = View.GONE; return@post }
            tv.maxLines = pick.second; tv.text = pick.first
        } }
    }

    // ---------- Esqueleto de carga (1.9.214) ----------
    // Mientras llega la ficha: bloques grises donde irán el logo, las etiquetas, los géneros, la sinopsis, los botones
    // y las pestañas, en las mismas medidas que la ficha (disneySizes), en vez de la ruedita.
    private var skeleton: SkeletonView? = null
    private fun showSkeleton() {
        findViewById<View>(R.id.loading).visibility = View.GONE
        val root = findViewById<android.widget.FrameLayout>(R.id.detailRoot)
        // Debajo del menú lateral y con el foco (así el menú no se abre solo mientras carga)
        val sk = SkeletonView(this).apply {
            isFocusable = true; isFocusableInTouchMode = false
            if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        }
        root.addView(sk, root.indexOfChild(page1), android.widget.FrameLayout.LayoutParams(-1, -1).apply { marginStart = dp(72) })
        // Aparece suave y solo si la ficha tarda (si llega antes de 0,3 s ni se nota)
        sk.alpha = 0f; sk.animate().alpha(1f).setStartDelay(300).setDuration(500).start()
        sk.requestFocus()
        skeleton = sk
        sk.post {
            val d = resources.displayMetrics.density
            fun px(v: Float) = v * d
            val left = px(u(36f)); val h = sk.height.toFloat()
            val r = px(6f)
            val blocks = ArrayList<FloatArray>()
            // Pestañas abajo
            val tabsY = h - px(u(36f)) - px(u(18f)) - px(u(24f)) - px(30f)
            blocks += floatArrayOf(left, tabsY, px(u(110f)), px(u(14f)), r)
            blocks += floatArrayOf(left + px(u(140f)), tabsY, px(u(100f)), px(u(14f)), r)
            blocks += floatArrayOf(left + px(u(270f)), tabsY, px(u(90f)), px(u(14f)), r)
            // Bloque de arriba, centrado en el alto que queda sobre las pestañas
            val logoH = px(u(110f)); val tagsH = px(u(20f)); val genH = px(u(14f)); val line = px(u(17f)); val btnH = px(u(47f))
            val total = logoH + px(u(22f)) + tagsH + px(u(10f)) + genH + px(u(20f)) + line * 2 + px(u(10f)) + px(u(22f)) + btnH
            var y = ((tabsY - total) / 2f).coerceAtLeast(px(u(24f)))
            blocks += floatArrayOf(left, y, px(u(300f)), logoH, px(10f)); y += logoH + px(u(22f))
            blocks += floatArrayOf(left, y, px(u(46f)), tagsH, r)
            blocks += floatArrayOf(left + px(u(58f)), y, px(u(40f)), tagsH, r)
            blocks += floatArrayOf(left + px(u(110f)), y, px(u(80f)), tagsH, r)
            blocks += floatArrayOf(left + px(u(202f)), y, px(u(84f)), tagsH, r); y += tagsH + px(u(10f))
            blocks += floatArrayOf(left, y, px(u(200f)), genH, r); y += genH + px(u(20f))
            blocks += floatArrayOf(left, y, px(u(540f)), line, r); y += line + px(u(10f))
            blocks += floatArrayOf(left, y, px(u(380f)), line, r); y += line + px(u(22f))
            blocks += floatArrayOf(left, y, px(u(200f)), btnH, btnH / 2)
            blocks += floatArrayOf(left + px(u(216f)), y, px(u(150f)), btnH, btnH / 2)
            sk.setBlocks(blocks)
        }
    }

    private fun hideSkeleton() {
        val sk = skeleton ?: return
        skeleton = null
        sk.isFocusable = false
        sk.animate().alpha(0f).setDuration(200).withEndAction { (sk.parent as? ViewGroup)?.removeView(sk) }.start()
        page1.alpha = 0f; page1.animate().alpha(1f).setDuration(250).withLayer().start()
    }

    // ---------- Pestañas (1.9.213) ----------
    private fun buildTabs() {
        val box = findViewById<LinearLayout>(R.id.tabs); box.removeAllViews(); tabViews.clear()
        val list = (if (isSeries) listOf(Tab.EPISODES) else emptyList()) + listOf(Tab.MORE, Tab.DETAILS)
        tab = list.first()
        for (t in list) {
            // Texto con la raya debajo dibujada en su fondo (así la raya mide lo mismo que la palabra)
            val v = TextView(this).apply {
                text = t.label; textSize = 16f; letterSpacing = 0.14f; setTypeface(typeface, Typeface.BOLD); includeFontPadding = false
                setPadding(0, dp(6), 0, dp(14)); background = TabLine(dp(3).toFloat())
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false // 01-01-2027: sin el recuadro gris de Android detrás de la palabra
                isFocusable = true; isClickable = true; contentDescription = t.label
                setOnClickListener { openTab(t) }
                setOnFocusChangeListener { _, _ -> paintTabs() }
            }
            tabViews += t to v
            box.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(40) })
        }
        paintTabs()
        hasPage2 = true
        showPage2()
    }

    // La pestaña enfocada (o, sin foco en las pestañas, la elegida) va en blanco y subrayada; las demás en gris
    private fun paintTabs() {
        val focused = tabViews.firstOrNull { it.second.isFocused }?.first
        for ((t, v) in tabViews) {
            val on = if (focused != null) t == focused else t == tab
            (v as TextView).setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFFA8A8AE.toInt())
            // La raya solo si la pestaña está enfocada o abierta (pedido del usuario: con el foco en los botones, ninguna)
            val line = v.background as TabLine; val show = on && (focused != null || level != 0)
            if (line.on != show) { line.on = show; v.invalidate() }
        }
    }

    // La raya blanca de la pestaña marcada
    private class TabLine(val h: Float) : android.graphics.drawable.Drawable() {
        var on = false
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        override fun draw(c: android.graphics.Canvas) { if (on) bounds.let { c.drawRoundRect(it.left.toFloat(), it.bottom - h, it.right.toFloat(), it.bottom.toFloat(), h / 2, h / 2, p) } }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun tabView(t: Tab) = tabViews.firstOrNull { it.first == t }?.second

    private fun openTab(t: Tab) {
        fillTab(t)
        page2.post { go(1, force = true) }
    }

    private var warmRun: Runnable? = null
    // Pone en el nivel 2 lo de la pestaña (también en la portada: ahí se asoma abajo, como en Disney+)
    private fun fillTab(t: Tab) {
        tab = t; paintTabs()
        // En la portada lo que se asoma no se puede enfocar (si no, una tarjeta quedaba marcada sin estar elegida)
        if (level == 0) {
            page2.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            if (inside(window.decorView.findFocus(), page2)) actions.getChildAt(0)?.requestFocus()
            strip.post { if (level == 0 && inside(window.decorView.findFocus(), page2)) actions.getChildAt(0)?.requestFocus() }
        }
        val title = findViewById<TextView>(R.id.sectionTitle)
        val seasons = findViewById<View>(R.id.seasonScroll)
        val panel = findViewById<LinearLayout>(R.id.detailsPanel)
        when (t) {
            Tab.EPISODES -> {
                title.text = "Episodios"; seasons.visibility = if (detail.seasons.size > 1) View.VISIBLE else View.INVISIBLE
                strip.visibility = View.VISIBLE; panel.visibility = View.GONE
                // 01-01-2027: ya están puestos (se asoman en la portada): no se rearman, solo vuelven a su lugar
                season?.let { s ->
                    val ad = strip.adapter as? EpisodesAdapter
                    if (ad == null || ad.list !== s.episodes) showSeason(s, true)
                    else { markSeason(s); (strip.layoutManager as LinearLayoutManager).let { lm -> val at = s.episodes.indexOfFirst { it.episode == ad.current }.coerceAtLeast(0); if (lm.findFirstCompletelyVisibleItemPosition() != at) lm.scrollToPositionWithOffset(at, 0) }
                        title.text = if (detail.seasons.size > 1) "Episodios" else "Episodios  ·  ${s.episodes.size}" }
                }
            }
            Tab.MORE -> {
                title.text = "También te puede gustar"; seasons.visibility = View.INVISIBLE; panel.visibility = View.GONE
                val items = similar.orEmpty()
                strip.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
                if (items.isEmpty()) title.text = if (similar == null) "Buscando sugerencias…" else "También te puede gustar"
                strip.adapter = TvCardsAdapter(items.map { dev.tvchile.app.phone.searchCard(it) }, onFocus = { c ->
                    // 1.9.214: el fondo de la sugerencia enfocada se deja bajado (al abrirla sale al instante)
                    // 1.9.246: y su ficha entera (datos, fondo elegido, logo)
                    // 01-01-2027: la espera anterior no se cancelaba nunca (`removeCallbacks(null)`): cada sugerencia por la que se
                    // pasaba bajaba y abría su fondo de pantalla completa. Ahora solo la última, sin apuro; en un equipo lento, en el clic
                    warmRun?.let { ui.removeCallbacks(it) }
                    if (!calm) warmRun = Runnable { if (!isFinishing) CatalogUi.warm(this@DetailActivity, c.type, c.id, low = true) { !isFinishing && !stopped } }.also { ui.postDelayed(it, 500) }
                }, onClick = { c ->
                    // 07-12: el fondo de la sugerencia en memoria en el clic (sale en el mismo cuadro)
                    Api.detailsCached(c.type, c.id)?.let { d -> BackPick.known(this@DetailActivity, d)?.let { CatalogUi.preloadBackUrl(this@DetailActivity, it) } } ?: CatalogUi.warm(this@DetailActivity, c.type, c.id)
                    startActivity(android.content.Intent(this@DetailActivity, DetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id)
                        .putExtra(TvSidebar.EXTRA_FROM, intent.getStringExtra(TvSidebar.EXTRA_FROM)))
                }, tall = if (roomy) 276 else 232, lift = 0) // carátulas un poco más grandes (pedido del usuario); 16-12: sin sombra (sobre el oscuro no se ve y se recalculaba en cada cuadro)
            }
            Tab.DETAILS -> {
                title.text = "Detalles"; seasons.visibility = View.INVISIBLE; strip.visibility = View.GONE
                buildDetailsPanel(panel); panel.visibility = View.VISIBLE
            }
        }
    }

    // «También te puede gustar»: secuelas, precuelas y parecidas de verdad (la API, Api.related)
    private fun loadSimilar() {
        // 1.9.270 (el usuario: «esto lo debe tener ya listo la API, el esfuerzo de la app debe ser nulo»): vienen armadas
        // en la ficha, se ponen en el mismo cuadro; solo una ficha sin internet que no las trae usa el inicio guardado
        similar = Api.related(detail).take(18).ifEmpty { Api.relatedFallback(Api.homeInMemory().orEmpty(), detail.id, detail.type, 18) }
        // 09-12: las fichas de las primeras sugerencias se piden juntas (1 pedido; las ya guardadas no): abren al instante
        Api.prefetchDetails(similar.orEmpty().take(12).map { it.type to it.id })
        // Películas: las sugerencias se asoman abajo de las pestañas desde el principio
        if (tab == Tab.MORE) { fillTab(Tab.MORE); if (level == 0) showPage2() }
    }

    // Sin uso: en la ficha el usuario quitó la etiqueta TOP 10 (1.9.213). Queda por si la vuelve a pedir
    private fun showTop(rank: Int, chile: Boolean) {
        val meta = findViewById<TextView>(R.id.meta)
        val p = meta.parent as ViewGroup
        p.findViewWithTag<View>("top10")?.let { p.removeView(it) }
        val t = TextView(this).apply {
            tag = "top10"; text = CatalogUi.topLine(rank, chile); setTextColor(0xFFFFFFFF.toInt())
            textSize = sp(17f, 14f); includeFontPadding = false
        }
        p.addView(t, p.indexOfChild(meta), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(u(22f).toInt()) })
        (meta.layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(u(10f).toInt())
        meta.requestLayout()
    }

    // Pestaña DETALLES: a la izquierda la sinopsis entera y para qué público es; a la derecha la ficha técnica
    private fun buildDetailsPanel(panel: LinearLayout) {
        panel.removeAllViews()
        fun tv(t: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            text = t; textSize = sp; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD); setLineSpacing(0f, 1.25f)
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(tv(detail.title, 26f, 0xFFFFFFFF.toInt(), bold = true))
        detail.overview?.let { left.addView(tv(it, 17f, 0xFFE6E6EA.toInt()).apply { maxLines = if (roomy) 7 else 5; ellipsize = android.text.TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }) }
        detail.age?.let { a ->
            val sb = android.text.SpannableStringBuilder(a)
            sb.setSpan(BadgeSpan(a, fill = 0xFFFFFFFF.toInt(), ink = 0xFF0B0B0D.toInt()), 0, a.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("\u2002\u2002").append(CatalogUi.ageText(a) ?: "")
            left.addView(tv(sb, 17f, 0xFFD6D8DD.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        }
        panel.addView(left, LinearLayout.LayoutParams(0, -2, 1.25f).apply { marginEnd = dp(40) })
        val rows = listOfNotNull(
            (if (detail.type == "series") "Creación" else "Dirección").let { k -> (if (detail.type == "series") detail.creators else detail.directors).takeIf { it.isNotEmpty() }?.let { k to it.take(3).joinToString(", ") } },
            detail.cast.takeIf { it.isNotEmpty() }?.let { "Reparto" to it.take(4).joinToString(", ") },
            detail.studio.takeIf { it.isNotEmpty() }?.let { (if (detail.type == "series") "Canal" else "Estudio") to it.joinToString(", ") },
            CatalogUi.date(detail.released)?.let { "Estreno" to it },
            if (detail.type == "series") detail.seasons.size.takeIf { it > 0 }?.let { n -> "Temporadas" to (if (n == 1) "1" else "$n") + (detail.episodeCount?.let { " · $it episodios" } ?: "") }
            else detail.runtime?.let { "Duración" to CatalogUi.runtime(it) },
            detail.status?.let { "Estado" to it },
            detail.countries.takeIf { it.isNotEmpty() }?.let { "País" to it.joinToString(", ") },
            detail.language?.let { l -> "Idioma original" to l + (detail.originalTitle?.takeIf { it != detail.title }?.let { " · $it" } ?: "") },
            "Audio" to (OriginalAudio.label(detail.id) ?: "Español (Latinoamérica)"),
        )
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((k, v) in rows) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(tv(k, 16f, 0xFFA8A8AE.toInt()), LinearLayout.LayoutParams(dp(150), -2))
            r.addView(tv(v, 16f, 0xFFF2F2F4.toInt()).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            grid.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        panel.addView(grid, LinearLayout.LayoutParams(0, -2, 1f))
    }

    // ---------- Los dos niveles ----------
    // El nivel 2 queda asomado abajo de la portada (solo su título) hasta que se baja a él
    private fun showPage2() {
        hasPage2 = true
        page2.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val root = findViewById<View>(R.id.detailRoot)
        root.post {
            // 1.9.213 (pedido del usuario: «sugerencias, extras, detalles… asomarse un poco»): abajo de las pestañas se
            // asoma la parte de arriba de las tarjetas de la pestaña marcada, como en Disney+
            if (level == 0) { page2.translationY = peekY(); page2.getChildAt(0).alpha = 0f; strip.alpha = PEEK_ALPHA; findViewById<View>(R.id.detailsPanel).alpha = PEEK_ALPHA }
            page2.visibility = View.VISIBLE
        }
    }

    // 14-12 (pedidos del usuario: «que el fondo tenga un parallax premium que no consuma prácticamente nada» y
    // «Disney+ hace como un parallax de profundidad al abrir la ficha»): al abrir, el fondo entra un poco acercado y se
    // asienta despacio, mientras el logo y los datos llegan más rápido por delante: cada capa a su velocidad = profundidad.
    // Una sola vez por ficha. Lo que se mueve son capas ya armadas (el fondo es UNA capa de la tarjeta gráfica,
    // composeLayer; la portada se funde pieza por pieza, DetailColumn): no se redibuja nada por cuadro, y después no corre nada.
    private var backEntered = false
    private var pageEntered = false

    // 14-12 (el usuario: «si abro varias fichas el parallax marea» → «que lo haga cada vez más suave»): cada ficha que
    // se abre seguida tiene la mitad de movimiento que la anterior (1, ½, ¼, ⅛…; bajo 0,1 ya no se mueve, solo aparece);
    // cada 30 s sin abrir fichas se recupera un paso. Se calcula una vez al abrir la ficha.
    // 01-01-2027: en una TV box lenta la ficha solo aparece (el acercamiento eran 1,8 s redibujando la pantalla entera a tirones)
    private val depth: Float by lazy { DetailDepth.strength(android.os.SystemClock.elapsedRealtime()).let { if (calm) 0f else it } }

    private fun backDepth() {
        if (backEntered) return
        backEntered = true
        val back = findViewById<View>(R.id.backLayer) ?: return
        val k = depth
        if (k < DEPTH_MIN) return
        val zoom = 1f + (DEPTH_ZOOM - 1f) * k
        back.scaleX = zoom; back.scaleY = zoom
        back.animate().scaleX(1f).scaleY(1f).setDuration((DEPTH_BACK_MS * (0.5f + 0.5f * k)).toLong())
            .setInterpolator(DEPTH_EASE).start()
    }

    private fun pageDepth() {
        if (pageEntered) return
        pageEntered = true
        val k = if (depth < DEPTH_MIN) 0f else depth
        page1.alpha = 0f; page1.translationY = dp(DEPTH_RISE_DP) * k
        page1.animate().alpha(1f).translationY(0f).setStartDelay((DEPTH_PAGE_DELAY_MS * k).toLong())
            .setDuration((DEPTH_PAGE_MS * (0.4f + 0.6f * k)).toLong())
            .setInterpolator(DEPTH_EASE).withEndAction { page1.animate().setStartDelay(0) }.start()
    }

    private var darkAnim: android.animation.ValueAnimator? = null
    private fun go(to: Int, force: Boolean = false) {
        if (!hasPage2 || (to == level && !force)) return
        level = to; paintTabs()
        strip.clipBounds = if (to == 0) strip.clipBounds else null; strip.requestLayout()
        val root = findViewById<View>(R.id.detailRoot)
        val (show, hide) = if (to == 1) page2 to page1 else page1 to page2
        // Primero se deja enfocar el nivel al que se va y se lleva el foco; después se cierra el que se deja
        show.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (to == 1) level2Target()?.requestFocus() else (tabView(tab) ?: actions.getChildAt(0))?.requestFocus()
        hide.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        page1.animate().translationY(if (to == 1) -root.height * 0.22f else 0f).alpha(if (to == 1) 0f else 1f).setDuration(SLIDE_MS).setInterpolator(EASE).start()
        // En el nivel 2, el bloque (temporadas + tarjetas) queda centrado en el alto de la pantalla
        val content = (0 until page2.childCount).sumOf { page2.getChildAt(it).height }
        val top = ((root.height - content) / 2).coerceAtLeast(dp(24)).toFloat()
        page2.post {
            val h = (0 until page2.childCount).sumOf { page2.getChildAt(it).let { c -> if (c.visibility == View.GONE) 0 else c.height } }
            val t = ((root.height - h) / 2).coerceAtLeast(dp(24)).toFloat()
            page2.animate().translationY(if (level == 1) t else peekY()).setDuration(SLIDE_MS).setInterpolator(EASE).start()
            page2.getChildAt(0).animate().alpha(if (level == 1) 1f else 0f).setDuration(SLIDE_MS).withLayer().start()
            // 30-12: solo si de verdad cambia (hoy lo que se asoma no va apagado): antes se armaba igual una capa del ancho
            // de la pantalla para fundir de 1 a 1
            for (v in arrayOf(strip, findViewById<View>(R.id.detailsPanel))) (if (level == 1) 1f else PEEK_ALPHA).let { a -> if (v.alpha != a) v.animate().alpha(a).setDuration(SLIDE_MS).withLayer().start() }
        }
        darkAnim?.cancel()
        darkAnim = android.animation.ValueAnimator.ofFloat(backLayer.dark, if (to == 1) 0.78f else 0f).apply {
            duration = SLIDE_MS; val b = backLayer; addUpdateListener { b.dark = it.animatedValue as Float }; start()
        }
    }

    // Cuánto se asoma lo de la pestaña bajo la portada
    private fun peekPx() = dp(u(18f).toInt()) // sutil, y el bloque de abajo más abajo (pedido del usuario)
    private fun peekY(): Float {
        val root = findViewById<View>(R.id.detailRoot)
        val panel = findViewById<View>(R.id.detailsPanel)
        val first = if (strip.visibility == View.VISIBLE) strip.top + strip.paddingTop else if (panel.visibility == View.VISIBLE) panel.top + panel.paddingTop else return root.height.toFloat()
        return (root.height - peekPx() - first).toFloat()
    }

    // A dónde va el foco en el nivel 2: el episodio/tarjeta, o el panel de detalles
    private fun level2Target(): View? = if (tab == Tab.DETAILS) findViewById(R.id.detailsPanel) else stripFocusTarget() ?: findViewById(R.id.detailsPanel)

    // A dónde va el foco al bajar: la primera tarjeta que se ve entera (la fila ya está puesta en el episodio en que se quedó)
    private fun stripFocusTarget(): View? {
        val lm = strip.layoutManager as LinearLayoutManager
        val p = lm.findFirstCompletelyVisibleItemPosition().takeIf { it >= 0 } ?: lm.findFirstVisibleItemPosition()
        return strip.findViewHolderForAdapterPosition(p)?.itemView
    }

    private fun inside(v: View?, parent: View): Boolean { var p: Any? = v; while (p is View) { if (p === parent) return true; p = p.parent }; return false }

    // El control: abajo desde los botones pasa al nivel 2; arriba desde las temporadas (o desde los episodios, si no
    // hay temporadas que elegir) vuelve a la portada; arriba desde un episodio va a la temporada elegida y abajo desde
    // una temporada al primer episodio (nunca "al que quede más cerca", que cambiaría la temporada sin querer)
    private var sideAt = 0L
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 01-01-2027: con la flecha mantenida, ~11 tarjetas por segundo (el control manda 20: se alcanzan a ver y la TV las alcanza a dibujar)
        if (event.action == KeyEvent.ACTION_DOWN && (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (event.repeatCount > 0 && event.eventTime - sideAt < SIDE_MS) return true
            sideAt = event.eventTime
        }
        if (FocusWall.blocks(this, event)) return true // tope al final de las filas y del menú
        // 04-12 (pedido del usuario): el botón GUÍA del control abre la guía de En vivo desde cualquier sección
        if (event.keyCode == KeyEvent.KEYCODE_GUIDE) { if (event.action == KeyEvent.ACTION_UP) TvSidebar.openLiveGuide(this); return true }
        if (event.action == KeyEvent.ACTION_DOWN && hasPage2) {
            val f = window.decorView.findFocus()
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    // 1.9.213: de los botones a las pestañas; de una pestaña, se abre
                    if (level == 0 && inside(f, actions)) { (tabView(tab) ?: tabViews.firstOrNull()?.second)?.requestFocus(); return true }
                    if (level == 0 && tabViews.any { it.second === f }) { openTab(tabViews.first { it.second === f }.first); return true }
                    if (level == 1 && f?.id == R.id.detailsPanel) return true
                    if (level == 1 && f in chips) { if (flushSeason()) strip.post { stripFocusTarget()?.requestFocus() } else stripFocusTarget()?.requestFocus(); return true }
                    if (level == 1 && inside(f, strip)) return true // no hay nada más abajo
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (level == 0 && tabViews.any { it.second === f }) { actions.getChildAt(0)?.requestFocus(); return true }
                    if (level == 1 && f?.id == R.id.detailsPanel) { go(0); return true }
                    if (level == 1 && inside(f, strip) && tab != Tab.EPISODES) { go(0); return true }
                    if (level == 1 && inside(f, strip)) {
                        val chip = chips.firstOrNull { it.isSelected }?.takeIf { chips.size > 1 }
                        if (chip != null) chip.requestFocus() else go(0)
                        return true
                    }
                    if (level == 1 && f in chips) { go(0); return true }
                    if (level == 0 && inside(f, actions)) return true // no hay nada más arriba
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private var epAd: EpisodesAdapter? = null
    private inner class EpisodesAdapter : RecyclerView.Adapter<EpisodesAdapter.VH>() {
        var list: List<Api.Episode> = emptyList(); private set
        var current = -1; private set
        private var progress = 0f
        private var soon: Api.Soon? = null
        fun set(l: List<Api.Episode>, cur: Int, pr: Float, s: Api.Soon?) { list = l; current = cur; progress = pr; soon = s; back = epFallback; notifyDataSetChanged() }
        // 01-01-2027: la imagen del tamaño justo (w500 en una TV de 720p: la mitad de lo que baja y abre w780) y pedida con su medida
        // (sin ella Glide esperaba a que la tarjeta se volviera a medir)
        private val w = dp(if (roomy) 400 else 330); private val ih = w * 9 / 16 // un poco más grandes (pedido del usuario)
        private var back: String? = null
        private fun img(e: Api.Episode) = if (w > 540) e.thumbnail else e.thumbnail?.replace("/w780", "/w500")
        /** Las que siguen a la derecha quedan abiertas antes de llegar. */
        private val aheadRun = Runnable {
            if (isFinishing || isDestroyed || stopped) return@Runnable
            for (i in aheadFrom + 3..aheadFrom + 6) { val u = list.getOrNull(i)?.let { img(it) }?.takeIf { it.isNotBlank() } ?: continue
                runCatching { Glide.with(this@DetailActivity).load(u).diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL).override(w, ih).centerCrop().priority(com.bumptech.glide.Priority.LOW).preload(w, ih) } }
        }
        private var aheadFrom = 0
        private fun ahead(at: Int) { aheadFrom = at; ui.removeCallbacks(aheadRun); ui.postDelayed(aheadRun, 200) }
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val frame: View = v.findViewById(R.id.epFrame); val thumb: ImageView = v.findViewById(R.id.epThumb)
            val num: TextView = v.findViewById(R.id.epNum); val track: View = v.findViewById(R.id.epTrack); val bar: View = v.findViewById(R.id.epBar)
            val title: TextView = v.findViewById(R.id.epTitle); val overview: TextView = v.findViewById(R.id.epOverview)
            val kick: View = v.findViewById(R.id.epKick)
            fun textLayers(on: Boolean) { val t = if (on) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE; title.setLayerType(t, null); overview.setLayerType(t, null) }
            // La tarjeta gris de debajo no se pinta cuando la imagen ya la tapa entera
            val cover = coverListener(v, frame)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tv_episode, parent, false)
            // En la TV 16:9 hay más alto: tarjetas más grandes
            v.layoutParams = v.layoutParams.apply { width = w }
            v.findViewById<View>(R.id.epFrame).apply { layoutParams = layoutParams.apply { height = ih }; clipToOutline = true } // el del XML solo vale desde Android 12
            if (android.os.Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false // 29-12: sin el rectángulo gris de Android (el foco lo marca el anillo)
            val h = VH(v)
            // 07-12: las escuchas se arman UNA vez por tarjeta (antes, dos nuevas cada vez que un episodio aparecía al
            // deslizar); leen el episodio que muestra ahora (guardado en la vista)
            v.setOnFocusChangeListener { _, has ->
                val e = v.getTag(R.id.epTitle) as? Api.Episode // null = «PRÓXIMAMENTE»: se puede enfocar, no se prepara
                val on = e != null && e.episode == current
                // 1.9.189: el foco quieto 0,9 s sobre un episodio lo deja preparado (si se elige, parte al instante)
                v.removeCallbacks(v.getTag(R.id.prepTag) as? Runnable)
                if (has && e != null) Runnable { if (v.hasFocus() && !isFinishing) PlayLauncher.prepareEpisode(this@DetailActivity, detail, e.season, e.episode, if (on) cw()?.optDouble("pos", 0.0) ?: 0.0 else 0.0) }
                    .also { v.setTag(R.id.prepTag, it); v.postDelayed(it, if (calm) 2_500 else 900) }
                if (has) h.bindingAdapterPosition.let { if (it >= 0) ahead(it) }
                h.frame.foreground = if (has) TvCardsAdapter.focusRing(h.frame.context) else null
                v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(120).withEndAction { h.textLayers(false) }.start()
                h.textLayers(true) // 30-12: solo los textos en capa mientras crece (la imagen se dibuja directo): 1/3 de lo de antes
            }
            v.setOnClickListener {
                if (level == 0) { go(1); return@setOnClickListener } // con el dedo sobre lo que se asoma: primero se abre
                val e = v.getTag(R.id.epTitle) as? Api.Episode ?: return@setOnClickListener
                val resume = if (e.episode == current) cw()?.optDouble("pos", 0.0) ?: 0.0 else 0.0
                PlayLauncher.playEpisode(this@DetailActivity, detail, e.season, e.episode, resume)
            }
            return h
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val s = soon.takeIf { position == list.size }
            h.kick.visibility = if (s != null) View.VISIBLE else View.GONE; h.num.visibility = if (s != null) View.GONE else View.VISIBLE
            if (s != null) {
                h.title.text = s.title; h.overview.text = s.day; h.track.visibility = View.GONE
                frameOn(h); h.thumb.loadFade(back, null, h.cover, w, ih); h.itemView.setTag(R.id.epTitle, null)
                return
            }
            val e = list[position]
            h.num.text = e.episode.toString()
            h.title.text = e.title
            // 1.9.293 (pedido del usuario): la nota de IMDb del capítulo al comienzo de la sinopsis
            h.overview.text = CatalogUi.imdb(e.rating)?.apply { if (!e.overview.isNullOrEmpty()) append("   ").append(e.overview) } ?: e.overview ?: ""
            frameOn(h); h.thumb.loadFade(img(e), back, h.cover, w, ih) // 29-11: sin foto del capítulo, el fondo de la serie
            val on = e.episode == current
            h.track.visibility = if (on) View.VISIBLE else View.GONE
            if (on) { h.bar.pivotX = 0f; h.bar.scaleX = progress.coerceIn(0.03f, 1f) }
            h.itemView.setTag(R.id.epTitle, e) // el episodio que muestra ahora (lo leen las escuchas de onCreateViewHolder)
        }

        private fun frameOn(h: VH) { h.itemView.setTag(R.id.epFrame, Any()); h.frame.background.alpha = 255 }

        override fun onViewRecycled(h: VH) {
            h.textLayers(false)
            h.itemView.animate().cancel(); h.itemView.scaleX = 1f; h.itemView.scaleY = 1f; h.frame.foreground = null
            h.itemView.removeCallbacks(h.itemView.getTag(R.id.prepTag) as? Runnable) // 07-12: un episodio que ya no está no se prepara
        }

        override fun getItemCount() = list.size + if (soon != null) 1 else 0
    }


    // Avisa cuando la imagen de un episodio ya tapa su tarjeta gris (con fundido, al terminar): deja de pintarse debajo
    private fun coverListener(card: View, frame: View) = object : RequestListener<Drawable> {
        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean) = false
        override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
            val token = card.getTag(R.id.epFrame)
            card.postDelayed({ if (card.getTag(R.id.epFrame) === token) frame.background.alpha = 0 }, 260)
            return false
        }
    }

    private companion object {
        const val SLIDE_MS = 200L // 01-01-2027: antes 280
        const val SEASON_MS = 140L
        const val SIDE_MS = 90L
        // Profundidad al abrir la ficha (14-12)
        const val PICK_WAIT_MS = 2000L
        const val BACK_RETRY_MS = 6000L
        const val DEPTH_MIN = 0.1f

        const val DEPTH_ZOOM = 1.08f
        const val DEPTH_BACK_MS = 1800L
        const val DEPTH_PAGE_MS = 700L
        const val DEPTH_PAGE_DELAY_MS = 120L
        const val DEPTH_RISE_DP = 26
        val DEPTH_EASE = android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)
        const val PEEK_ALPHA = 1f // lo que se asoma, sin apagar (pedido del usuario)
        val EASE = DecelerateInterpolator(1.8f)
    }
}


/** Demos de espacios de la ficha de la TV (solo capturas). */
object DetailLook {
    @JvmField var look = ""
    class P(val gap: Float = 1f, val logo: Float = 1f, val ov: Float = 19f, val line: Float = 1.25f, val ovW: Float = 560f, val btn: Float = 47f, val tabs: Float = 1f)
    fun params(): P = when (look) {
        "A" -> P(gap = 1.5f)
        "B" -> P(gap = 1.7f, logo = 0.82f, ov = 17f, line = 1.35f, btn = 44f)
        "C" -> P(gap = 1.35f, logo = 0.9f, ov = 18f, line = 1.35f, tabs = 2.2f)
        "D" -> P(gap = 1.45f, logo = 1.05f, ov = 18f, line = 1.3f, ovW = 680f, tabs = 1.4f)
        else -> P()
    }
}
