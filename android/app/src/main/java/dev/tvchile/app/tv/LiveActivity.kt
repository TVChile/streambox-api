package dev.tvchile.app.tv

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.PixelCopy
import android.view.SurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.tvchile.app.OkDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import dev.tvchile.app.Mega
import dev.tvchile.app.LiveResolve
import dev.tvchile.app.LiveWarm
import android.os.SystemClock

// "En vivo" en la TV (1.9.20+, pedido del usuario): el canal suena SIEMPRE de fondo, a pantalla completa y con la imagen
// estirada (sin opción para cambiarla), y la guía (diseño elegido el 05-11) aparece ENCIMA del video. Reproductor propio
// de lo en vivo, distinto al de películas: sin barra para adelantar, sin "Continuar viendo" ni descargas.
//  - Guía cerrada: arriba/abajo o CH+/CH− cambian de canal (franja abajo unos segundos); los números del control van
//    directo a un canal; OK, menú o Atrás abren la guía; CC activa o quita subtítulos.
//  - Guía abierta: OK sobre un canal lo pone de fondo y cierra la guía; Atrás sale de "En vivo".
//  - Las 3 barritas azules del canal que suena se mueven con su sonido real (LiveAudio).
// Consumo: un solo canal a la vez, del servidor del canal directo al equipo; 0 peticiones a la API por canal.
@OptIn(UnstableApi::class)
private val SPACES = Regex("\\s+") // armada una vez (1.9.277)
class LiveActivity : FragmentActivity(), dev.tvchile.app.tv.Presence.Watching {
    // 15-12: el canal que suena, para el panel /familias (conectado / viendo e historial)
    override fun watching(): dev.tvchile.app.tv.Presence.Item? = playing?.let { dev.tvchile.app.tv.Presence.Item("l", "canal:${it.id}", it.name) }
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private lateinit var list: RecyclerView
    private var guideLayers: RowLayers? = null
    private lateinit var loading: ProgressBar
    private lateinit var heroArt: ImageView
    private lateinit var heroLogo: ImageView
    private lateinit var heroIni: TextView
    private lateinit var heroName: TextView
    private lateinit var heroDesc: TextView
    private var all: List<Api.Channel> = emptyList()
    private var filter = "Todos"
    // El canal elegido: siempre queda marcado (borde blanco fino), aunque el foco esté en las categorías o en el menú
    private var selected = 0
    // El canal que está sonando de fondo
    private var playing: Api.Channel? = null
    // Mega (mega:<id>): el enlace con token lo saca el equipo al reproducir (Mega.kt); si el token vence a mitad de la
    // transmisión se pide de nuevo (hasta 3 veces cada 10 min, para no recargar la página en bucle)
    private var megaJob: Job? = null
    private val megaRetries = ArrayDeque<Long>()
    private var pagePost: Pair<Int, String>? = null // (canal, m3u8) a guardar en el servidor cuando confirme que reproduce
    private lateinit var video: PlayerView
    private lateinit var guide: View
    private lateinit var sidebar: View
    private lateinit var heroLabel: TextView
    private val ui = Handler(Looper.getMainLooper())
    // La franja sale bajando y desvaneciéndose (acelera al irse)
    private val hideZap = Runnable {
        val z = findViewById<View>(R.id.zap)
        // 1.9.235 (pedido del usuario con foto: «a veces se abre el panel inferior y el superior no»): con los recientes
        // abiertos, la franja de arriba es parte de ellos y se va junto con la fila (hideOverlay), nunca sola
        if (overlay) return@Runnable
        if (z.visibility != View.VISIBLE) return@Runnable
        z.animate().alpha(0f).translationY(dp(28).toFloat()).scaleX(0.985f).scaleY(0.985f).setDuration(260).withLayer()
            .setInterpolator(android.view.animation.AccelerateInterpolator(1.6f))
            .withEndAction { z.visibility = View.GONE }.start()
    }
    private var digits = ""
    private val goDigits = Runnable {
        if (guide.visibility == View.VISIBLE) guideJump(digits) else jumpTo(digits)
        digits = ""; digitBox?.visibility = View.GONE
    }

    // Con la guía abierta, el número marcado enfoca ese canal en la guía (no lo pone a sonar; OK lo reproduce)
    // (1.9.154, pedido del usuario). Fuera de rango, el primero o el último. Si la categoría elegida no lo tiene, pasa a «Todos»
    private fun guideJump(num: String) {
        val n = num.toIntOrNull() ?: return
        if (all.isEmpty()) return
        val ch = all[n.coerceIn(1, all.size) - 1]
        if (shown.none { it.id == ch.id }) { filter = "Todos"; buildChips(); show() }
        val idx = shown.indexOfFirst { it.id == ch.id }
        if (idx < 0) return
        selected = idx
        (list.adapter as? LiveAdapter)?.repaintVisible()
        focusSelected(0, idx)
    }
    // Al marcar un número, la franja de abajo sale recién cuando el canal ya carga (pedido del usuario, 15-11);
    // mientras se marca, solo el número arriba a la izquierda
    private var zapAfterLoad = false
    private var digitBox: TextView? = null
    private fun showDigits(d: String) {
        val tv = digitBox ?: TextView(this).apply {
            textSize = 44f; setTextColor(0xFFFFFFFF.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD
            setShadowLayer(dp(6).toFloat(), 0f, 0f, 0xCC000000.toInt())
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xB0000000.toInt()); cornerRadius = dp(14).toFloat() }
            // OJO: dentro de apply, findViewById sería el del TextView (null): la 1.9.152 se cerraba al marcar un número
            this@LiveActivity.findViewById<android.view.ViewGroup>(android.R.id.content).addView(this,
                android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { gravity = Gravity.TOP or Gravity.START; leftMargin = dp(48); topMargin = dp(24) })
        }.also { digitBox = it }
        tv.text = d; tv.visibility = View.VISIBLE; tv.bringToFront()
    }

    // Atrás (con la guía abierta) sale de la app: En vivo es la base desde la 1.9.49
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    // ---------- Reporte de tiempos (1.9.253, pedido del usuario: «reportes de todo») ----------
    // Cada canal que se pone: cuánto tardó en verse y cómo (de la reserva, con precarga o sin nada); el primero de cada
    // apertura de la app, además cuánto desde que se abrió
    private val tOpen = SystemClock.elapsedRealtime()
    private var tFirstZap = true
    private fun reportZap(ms: Long) {
        if (ms < 0) return
        val ev = org.json.JSONObject().put("ms", ms).put("canal", LiveMonitor.startName.take(60)).put("como", LiveMonitor.lastStartKind)
        if (tFirstZap) ev.put("desdeAbrir", SystemClock.elapsedRealtime() - tOpen)
        LiveMonitor.lastPhases.forEach { (k, v) -> ev.put(k, v) } // 1.9.278: cada paso del arranque
        // 17-12: con qué decodificador partió (¿por software al abrir la app? se come el procesador y traba el sonido)
        main?.let { b -> b.dec?.let { d -> ev.put("decoNombre", d.take(60))
            if (LiveDecoder.isSoftware(d, b.p.videoFormat?.sampleMimeType)) ev.put("software", true) } }
        tFirstZap = false
        dev.tvchile.app.TimingReport.add(this, "canal", ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.tvchile.app.StartupReport.first(this, "envivo-tv") // 22-11: medición del arranque
        dev.tvchile.app.StartupReport.mark("envivo") // 04-12: pasos del arranque
        EpgArt.init(this) // imágenes del recuadro de arriba: las guardadas pasan a memoria desde ya
        LiveMaster.init(this) // 22-11: listas principales de Mega recordadas
        LiveHosts.init(this) // 1.9.401: servidores de una transmisión a la vez (GTD)
        LiveEdges.install(this) // 11-12: aviso de cada cambio a otro servidor de GTD
        dev.tvchile.app.MemWatch.listen(memFree) // 09-12: si falta memoria con En vivo tapado (película encima), se suelta el canal
        // Que la pantalla no se apague mientras se ve TV (pedido del usuario: se apagaba por inactividad)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_tv_live)
        dev.tvchile.app.StartupReport.mark("envivoVista")
        window.setBackgroundDrawable(null) // 1.9.235: la pantalla ya es negra entera; así no se pinta 2 veces el negro en cada cuadro (gráficas débiles)
        // clipToOutline del XML solo vale desde Android 12: en código, para las TV más viejas
        findViewById<View>(R.id.heroImgBox).clipToOutline = true; findViewById<View>(R.id.zapImage).clipToOutline = true
        heroArt = findViewById(R.id.heroArt); heroLogo = findViewById(R.id.heroLogo); heroIni = findViewById(R.id.heroIni)
        heroName = findViewById(R.id.heroName); heroDesc = findViewById(R.id.heroDesc)
        // 08-12 (demo «B» elegida por el usuario): el recuadro de arriba con la letra Inter (en res/font)
        // y los títulos AHORA / A CONTINUACIÓN de la guía con la misma letra que el nombre del programa (08-12)
        Fonts.interBold(this)?.let { // 16-12: leída una vez por proceso (Fonts), ya lista desde el arranque
            heroName.typeface = it; findViewById<TextView>(R.id.headNow).typeface = it; findViewById<TextView>(R.id.headNext).typeface = it
        }
        Fonts.interRegular(this)?.let { heroDesc.typeface = it; findViewById<TextView>(R.id.heroLabel).typeface = it }
        fixHeroHeight()
        list = findViewById(R.id.list); loading = findViewById(R.id.loading)
        // 31-12: las filas de la guía sin foco van como una imagen ya hecha; la del canal que suena (barritas) se dibuja directo
        guideLayers = RowLayers(list) { v -> v.findViewById<View>(R.id.eq)?.visibility == View.VISIBLE }
        list.setTag(R.id.focusWrap, true) // la guía da la vuelta con wrapList: FocusWall no bloquea su arriba/abajo (04-12)
        // El canal elegido queda al centro, salvo los primeros y los últimos, que quedan arriba o abajo sin espacio vacío
        // (1.9.161, pedido del usuario con foto: el espacio vacío sobre el canal 1 de la 1.9.155 «está mal»)
        video = findViewById(R.id.liveVideo); guide = findViewById(R.id.guide); heroLabel = findViewById(R.id.heroLabel)
        ts = LiveTimeshift(this, guide.parent as android.widget.FrameLayout, guide, tsCallbacks) // pausar y retroceder (1.9.300)
        heroPreview = findViewById(R.id.heroPreview)
        loadCard = findViewById(R.id.loadCard)
        // Mega: si la última vez quedó un canal de Mega, empezar a sacar su token YA, en paralelo a cargar la
        // lista (si la app abre directo en ese canal, al autoabrirse el token suele estar listo)
        // 1.9.177 (arranque más liviano): solo si el canal que va a sonar es ese; antes se hacía siempre que alguna vez
        // se vio Mega o un page: (al abrir con otro canal, ese trabajo competía con el canal que arranca)
        val lastUrl = Api.channelFrom(prefs.getString("lastCh", null))?.url.orEmpty()
        prefs.getString("megaLast", null)?.takeIf { Mega.isMega(lastUrl) && Mega.idOf(lastUrl) == it }?.let { Mega.prefetch(this, it) }
        prefs.getString("pageLast", null)?.takeIf { LiveResolve.isPage(lastUrl) && LiveResolve.pageOf(lastUrl) == it }?.let { LiveResolve.prefetch(this, it) }
        // Último canal page: (TeleClásica): abrir ya su sesión, en paralelo a cargar la lista (LiveWarm, 1.9.96)
        prefs.getString("warmPage", null)?.let { pg -> LiveResolve.known(this, pg)?.let { LiveWarm.warm(it, LiveResolve.UA, LiveResolve.headers(pg)) } }
        list.layoutManager = CenterLayoutManager(this)
        list.itemAnimator = null
        list.setHasFixedSize(true); list.setItemViewCacheSize(16) // (1.9.54; 16 desde la 1.9.169) filas listas para volver sin rearmarlas
        val fromMenu = intent?.getBooleanExtra(TvSidebar.EXTRA_MENU, false) == true || intent?.getBooleanExtra(TvSidebar.EXTRA_VIA_MENU, false) == true // attach borra la 1.ª
        intent?.removeExtra(TvSidebar.EXTRA_VIA_MENU)
        sidebar = TvSidebar.attach(this, TvSidebar.Section.LIVE) { focusSelected(0) } // OK en «En vivo»: el foco vuelve al canal marcado
        TvSidebar.setBackView(sidebar, guide) // 16-12: lo que queda detrás del menú es la guía (el video va en su propia capa)
        // Celular en modo TV (táctil): tocar el video abre la guía
        // Tocar el video (guía cerrada) muestra los canales recientes; tocar de nuevo los cierra
        video.setOnClickListener { if (guide.visibility != View.VISIBLE) { if (overlay) hideOverlay() else showOverlay() } }
        // Al abrir: el canal a pantalla completa, SIN la guía encima (pedido del usuario, 12-11: «muestra la lista epg,
        // no el canal»). La 1.ª vez el canal 1 de la lista; después, el último visto (lastCh/lastId). La guía se abre
        // con Menú, Guía o izquierda/derecha, como siempre
        guide.visibility = View.GONE; sidebar.visibility = View.GONE
        guideLight(false)
        video.requestFocus()
        // 04-12: si Android rearmó En vivo y se llega desde el menú de otra sección, se abre directo con la guía (antes salía
        // el canal a pantalla completa y la guía no volvía)
        if (fromMenu) showGuide(true)
        // 15-12 (el usuario: «en el Catálogo apreté GUÍA, me lleva a la guía pero al navegar recorro la navbar en lugar de
        // la guía»): con la guía abierta, el foco solo entra al menú lateral si se apretó izquierda (o Menú). Si cae ahí
        // solo (la lista se rearmó al llegar la de internet, la pantalla recién abierta, etc.), vuelve al canal marcado
        list.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            val inNew = new != null && isInside(new, sidebar)
            val inOld = old != null && isInside(old, sidebar)
            if (!inNew) { if (inOld) menuEntered = false; return@addOnGlobalFocusChangeListener }
            if (inOld) return@addOnGlobalFocusChangeListener
            val asked = SystemClock.uptimeMillis() - lastKeyAt < 1500 && (lastKey == KeyEvent.KEYCODE_DPAD_LEFT || lastKey == KeyEvent.KEYCODE_MENU)
            if (asked || list.isInTouchMode || guide.visibility != View.VISIBLE) { menuEntered = true; return@addOnGlobalFocusChangeListener }
            list.post { if (guide.visibility == View.VISIBLE) { focusSelected(0); TvSidebar.collapseNow(this, sidebar) } }
        }
        // Al volver a la lista desde las categorías o el menú, el foco cae en el canal elegido (no en otro cualquiera)
        list.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new == null || !isInside(new, list) || (old != null && isInside(old, list))) return@addOnGlobalFocusChangeListener
            val target = list.findViewHolderForAdapterPosition(selected)?.itemView
            if (target != null && target !== new) target.post { target.requestFocus() }
        }
        // 1.9.239: la guía guardada se empieza a leer YA (antes, recién al llegar la lista de canales de la API): así la
        // pantalla de carga del primer canal sale con la imagen del programa y no con la de fondo del canal
        Epg.appOpened() // la guía se revisa en cada apertura (1.9.301)
        // 04-12: aquí solo la guardada (net = false); la revisión por internet cuando el canal ya se ve (load → afterStart)
        lifecycleScope.launch { Epg.ensure(this@LiveActivity, net = false) { onEpgReady() } }
        // Último canal: empieza a sonar YA con lo guardado en el equipo, sin esperar la lista de la API (1.9.113)
        Api.channelFrom(prefs.getString("lastCh", null))?.let { play(it) }
        dev.tvchile.app.StartupReport.mark("envivoCanal")
        load()
        dev.tvchile.app.StartupReport.mark("envivoListo")
    }

    // Llegó la lista: si el canal que ya suena es el mismo (arrancado con lo guardado), solo se toma su versión al
    // día (nombre, logo, imagen…) sin cortarlo; si no, se reproduce el de la lista
    // Llegó (o cambió) la guía: pantalla de carga, filas, recuadro de arriba e imágenes de cada canal
    private fun onEpgReady() {
        if (!Epg.ready || isFinishing) return
        playing?.let { if (loadFor == it.id) { ui.removeCallbacks(epgWait); paintLoadArt(it) } }
        if (all.isEmpty()) return // sin lista todavía: lo demás se hace cuando llegue
        afterStart("epg") { LiveImages.preloadArt(this@LiveActivity, all); prefetchHeroArt() } // imagen del programa actual de cada canal
        list.adapter?.notifyDataSetChanged()
        shown.getOrNull(selected)?.let { paintHero(it, selected) }
    }

    private fun playOrAdopt(ch: Api.Channel) {
        val cur = playing
        if (cur != null && Api.samePlayback(cur, ch)) {
            playing = ch
            main?.gain?.setChannel(ch.volume, smooth = true) // si cambió el volumen en /tv, se toma sin cortar
            prefs.edit().putString("lastCh", Api.channelJson(ch)).apply()
            refreshRows()
        } else play(ch)
    }

    private fun load() {
        lifecycleScope.launch {
            // La lista guardada en el equipo, al instante (1.9.302, el usuario: «es estúpido que esté vacío y sin número
            // después de la primera vez»): OK, los números y la franja funcionan antes de que responda la API
            // 04-12 (el usuario: «a veces al abrir la guía está vacía, se demora en cargar»): la guía también se arma YA con la
            // lista guardada (antes recién al responder la API: en un TV box recién abierto, varios segundos con la guía vacía)
            if (all.isEmpty()) Api.liveSaved(this@LiveActivity)?.let { saved ->
                all = saved; openAskedOverlay()
                if (playing == null) { val last = prefs.getInt("lastId", -1); play(saved.firstOrNull { it.id == last } ?: saved[0]) }
                buildChips(); show(); loading.visibility = View.GONE
            }
            val savedList = all
            Api.ensureConfig(this@LiveActivity)
            all = try { Api.live(this@LiveActivity) } catch (e: Exception) { all.ifEmpty { emptyList() } }
            // 29-12: se salió de En vivo mientras llegaba la lista (cancelar la tarea también cae en el catch de arriba y
            // seguía con la pantalla cerrada: se cerraba la app)
            if (isFinishing || isDestroyed) return@launch
            openAskedOverlay()
            // logos blancos: guardados en el equipo, se bajan solo si faltan. Al terminar, si la pantalla de carga sigue
            // sin logo (no estaba guardado o falló al abrir), se pone (1.9.177)
            WhiteLogos.preload(this@LiveActivity, all) { refreshLoadCard() }
            // logos de todos los canales e imágenes del recuadro de arriba: cuando el canal ya se ve (afterStart)
            // 1.9.235 (TV box lentos): los logos de la guía, 4 s más tarde (no en el mismo momento que las imágenes y las
            // pantallas de carga, cuando el canal recién arranca); si se abre la guía antes, cada fila pide el suyo primero
            afterStart("logos") { LiveImages.preloadLogos(this@LiveActivity, all, tv = true, recSize = REC_LOGO); prefetchHeroArt() } // 17-12: de a una tarea (antes +4 s)
            // Nombres de los servidores de los canales (~15) resueltos por adelantado (1.9.163): el primer canal de cada
            // servidor no espera la consulta de DNS. Solo DNS: 0 peticiones a los servidores de video
            // Pase de NetMirror (1.9.172): desde la 1.9.180 se saca al entrar al catálogo (TvActivity), no al abrir En vivo
            afterStart("dns") {
                val hosts = all.flatMap { c -> c.variants().map { it.url } }.mapNotNull { runCatching { android.net.Uri.parse(it).host }.getOrNull() }.distinct()
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { for (h in hosts) runCatching { java.net.InetAddress.getAllByName(h) } }
            }
            // Mega: su enlace se saca en segundo plano apenas se abre En vivo (1.9.62, el usuario lo quiere instantáneo):
            // al elegir el canal ya está listo. Se reusa 1 h, así que abrir la app seguido no recarga la página
            // 1.9.177: cuando el canal que suena ya se ve (afterStart), no mientras arranca: si el camino rápido de Mega falla
            // se abre una ventana web escondida, que en una TV lenta pesa varios segundos
            afterStart("banner") { TvBanner.prewarm(this@LiveActivity) } // 15-12: el banner del Catálogo, listo antes de entrar (17-12: la última tarea; antes +5 s)
            // 02-01-2027: TODOS los canales de Mega (Mega 2, Meganoticias y Megatiempo), de a uno; antes solo el primero
            afterStart("mega") { megaKeep() }
            // page: con m3u8 guardado en el servidor, se recuerda en el equipo; solo se saca por adelantado si no hay ninguno
            all.filter { LiveResolve.isPage(it.url) }.forEach { ch ->
                val r = ch.resolved
                if (r != null) LiveResolve.remember(this@LiveActivity, LiveResolve.pageOf(ch.url), r)
                else afterStart("page:" + ch.id) { LiveResolve.prefetch(this@LiveActivity, LiveResolve.pageOf(ch.url)) }
            }
            loading.visibility = View.GONE
            if (all.isEmpty()) {
                // Sin lista (sin canales o sin red): si ya suena el último canal guardado, se sigue viendo a pantalla
                // completa; si no, el aviso y la guía con el menú lateral, para poder ir a otra sección
                if (playing == null) {
                    findViewById<TextView>(R.id.empty).apply { text = "No hay canales."; visibility = View.VISIBLE }
                    showGuide(true)
                }
                return@launch
            }
            val last = prefs.getInt("lastId", -1)
            playOrAdopt(all.firstOrNull { it.id == last } ?: all[0])
            playing?.let { warmZap(it) } // con la lista ya se conocen sus vecinos
            // Si la de internet es igual a la guardada (lo normal) no se rearma nada: la guía ya está dibujada
            if (!sameChannels(all, savedList) || list.adapter == null) {
                val f = window.decorView.findFocus()
                val guideFocus = guide.visibility == View.VISIBLE && f != null && isInside(f, list)
                buildChips(); show()
                if (guide.visibility == View.VISIBLE && !guideFocus) (f ?: video).let { if (it.isAttachedToWindow) it.requestFocus() }
            }
            // Al abrir, la franja del canal abajo unos segundos (número, logo y programa), como al hacer zapping
            if (!openZap && guide.visibility != View.VISIBLE) { openZap = true; zapWhenLoaded() }
            // Guía EPG (archivos estáticos de la web, epg/): se carga aparte para no demorar los canales.
            // Al llegar, se refrescan las filas, el recuadro de arriba y la franja con AHORA / A CONTINUACIÓN.
            // Primero la guía guardada en el equipo (al instante) y después la recién bajada, en silencio (1.9.98)
            // 04-12: la revisión por internet cuando el canal ya se ve (afterStart); sin guía guardada, al tiro
            val epgNet = {
                lifecycleScope.launch {
                    var called = false
                    Epg.ensure(this@LiveActivity, all) { called = true; onEpgReady() }
                    // 1.9.239: la guía guardada ya se leyó al abrir (onCreate): si no hubo que bajar nada nuevo, ensure no avisa
                    if (!called && Epg.ready) onEpgReady()
                }
                Unit
            }
            if (Epg.ready) { onEpgReady(); afterStart("epgnet") { epgNet() } } else epgNet() // 17-12: de a una tarea (antes +3 s)
        }
    }

    // Misma lista (la de internet igual a la guardada): por su texto, porque el DRM va en un JSONObject (sin igualdad)
    private fun sameChannels(a: List<Api.Channel>, b: List<Api.Channel>): Boolean =
        a === b || (a.size == b.size && a.indices.all { i -> a[i] == b[i] || Api.channelJson(a[i]) == Api.channelJson(b[i]) })

    private fun buildChips() {
        val box = findViewById<LinearLayout>(R.id.chips); box.removeAllViews()
        val cats = listOf("Todos") + all.map { it.category }.distinct()
        for (c in cats) {
            val chip = TextView(this).apply {
                // Letra más grande (19 sp) sin agrandar el botón (pedido del usuario): misma altura fija de antes
                // (35 dp) y sin el espacio extra de la fuente; un poco menos de margen a los lados
                text = c; textSize = 19f; gravity = Gravity.CENTER; includeFontPadding = false
                setPadding(dp(18), 0, dp(18), 0)
                isClickable = true; isFocusable = true
                setOnClickListener { filter = c; buildChips(); show() }
            }
            styleChip(chip, c == filter)
            chip.setOnFocusChangeListener { _, has -> styleChip(chip, c == filter, has) }
            box.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(35)).apply { marginEnd = dp(8) })
        }
    }

    // Píldoras: la elegida en blanco, las demás gris muy oscuro; la enfocada lleva borde azul (se ve de lejos)
    private fun styleChip(chip: TextView, on: Boolean, focused: Boolean = false) {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat(); setColor(if (on) 0xFFFFFFFF.toInt() else 0xFF1A1A1A.toInt())
            if (focused) setStroke(dp(3), 0xFF4FA8F7.toInt())
        }
        chip.background = bg; chip.setTextColor(if (on) 0xFF000000.toInt() else 0xFFEDEDED.toInt())
    }

    // Último canal que se abrió: se recuerda en el equipo (sin API) para que al volver o al entrar quede marcado
    private val prefs by lazy { getSharedPreferences("live", MODE_PRIVATE) }

    private var shown: List<Api.Channel> = emptyList()

    private var openZap = false

    private fun show() {
        shown = all.filter { filter == "Todos" || it.category == filter }
        val shown = shown
        selected = shown.indexOfFirst { it.id == playing?.id }.coerceAtLeast(0)
        list.adapter = LiveAdapter(shown, onFocus = { ch, idx -> heroLater(ch, idx) }, onClick = { ch ->
            // OK sobre un canal: pasa a sonar de fondo y la guía se cierra
            if (ch.id != playing?.id) play(ch)
            showGuide(false); zapWhenLoaded()
        })
        if (shown.isNotEmpty()) { paintHero(shown[selected], selected); focusSelected(0) }
        warmRows()
    }

    // 10-12 («sigue faltando fluidez en TV box lentas»): filas de la guía armadas de antemano, de a una cuando la pantalla
    // queda libre. Al bajar por primera vez cada fila nueva se armaba desde el XML en el momento de la flecha (un cuarto del
    // trabajo de cada tecla en la medición): las 16 que guarda la lista para volver no alcanzan a pasar a la reserva hasta
    // que se llena. Solo para el adaptador que se ve; si cambia (otra categoría), se deja.
    private fun warmRows() {
        val ad = list.adapter as? LiveAdapter ?: return
        val pool = list.recycledViewPool
        pool.setMaxRecycledViews(0, WARM_ROWS + 4)
        android.os.Looper.myQueue().addIdleHandler(object : android.os.MessageQueue.IdleHandler {
            override fun queueIdle(): Boolean {
                if (isFinishing || isDestroyed || list.adapter !== ad) return false
                if (pool.getRecycledViewCount(0) >= WARM_ROWS) return false
                pool.putRecycledView(ad.createViewHolder(list, 0))
                return true
            }
        })
    }

    // Deja el canal elegido al centro de la lista (en los extremos queda arriba o abajo: la lista no deja huecos) y lo
    // enfoca. Si la lista todavía no lo dibujó, reintenta en el siguiente cuadro (unas pocas veces).
    private fun focusSelected(tries: Int, pos: Int = selected) {
        list.post {
            // 1.9.158: el centro se calcula en el mismo paso en que la lista se acomoda (con su alto real); antes se usaba
            // el alto de antes de abrir la guía (0 la primera vez) y el canal quedaba arriba un momento antes de centrarse
            if (tries == 0) (list.layoutManager as? CenterLayoutManager)?.centerOn(pos, dp(90))
                ?: (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(pos, 0)
            val v = list.findViewHolderForAdapterPosition(pos)?.itemView
            if (v != null) v.requestFocus()
            // 15-12: el reintento espera un cuadro (20 ms): con `post` los 10 intentos se gastaban antes de que la lista se
            // volviera a dibujar (al llegar la lista nueva el foco caía en «Todos» y se quedaba ahí)
            else if (tries < 10) list.postDelayed({ focusSelected(tries + 1, pos) }, 20)
            // 15-12: si la fila no llegó a armarse, el foco igual va a la lista (al canal a la vista más cercano), nunca queda afuera
            else if (guide.visibility == View.VISIBLE && window.decorView.findFocus()?.let { isInside(it, list) } != true)
                (0 until list.childCount).map { list.getChildAt(it) }.minByOrNull { kotlin.math.abs(list.getChildAdapterPosition(it) - pos) }?.requestFocus()
        }
    }

    // 15-12: el foco a la guía en el MISMO momento (el canal marcado si está a la vista; si no, el más cercano a la vista y
    // después se centra el marcado): ningún cuadro queda con el foco afuera
    private fun focusGuideNow() {
        val v = list.findViewHolderForAdapterPosition(selected)?.itemView
            ?: (0 until list.childCount).map { list.getChildAt(it) }.minByOrNull { kotlin.math.abs(list.getChildAdapterPosition(it) - selected) }
        v?.requestFocus()
        if (v == null || list.getChildAdapterPosition(v) != selected) focusSelected(0)
    }

    // Guía: arriba en el primer canal salta al último y abajo en el último salta al primero, al instante (1.9.51/1.9.57,
    // pedido del usuario). Si se viene bajando/subiendo rápido (tecla mantenida o toques seguidos), primero se frena en
    // el borde, así no se pasa de largo sin querer
    private var lastNavAt = 0L
    private fun wrapList(e: KeyEvent): Boolean {
        val k = e.keyCode
        if (e.action != KeyEvent.ACTION_DOWN || (k != KeyEvent.KEYCODE_DPAD_UP && k != KeyEvent.KEYCODE_DPAD_DOWN)) return false
        val f = window.decorView.findFocus() ?: return false
        if (!isInside(f, list)) return false
        val n = list.adapter?.itemCount ?: 0
        val now = android.os.SystemClock.uptimeMillis()
        // Recién dio la vuelta y el foco todavía va en camino: no se cuenta como borde otra vez
        if (now - wrapAt < 250) return true
        // El canal que tiene el foco (no "selected": mientras la lista se mueve rápido pueden no coincidir)
        val item = list.findContainingItemView(f) ?: return true
        val pos = list.getChildAdapterPosition(item)
        if (pos == RecyclerView.NO_POSITION) return true // la fila se está moviendo: se espera al siguiente paso
        val target = pos + if (k == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
        val edge = target < 0 || target >= n
        if (!edge) {
            // Bajando o subiendo seguido (tecla mantenida o toques rápidos), la lista se mueve al instante en vez de con
            // animación: así nunca se queda atrás del foco (1.9.54, pedido del usuario: navegar la guía muy rápido)
            (list.layoutManager as? CenterLayoutManager)?.instant = e.repeatCount > 0 || now - lastNavAt < 250
            edgeAt = 0L; lastNavAt = now
            // El foco lo mueve la app al canal de al lado, sin dejarlo a la búsqueda de Android: con la tecla mantenida,
            // a veces la fila siguiente aún no estaba armada y el foco se escapaba a las categorías o al menú lateral
            // (pedido del usuario, 07-11). Si la fila no está armada, se lleva la lista hasta ella y se enfoca.
            val next = list.findViewHolderForAdapterPosition(target)?.itemView
            // 1.9.160 (pedido del usuario: «nunca debe estar enfocado uno no centrado»): PRIMERO se mueve la lista para que
            // el canal de al lado quede al centro y DESPUÉS recibe el foco; así ningún cuadro lo muestra enfocado fuera del centro
            if (next != null && next.isAttachedToWindow) {
                val dy = next.top + next.height / 2 - list.height / 2
                if (dy != 0) { list.stopScroll(); list.scrollBy(0, dy) }
                next.requestFocus()
            } else focusSelected(0, target)
            return true
        }
        // Con la tecla mantenida o toques seguidos, en el borde hay una pausa leve (0,5 s) y después da la vuelta y sigue
        // (código para la 1.9.59, pedido del usuario: manteniendo la tecla también tiene que dar la vuelta)
        if (e.repeatCount > 0 || now - lastNavAt < 450) {
            if (edgeAt == 0L) edgeAt = now
            if (now - edgeAt < 500) return true
        }
        // Un toque suelto da la vuelta al instante, sin esperar (1.9.57, pedido del usuario)
        edgeAt = 0L; lastNavAt = now; wrapAt = now
        if (n > 1) focusSelected(0, if (k == KeyEvent.KEYCODE_DPAD_UP) n - 1 else 0)
        return true
    }
    private var edgeAt = 0L
    private var wrapAt = 0L

    // Botón GUÍA del control con la guía abierta: lleva a las categorías; apretado de nuevo, vuelve al canal elegido
    // (1.9.57, pedido del usuario; reemplaza el "dos veces arriba en el primer canal" de la 1.9.52)
    private fun guideKeyInGuide() {
        val box = findViewById<LinearLayout>(R.id.chips)
        val f = currentFocus
        if (f != null && isInside(f, box)) { focusSelected(0); return }
        val cats = listOf("Todos") + all.map { it.category }.distinct()
        (box.getChildAt(cats.indexOf(filter).coerceAtLeast(0)) ?: box.getChildAt(0))?.requestFocus()
    }

    // Al volver a la app, el canal que suena queda enfocado y al centro (si la guía está abierta)
    override fun onResume() {
        super.onResume()
        TvSidebar.noteSection(this, true) // 13-12: «donde lo dejé» (la próxima vez abre en En vivo)
        if (isTaskRoot) TvSidebar.setLiveBase(true)
        // 04-12 (pedido del usuario): el botón GUÍA en otra sección (Catálogo, Búsqueda, Config) abre la guía de En vivo
        if (TvSidebar.openGuide) { TvSidebar.openGuide = false; if ((all.isNotEmpty() || playing != null) && guide.visibility != View.VISIBLE) showGuide(true) }
        if (list.adapter != null && guide.visibility == View.VISIBLE) { focusSelected(0); startBlur(); guideTickOn() }
    }

    // ---------- Reproductor en vivo ----------
    // Dos reproductores (1.9.114, pedido del usuario: «que cargue lo más rápido posible»): el PRINCIPAL (el que se ve
    // y se oye) y uno de RESERVA. Con la guía o los recientes abiertos, cuando el foco se detiene 0,6 s en un canal
    // que no suena, la reserva lo prepara SIN imagen ni sonido (1.9.117: token de Mega, conexión y listas; sin
    // decodificadores ni video en memoria: lo menos de RAM posible; `GatedLoadControl` frena por si acaso). Al apretar OK en ese canal, se suelta el anterior, la reserva
    // pasa a ser el principal (pantalla, imagen y sonido) y salta al vivo: solo falta bajar el trozo de video. Un solo canal en reserva a la vez; se suelta al mover el foco a
    // otro canal, al cerrar la guía sin elegirlo o a los 60 s. Sin reserva (o si falló), todo es como antes.
    // Consumo (REGLA 1): 0 en el Worker/D1/cuentas. En la red de la casa, ~4 s de video por canal en que el foco se
    // detiene (las listas; a lo más un trozo si el canal no dice sus códecs en la lista). Mega: el mismo token que ya se sacaba al marcarlo.
    /** Cuándo llegó lo último de la red a este reproductor (respuesta o bytes): vigilante de arranque (08-12). */
    private class Rx {
        @Volatile var at = 0L
        @Volatile var any = 0L // cuándo respondió algo (lista o video): 0 = el servidor todavía no contesta nada
        val media: MutableSet<androidx.media3.datasource.DataSource> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
        companion object {
            /** ¿Es una lista (m3u8/mpd) y no video? Por la dirección o por el tipo que dijo el servidor. */
            fun isList(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec): Boolean {
                val path = (d.uri.path ?: "").lowercase()
                if (path.endsWith(".m3u8") || path.endsWith(".m3u") || path.endsWith(".mpd")) return true
                val ct = runCatching { s.responseHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull() }.getOrNull()?.lowercase() ?: return false
                return "mpegurl" in ct || "dash+xml" in ct
            }
        }
    }
    private class Built(val p: ExoPlayer, val http: OkDataSource.Factory, val ks: LiveKeyStart, val gate: GatedLoadControl, val policy: LiveErrorPolicy, val gain: LiveGain, val rx: Rx) {
        var dec: String? = null    // decodificador de video abierto (LiveDecoder, 1.9.173)
        var hwTries = 0            // intentos de volver al de hardware en este canal
        var swCap = false          // ¿quedó en 720p/30 por no conseguir el de hardware? (solo mientras se ve este canal)
        var src: Src? = null       // qué está cargado (para estacionarlo al cambiar de canal, 1.9.184)
        var framed = false         // ¿ya mostró una imagen? (protección del modo túnel, 1.9.185)
        var lastMedia = 0L         // cuándo llegó el último trozo de video o sonido (canal pegado, 1.9.309)
    }
    private class Src(val url: String, val ua: String, val hdr: Map<String, String>, val drm: org.json.JSONObject?, val warm: Boolean, val post: String?, val token: Boolean = false, val sim: SimChannel.Plan? = null)
    private class Standby(val ch: Api.Channel, val b: Built, val src: Src)

    private var main: Built? = null
    // Enlaces de respaldo (09-11): `cur` es el enlace que suena de `playing` (el principal o un respaldo, índice `alt`)
    private var cur: Api.Channel? = null
    private var alt = 0
    private var everReady = false // ¿el enlace actual ya llegó a verse? (si no, falló al arrancar: respaldo enseguida)

    // Canal muerto (1.9.181, pedido del usuario 17-11: «tarda en aparecer… si un canal está muerto y sin respaldo debe
    // ser claro que no funciona»): si un enlace normal (no Mega ni page:) no llega a verse en DEAD_MS, se da por caído:
    // se pasa al respaldo si hay y, si no, sale el aviso. Antes un servidor que no contestaba podía tener la pantalla
    // de carga más de un minuto (15 s de conexión por intento, varios intentos). 0 peticiones (al contrario: corta antes).
    private val deadWatch: Runnable = Runnable {
        val base = playing ?: return@Runnable
        val c = cur ?: return@Runnable
        if (everReady || isFinishing || Mega.isMega(c.url) || LiveResolve.isPage(c.url)) return@Runnable
        // Con la app atrás no se declara caído (nadie lo ve; al volver se recarga o sigue): se espera otro plazo
        if (stoppedAt > 0) { ui.postDelayed(deadWatch, DEAD_MS); return@Runnable }
        if (main?.p?.playbackState == Player.STATE_READY) return@Runnable
        if (!NetWatch.online(this)) { waitOffline(); return@Runnable } // sin internet no está caído (1.9.197)
        downSnap = main?.let { snapshot(it) } // el estado de verdad, antes de detenerlo (08-12)
        main?.p?.stop()
        if (failover()) { downSnap = null; return@Runnable }
        LiveFallback.forget(this, base)
        downWhy = "sin imagen en 20 s"
        showDown(base)
    }

    // Modo túnel sin imagen (1.9.185): el canal suena con túnel pero en 5 s no mostró ninguna imagen → sin túnel para
    // ese canal (se recuerda) y se reabre la imagen al momento
    private val tunnelWatch = Runnable {
        val m = main ?: return@Runnable
        if (m.framed || !Tunnel.active(m.p) || m.p.playbackState != Player.STATE_READY) return@Runnable
        if (!m.p.currentTracks.containsType(C.TRACK_TYPE_VIDEO)) return@Runnable // radio: sin imagen es normal
        m.src?.url?.let { Tunnel.failed(this, it) }
        Tunnel.setFor(m.p, false)
    }

    // Pasa al siguiente enlace del canal que suena; false si no quedan
    private fun failover(): Boolean {
        val base = playing ?: return false
        LiveFallback.next(base, alt) ?: return false
        // 08-12: reporte de por qué se dejó este enlace (los canales de GTD caían a respaldos que también fallaban)
        main?.let { m -> if (!everReady) reportStart(base, m, "paso a respaldo" + (lastErr?.let { ": " + it.errorCodeName } ?: "")) }
        dropStandby(); ui.removeCallbacks(zapPreRun)
        play(base, altIdx = alt + 1)
        return true
    }
    private var keyStart: LiveKeyStart? = null
    private var warmFor: Int? = null // canal que empezó con una sesión precargada (LiveWarm)
    private var standby: Standby? = null
    private var standbyJob: kotlinx.coroutines.Job? = null

    // ---------- Vista previa en el recuadro de arriba de la guía (pedido del usuario, 09-11) ----------
    // Si el foco se queda 7 s (1.9.122, elegido por el usuario; antes 1,5 y 3 s, muy poco) en un canal que no suena, la RESERVA (que ya lo tiene preparado) muestra su imagen en el
    // recuadro de arriba: chica, SIN sonido (sin decodificador de audio) y en la calidad MÁS BAJA del canal. Aparece con
    // un fundido cuando llega la primera imagen y se va al mover el foco o cerrar la guía. Si la TV no puede abrir un 2.º
    // video, la reserva falla en silencio y queda la imagen de siempre (el canal que suena no se toca). Al apretar OK en
    // ese canal ya está andando y pasa a pantalla completa. Consumo: solo mientras se mira la vista previa, la calidad
    // más baja del canal (~0,3–0,8 Mb/s); 0 Worker/D1/cuentas.
    private lateinit var heroPreview: android.view.TextureView
    private var previewing: Standby? = null
    private var previewListener: Player.Listener? = null
    private var previewFor: Int? = null
    private var previewSince = 0L
    private val DEAD_MS = 20_000L // un enlace normal que no se ve en este tiempo se da por caído (1.9.181)
    // Audio del canal caído (1.9.307, pedido del usuario: «debe aparecer si me quedo mucho tiempo en el canal, y repetirse
    // pero cada vez espera más tiempo»): la 1.ª vez a los 20 s de seguir en el canal caído y después cada vez el doble
    // (40 s, 80 s, 2 min 40 s…) hasta 5 min entre una y otra. Antes: al instante y cada 30 s
    private val DOWN_SOUND_FIRST_MS = 20_000L
    private val DOWN_SOUND_MAX_MS = 300_000L
    private var downWait = DOWN_SOUND_FIRST_MS
    private val PREVIEW_DELAY_MS = 7000L // cuánto tiene que quedarse el foco en un canal para ver la vista previa
    private val previewRun = object : Runnable {
        override fun run() {
            val id = previewFor ?: return
            if (isFinishing || guide.visibility != View.VISIBLE || playing?.id == id) return
            val sb = standby
            if (sb != null && sb.ch.id == id) { startPreview(sb); return }
            // la reserva todavía se está armando (p. ej. el token de Mega): se espera un poco más
            if (SystemClock.elapsedRealtime() - previewSince < PREVIEW_DELAY_MS + 8_000) ui.postDelayed(this, 250)
        }
    }

    private val lightOn get() = LiveLight.isOn(this)
    private fun previewLater(ch: Api.Channel?) {
        hidePreview()
        ui.removeCallbacks(previewRun)
        previewFor = ch?.id
        if (ch == null || ch.id == playing?.id || !LiveDrm.canPreload(ch.drm) || guide.visibility != View.VISIBLE) return
        if (lightOn) return // modo liviano (TV lenta): sin vista previa, que es un 2.º video (1.9.170)
        previewSince = SystemClock.elapsedRealtime()
        ui.postDelayed(previewRun, PREVIEW_DELAY_MS)
    }

    // Calidad para cada uso: normal (principal), reserva (sin imagen ni sonido) y vista previa (imagen chica, sin sonido)
    private fun paramsNormal(p: ExoPlayer) = LiveLight.cap(this, p.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
        .clearVideoSizeConstraints().setMinVideoSize(854, 480).setForceLowestBitrate(false)).build()
    private fun paramsStandby(p: ExoPlayer) = p.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
        .clearVideoSizeConstraints().setMinVideoSize(854, 480).setForceLowestBitrate(false).build()
    private fun paramsPreview(p: ExoPlayer) = p.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
        .clearVideoSizeConstraints().setMinVideoSize(0, 0).setForceLowestBitrate(true).build()

    private fun startPreview(sb: Standby) {
        if (previewing === sb) return
        hidePreview()
        val p = sb.b.p
        previewing = sb
        sb.b.gate.limitUs = 6_000_000L
        p.trackSelectionParameters = paramsPreview(p)
        p.volume = 0f
        p.setVideoTextureView(heroPreview)
        heroPreview.alpha = 0f; heroPreview.visibility = View.VISIBLE
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (previewing !== sb) return
                heroPreview.animate().cancel(); heroPreview.animate().alpha(1f).setDuration(250).start()
            }
        }
        previewListener = l
        p.addListener(l)
        if (p.isCurrentMediaItemLive) p.seekToDefaultPosition()
        p.playWhenReady = true
    }

    // Quita la vista previa: vuelve la imagen y la reserva queda como antes (sin imagen ni sonido, detenida)
    private fun hidePreview() {
        val sb = previewing ?: run { heroPreview.visibility = View.GONE; heroPreview.alpha = 0f; return }
        previewing = null
        heroPreview.animate().cancel(); heroPreview.alpha = 0f; heroPreview.visibility = View.GONE
        val p = sb.b.p
        previewListener?.let { p.removeListener(it) }; previewListener = null
        if (standby === sb) {
            p.playWhenReady = false
            p.clearVideoTextureView(heroPreview)
            p.trackSelectionParameters = paramsStandby(p)
            sb.b.gate.limitUs = 2_000_000L
        }
    }

    // ---------- Sin reconexiones (11-12, pedido del usuario: «los canales se pegan, pasan a negro y se reconectan todo
    // el tiempo sin estar pegados… quitarle todas las reconexiones, que solo reconecte cuando se va el internet y
    // vuelve») ----------
    // Se quitaron los vigilantes que cerraban y volvían a abrir el canal o su imagen por su cuenta: el rescate del
    // arranque (reproductor nuevo cada 4–9 s, 08-12), «imagen pegada» (apagaba y prendía la imagen: pantalla negra, hasta
    // 3 veces por minuto, 1.9.185), «canal pegado» (reabría el canal, 1.9.306), el reintento del decodificador por hardware
    // (1.9.173) y las reaperturas por error (reintentos de la pantalla, cifrado, 404 al partir, servidor ocupado). El
    // canal ahora solo se vuelve a abrir cuando se va internet y vuelve (`netBack`). Un corte de la señal lo aguanta el
    // propio reproductor (sigue pidiendo lo que falta sin rearmar nada, LiveErrorPolicy) y, si de verdad no vuelve, pasa
    // al respaldo o sale el aviso de canal caído. 0 peticiones (menos: ya no se reabren canales por su cuenta).

    // Canal nuevo en este reproductor: se vuelve a la calidad normal si el anterior quedó en 720p por software
    private fun newChannelDecoder(b: Built) {
        if (b.swCap) { b.swCap = false; if (main === b) b.p.trackSelectionParameters = paramsNormal(b.p) }
    }

    // Cuando el canal ya se ve con el decodificador por software teniendo la TV uno por hardware: ya no se cierra y se
    // vuelve a abrir la imagen para pedir el de hardware (era un parpadeo negro); se queda liviano (720p, 30 imágenes por
    // segundo) mientras se ve este canal
    private fun checkDecoder(b: Built) {
        if (main !== b || !onSoftware(b) || b.swCap) return
        b.swCap = true
        b.p.trackSelectionParameters = b.p.trackSelectionParameters.buildUpon().setMaxVideoSize(1280, 720).setMaxVideoFrameRate(30).build()
    }

    private fun onSoftware(b: Built): Boolean {
        val name = b.dec ?: return false
        val mime = b.p.videoFormat?.sampleMimeType ?: return false
        return LiveDecoder.isSoftware(name, mime) && LiveDecoder.hasHardware(mime)
    }

    // Pausa larga (1.9.310, el usuario: «cuando pause un en vivo que siga pudiendo ver en diferido sin saltar a en vivo»):
    // con el canal en pausa o atrasado, LiveRewind conserva la lista desde ese punto y sigue bajando los trozos nuevos al
    // disco (hasta 30 min de atraso). En el vivo, nada de eso (el retroceso sigue siendo 1,5 min).
    private val holdWin = androidx.media3.common.Timeline.Window()
    private fun holdCheck(b: Built) {
        val p = b.p
        if (b.src?.sim != null || stoppedAt > 0 || p.currentTimeline.isEmpty || !p.isCurrentMediaItemLive) { LiveRewind.holding = false; return }
        p.currentTimeline.getWindow(p.currentMediaItemIndex, holdWin)
        val behind = if (holdWin.defaultPositionMs == C.TIME_UNSET) 0L else (holdWin.defaultPositionMs - p.currentPosition).coerceAtLeast(0)
        LiveRewind.holdMs = behind
        // Reproduciendo y ya al día con el vivo: deja de contar como diferido voluntario (si retrocedió y dejó correr)
        if (tsUser && p.playWhenReady && behind < 5_000L) tsUser = false
        // Solo se conserva la ventana de diferido si el atraso es VOLUNTARIO (pausa, o retroceso con tsUser). Un atraso por
        // buffering (tsUser=false, reproduciendo) ya no la conserva: así no queda «atrasado» solo (04-12, pedido del usuario)
        LiveRewind.holding = !p.playWhenReady || (tsUser && behind > 8_000L)
    }

    // Cada segundo, con la pantalla a la vista: solo lo de pausar y retroceder (ya no revisa si el canal «está pegado»)
    private val freezeWatch: Runnable = object : Runnable {
        override fun run() {
            ui.postDelayed(this, 1000)
            val b = main ?: run { LiveRewind.holding = false; return }
            holdCheck(b)
        }
    }

    private fun buildPlayer(): Built {
        // Anota los saltos (1.9.163) y, desde el 08-12, cuándo llega VIDEO de la red (vigilante de arranque). Las listas
        // (m3u8/mpd) no cuentan: en vivo se renuevan cada pocos segundos aunque el trozo de video esté trabado
        val rx = Rx()
        val red = LiveRedirect.listener
        val tl = object : androidx.media3.datasource.TransferListener {
            override fun onTransferInitializing(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean) = red.onTransferInitializing(s, d, n)
            override fun onTransferStart(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean) {
                rx.any = SystemClock.elapsedRealtime()
                if (!Rx.isList(s, d)) { rx.media.add(s); rx.at = rx.any }
                red.onTransferStart(s, d, n)
            }
            override fun onBytesTransferred(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean, b: Int) {
                if (s in rx.media) rx.at = SystemClock.elapsedRealtime()
                red.onBytesTransferred(s, d, n, b)
            }
            override fun onTransferEnd(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean) { rx.media.remove(s); red.onTransferEnd(s, d, n) }
        }
        val policy = LiveErrorPolicy()
        // 08-12 (causa de fondo de los canales que se quedaban cargando): HTTP/1.1 con conexiones propias de En vivo
        // (Net.liveClient) y, mientras el canal aún no se ve, un pedido que pasa 5 s sin recibir nada se deja (antes
        // 20 s) y el reintento va por una conexión nueva
        val http = OkDataSource.Factory().setTransferListener(tl).setLive()
            .setUserAgent(UA).setAllowCrossProtocolRedirects(true)
            // 10-12 (el usuario: «en la TV de Entel los canales pasan a negro y quedan ahí; a veces vuelve un poco y pasa a
            // negro de nuevo»; reportes «vivo-pegado» del SDMC: en canales de GTD y de mdstrm el video dejó de llegar más de
            // 12 s y lo guardado se acabó): ya visto el canal, un pedido que pasa 8 s sin recibir NADA se deja y se repite
            // por una conexión nueva (antes se esperaba 20 s, más de lo que dura lo guardado en vivo). Lento pero llegando
            // no cuenta: el tiempo es entre bytes
            // 11-12 (el usuario: «el canal se sigue pegando»): conectar con el servidor, 5 s como máximo (antes 15). En la TV
            // box de Entel la 1.ª lista de GTD tardó 13–16 s (= 15 s esperando una conexión que nunca contestó + 1 s del
            // reintento): una conexión nueva sí contesta, así que se deja antes y el reproductor la pide de nuevo. Una
            // conexión normal tarda menos de 1 s (lo seguro del sitio va aparte, con el tiempo de lectura)
            .setConnectTimeoutMs(5000).setReadTimeoutMs(8000)
            .setQuickReadMs(5000) { policy.startup }
        // Arrancar antes: mostrar la imagen con ~1 s guardado (antes 2,5 s), sin achicar el búfer que
        // protege de los cortes (min/máx se quedan grandes: el usuario rechazó achicarlo en la 1.9.26).
        // En reserva se frena a ~4 s (gate); al pasar a principal vuelve al búfer grande de siempre
        val gate = GatedLoadControl(50000, 50000, 1000, 2000)
        val gain = LiveGain() // volumen del canal (09-11)
        val p = ExoPlayer.Builder(this, LiveRenderersFactory(this, gain))
            .experimentalSetDynamicSchedulingEnabled(true) // 1.9.182: el motor solo despierta cuando tiene algo que hacer
            // Retroceder lo ya visto en cualquier canal HLS (1.9.305): los HLS van por LiveRewind (lista con lo ya visto delante y
            // trozos guardados en el disco); lo demás como siempre
            .setMediaSourceFactory(SimMaster.wrap(LiveMaster.wrap(LiveHead.wrap(http)), SimMaster.files(UA, http, tl)).let { up ->
                LiveRewind.SourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(up), LiveRewind.hlsFactory(this, up) { policy.startup })
                    .setLoadErrorHandlingPolicy(policy).setDrmSessionManagerProvider(LiveDrm.provider(http))
            })
            .setLoadControl(gate)
            // Estimación inicial baja: el reproductor arranca en una calidad baja (se ve enseguida) y SUBE SOLO a la
            // mejor a medida que mide la conexión (ABR), entre segmentos y SIN PAUSA. Sin forzar la calidad a mano
            // (forzarla a mitad vaciaba el búfer y hacía las micro pausas al subir, 1.9.72)
            .setBandwidthMeter(LiveBandwidth.get(this)) // una sola medición para todos, recordada en el equipo (1.9.163)
            // Menos cambios de calidad (1.9.185, «canales con parpadeos negros y que se pegan»): cada cambio de
            // resolución reinicia el chip de video y en muchas TV eso es un parpadeo negro o un pegón. Sube como antes
            // (10 s estables), pero solo BAJA si le quedan menos de 8 s de video (antes bajaba con 25 s guardados
            // ante cualquier titubeo de internet y después volvía a subir: ida y vuelta = 2 parpadeos)
            .setTrackSelector(androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this,
                androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.Factory(10_000, 8_000, 25_000, 0.75f)))
            .build()
        val ks = LiveKeyStart(p) // empezar en la primera imagen completa (1.9.94)
        // Subtítulos apagados. Calidad: la elige el reproductor (ABR) pero NUNCA por debajo de 480p (pedido del
        // usuario, 1.9.73): arranca en 480p y sube. Ajuste fijo desde el inicio (no se cambia a mitad: sin pausas)
        // Modo liviano para TV lentas (1.9.170): tope de 720p y 30 imágenes por segundo (ver LiveLight)
        p.trackSelectionParameters = LiveLight.cap(this, p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setMinVideoSize(854, 480))
            .build()
        // TV que no da abasto (bota muchas imágenes): pasa a modo liviano en ese momento y queda recordado (1.9.170)
        p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoInputFormatChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, format: androidx.media3.common.Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                if (main?.p === p) LiveMonitor.qualityChanges++ // monitor: cada cambio de resolución
            }
            override fun onVideoDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                val b = main?.takeIf { it.p === p } ?: standby?.b?.takeIf { it.p === p } ?: spare?.takeIf { it.p === p } ?: return
                b.dec = decoderName
                if (main?.p === p) { LiveMonitor.mark("deco"); LiveMonitor.mark("decoMs", initializationDurationMs) }
            }
            // 1.9.278: cuándo llegan la 1.ª lista y el 1.er trozo de video del canal que se está poniendo
            override fun onLoadCompleted(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, info: androidx.media3.exoplayer.source.LoadEventInfo, data: androidx.media3.exoplayer.source.MediaLoadData) {
                if (data.dataType == C.DATA_TYPE_MEDIA) main?.takeIf { it.p === p }?.lastMedia = SystemClock.elapsedRealtime()
                if (main?.p !== p) return
                if (data.dataType == C.DATA_TYPE_MANIFEST) { LiveMonitor.mark("lista"); LiveMonitor.mark("listaMs", info.loadDurationMs) }
                else if (data.dataType == C.DATA_TYPE_MEDIA && (data.trackType == C.TRACK_TYPE_VIDEO || data.trackType == C.TRACK_TYPE_DEFAULT)) {
                    LiveMonitor.mark("trozo1"); LiveMonitor.mark("trozo1Kb", info.bytesLoaded / 1024); LiveMonitor.mark("trozo1Ms", info.loadDurationMs)
                }
            }
            override fun onDroppedVideoFrames(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (main?.p === p) LiveMonitor.dropped += droppedFrames // monitor de recursos (modo prueba)
                // Con el decodificador por software de paso (chip ocupado un momento) no cuenta como «TV lenta» (1.9.173)
                if (main?.p === p && onSoftware(main!!)) return
                if (main?.p !== p || !LiveLight.onDropped(this@LiveActivity, droppedFrames)) return
                p.trackSelectionParameters = LiveLight.cap(this@LiveActivity, p.trackSelectionParameters.buildUpon()).build()
                hidePreview(); ui.removeCallbacks(previewRun)
            }
        })
        p.addListener(object : Player.Listener {
            // Candado (1.9.188, pedido del usuario: «reproduce el canal en vivo y la película»): con En vivo fuera de la
            // vista (una película, el catálogo, otra app) ningún reproductor de esta pantalla puede sonar, aunque una
            // tarea atrasada (la lista que llega, un reintento, un respaldo) lo vuelva a abrir. Al volver, onStart lo reanuda
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying && stoppedAt > 0) p.playWhenReady = false }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (playWhenReady && stoppedAt > 0) ui.post { if (stoppedAt > 0) p.playWhenReady = false } }
            override fun onPlayerError(error: PlaybackException) {
                // La reserva que falla se suelta en silencio (al elegir el canal se abre como siempre)
                if (main?.p !== p) { if (standby?.b?.p === p) dropStandby(); return }
                // Sin internet (1.9.197): el canal no está caído; se espera y se retoma solo cuando vuelve la conexión
                if (!NetWatch.online(this@LiveActivity)) { waitOffline(); return }
                // Tras un corte largo de la señal el reproductor quedó detrás de lo que guarda el servidor: sigue en el vivo
                // con el mismo reproductor y la misma conexión (no es una reconexión: es lo que hace al volver la señal)
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { keyStart?.arm(); p.seekToDefaultPosition(); p.prepare(); return }
                // 29-12 (reporte «vivo-trabado» de TVN: 66 s pegado pidiendo un trozo que el servidor ya había botado, 404):
                // lo mismo, sigue en el vivo con el mismo reproductor. Hasta 2 veces por minuto; si no, lo de abajo
                if (everReady && cur?.let { !SimChannel.isSim(it.url) } == true && LiveErrorPolicy.goneSegment(error) && goneSkip.take()) {
                    keyStart?.arm(); p.seekToDefaultPosition(); p.prepare(); return
                }
                noteErr(error)
                lastErr = error
                val base = playing
                val ch = cur
                // Lo ÚNICO que se vuelve a pedir sin que se vaya internet: un atajo que la app guardó y que falló antes de
                // que el canal se viera (el salto del redirector, la lista principal recordada o la sesión precargada de un
                // page:). No es una reconexión: es el primer intento de verdad, con la dirección original, 1 vez por enlace
                val rk = base?.let { it.id * 8 + alt }
                if (ch != null && base != null && !everReady && rk != memoRetried && (LiveRedirect.has(ch.url) || LiveMaster.has(ch.url))) {
                    memoRetried = rk; LiveRedirect.forget(ch.url); LiveMaster.forget(ch.url); play(base, fresh = true); return
                }
                if (ch != null && warmFor == ch.id && ch.resolved != null) { warmFor = null; LiveMaster.forget(ch.resolved); start(main!!, Src(ch.resolved, LiveResolve.UA, LiveResolve.headers(LiveResolve.pageOf(ch.url)), null, false, null)); return }
                // Servidor que rechazó la conexión mientras otra transmisión de la app estaba ahí (1.9.401): se anota como
                // «de una transmisión a la vez» para no volver a abrir dos ahí (sin reabrir nada ahora)
                val su = main?.src?.url ?: ch?.url
                if (!everReady && ch != null && refused(error) && auxOn(su) && LiveHosts.learn(su)) LiveMonitor.bump("soloAprendido")
                // Mega / page: el enlace lleva un permiso que vence (token): se saca uno nuevo (solo ante un error de verdad)
                val special = ch != null && (Mega.isMega(ch.url) || LiveResolve.isPage(ch.url))
                if (base != null && special && megaRetry()) { play(base, fresh = true); return }
                // 11-12 (pedido del usuario: «quitarle todas las reconexiones»): ya no se reabre el mismo enlace (antes hasta
                // 2 veces por minuto, también con el canal ya visto, más las reaperturas por cifrado, por un 404 al partir y
                // por servidor ocupado). El reproductor ya insistió por su cuenta (LiveErrorPolicy): el siguiente enlace del
                // canal o, si no hay, el aviso de canal caído. Si fue por internet, vuelve solo al regresar la conexión
                // 25-12: con la memoria de la app llena la culpa no es del enlace: se suelta lo que sobra y se reabre el mismo
                val fault = LiveErrorPolicy.appFault(error)
                val seen = everReady
                if (!(fault && seen) && failover()) return
                if (base != null && seen && seenRetry()) {
                    reportReopen(base, error)
                    if (fault) { LivePreheat.stop(); memFree() }
                    ui.post { if (playing === base && !isFinishing) { play(base, fresh = special); ui.removeCallbacks(deadWatch); ui.postDelayed(deadWatch, DEAD_MS) } }
                    return
                }
                if (fault && seen && failover()) return
                base?.let { LiveFallback.forget(this@LiveActivity, it) }
                showDown(playing) // aviso claro de canal caído (1.9.180), sin abrir la guía
            }
            override fun onRenderedFirstFrame() { (main?.takeIf { it.p === p } ?: standby?.b?.takeIf { it.p === p })?.framed = true; if (main?.p === p) { reportZap(LiveMonitor.firstFrame()); dev.tvchile.app.CpuWatch.mark("canal visto"); hideLoadCard(); startedSoon(); checkDecoder(main!!) } }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) policy.startup = false // ya se ve: el reproductor aguanta solo los cortes (LiveErrorPolicy)
                if (main?.p !== p) return
                // Canal simulado: se acabó la lista → se vuelve a calcular qué va ahora (siguiente capítulo, al segundo)
                // (si terminó recién partido —el video dura un poco menos que lo anotado— se espera 2 s: sin vueltas seguidas)
                if (state == Player.STATE_ENDED && SimChannel.isSim(cur?.url)) {
                    val base0 = playing ?: return
                    // Si se venía atrasado (pausa, retroceso o un capítulo anterior), se sigue igual de atrasado (1.9.300)
                    simShiftNext = main?.src?.sim?.let { pl -> SimChannel.now() - (pl.contentStart + pl.items.sumOf { it.dur }) }?.takeIf { it > 5000 } ?: 0L
                    val wait = if (SystemClock.elapsedRealtime() - simStartedAt < 5000) 2000L else 0L
                    ui.postDelayed({ if (playing === base0 && !isFinishing && main?.p?.playbackState == Player.STATE_ENDED) play(base0, fresh = true) }, wait)
                    return
                }
                // 11-12: un pegón con el canal ya visto se mide (reporte «vivo-trabado»); no se hace nada más
                main?.let { m ->
                    if (state == Player.STATE_BUFFERING && everReady && m.framed && stoppedAt == 0L && rebufAt == 0L) rebufStart(m)
                    else if (state == Player.STATE_READY && rebufAt > 0) rebufEnd(m, "siguió solo")
                }
                if (state == Player.STATE_READY) {
                    ui.removeCallbacks(deadWatch)
                    main?.let { m -> if (Tunnel.active(m.p) && !m.framed) { ui.removeCallbacks(tunnelWatch); ui.postDelayed(tunnelWatch, 5000) } }
                    if (loadFor != null) { ui.removeCallbacks(loadFallback); ui.postDelayed(loadFallback, 2500) }
                    // Enlaces de respaldo: este funcionó (si es un respaldo, se recuerda 3 h para entrar directo a él)
                    if (!everReady) { everReady = true; val b0 = playing; val c0 = cur; if (b0 != null && c0 != null) LiveFallback.worked(this@LiveActivity, b0, alt, c0.url) }
                    findViewById<View>(R.id.liveStatus).visibility = View.GONE
                    zapPreloadLater() // zapping: el canal siguiente a la reserva, cuando este ya se ve
                    // page: reprodujo bien un enlace que saqué yo → lo guardo en el servidor para todos (REGLA 1: 1 vez)
                    pagePost?.let { (id, m) -> pagePost = null; lifecycleScope.launch { Api.saveResolved(id, m) } }
                }
            }
        })
        return Built(p, http, ks, gate, policy, gain, rx)
    }

    private val player: ExoPlayer? get() = main?.p

    private fun ensurePlayer(): Built = main ?: (spare?.also { spare = null; it.p.trackSelectionParameters = paramsNormal(it.p) } ?: buildPlayer()).also { b -> setMain(b) }

    // ---------- Canal anterior estacionado (1.9.184, pedido del usuario 17-11: «en Mega 2, si voy al canal de arriba o
    // al de abajo y vuelvo de inmediato, que cargue al instante») ----------
    // Al cambiar de canal, el que se deja no se suelta: queda 60 s SIN imagen ni sonido (como la reserva: solo listas y
    // conexión al día, sin decodificadores) y si se vuelve a él sale casi al instante, sin sacar otra vez el enlace de
    // Mega ni bajar sus listas. Vale para todos los canales. Pasado el minuto se suelta solo (o al salir de la app).
    // Consumo: 0 API; mientras está estacionado, la lista del canal al día (como la reserva).
    private val PREV_MS = 60_000L
    private var prev: Standby? = null
    private val prevExpire = Runnable { dropPrev() }
    private fun dropPrev() {
        ui.removeCallbacks(prevExpire)
        prev?.b?.let { recycle(it) }
        prev = null
    }
    // ---------- Servidores de una transmisión a la vez (1.9.401, LiveHosts) ----------
    private var memoRetried: Int? = null // 1.9.404: enlace al que ya se le olvidó el salto o la lista recordada (1 vez)
    /** 1.9.404: el error queda en el reporte «llamadas» (código, HTTP y servidor), para ver qué falló en cada intento. */
    private fun noteErr(e: PlaybackException) {
        if (startLogUrl == null) return
        var t: Throwable? = e.cause; var n = 0; var http = ""
        while (t != null && n++ < 8) {
            if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                http = " ${t.responseCode} ${runCatching { android.net.Uri.parse(t.dataSpec.uri.toString()).let { it.host + it.path?.takeLast(40) } }.getOrNull()}"; break
            }
            t = t.cause
        }
        startCalls.addLast("${SystemClock.elapsedRealtime() - startLogAt}ms error ${e.errorCodeName}$http ${(e.cause?.message ?: "").take(80)}")
        while (startCalls.size > 12) startCalls.removeFirst()
    }
    /** ¿Hay otra transmisión de la app (estacionado, reserva, precarga) en el servidor de [url]? */
    private fun auxOn(url: String?): Boolean =
        LiveHosts.sameHost(prev?.src?.url, url) || LiveHosts.sameHost(standby?.src?.url, url) || LivePreheat.onHost(url)
    /** Suelta todo lo de la app que no es el canal que suena y está en el servidor de [url]. */
    private fun dropHost(url: String?) {
        if (LiveHosts.sameHost(prev?.src?.url, url)) dropPrev()
        if (LiveHosts.sameHost(standby?.src?.url, url) || LiveHosts.sameHost(standby?.ch?.url, url)) dropStandby()
        LivePreheat.dropHost(url)
    }
    /** El servidor rechazó la conexión, la cortó, no respondió o dijo 403/429/503 (no «no existe»). */
    private fun refused(e: PlaybackException): Boolean {
        // 1.9.406: un certificado que el equipo no reconoce no es «servidor ocupado» (era la raíz nueva de Sectigo de GTD:
        // ver ExtraTrust); no se aprende como servidor de una transmisión
        if (generateSequence(e as Throwable) { it.cause }.take(8).any { it is java.security.cert.CertPathValidatorException }) return false
        if (e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) return true
        var t: Throwable? = e.cause; var n = 0
        while (t != null && n++ < 8) {
            if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) return t.responseCode in setOf(403, 429, 503)
            t = t.cause
        }
        return false
    }

    /** Estaciona [m] (el reproductor del canal [c] que se deja); false si no corresponde (no llegó a verse). */
    private fun park(m: Built, c: Api.Channel?, wasReady: Boolean): Boolean {
        val s = m.src ?: return false
        if (c == null || !wasReady || isFinishing || s.sim != null) return false // simulado: al volver se recalcula
        if (LiveHosts.solo(s.url)) return false // 1.9.401: servidor de una transmisión a la vez (GTD): no se deja abierto
        dropPrev()
        try {
            // 16-12 (reporte de trabas de la TV box de Entel: 1 s del hilo de la pantalla esperando al cambiar de canal):
            // la imagen se le quita a este reproductor ANTES de que suelte sus decodificadores. Antes se le quitaba después
            // (al poner el nuevo en la vista) y la pantalla esperaba a que terminara de soltarlos (en esa TV, lento)
            if (video.player === m.p) video.player = null
            m.p.playWhenReady = false; m.p.volume = 0f
            m.p.trackSelectionParameters = paramsStandby(m.p) // sin imagen ni sonido: suelta sus decodificadores
            m.gate.limitUs = 2_000_000L; m.gate.limited = true
        } catch (_: Exception) { return false }
        prev = Standby(c, m, s)
        ui.postDelayed(prevExpire, PREV_MS)
        return true
    }

    private fun setMain(b: Built) {
        b.gate.limited = false
        b.p.volume = 1f
        b.gain.setChannel(playing?.volume ?: 100) // volumen del canal que va a sonar (el de /tv)
        main = b; keyStart = b.ks
        video.player = b.p
        lowRes(guide.visibility == View.VISIBLE)
    }

    // ¿Qué reproducir de este canal? (dirección, agente, cabeceras, DRM). Mega y page: se sacan en el equipo
    private suspend fun source(ch: Api.Channel, fresh: Boolean): Src? {
        // Canal simulado 24/7 (sim:<nombre>, 29-11): el capítulo que va según el reloj, desde su segundo, y los siguientes
        if (SimChannel.isSim(ch.url)) {
            val pl = SimChannel.plan(this, ch.url, simShiftNext) ?: return null
            return Src(pl.urls[0], pl.ua ?: UA, pl.headers, null, false, null, sim = pl)
        }
        if (LiveResolve.isPage(ch.url) && !fresh && ch.resolved != null) {
            // page: ya hay un m3u8 guardado por otra app (para TODOS): se usa al instante, sin extraer nada.
            // Si la sesión del canal ya se abrió por adelantado (LiveWarm, 1.9.96), se entra directo a la lista real
            LiveResolve.remember(this, LiveResolve.pageOf(ch.url), ch.resolved)
            val hdr = LiveResolve.headers(LiveResolve.pageOf(ch.url))
            LiveWarm.warm(ch.resolved, LiveResolve.UA, hdr)
            val u = LiveWarm.take(ch.resolved)
            return Src(u ?: ch.resolved, LiveResolve.UA, hdr, null, u != null, null)
        }
        if (Mega.isMega(ch.url)) {
            val u = Mega.resolve(this, Mega.idOf(ch.url), fresh) ?: return null
            return Src(u, Mega.UA, Mega.headers(), null, false, null, token = true)
        }
        if (LiveResolve.isPage(ch.url)) {
            val u = LiveResolve.resolve(this, LiveResolve.pageOf(ch.url), fresh) ?: return null
            // lo saqué yo en el equipo; cuando confirme que reproduce, lo guardo en el servidor para todos
            return Src(u, LiveResolve.UA, LiveResolve.headers(LiveResolve.pageOf(ch.url)), null, false, u)
        }
        return Src(LiveRedirect.use(ch.url) ?: ch.url, ch.userAgent() ?: UA, ch.extraHeaders(), ch.drm, false, null)
    }

    /** Mega o page: que se puede abrir ya, sin sacar ni esperar nada; o null. */
    private fun instantSrc(ch: Api.Channel): Src? {
        if (Mega.isMega(ch.url)) return Mega.instant(this, Mega.idOf(ch.url))?.let { Src(it, Mega.UA, Mega.headers(), null, false, null, token = true) }
        val r = ch.resolved ?: return null
        // page: solo si su lista ya está bajada (si no, LiveWarm la abre, con pedido doble si tarda)
        if (!LiveResolve.isPage(ch.url) || !(LiveMaster.has(r) || LiveHead.hasList(r))) return null
        return Src(r, LiveResolve.UA, LiveResolve.headers(LiveResolve.pageOf(ch.url)), null, false, null)
    }
    private fun megaKeep() = Mega.prefetchAll(this, all.filter { Mega.isMega(it.url) }.map { Mega.idOf(it.url) })

    // `base` es el canal de la lista; `altIdx`, qué enlace usar (0 = principal, 1.. = respaldos). Sin `altIdx`: si es el
    // mismo canal (reintento) sigue con el mismo enlace; si no, el respaldo que funcionó hace poco o el principal
    private fun play(base: Api.Channel, fresh: Boolean = false, altIdx: Int? = null) {
        // 29-12 (3 cierres de la app: «You cannot start a load for a destroyed activity»): la lista que llega de internet o
        // un reproductor que falla al soltarse no pueden abrir un canal en una pantalla que ya se cerró
        if (isFinishing || isDestroyed) return
        val again = playing === base
        if (!again) { simShiftNext = 0L; ts.reset(); tsUser = false } // pausar y retroceder: otro canal parte en el vivo (1.9.300)
        val leaving = if (again) null else cur // el enlace que sonaba (para estacionarlo, 1.9.184)
        // 08-12: se deja un canal que todavía estaba cargando (más de 3 s): se reporta en qué estado quedó
        if (!again) { val m0 = main; val p0 = playing
            if (m0 != null && p0 != null && !everReady && !m0.framed && m0.src != null && armAt > 0 && SystemClock.elapsedRealtime() - armAt > 3000)
                reportStart(p0, m0, "dejado cargando")
            // El vigilante del canal anterior se apaga aquí (08-12: seguía corriendo y rescataba el canal nuevo por error)
            armAt = 0L }
        val leavingReady = everReady
        // Reintento del mismo enlace: el plazo sigue corriendo (no vuelve a empezar); canal o enlace nuevo: plazo nuevo
        if (!again || altIdx != null) ui.removeCallbacks(deadWatch)
        if (!again) { lastErr = null; downWhy = ""; memoRetried = null; rebufEnd(main, "cambió de canal") }
        playing = base
        if (!again && loadFor != base.id) showLoadCard(base) // pantalla de carga (no en los reintentos del mismo canal)
        if (!again || altIdx != null) megaRetries.clear()
        alt = altIdx ?: if (again) alt else LiveFallback.pick(this, base).first
        val ch = base.variants().getOrElse(alt) { alt = 0; base } // el enlace que se va a reproducir (mismo id y nombre)
        cur = ch
        LiveFallback.setActive(base, ch, alt) // la guía sigue al enlace que suena
        // 1.9.401: canal de un servidor de una transmisión a la vez (GTD): antes de abrirlo se suelta todo lo demás que
        // esté en ese servidor (como el celular, que abre el canal con un solo reproductor)
        if (LiveHosts.solo(ch.url)) dropHost(ch.url)
        everReady = false
        // 1.9.287: lo que se recuerda del canal va en UNA sola escritura del archivo de ajustes (antes 2–3 por cambio de canal)
        val ed = prefs.edit().putInt("lastId", base.id).putString("lastCh", Api.channelJson(base))
        rememberRecent(base, ed)
        warmZap(base)
        findViewById<View>(R.id.liveStatus).visibility = View.GONE
        megaJob?.cancel(); megaJob = null
        pagePost = null
        warmFor = null
        // Para precargar la sesión al volver a abrir En vivo: solo si el último canal es page: (LiveWarm)
        if (LiveResolve.isPage(ch.url)) ed.putString("warmPage", LiveResolve.pageOf(ch.url)).putString("pageLast", LiveResolve.pageOf(ch.url))
        else ed.remove("warmPage")
        if (Mega.isMega(ch.url)) ed.putString("megaLast", Mega.idOf(ch.url))
        ed.apply()
        // ¿Es el canal recién dejado (estacionado)? Pasa por el mismo camino que la reserva: sale casi al instante
        prev?.let { pv -> if (!fresh && Api.samePlayback(pv.ch, ch) && standby?.ch?.let { Api.samePlayback(it, ch) } != true) {
            ui.removeCallbacks(prevExpire); prev = null; dropStandby(); standby = pv
        } }
        // ¿Ya estaba cargando en la reserva? Pasa a ser el principal: sale casi al instante
        val sb = standby
        if (!fresh && sb != null && Api.samePlayback(sb.ch, ch)) {
            standby = null; standbyJob = null
            LiveMonitor.started("reserva", ch.name) // monitor: el canal sale de la reserva
            // Si se estaba viendo en el recuadro de arriba, ya va andando: se le saca de ahí y pasa a pantalla completa
            val wasPreview = previewing === sb
            if (wasPreview) {
                previewing = null; previewListener?.let { sb.b.p.removeListener(it) }; previewListener = null
                sb.b.p.clearVideoTextureView(heroPreview)
                heroPreview.animate().cancel(); heroPreview.alpha = 0f; heroPreview.visibility = View.GONE
            }
            sb.b.gate.limitUs = 2_000_000L
            val old = main
            // El anterior queda estacionado 60 s (1.9.184) o, si no corresponde, se suelta; primero suelta su
            // decodificador de video y después se activa la imagen del nuevo
            val parked = old != null && park(old, leaving, leavingReady)
            if (!parked) old?.p?.release()
            setMain(sb.b)
            val np = sb.b.p
            if (parked && !wasPreview) {
                // Sonido ya; imagen un instante después, cuando el estacionado ya soltó su decodificador (muchas TV tienen uno)
                np.trackSelectionParameters = paramsNormal(np).buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
                ui.postDelayed({ if (main === sb.b && !isFinishing) { np.trackSelectionParameters = paramsNormal(np); newChannelDecoder(sb.b) } }, 150)
            } else np.trackSelectionParameters = paramsNormal(np) // imagen y sonido, calidad normal (como cualquier canal)
            newChannelDecoder(sb.b) // al activar la imagen abre su decodificador (o sigue el de la vista previa)
            if (wasPreview) ui.postDelayed({ main?.let { if (it === sb.b) checkDecoder(it) } }, 300)
            // Al vivo: la lista del canal ya está bajada y la conexión abierta, así que solo falta el trozo de video
            // (si venía de la vista previa ya está en el vivo y andando: no se salta)
            if (np.isCurrentMediaItemLive && !wasPreview) np.seekToDefaultPosition()
            sb.b.ks.arm()
            np.playWhenReady = true
            armStartWatch() // solo anota cuándo empezó (para el reporte de un canal que se deja cargando)
            warmFor = if (sb.src.warm) ch.id else null
            pagePost = if (alt == 0) sb.src.post?.let { ch.id to it } else null // un respaldo page: no pisa el guardado del principal
            zapPreloadLater(1500) // zapping: ya se carga el próximo (por si no llega el aviso de "listo")
            if (np.playbackState != Player.STATE_READY) ui.postDelayed(deadWatch, DEAD_MS) // la reserva aún no estaba lista
            refreshRows()
            return
        }
        if (!again || altIdx != null) {
            val warm = LivePreheat.isWarm(LiveRedirect.use(ch.url) ?: ch.url)
            LiveMonitor.started(if (warm) "precarga liviana" else "sin precarga", ch.name)
            LivePreheat.stop() // el que suena no se sigue precalentando (el siguiente se pide al verse este)
        }
        dropStandby()
        // Canal nuevo sin reserva: el que sonaba queda estacionado 60 s (1.9.184) y este va en otro reproductor
        if (!again) main?.let { m -> if (park(m, leaving, leavingReady)) main = null }
        val b = ensurePlayer()
        b.gain.setChannel(ch.volume) // volumen del canal (el de /tv)
        if (LiveResolve.isPage(ch.url) && !fresh && ch.resolved != null) maybeRefreshPage(ch) // si quedó viejo, se refresca por detrás
        val plain = !Mega.isMega(ch.url) && !LiveResolve.isPage(ch.url) && !SimChannel.isSim(ch.url)
        if (plain) {
            start(b, Src(LiveRedirect.use(ch.url) ?: ch.url, ch.userAgent() ?: UA, ch.extraHeaders(), ch.drm, false, null))
            if (!again || altIdx != null) ui.postDelayed(deadWatch, DEAD_MS)
            refreshRows(); return
        }
        // Mega / page: con el enlace (y su comienzo) ya listo: parte en este mismo momento, como cualquier canal (02-01-2027)
        if (!fresh) instantSrc(ch)?.let { src ->
            start(b, src)
            if (src.token) Mega.used(Mega.idOf(ch.url), src.url) else warmFor = ch.id // page: si lo guardado no sirve, su lista de siempre
            refreshRows(); return
        }
        // Mega / page: el enlace se saca aquí, en el equipo: mientras, se calla el canal anterior
        val needsExtract = Mega.isMega(ch.url) || fresh || ch.resolved == null
        // Sin el aviso «Conectando con …» (1.9.164, pedido del usuario: tapaba el logo de la pantalla de carga, que ya es la carga)
        if (needsExtract) b.p.stop()
        else {
            val hdr = LiveResolve.headers(LiveResolve.pageOf(ch.url))
            LiveWarm.warm(ch.resolved!!, LiveResolve.UA, hdr) // sin precarga: se abre aquí (con pedido doble si tarda)
            if (LiveWarm.pending(ch.resolved)) b.p.stop()
        }
        megaJob = lifecycleScope.launch {
            val src = source(ch, fresh)
            if (playing?.id != ch.id || cur !== ch || isFinishing) return@launch
            if (src == null) {
                if (failover()) return@launch // no se pudo sacar el enlace: se sigue con el respaldo
                downWhy = "no se pudo sacar el enlace"
                showDown(playing ?: ch) // aviso claro de canal caído (1.9.180), sin abrir la guía
                return@launch
            }
            warmFor = if (src.warm) ch.id else null
            pagePost = if (alt == 0) src.post?.let { ch.id to it } else null
            start(main ?: b, src)
        }
        refreshRows()
    }

    // ---------- Reserva: el canal marcado se carga en silencio para que OK lo muestre al instante ----------
    private var preloadPending: Api.Channel? = null
    private val preloadRun = Runnable {
        preloadPending?.let { ch ->
            // Su pantalla de carga queda lista de fondo (1.9.235: ya no se preparan las de todos los canales)
            loadExtra.remove(ch.id); loadExtra.add(ch.id); while (loadExtra.size > 8) loadExtra.remove(loadExtra.first())
            prepareLoadCards()
            // Mega y page: con precarga liviana ya tienen su comienzo en memoria (megaPre): abrir así es más rápido que pasar
            // por la reserva (al tomarla había que bajar listas y trozo otra vez: 2,1–4,6 s en los reportes). La reserva se arma
            // recién cuando está por salir la vista previa
            val pick = LiveFallback.pick(this, ch).second.url
            if (LivePreheat.on(this) && (Mega.isMega(pick) || LiveResolve.isPage(pick))) {
                if (!lightOn) ui.postDelayed(standbyLate, PREVIEW_DELAY_MS - 2000)
            } else startStandby(ch)
        }
    }
    private val standbyLate = Runnable { preloadPending?.let { if (it.id != playing?.id) startStandby(it) } }
    private val standbyExpire = Runnable { dropStandby(); zapPreloadLater() }

    // ---------- Zapping (guía cerrada: arriba/abajo, CH+/CH−; 1.9.115, pedido del usuario) ----------
    // Mientras se ve un canal a pantalla completa, la reserva tiene cargado el canal SIGUIENTE en la dirección en que
    // se viene cambiando (al principio, CH+): al cambiar, sale casi al instante y se carga el próximo. Empieza 0,8 s
    // después de que el canal que suena ya se ve (no le quita internet al arranque). Consumo: un trozo de video (~2 s)
    // por canal + mantener la lista de la reserva al día; se renueva cada 3 min mientras se mira.
    private var zapDir = 1
    private val zapPreRun = Runnable {
        if (isFinishing || guide.visibility == View.VISIBLE || overlay || all.isEmpty()) return@Runnable
        val i = all.indexOfFirst { it.id == playing?.id }
        if (i < 0) return@Runnable
        val next = all[(i + zapDir + all.size) % all.size]
        if (next.id == playing?.id) return@Runnable
        if (standby?.ch?.let { Api.samePlayback(it, next) } == true) return@Runnable
        preloadPending = next
        // Precarga liviana (1.9.183): sin 2.º reproductor. 1.9.349: se calientan los DOS vecinos (antes solo el de la
        // dirección en que se venía: al cambiar de dirección el canal abría en frío, hasta 9 s en los reportes)
        if (LivePreheat.on(this)) {
            val other = all[(i - zapDir + all.size) % all.size]
            preheat(listOf(next) + (if (other.id != playing?.id && other.id != next.id) listOf(other) else emptyList()))
            return@Runnable
        }
        startStandby(next, zapping = true)
    }
    private fun preheat(chs: List<Api.Channel>) {
        dropStandby(); spare?.p?.release(); spare = null // fuera el 2.º reproductor (y su memoria)
        LivePreheat.warm(chs.withIndex().mapNotNull { (k, c) -> preheatSpec(c, primary = k == 0) })
    }
    /**
     * Lo que hay que calentar de [c]. Mega y page: (02-01-2027; antes quedaban fuera): además del enlace, su comienzo listo en
     * memoria (LiveHead); el trozo de video, solo del [primary] (el siguiente, el marcado en la guía o con números).
     */
    private fun preheatSpec(c: Api.Channel, primary: Boolean): LivePreheat.Spec? {
        val ch = LiveFallback.pick(this, c).second
        return when {
            Mega.isMega(ch.url) -> {
                val id = Mega.idOf(ch.url); val app = applicationContext
                Mega.prefetch(this, id)
                LivePreheat.Spec(ch.url, Mega.UA, Mega.headers(), link = { Mega.instant(app, id) }, seg = primary)
            }
            LiveResolve.isPage(ch.url) -> ch.resolved?.let { r ->
                val hdr = LiveResolve.headers(LiveResolve.pageOf(ch.url))
                if (primary) LiveWarm.warm(r, LiveResolve.UA, hdr)
                LivePreheat.Spec(ch.url, LiveResolve.UA, hdr, link = { r }, seg = primary)
            }
            SimChannel.isSim(ch.url) -> null
            LiveHosts.solo(ch.url) || LiveHosts.solo(LiveRedirect.use(ch.url)) -> null // 1.9.401: GTD, una transmisión a la vez
            ch.drm == null -> LivePreheat.Spec(LiveRedirect.use(ch.url) ?: ch.url, ch.userAgent() ?: UA, ch.extraHeaders())
            else -> null
        }
    }
    // 1.9.349: al marcar un número, el canal se calienta mientras se espera el siguiente dígito (1,5 s): al abrir ya
    // tiene la conexión y la lista principal (antes los números siempre abrían en frío)
    private fun preheatNumber(num: String) {
        if (!LivePreheat.on(this) || all.isEmpty()) return
        val n = num.toIntOrNull() ?: return
        val ch = all[n.coerceIn(1, all.size) - 1]
        if (ch.id == playing?.id) return
        preheatSpec(ch, primary = true)?.let { LivePreheat.add(it) }
    }
    private fun zapPreloadLater(delayMs: Long = 800) { ui.removeCallbacks(zapPreRun); ui.postDelayed(zapPreRun, delayMs) }

    // Se llama al marcar un canal en la guía o en los recientes: si el foco se queda 0,6 s, se carga en reserva
    private fun preloadLater(ch: Api.Channel?) {
        ui.removeCallbacks(preloadRun); ui.removeCallbacks(standbyLate)
        preloadPending = ch
        if (ch == null || ch.id == playing?.id) return
        if (standby?.ch?.let { Api.samePlayback(it, ch) } == true) return
        ui.postDelayed(preloadRun, 600)
    }

    private fun startStandby(baseCh: Api.Channel, zapping: Boolean = false) {
        val ch = LiveFallback.pick(this, baseCh).second // el respaldo que funcionó hace poco, o el principal
        if (isFinishing || ch.id == playing?.id || !LiveDrm.canPreload(ch.drm)) return // DRM con licencia por servidor no (ClearKey con claves sí)
        if (SimChannel.isSim(ch.url)) return // canal simulado: lo cargado quedaría atrasado respecto del reloj; se abre al elegirlo
        // 1.9.401: servidor de una transmisión a la vez (GTD): una 2.ª transmisión hacía que rechazara al canal que suena
        if (LiveHosts.solo(ch.url) || LiveHosts.solo(LiveRedirect.use(ch.url))) return
        if (!zapping && guide.visibility != View.VISIBLE && !overlay) return
        if (standby?.ch?.let { Api.samePlayback(it, ch) } == true) return
        dropStandby()
        standbyJob = lifecycleScope.launch {
            val src = source(ch, false) ?: return@launch
            if (isFinishing || playing?.id == ch.id || preloadPending?.id != ch.id) return@launch
            // El reproductor se reusa (1.9.152): rearmar uno nuevo (hilos, búferes, conexiones) en cada canal que se marca
            // o en cada renovación de 3 min costaba más procesador y memoria que volver a prepararlo
            val b = spare?.also { spare = null } ?: buildPlayer()
            b.gate.limitUs = 2_000_000L
            b.gate.limited = true // solo un trozo de video mientras espera
            b.p.volume = 0f
            b.p.playWhenReady = false
            // SIN imagen NI sonido mientras espera (1.9.117, pedido del usuario: lo menos de RAM posible): no se abre
            // ningún decodificador ni salida de sonido y no se guarda video en memoria; la reserva solo deja listos el
            // token, la conexión y las listas del canal (lo que más tiempo ahorra, casi sin memoria). Imagen y sonido se
            // activan al pasar a principal, ya con el anterior suelto (muchas TV tienen un solo decodificador de video)
            b.p.trackSelectionParameters = paramsStandby(b.p)
            standby = Standby(ch, b, src)
            start(b, src, play = false)
            // En la guía se suelta al minuto. En zapping se renueva cada 3 min solo si su enlace vence (Mega, token); los
            // demás mantienen su lista al día solos y el trozo guardado igual se pide de nuevo al cambiar (salta al vivo):
            // renovarlos volvía a bajar lista principal, lista y un trozo cada 3 min sin ganar nada (1.9.152)
            ui.removeCallbacks(standbyExpire)
            if (!zapping) ui.postDelayed(standbyExpire, 60_000L) else if (src.token) ui.postDelayed(standbyExpire, 180_000L)
        }
    }

    private fun dropStandby() {
        hidePreview()
        ui.removeCallbacks(standbyExpire)
        standbyJob?.cancel(); standbyJob = null
        standby?.b?.let { recycle(it) }
        standby = null
    }

    // Reproductor de repuesto (1.9.152): la reserva que se suelta queda detenida y vacía (sin decodificadores, sin
    // video en memoria) para la próxima. Uno solo; con la app cerrándose se suelta del todo
    private var spare: Built? = null
    private fun recycle(b: Built) {
        if (isFinishing || isDestroyed || spare != null) { b.p.release(); return }
        try {
            // 16-12: la imagen se suelta ANTES de parar (parar suelta los decodificadores y quitar la imagen después
            // obligaba al hilo de la pantalla a esperar que terminaran)
            if (video.player === b.p) video.player = null
            b.p.clearVideoSurface()
            b.p.playWhenReady = false
            b.p.stop(); b.p.clearMediaItems()
            b.src = null; b.framed = false
            b.p.volume = 0f
            b.p.trackSelectionParameters = paramsStandby(b.p)
            b.gate.limitUs = 2_000_000L; b.gate.limited = true
            spare = b
        } catch (_: Exception) { b.p.release() }
    }

    // page: guardado hace más de 1 día → se busca uno fresco por detrás (solo HTTP, sin ventana) y, si cambió, se
    // guarda para todos. No corta lo que se está viendo ni pesa en el arranque
    private fun maybeRefreshPage(ch: Api.Channel) {
        if (System.currentTimeMillis() - ch.resolvedAt < 24 * 60 * 60_000L) return
        lifecycleScope.launch {
            val u = LiveResolve.resolveHttpOnly(LiveResolve.pageOf(ch.url)) ?: return@launch
            if (u != ch.resolved) Api.saveResolved(ch.id, u)
        }
    }

    private var simStartedAt = 0L
    private var startedSrcAt = 0L // cuándo se preparó en el principal el enlace que está cargando (1.9.403)
    private var startLogUrl: String? = null; private var startLogAt = 0L
    private val startCalls = ArrayDeque<String>() // quién pidió cada arranque del principal (reporte «llamadas», 1.9.403)
    private fun start(b: Built, src: Src, play: Boolean = true) {
        if (play && b === main) {
            // 1.9.403 (reportes de la 1.9.402, History Channel de GTD: la lista en 0,4 s, ni un byte de video y el arranque
            // «armado» 32 veces en 20 s): algo de la interfaz de TV volvía a preparar el MISMO enlace mientras todavía
            // cargaba, y cada vez el reproductor tiraba lo pedido y empezaba de cero: nunca alcanzaba a bajar el primer
            // trozo. El celular lo abre una sola vez. Ahora, si el principal ya está cargando ese mismo enlace (sin error,
            // sin haberse visto), no se vuelve a preparar: sigue cargando. Los reintentos tras un error (reproductor
            // detenido) y los rescates (reproductor nuevo) siguen igual. Se anota quién lo pidió (reporte «llamadas»)
            val now = SystemClock.elapsedRealtime()
            val who = Throwable().stackTrace.drop(1).filter { !it.methodName.startsWith("start") && !it.methodName.endsWith("\$default") }.take(3)
                .joinToString("<") { it.methodName.substringBefore('$') + ":" + it.lineNumber }
            val same = b.src?.url == src.url && src.sim == null && !b.framed && b.p.playerError == null &&
                b.p.playbackState == Player.STATE_BUFFERING && b.p.currentMediaItem != null && now - startedSrcAt < 20_000
            if (src.url != startLogUrl) { startLogUrl = src.url; startLogAt = now; startCalls.clear() }
            startCalls.addLast("${now - startLogAt}ms ${if (same) "repetido " else ""}$who")
            while (startCalls.size > 12) startCalls.removeFirst()
            if (same) { LiveMonitor.bump("arranqueRepetido"); b.p.playWhenReady = stoppedAt == 0L; return }
            startedSrcAt = now
        }
        if (b === main) LiveMonitor.mark("enlace") // 1.9.278: el enlace listo (en Mega/page:, después de sacar el que tiene permiso)
        b.http.setUserAgent(src.ua).setDefaultRequestProperties(src.hdr)
        b.policy.failFast = src.token // solo Mega se rinde al instante ante un 403 (token vencido)
        b.policy.startup = true // hasta que se vea, un canal muerto no se reintenta una y otra vez (1.9.181)
        b.src = src
        b.framed = false
        // 08-12 (canal que se quedaba cargando sin pedir video): el reproductor que va a sonar nunca puede quedar con la
        // imagen o el sonido apagados ni frenado como reserva (un reproductor reusado podía arrastrarlo del canal anterior)
        if (play && b === main) {
            b.gate.limited = false
            if (b.p.trackSelectionParameters.disabledTrackTypes.isNotEmpty()) b.p.trackSelectionParameters = paramsNormal(b.p)
        }
        Tunnel.setFor(b.p, Tunnel.want(this, src.url)) // modo túnel (de fábrica en la TV), salvo en canales que fallaron con él
        // La calidad la maneja el reproductor solo (ABR, estimación inicial baja): arranca bajo y sube a la mejor
        // entre segmentos, sin pausa. No se fuerza ni se escalona a mano (eso hacía las micro pausas al subir)
        // .mpd (DASH) o .m3u8 (HLS), con DRM si el canal lo trae (ClearKey/Widevine/PlayReady, 1.9.85)
        newChannelDecoder(b)
        val sim = src.sim
        if (sim != null) {
            simStartedAt = SystemClock.elapsedRealtime()
            // Canal simulado: el capítulo actual desde su segundo y los siguientes en lista (pasa de uno a otro solo).
            // Sin LiveKeyStart: no es un vivo (el salto a la imagen completa es para canales que parten a mitad de trozo)
            b.p.setMediaItems(sim.urls.map { androidx.media3.common.MediaItem.fromUri(it) }, 0, sim.startMs)
        } else {
            b.ks.arm()
            b.p.setMediaItem(LiveDrm.mediaItem(src.url, src.drm))
        }
        b.p.prepare(); b.p.playWhenReady = play && stoppedAt == 0L // con la pantalla atrás, no suena
        if (play && b === main) armStartWatch()
    }

    // ---------- Arranque (08-12): solo se anota cuándo se abrió el enlace, para los reportes ----------
    // 11-12 (pedido del usuario: «quitarle todas las reconexiones»): aquí había un vigilante que, si el canal no se veía
    // en 4–9 s, soltaba el reproductor y abría el mismo enlace en uno nuevo (hasta 3 veces). Se quitó: cada vez era
    // empezar de cero (y con los servidores de GTD, pedir de nuevo cada 4 s), y el canal se veía «reconectando». Ahora
    // el reproductor sigue con el pedido que tiene (un pedido sin respuesta se deja a los 5 s y lo repite él mismo, sin
    // rearmar nada) y, si en 20 s no se ve, pasa al respaldo o sale el aviso (deadWatch)
    private var armedFirst = 0L // cuándo se abrió este enlace
    private var armedUrl: String? = null
    private var arms = 0 // cuántas veces se preparó este enlace (reporte)
    private var armAt = 0L
    private fun armStartWatch() {
        val now = SystemClock.elapsedRealtime()
        val u = main?.src?.url
        if (u != armedUrl || armedFirst <= 0 || now - armedFirst > 30_000) { armedFirst = now; armedUrl = u; arms = 0 }
        arms++
        armAt = now
    }

    // ---------- Pegones con el canal ya visto (11-12, solo para medir; no se reabre nada) ----------
    // Cuánto duró cada vez que el canal se quedó sin video, cuánto tenía guardado y qué tan atrás del vivo iba, y qué error
    // de carga hubo. Va al reporte de tiempos (`/v1/diag?list=1` → `tiempos`, `k: "vivo-trabado"`), como mucho 30 por apertura
    private var rebufAt = 0L
    private var rebufEv: org.json.JSONObject? = null
    private var rebufErrs = 0
    private var rebufReports = 0
    private fun rebufStart(m: Built) {
        val now = SystemClock.elapsedRealtime()
        rebufAt = now; rebufErrs = m.policy.loadErrors
        val off = m.p.currentLiveOffset
        rebufEv = org.json.JSONObject().put("canal", playing?.name?.take(60) ?: "")
            .put("host", runCatching { android.net.Uri.parse(m.src?.url).host }.getOrNull() ?: "")
            .put("detrasDelVivoMs", if (off == C.TIME_UNSET) -1 else off)
            .put("videoHaceMs", if (m.rx.at > 0) now - m.rx.at else -1)
            .put("respaldoN", alt).put("tunel", Tunnel.active(m.p))
        // Colchón de GTD (1.9.426): largo de la lista del servidor, duración de un trozo y el colchón que se puso
        if (LiveCushion.lastListMs > 0) rebufEv?.put("listaMs", LiveCushion.lastListMs)?.put("trozoMs", LiveCushion.lastTargetMs)?.put("colchonMs", LiveCushion.lastHoldMs)
        ui.removeCallbacks(netProbe); ui.postDelayed(netProbe, 3000)
    }

    // 1.9.426: si la trabada sigue a los 3 s, ¿hay internet? Un pedido chico a Pages (Cloudflare en Santiago) y otro al
    // redirector de GTD (otra red que sus servidores de video): así el reporte dice si se cayó todo internet en la casa
    // o solo el camino a GTD. Como mucho 1 vez por trabada (máx. 30 por apertura).
    private val netProbe = Runnable {
        val ev = rebufEv ?: return@Runnable
        val red = NetWatch.online(this)
        ev.put("redAndroid", red)
        val isGtd = runCatching { android.net.Uri.parse(main?.src?.url).host }.getOrNull()?.let { LiveCushion.applies(it) } == true
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val probe = dev.tvchile.app.Net.client.newBuilder().connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS).followRedirects(false).build()
            fun hit(url: String): String {
                val t = SystemClock.elapsedRealtime()
                return try {
                    probe.newCall(okhttp3.Request.Builder().url(url).head().build()).execute().use { r -> "HTTP ${r.code()} en ${SystemClock.elapsedRealtime() - t} ms" }
                } catch (e: Exception) { "falló (${e.javaClass.simpleName}: ${e.message?.take(80)}) en ${SystemClock.elapsedRealtime() - t} ms" }
            }
            val web = hit("https://tvchile.pages.dev/apk/version.json")
            val gtd = if (isGtd) hit("https://tv-mgmt.gtd.cl/") else null
            ui.post { if (rebufEv === ev) { ev.put("internet", web); gtd?.let { ev.put("redirectorGtd", it) } } }
        }
    }
    private fun rebufEnd(m: Built?, how: String) {
        ui.removeCallbacks(netProbe)
        val at = rebufAt; val ev = rebufEv
        rebufAt = 0L; rebufEv = null
        if (at <= 0 || ev == null || m == null) return
        val ms = SystemClock.elapsedRealtime() - at
        if (ms < 1000 || rebufReports >= 30) return
        rebufReports++
        ev.put("ms", ms).put("como", how).put("erroresCarga", m.policy.loadErrors - rebufErrs)
        if (m.policy.lastErrorAt >= at) ev.put("ultimoError", m.policy.lastErrorText ?: "")
        val off = m.p.currentLiveOffset
        ev.put("detrasDespuesMs", if (off == C.TIME_UNSET) -1 else off)
        LiveEdges.summary().takeIf { it.isNotEmpty() }?.let { ev.put("servidores", it.take(400)) }
        dev.tvchile.app.TimingReport.add(this, "vivo-trabado", ev)
    }

    /** Reporte «arranque» (08-12): foto del reproductor de un canal que no partía (rescate) o que se dejó cargando. */
    private fun reportStart(c: Api.Channel, m: Built, por: String) {
        val ev = snapshot(m).put("canal", c.name.take(60)).put("por", por).put("enlace", alt).put("respaldoN", alt).put("como", LiveMonitor.currentKind())
        m.src?.url?.let { u -> ev.put("host", runCatching { android.net.Uri.parse(u).host }.getOrNull() ?: u.take(40)) }
        LiveMonitor.lastPhasesNow().forEach { (k, v) -> ev.put(k, v) }
        dev.tvchile.app.TimingReport.add(this, "arranque-canal", ev)
    }
    /** Estado del reproductor (para los reportes de arranque y de canal caído). */
    private fun snapshot(m: Built): org.json.JSONObject {
        val now = SystemClock.elapsedRealtime()
        val ev = org.json.JSONObject()
            .put("estado", when (m.p.playbackState) { Player.STATE_IDLE -> "idle"; Player.STATE_BUFFERING -> "cargando"; Player.STATE_READY -> "listo"; else -> "fin" })
            .put("suena", m.p.isPlaying).put("cargadoMs", m.p.totalBufferedDuration)
            .put("videoHaceMs", if (m.rx.at > 0) now - m.rx.at else -1).put("imagen", m.framed)
            .put("tunel", Tunnel.active(m.p)).put("frenado", m.gate.limited)
            .put("pistaVideo", m.p.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
            .put("deco", m.dec ?: "")
            .put("quiereSonar", m.p.playWhenReady).put("enPantalla", stoppedAt == 0L)
            .put("vigilando", armAt > 0).put("haceArmadoMs", if (armAt > 0) now - armAt else -1)
            .put("abiertoMs", if (armedFirst > 0) now - armedFirst else -1).put("armados", arms)
        if (startCalls.isNotEmpty()) ev.put("llamadas", startCalls.joinToString(" | ").take(1200))
        m.p.playerError?.let { ev.put("errorRepro", it.errorCodeName) }
        dev.tvchile.app.ExtraTrust.note().takeIf { it.isNotEmpty() }?.let { ev.put("cert", it.take(800)) } // 1.9.405
        return ev
    }

    // Se saca tras 0,6 s marcado (pasar de largo por el canal no carga nada)
    private val megaPre = Runnable { megaPending?.let { ch ->
        // 02-01-2027: con precarga liviana, su comienzo entero a la memoria (LiveHead)
        if (LivePreheat.on(this) && ch.id != playing?.id) { preheatSpec(ch, primary = true)?.let { LivePreheat.add(it) }; return@let }
        if (Mega.isMega(ch.url)) Mega.prefetch(this, Mega.idOf(ch.url))
        else if (LiveResolve.isPage(ch.url)) {
            val r = ch.resolved
            if (r != null) LiveWarm.warm(r, LiveResolve.UA, LiveResolve.headers(LiveResolve.pageOf(ch.url))) // sesión lista para OK
            else LiveResolve.prefetch(this, LiveResolve.pageOf(ch.url))
        }
    } }
    private var megaPending: Api.Channel? = null
    private fun megaPrefetch(ch: Api.Channel) { megaPending = ch; ui.removeCallbacks(megaPre); ui.postDelayed(megaPre, 300) }

    // 25-12 (el usuario: «marca Canales temporalmente sin señal siendo que se estaba reproduciendo bien y si salgo y vuelvo
    // sigue funcionando»): un canal que YA se veía y cuyo reproductor se detuvo con un error de verdad (por falta de memoria
    // de la app, o el siguiente enlace no existe) se vuelve a abrir solo, lo mismo que salir y volver; el aviso de caído sale
    // solo si al reabrirlo tampoco se ve. NO es un vigilante: el reproductor ya se rindió y si no quedaría el aviso puesto.
    // Hasta 2 veces cada 5 min
    private val goneSkip = LiveErrorPolicy.Budget(2, 60_000L) // trozos que el servidor ya botó (29-12)
    private val seenRetries = ArrayDeque<Long>()
    private fun seenRetry(): Boolean {
        val now = SystemClock.elapsedRealtime()
        while (seenRetries.isNotEmpty() && now - seenRetries.first() > 5 * 60_000L) seenRetries.removeFirst()
        if (seenRetries.size >= 2) return false
        seenRetries.addLast(now)
        return true
    }
    private fun reportReopen(c: Api.Channel, e: PlaybackException) {
        val root = generateSequence(e as Throwable) { it.cause }.take(10).last()
        dev.tvchile.app.TimingReport.add(this, "vivo-reabierto", org.json.JSONObject().put("canal", c.name.take(60)).put("error", e.errorCodeName)
            .put("causa", root.javaClass.simpleName).put("causaMsg", (root.message ?: "").take(160)).put("memoria", dev.tvchile.app.MemWatch.usedPct()))
    }

    private fun megaRetry(): Boolean {
        val now = SystemClock.elapsedRealtime()
        while (megaRetries.isNotEmpty() && now - megaRetries.first() > 10 * 60_000L) megaRetries.removeFirst()
        if (megaRetries.size >= 3) return false
        megaRetries.addLast(now)
        return true
    }

    private fun status(msg: String) {
        findViewById<TextView>(R.id.liveStatus).apply { text = msg; visibility = View.VISIBLE }
        if (msg.startsWith("No se pudo")) hideLoadCard(failed = true) // error: se quita la pantalla de carga para que se lea el aviso
    }

    // ---------- Pantalla de carga al cambiar de canal (1.9.133, pedido del usuario con un video de referencia) ----------
    // Mientras el canal carga: la imagen del programa que está al aire de fondo (o lo elegido para el canal en /tv: gris, degradado o su imagen de fondo, 27-12),
    // oscurecida, y al centro el logo blanco del canal (o su nombre) latiendo, sin ruedita. Sale al instante: la imagen y el logo
    // ya están en el equipo (EpgArt / WhiteLogos), 0 peticiones. Se desvanece con la primera imagen del canal.
    private lateinit var loadCard: View
    private var loadFor: Int? = null
    private val loadFallback = Runnable { if (main?.p?.isPlaying == true) hideLoadCard() } // canales sin video (radio)

    private fun paintLoadArt(ch: Api.Channel) {
        val art = findViewById<ImageView>(R.id.loadArt)
        // 1.9.239 (pedido del usuario con fotos: «cada vez que abro la app primero muestra el background fallback y no el
        // de la EPG»): al abrir, la guía guardada todavía no está leída, así que la imagen del programa no se conoce y salía
        // la de fondo del canal; después cambiaba a la del programa. Mientras la guía se lee (empieza en onCreate, ~0,1–0,3 s)
        // se usa el fondo que tuvo este canal la última vez (casi siempre la del programa) y, si no hay, se espera a la guía
        // (como mucho 0,8 s) antes de poner la de fondo del canal
        val epgPending = !Epg.ready && !epgWaitOver
        // Ya preparado en segundo plano (prepareLoadCards): aquí solo se pone; si justo no está, se hace al momento (~1 ms)
        val urls = if (epgPending) emptyList() else loadArtUrls(ch)
        val bmp = urls.firstNotNullOfOrNull { u -> loadBlur.get(u) ?: EpgArt.tiny(u)?.let { blurDark(it) }?.also { loadBlur.put(u, it) } }
            ?: (if (!Epg.ready || urls.isNotEmpty()) loadSnapshot(ch) else null) // 1.9.177: el fondo que tuvo este canal la última vez (al abrir la app, sin guía ni imágenes aún)
        if (epgPending) {
            ui.removeCallbacks(epgWait); ui.postDelayed(epgWait, 800)
            if (bmp != null) { art.background = null; art.setImageBitmap(bmp) } // sin guardarlo de nuevo: es el mismo
            else { art.setImageDrawable(null); art.background = LiveImages.loadBack(ch) }
            return
        }
        if (bmp != null) { art.background = null; art.setImageBitmap(bmp); saveSnapshot(ch, bmp) }
        else {
            art.setImageDrawable(null)
            art.background = LiveImages.loadBack(ch)
            // Sin imagen: la guardada de antes (otro programa) no debe salir al volver a abrir la app
            if (Epg.ready && urls.isEmpty() && prefs.getInt("loadSnapId", -1) == ch.id) { snapSaved = null; prefs.edit().remove("loadSnapId").apply() }
        }
        // 1.9.177 (pedido del usuario con foto: al abrir salía solo el fondo de color): si la imagen aún no está en el
        // equipo se pide YA, primera en la cola (antes esperaba a que el canal se viera), y al llegar se repinta
        // (la del programa es la preferida: si se puso la de fondo o la guardada, igual se pide la del programa)
        val want = urls.firstOrNull { loadBlur.get(it) == null } ?: return
        if (urls.indexOf(want) > 0 && loadBlur.get(urls[0]) != null) return
        if (loadAsked.add(want)) EpgArt.fetchNow(want) { if (loadFor == ch.id && !isFinishing) paintLoadArt(playing ?: ch) }
    }
    private val loadAsked = HashSet<String>() // cada imagen se pide de urgencia una sola vez (sin vueltas si falla)
    // La guía no llegó a tiempo (0,8 s): la pantalla de carga usa lo que haya (fondo del canal), como antes
    private var epgWaitOver = false
    private val epgWait = Runnable { epgWaitOver = true; playing?.let { if (loadFor == it.id && !isFinishing) paintLoadArt(it) } }

    // Fondo de la pantalla de carga del último canal, guardado en el equipo (150x84, ~10 KB): al abrir la app sale al
    // instante aunque la guía todavía no se lea o la imagen del programa haya cambiado de dirección
    private var snapSaved: android.graphics.Bitmap? = null
    // 29-12: leída del equipo UNA vez (antes se volvía a leer y decodificar el PNG en el hilo de la pantalla cada vez
    // que se pintaba la carga de ese canal sin su imagen en memoria)
    private var snapRead: Pair<Int, android.graphics.Bitmap?>? = null
    private fun loadSnapshot(ch: Api.Channel): android.graphics.Bitmap? {
        if (prefs.getInt("loadSnapId", -1) != ch.id) return null
        snapRead?.takeIf { it.first == ch.id }?.let { return it.second }
        return runCatching { android.graphics.BitmapFactory.decodeFile(java.io.File(filesDir, "loadcard2.png").path) }.getOrNull()
            .also { snapRead = ch.id to it }
    }
    private fun saveSnapshot(ch: Api.Channel, bmp: android.graphics.Bitmap) {
        if (snapSaved === bmp || ch.id != playing?.id) return
        snapSaved = bmp; snapRead = null
        val f = java.io.File(filesDir, "loadcard2.png")
        LowPriority.single.execute {
            runCatching {
                val tmp = java.io.File(filesDir, "loadcard.tmp")
                tmp.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                tmp.renameTo(f)
                prefs.edit().putInt("loadSnapId", ch.id).apply()
                ui.post { snapRead = null } // lo leído antes de terminar de escribir ya no vale
            }
        }
    }

    // Fondo de la pantalla de carga: desenfocado y oscurecido 80 % de una vez, en una imagen de 128x72 (≈18 KB) que el
    // equipo estira. Se hace 1 vez por imagen (se guardan las últimas 8); nada se recalcula mientras se ve.
    // ≈50 KB c/u (150x84): todos los canales caben (tope 8 MB)
    private val loadBlur = object : android.util.LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(k: String, v: android.graphics.Bitmap) = v.byteCount
    }
    private fun loadArtUrls(ch: Api.Channel) = LiveImages.loadUrls(ch).filter { !EpgArt.failed(it) }
    // Fondo elegido por el usuario (demo 11-11): la imagen chica (150x84) que el equipo estira (queda suave, sin
    // desenfoque aparte) y oscurecida en un degradado suave: 76 % al centro → 88 % en las esquinas. Se calcula 1 vez
    // por imagen en segundo plano (12.600 píxeles); mientras se ve no se recalcula nada.
    private fun blurDark(src: android.graphics.Bitmap): android.graphics.Bitmap {
        val w = 150; val h = 84
        val sc = android.graphics.Bitmap.createScaledBitmap(src, w, h, true)
        if (sc !== src) src.recycle()
        val px = IntArray(w * h); sc.getPixels(px, 0, w, 0, 0, w, h); sc.recycle()
        val vig = vignette
        for (y in 0 until h) for (x in 0 until w) {
            val keep = vig[y * w + x]
            val p = px[y * w + x]
            px[y * w + x] = (0xFF shl 24) or ((((p shr 16) and 0xFF) * keep).toInt() shl 16) or ((((p shr 8) and 0xFF) * keep).toInt() shl 8) or ((p and 0xFF) * keep).toInt()
        }
        // 1.9.155: suavizado (3x3, dos pasadas) para que al estirarla a pantalla completa no se vean escalones
        // (pedido del usuario con foto: «el fondo se ve un poco pixeleado»)
        repeat(2) { boxBlur(px, w, h) }
        return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
    }
    private fun boxBlur(px: IntArray, w: Int, h: Int) {
        val src = px.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0; var n = 0
            for (dy in -1..1) { val yy = y + dy; if (yy < 0 || yy >= h) continue
                for (dx in -1..1) { val xx = x + dx; if (xx < 0 || xx >= w) continue
                    val p = src[yy * w + xx]; r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++ } }
            px[y * w + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
    }
    // Cuánto se deja de cada píxel (76 % oscuro al centro → 88 % en las esquinas): se calcula una sola vez (1.9.152)
    private val vignette: FloatArray by lazy {
        val w = 150; val h = 84; val cx = w / 2f; val cy = h / 2f
        FloatArray(w * h) { i ->
            val dx = (i % w - cx) / cx; val dy = (i / w - cy) / cy
            1f - (0.76f + 0.12f * (kotlin.math.sqrt(dx * dx + dy * dy) / 1.4142f).coerceIn(0f, 1f))
        }
    }

    private fun showLoadCard(ch: Api.Channel) {
        loadFor = ch.id
        stopDownSound()
        findViewById<View>(R.id.loadErr).visibility = View.GONE; findViewById<View>(R.id.loadPulse).visibility = View.VISIBLE
        // La ruedita de «cargando la lista» no va encima del logo: el logo ya es la carga (1.9.157, pedido del usuario)
        loading.visibility = View.GONE
        ui.removeCallbacks(loadFallback)
        paintLoadArt(ch)
        val logo = findViewById<ImageView>(R.id.loadLogo); val back = findViewById<ImageView>(R.id.loadLogoBack)
        val name = findViewById<TextView>(R.id.loadName)
        if (ch.whiteLogo != null) {
                        val (w, h) = loadLogoSize(ch)
            if (logo.layoutParams.height != h) logo.layoutParams = logo.layoutParams.apply { height = h }
            logo.maxWidth = w; logo.visibility = View.VISIBLE
            WhiteLogos.show(logo, ch)
            WhiteLogos.clear(back); back.visibility = View.GONE // 1.9.155: sin la copia tenue de detrás
            name.visibility = View.GONE
        } else {
            WhiteLogos.clear(logo); WhiteLogos.clear(back); logo.visibility = View.GONE; back.visibility = View.GONE
            name.text = ch.name; name.visibility = View.VISIBLE
        }
        // Número del canal (posición en la lista, como en el control); sin lista todavía, no se muestra
        findViewById<TextView>(R.id.loadNum).apply {
            val n = all.indexOfFirst { it.id == ch.id } + 1
            if (n > 0) { text = n.toString(); visibility = View.VISIBLE } else visibility = View.GONE
        }
        loadCard.animate().cancel(); loadCard.alpha = 1f; loadCard.visibility = View.VISIBLE
        clockShow()
        startLoadPulse()
    }

    // Logo grande (demo aprobada 11-11): 143 dp de alto al 100 % (×4,2 el de la guía), con el tamaño de cada canal
    private fun loadLogoSize(ch: Api.Channel) = dp(728 * ch.whiteLogoScale / 100) to dp(143 * ch.whiteLogoScale / 100)

    // Para que al hacer zapping la pantalla de carga salga en el mismo cuadro: el fondo (desenfocado y oscuro) y el
    // logo al tamaño de la carga de TODOS los canales se dejan listos en segundo plano al llegar la lista, la guía y
    // las imágenes nuevas (cada minuto). Solo se calcula lo que falta; memoria total ≈ 2–3 MB.
    // 1.9.152, mismo resultado con menos trabajo: si nada cambió desde la vuelta anterior (mismas imágenes y logos) no
    // se recorre nada; nunca dos vueltas a la vez; y el cálculo de qué imagen toca a cada canal va fuera del hilo de la pantalla
    private var loadPrepJob: kotlinx.coroutines.Job? = null
    @Volatile private var loadSig = ""
    private fun prepareLoadCards() {
        val chans = all.toList(); if (chans.isEmpty()) return
        if (loadPrepJob?.isActive == true) { loadPrepAgain = true; return }
        val app = applicationContext
        // 1.9.235 (TV box lentos): solo los vecinos del que suena (zapping), los recientes y los que se enfocaron en la
        // guía. Antes se leían y oscurecían los fondos de los 86 canales en cada apertura (86 imágenes justo cuando el
        // canal recién arranca); un canal lejano (número o guía) lo arma al momento, en el mismo cuadro (paintLoadArt)
        val near = nearIds(chans) + loadExtra
        val pick = chans.filter { it.id in near }
        val sizes = pick.map { loadLogoSize(it) }
        loadPrepJob = lifecycleScope.launch(lowDispatcher) { // prioridad baja: el video primero (1.9.173)
            val jobs = pick.mapIndexed { i, ch -> Triple(ch, loadArtUrls(ch).firstOrNull(), sizes[i]) }
            val sig = jobs.joinToString("|") { (ch, url, s) -> "${ch.id}:$url:${ch.whiteLogo}:${s.second}" }
            if (sig == loadSig) return@launch
            var complete = true // si alguna imagen aún no está en el equipo, la próxima vuelta lo vuelve a intentar
            for ((ch, url, size) in jobs) {
                if (url != null && loadBlur.get(url) == null) EpgArt.tiny(url)?.let { loadBlur.put(url, blurDark(it)) } ?: run { complete = false }
                // 1.9.234: el logo blanco solo de los vecinos del que suena (a donde se hace zapping): antes de los 86
                // canales, ~16 MB en memoria; los demás se leen del equipo al mostrarlos (milisegundos)
                if (ch.whiteLogo != null) WhiteLogos.prepare(app, ch, size.first, size.second)
            }
            if (complete) loadSig = sig
        }.also { j -> j.invokeOnCompletion { ui.post { if (loadPrepAgain) { loadPrepAgain = false; prepareLoadCards() } } } }
    }
    private var loadPrepAgain = false
    private val loadExtra = LinkedHashSet<Int>() // enfocados en la guía o los recientes (los últimos 8)
    private val lowDispatcher by lazy { LowPriority.single.asCoroutineDispatcher() }

    private fun stopLoadPulse() {
        loadPulse?.cancel(); loadPulse = null
        findViewById<SheenImageView>(R.id.loadLogo).sheen = -1f
        listOf(R.id.loadLogo, R.id.loadName).forEach { findViewById<View>(it).setLayerType(View.LAYER_TYPE_NONE, null) }
    }

    // 1.9.155 (demo «B + C», elegida por el usuario 15-11; antes el latido de 2 s, 0,4 → 1 y 1 → 1,05): cada 2,6 s el logo
    // crece a 1,035 y se aclara (60 % → 85 %), y una luz suave lo cruza de lado a lado (SheenImageView)
    private var loadPulse: android.animation.ValueAnimator? = null
    private fun startLoadPulse() {
        if (loadPulse?.isRunning == true) return
        val box = findViewById<View>(R.id.loadPulse)
        val front = listOf(findViewById<View>(R.id.loadLogo), findViewById<View>(R.id.loadName))
        // Capa propia en la GPU solo para el nombre (quieto: el latido solo cambia transparencia y tamaño). El logo NO
        // (1.9.273): la luz que lo cruza cambia su dibujo en cada cuadro y con capa se rehacía la capa entera y además se
        // pegaba encima (trabajo doble); sin capa, su transparencia se aplica directo al dibujarlo
        findViewById<View>(R.id.loadName).setLayerType(View.LAYER_TYPE_HARDWARE, null)
        val sheen = findViewById<SheenImageView>(R.id.loadLogo)
        loadPulse = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600; repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val u = it.animatedValue as Float
                val f = ((1 - kotlin.math.cos(2 * Math.PI * u)) / 2).toFloat()
                front.forEach { v -> v.alpha = (0.70f + 0.30f * f) * 0.85f }
                val sc = 1f + 0.035f * f; box.scaleX = sc; box.scaleY = sc
                sheen.sheen = u
            }
            start()
        }
    }

    // Canal caído (1.9.180, demo «A» elegida por el usuario 17-11: «un mensaje claro de que está temporalmente caído, con
    // diseño profesional»; antes salía «No se pudo reproducir… Elige otro.» y se abría la guía sola, que el usuario no
    // quiere). Sobre el fondo de la carga (imagen del programa oscurecida), el logo blanco tenue y el mensaje. Se quita al
    // cambiar de canal (vuelve la pantalla de carga normal) o si el canal llega a verse.
    // ---------- Sin internet (1.9.197, pedido del usuario 18-11: «al irse el internet y volver, el canal no retoma la
    // conexión») ----------
    // Antes, sin internet el canal fallaba, se reintentaba (también sin internet), se daba por caído y ahí quedaba. Ahora
    // se avisa «Sin conexión a internet» y, apenas Android dice que volvió la conexión, el canal se vuelve a abrir solo
    // (también si quedó el aviso de canal caído o el reproductor con error). 0 peticiones.
    private var waitingNet = false
    private var stopNetWatch: (() -> Unit)? = null
    private fun waitOffline() {
        waitingNet = true
        ui.removeCallbacks(deadWatch)
        main?.p?.stop()
        showDown(playing, offline = true)
    }
    private fun netBack() {
        if (stoppedAt > 0 || isFinishing) return
        val base = playing ?: return
        val p = main?.p
        val stuck = waitingNet || findViewById<View>(R.id.loadErr).visibility == View.VISIBLE ||
            p == null || p.playerError != null || p.playbackState == Player.STATE_IDLE
        if (!stuck) return
        waitingNet = false
        // Un momento para que la conexión quede firme (DNS, ruta) y se abre el canal de nuevo, al vivo
        ui.postDelayed({ if (stoppedAt == 0L && !isFinishing && playing === base) { showLoadCard(base); play(base, fresh = true) } }, 1500)
    }

    // Audio del canal caído (1.9.295, pedido del usuario 29-11 con el archivo: «cuando un canal no funciona, aparte del
    // mensaje "Señal temporalmente caída", debe tener ese audio»): res/raw/canal_caido.mp3 (5 s). Suena al salir el aviso
    // y se repite cada 30 s mientras siga en pantalla; se corta al cambiar de canal, si el canal vuelve o al dejar la
    // app. Sin internet no suena (ese aviso es otro). 0 peticiones (va dentro de la APK).
    private var downSound: android.media.MediaPlayer? = null
    private val downRepeat = Runnable { playDownSound() }
    private fun playDownSound() {
        if (stoppedAt > 0 || isFinishing) return
        try {
            val mp = downSound ?: android.media.MediaPlayer.create(this, R.raw.canal_caido)?.also { downSound = it } ?: return
            mp.setOnCompletionListener {
                ui.removeCallbacks(downRepeat)
                downWait = (downWait * 2).coerceAtMost(DOWN_SOUND_MAX_MS)
                ui.postDelayed(downRepeat, downWait)
            }
            mp.seekTo(0); mp.start()
        } catch (_: Exception) { stopDownSound() }
    }
    private fun stopDownSound() {
        ui.removeCallbacks(downRepeat)
        downSound?.let { try { it.release() } catch (_: Exception) {} }
        downSound = null
    }

    // Último error del reproductor del canal que se está abriendo (para el reporte de canal caído, 08-12)
    private var lastErr: PlaybackException? = null
    private var downWhy = ""
    /** Reporte «caido» (08-12): por qué se marcó un canal como caído, para encontrar los falsos. Solo si no es por internet. */
    private var downSnap: org.json.JSONObject? = null
    private fun reportDown(c: Api.Channel) {
        val ev = org.json.JSONObject().put("canal", c.name.take(60)).put("por", downWhy.ifEmpty { "error" })
            .put("enlace", alt).put("enlaces", c.variants().size)
        cur?.url?.let { u -> ev.put("host", runCatching { android.net.Uri.parse(u).host }.getOrNull() ?: u.take(40)) }
        lastErr?.let { e ->
            ev.put("error", e.errorCodeName)
            var t: Throwable? = e; var n = 0
            while (t != null && n++ < 8) {
                if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) { ev.put("http", t.responseCode); ev.put("url", t.dataSpec.uri.toString().substringBefore('?').takeLast(80)); break }
                t = t.cause
            }
            if (!ev.has("http")) {
                val root = generateSequence(e as Throwable) { it.cause }.last()
                ev.put("causa", root.javaClass.simpleName)
                root.message?.let { ev.put("causaMsg", it.take(160)) }
                if (root is android.media.MediaCodec.CryptoException) ev.put("cifradoCodigo", root.errorCode)
            }
        }
        (downSnap ?: main?.let { snapshot(it) })?.let { sn -> sn.keys().forEach { k -> if (!ev.has(k)) ev.put(k, sn.get(k)) } }
        downSnap = null
        LiveMonitor.lastPhasesNow().forEach { (k, v) -> ev.put(k, v) }
        dev.tvchile.app.TimingReport.add(this, "caido", ev)
        downWhy = ""; lastErr = null
    }

    private fun showDown(ch: Api.Channel?, offline: Boolean = false) {
        if (!offline) ch?.let { reportDown(it) }
        rebufEnd(main, if (offline) "sin internet" else "caído")
        ui.removeCallbacks(deadWatch)
        stopDownSound()
        findViewById<TextView>(R.id.liveStatus).visibility = View.GONE
        val c = ch ?: return
        ui.removeCallbacks(loadFallback)
        loadFor = null
        stopLoadPulse()
        paintLoadArt(c)
        findViewById<View>(R.id.loadPulse).visibility = View.GONE
        val logo = findViewById<ImageView>(R.id.errLogo); val name = findViewById<TextView>(R.id.errName)
        if (c.whiteLogo != null) { logo.visibility = View.VISIBLE; name.visibility = View.GONE; WhiteLogos.show(logo, c) }
        else { WhiteLogos.clear(logo); logo.visibility = View.GONE; name.text = c.name; name.visibility = View.VISIBLE }
        // 1.9.408: con la hora del equipo corrida ningún certificado sirve (ExtraTrust la mide al fallar uno por fecha)
        val clock = !offline && dev.tvchile.app.ExtraTrust.clockWrong
        findViewById<TextView>(R.id.errTitle).text = when { offline -> "Sin conexión a internet"; clock -> "La fecha y hora del equipo están mal"; else -> "Señal temporalmente caída" }
        findViewById<TextView>(R.id.errText).text = when {
            offline -> "${c.name} vuelve solo apenas regrese la conexión."
            clock -> "Así los canales no pueden abrir.\nCorrígela en la configuración del equipo (Fecha y hora)."
            else -> "${c.name} no está funcionando en este momento.\nPrueba con otro canal o vuelve más tarde."
        }
        findViewById<View>(R.id.loadErr).visibility = View.VISIBLE
        findViewById<TextView>(R.id.loadNum).apply { val n = all.indexOfFirst { it.id == c.id } + 1; if (n > 0) { text = n.toString(); visibility = View.VISIBLE } else visibility = View.GONE }
        loadCard.animate().cancel(); loadCard.alpha = 1f; loadCard.visibility = View.VISIBLE
        clockShow()
        if (!offline && !clock) { downWait = DOWN_SOUND_FIRST_MS; ui.postDelayed(downRepeat, DOWN_SOUND_FIRST_MS) }
    }

    // La pantalla de carga sigue a la vista: vuelve a poner el logo y el fondo (por si llegaron después de mostrarla)
    private fun refreshLoadCard() {
        val id = loadFor ?: return
        if (loadCard.visibility != View.VISIBLE || isFinishing) return
        val ch = all.firstOrNull { it.id == id } ?: playing?.takeIf { it.id == id } ?: return
        if (ch.whiteLogo != null) findViewById<ImageView>(R.id.loadLogo).let { if (it.drawable == null) WhiteLogos.show(it, ch) }
        paintLoadArt(ch)
        findViewById<TextView>(R.id.loadNum).apply { val n = all.indexOfFirst { it.id == id } + 1; if (n > 0) { text = n.toString(); visibility = View.VISIBLE } }
    }

    private fun hideLoadCard(failed: Boolean = false) {
        if (!failed) stopDownSound()
        ui.removeCallbacks(loadFallback)
        loadFor = null
        clockShow()
        if (zapAfterLoad) { zapAfterLoad = false; if (!failed && guide.visibility != View.VISIBLE && !overlay) showZap() }
        if (loadCard.visibility != View.VISIBLE) return
        loadCard.animate().cancel()
        loadCard.animate().alpha(0f).setDuration(250).withLayer().withEndAction { if (loadFor == null) { loadCard.visibility = View.GONE; stopLoadPulse() } }.start()
    }

    // Repinta las filas visibles (barritas en el canal que suena) sin rearmar la lista (no pierde el foco)
    private fun refreshRows() {
        val a = list.adapter as? LiveAdapter ?: return
        for (i in 0 until list.childCount) (list.getChildViewHolder(list.getChildAt(i)) as? LiveAdapter.VH)?.let { a.repaint(it) }
        playing?.let { if (guide.visibility == View.VISIBLE) paintHero(it, selected) }
    }

    // Con la guía abierta, el canal solo asoma como una luz suave arriba a la derecha (pedido del usuario: "más sutil"):
    // fondo negro con un degradado redondo que deja ver un poco del video en esa esquina (sin desenfoque desde la 1.9.53).
    // 08-12 (pedido del usuario): ver el canal detrás de la guía (la luz borrosa arriba a la derecha) se elige en
    // Configuración y viene APAGADO: sin él, la guía va sobre negro y no se copia el cuadro del video (menos trabajo)
    private fun guideChannelOn() = getSharedPreferences("player", MODE_PRIVATE).getBoolean("guideChannel", false)
    private fun guideLight(show: Boolean) {
        if (show && !guideChannelOn()) { findViewById<View>(R.id.guideScrim).background = null; return }
        if (show) {
            val scrim = findViewById<View>(R.id.guideScrim)
            scrim.post {
                val w = guide.width.toFloat(); val h = guide.height.toFloat()
                scrim.background = GradientDrawable().apply {
                    gradientType = GradientDrawable.RADIAL_GRADIENT
                    setGradientCenter(0.80f, 0.20f)
                    // 1.9.32: aún más sutil (pedido del usuario): el negro tarda más en transparentar (paso largo y
                    // gradual): 80 % negro en el centro, 90 %, 95 %, 98 % y negro entero en el borde
                    gradientRadius = maxOf(w, h) * 0.40f
                    colors = intArrayOf(0xCC000000.toInt(), 0xE6000000.toInt(), 0xF2000000.toInt(), 0xFA000000.toInt(), 0xFF000000.toInt())
                }
            }
            // 1.9.53 (rendimiento): sin desenfoque del video. Desenfocar el video en cada cuadro era lo más pesado en
            // una TV real; además el video ahora va en SurfaceView (lo dibuja el propio equipo, sin pasar por la app)
        }
    }

    // Blur "falso" del canal detrás de la guía: una foto CHICA del cuadro (PixelCopy, 192x108) estirada a pantalla
    // completa (el estirado la hace borrosa), refrescada cada 1,5 s. ~80 KB de RAM, un copiado barato cada 1,5 s; NO
    // es el desenfoque por cuadro prohibido (RenderEffect/texture_view). Pedido del usuario (1.9.72).
    // Blur falso: foto DIMINUTA (32x18) del cuadro, estirada con suavizado (manchas de color). Cada 3 s se toma una
    // nueva y aparece encima de la anterior en 0,8 s (la vieja queda entera: sin parpadeo ni fundido a negro).
    // 1.9.75 (pedido del usuario, "reduce un poquito más"): antes cada 1,5 s y fundido de 1 s; ahora la capa se
    // redibuja ~1/4 del tiempo. Una foto nueva por captura (~2 KB), sin copias extra.
    private var blurShown: android.graphics.drawable.Drawable? = null
    private val blurRun = Runnable { captureBlur() }
    private fun startBlur() { if (Build.VERSION.SDK_INT >= 24 && guideChannelOn()) { ui.removeCallbacks(blurRun); ui.post(blurRun) } }
    private fun stopBlur() {
        ui.removeCallbacks(blurRun)
        findViewById<ImageView>(R.id.guideBlur).setImageDrawable(null)
        blurShown = null; blurFade = null
    }
    // Reloj único de la guía (1.9.180): 30 veces por segundo mueve las barritas de «sonando» y el fundido del fondo
    // borroso en el MISMO cuadro. Si no hay nada que mover (sin sonido y sin fundido), no pide cuadros.
    private var blurFade: android.graphics.drawable.Drawable? = null
    private var blurFadeAt = 0L
    private var guideTicking = false
    private val guideTick = object : Runnable {
        override fun run() {
            if (guide.visibility != View.VISIBLE || isFinishing) { guideTicking = false; return }
            blurFade?.let { d ->
                val t = ((SystemClock.uptimeMillis() - blurFadeAt) / 800f).coerceIn(0f, 1f)
                d.alpha = (t * 255).toInt()
                if (t >= 1f) { findViewById<ImageView>(R.id.guideBlur).setImageDrawable(d); blurFade = null }
            }
            // 16-12 (el usuario: «que no se pegue al navegar por la guía»): mientras se mueve el foco (hasta 1,2 s después
            // de la última tecla) las barritas se quedan quietas: cada movimiento suyo obliga a dibujar la pantalla entera
            // otra vez y en una TV box lenta ese cuadro le quitaba el turno al de la tecla. En equipos lentos (cuadros
            // medidos de más de 25 ms) se mueven 10 veces por segundo en vez de 30 (FrameWatch.slowUi)
            // 29-12 (rendimiento): el reloj ya no despierta la pantalla 30 veces por segundo si no hay nada que mover. Antes,
            // con la guía abierta y sin sonido (o navegando), seguía corriendo cada 33 ms y buscaba las barritas en todas las
            // filas (findViewById en cada una). Ahora: navegando, espera a que se suelte la tecla; sin barritas que muevan,
            // mira 4 veces por segundo si empezó a sonar; las barritas se toman de la fila (sin buscarlas)
            val now = SystemClock.uptimeMillis()
            val quietIn = lastKeyAt + 1200 - now
            var moving = false
            if (quietIn <= 0) for (i in 0 until list.childCount) {
                val eq = (list.getChildViewHolder(list.getChildAt(i)) as? LiveAdapter.VH)?.eq as? EqView ?: continue
                if (eq.visibility == View.VISIBLE && !eq.idle()) { eq.invalidate(); moving = true }
            }
            ui.postDelayed(this, when {
                blurFade != null -> 33L // el fundido del fondo borroso
                quietIn > 0 -> quietIn
                moving -> if (eqSlow) 100L else 33L
                else -> 250L
            })
        }
    }
    private val eqSlow by lazy { dev.tvchile.app.FrameWatch.slowUi(this) }
    // Si ya corría con una espera larga (nada que mover), se adelanta: el fundido del fondo parte en el cuadro siguiente
    private fun guideTickOn() { guideTicking = true; ui.removeCallbacks(guideTick); ui.post(guideTick) }

    private fun captureBlur() {
        if (Build.VERSION.SDK_INT < 24 || guide.visibility != View.VISIBLE) return
        val sv = video.videoSurfaceView as? SurfaceView
        val p = player
        if (sv != null && sv.width > 0 && sv.height > 0 && p != null && p.isPlaying) {
            val bmp = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(sv, bmp, { res ->
                    if (res == PixelCopy.SUCCESS && guide.visibility == View.VISIBLE) {
                        val iv = findViewById<ImageView>(R.id.guideBlur)
                        val next = android.graphics.drawable.BitmapDrawable(resources, bmp).apply { isFilterBitmap = true }
                        val prev = blurShown
                        if (prev == null) iv.setImageDrawable(next)
                        else {
                            // La vieja queda entera y la nueva aparece encima en 0,8 s (nunca se ve el negro). 1.9.180: el
                            // fundido lo avanza el reloj de la guía, en los mismos cuadros que las barritas (antes, una
                            // transición propia pedía cuadros aparte y la guía se redibujaba hasta 60 veces por segundo)
                            next.alpha = 0
                            iv.setImageDrawable(android.graphics.drawable.LayerDrawable(arrayOf(prev, next)))
                            blurFade = next; blurFadeAt = SystemClock.uptimeMillis(); guideTickOn()
                        }
                        blurShown = next
                    }
                }, ui)
            } catch (_: Exception) {}
        }
        ui.removeCallbacks(blurRun); ui.postDelayed(blurRun, 3000)
    }

    // Las barritas solo miden el sonido mientras se ven (guía abierta). La calidad del video NO se cambia al abrir o
    // cerrar la guía: se notaba el salto de imagen y el sonido se cortaba unos segundos (el usuario lo rechazó, 1.9.26)
    private fun lowRes(on: Boolean) { LiveAudio.active = on }
    private var rootBg: android.graphics.drawable.Drawable? = null

    private fun showGuide(show: Boolean) {
        // Al cerrar la guía: la reserva pasa a ser la del zapping (el canal siguiente; si no era ese, se cambia)
        if (!show) { ui.removeCallbacks(previewRun); previewFor = null; hidePreview() } // la vista previa es solo de la guía
        if (!show && !overlay) { ui.removeCallbacks(preloadRun); zapPreloadLater(1500) } else if (show) ui.removeCallbacks(zapPreRun)
        if (show) { hideOverlay(); ts.close() } else ts.refresh()
        lowRes(show)
        guideLight(show)
        guide.visibility = if (show) View.VISIBLE else View.GONE
        // 16-12: con la guía abierta (negra y a pantalla completa) el negro de la pantalla de abajo no se ve: no se dibuja
        // (una capa entera menos en cada cuadro mientras se navega; en una TV box lenta cada capa cuenta)
        (guide.parent as? View)?.let { r -> if (rootBg == null) rootBg = r.background; r.background = if (show) null else rootBg }
        if (show) { startBlur(); guideTickOn() } else stopBlur()
        LiveClock.style(findViewById(R.id.liveClock), inGuide = show) // en la guía, sin fondo ni contorno (08-12)
        clockShow()
        sidebar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            ui.removeCallbacks(hideZap); findViewById<View>(R.id.zap).apply { animate().cancel(); visibility = View.GONE }
            (list.adapter as? LiveAdapter)?.let { a ->
                a.indexOf(playing)?.let { selected = it }
                a.notifyDataSetChanged()
                playing?.let { paintHero(it, selected) }
                focusSelected(0)
                guideFocusWait(0) // 15-12: y se confirma que quedó en la lista (llegando desde el menú o con GUÍA caía en otra cosa)
            } ?: guideFocusWait(0) // 14-12: la lista aún no está (GUÍA desde otra sección): el foco quedaba en «Todos» o en el menú
        } else video.requestFocus()
    }

    // 14-12 (el usuario: «en el Catálogo aprieto GUÍA, me lleva a la guía pero arriba/abajo recorren el menú lateral»): la
    // guía se abría antes de armar la lista y el foco caía en otra cosa. Se espera la lista (hasta 5 s) y se enfoca el canal
    private fun guideFocusWait(n: Int) {
        ui.postDelayed({
            if (isFinishing || isDestroyed || guide.visibility != View.VISIBLE) return@postDelayed
            val f = window.decorView.findFocus()
            if (f != null && isInside(f, list)) return@postDelayed
            if (list.adapter is LiveAdapter && (list.adapter?.itemCount ?: 0) > 0) focusSelected(0) else if (n < 50) guideFocusWait(n + 1)
        }, 100)
    }

    // Logo de la franja ya en memoria para el canal que va a sonar y sus vecinos (a donde se hace zapping) (1.9.152):
    // la franja sale con el logo en el mismo cuadro. Solo esos pocos (los demás siguen en el disco): 0 peticiones
    private fun warmZap(ch: Api.Channel) {
        if (isFinishing || isDestroyed) return // 29-12: Glide cierra la app si se le pide algo con la pantalla cerrada
        val i = all.indexOfFirst { it.id == ch.id }
        val near = if (i < 0) listOf(ch) else listOf(ch, all[(i + 1) % all.size], all[(i - 1 + all.size) % all.size])
        val rm = Glide.with(this)
        for (c in near) if (c.logo != null) LiveImages.zapLogo(rm, this, c).priority(com.bumptech.glide.Priority.HIGH).preload()
        EpgArt.warm(near.drop(1).mapNotNull { heroArtOf(it) }) // 29-12: la imagen de la franja de los vecinos, ya decodificada
        // Logo blanco de la pantalla de carga de los vecinos (±2), listo de fondo (1.9.234: ya no están todos en memoria)
        if (all.isNotEmpty()) {
            val ids = nearIds(all, ch)
            val jobs = all.filter { it.id in ids && it.whiteLogo != null }.map { c -> loadLogoSize(c).let { (w, h) -> Triple(c, w, h) } }
            // 17-12 (arranque tranquilo): al abrir, dibujar los vectores de los vecinos espera su turno con lo demás de fondo
            // (si se cambia de canal antes, la pantalla de carga pone el suyo al momento, como siempre)
            afterStart("vecinos") { WhiteLogos.prepareAsync(this, jobs) }
            if (heavyOk) prepareLoadCards() // fondos de carga de los nuevos vecinos (1.9.235)
        }
    }

    private fun recentIds(): List<Int> = prefs.getString("recent", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }

    // El canal que suena, 2 hacia cada lado (zapping) y los vistos hace poco
    private fun nearIds(chans: List<Api.Channel>, cur: Api.Channel? = playing): Set<Int> {
        val out = HashSet<Int>()
        val i = chans.indexOfFirst { it.id == cur?.id }
        if (i >= 0) for (d in -2..2) out.add(chans[((i + d) % chans.size + chans.size) % chans.size].id)
        recentIds().take(6).forEach { out.add(it) }
        return out
    }

    // Al abrir, lo que es para más tarde (logos en todos los tamaños, imágenes de todos los canales, pantallas de carga)
    // espera a que el canal ya se vea (1.9.152). Lo pedido antes se junta y corre una sola vez (la última versión de cada
    // tarea).
    // 17-12, ARRANQUE TRANQUILO (el usuario: «la app se pega harto, anda lenta, a tirones, las animaciones trabadas, el canal
    // pegado con sonido entrecortado… al abrir la app; luego con el paso del tiempo anda mejor»). Los reportes de la TV box de
    // Entel: en los primeros 20 s, 8 de cada 10 cuadros lentos; la lista del canal tardaba 5–13 s (después 0,1–0,5 s), el
    // decodificador 2 s (después 0,3 s) y hasta un hilo nuevo tardaba 1,4 s en partir. Y todo lo pesado de fondo (imágenes y
    // logos de todos los canales, la guía por internet, el banner del Catálogo, DNS, Mega) partía JUNTO: a los 5 s aunque el
    // canal siguiera cargando, o 1,5 s después de verse. Ahora:
    // - espera a que el canal ANDE un rato: 15 s después de su primera imagen en equipos lentos (3 s en los demás); si el canal
    //   no parte, como mucho 40 s (12 s) desde que se pidió la primera tarea;
    // - y sale DE A UNA, en orden de importancia ([HEAVY_ORDER]), con 3 s (0,8 s) entre una y otra.
    // Lo que se ve no cambia: si se abre la guía o se cambia de canal antes, cada fila, la franja y la pantalla de carga piden
    // lo suyo al momento (como siempre). Solo cambia CUÁNDO se prepara lo de fondo. 0 peticiones nuevas.
    private var heavyOk = false // ya salió todo lo pendiente: lo que llegue corre al instante
    private var heavyStaging = false // saliendo de a una
    private var heavySince = 0L // cuándo se pidió la primera tarea pendiente (para el tope)
    private val heavyQueue = LinkedHashMap<String, () -> Unit>()
    private val calmSlow by lazy { LiveLight.weakDevice(this) || dev.tvchile.app.FrameWatch.slowUi(this) }
    private val heavyRun = Runnable { if (!heavyOk && !heavyStaging) { heavyStaging = true; heavyNext() } }
    private val heavyStep = Runnable { heavyNext() }
    private fun heavyNext() {
        if (isDestroyed || !heavyStaging) return
        val key = HEAVY_ORDER.firstNotNullOfOrNull { k -> heavyQueue.keys.firstOrNull { it == k || it.startsWith("$k:") } }
            ?: heavyQueue.keys.firstOrNull()
        if (key == null) { heavyStaging = false; heavyOk = true; return }
        val job = heavyQueue.remove(key) ?: return
        dev.tvchile.app.CpuWatch.mark("tarea $key")
        job()
        ui.postDelayed(heavyStep, if (calmSlow) HEAVY_GAP_SLOW_MS else HEAVY_GAP_MS)
    }
    private var heavyTimer = false
    private fun afterStart(key: String, job: () -> Unit) {
        if (heavyOk) { job(); return }
        heavyQueue[key] = job
        if (!heavyTimer) {
            heavyTimer = true; heavySince = SystemClock.elapsedRealtime()
            ui.postDelayed(heavyRun, if (calmSlow) CALM_MAX_SLOW_MS else CALM_MAX_MS)
        }
    }
    // El canal ya se ve: lo de fondo sale después de que ande un rato (sin pasar el tope desde la primera tarea pedida)
    private fun startedSoon() {
        if (heavyOk || heavyStaging) return
        val calm = if (calmSlow) CALM_SLOW_MS else CALM_MS
        val left = if (heavySince > 0) (if (calmSlow) CALM_MAX_SLOW_MS else CALM_MAX_MS) - (SystemClock.elapsedRealtime() - heavySince) else calm
        heavyTimer = true; if (heavySince == 0L) heavySince = SystemClock.elapsedRealtime()
        ui.removeCallbacks(heavyRun); ui.postDelayed(heavyRun, minOf(calm, left).coerceAtLeast(0))
    }

    // La franja de abajo sale cuando el canal YA se ve (1.9.154, pedido del usuario con foto: salía sobre la pantalla de
    // carga): si está cargando, espera a la primera imagen (hideLoadCard); si ya suena, sale al momento. Vale para
    // flechas, CH+/CH−, números, la guía, los recientes y al abrir la app
    private fun zapWhenLoaded() {
        val ch = playing ?: return
        // Con los recientes abiertos la franja ya está arriba y se queda así (1.9.235: antes, si la lista de canales llegaba
        // con los recientes abiertos, esto programaba esconderla a los 8 s y quedaba solo la fila de abajo)
        if (overlay) { zapAfterLoad = false; return }
        if (loadFor == ch.id) {
            zapAfterLoad = true
            ui.removeCallbacks(hideZap); findViewById<View>(R.id.zap).apply { animate().cancel(); visibility = View.GONE }
        } else { zapAfterLoad = false; showZap() }
    }

    // Cambiar de canal sin abrir la guía (arriba/abajo, CH+/CH−)
    private fun zap(delta: Int) {
        if (all.isEmpty()) return
        zapDir = if (delta < 0) -1 else 1
        val i = all.indexOfFirst { it.id == playing?.id }.coerceAtLeast(0)
        play(all[(i + delta + all.size) % all.size]); zapWhenLoaded()
    }

    private fun jumpTo(num: String) {
        val n = num.toIntOrNull() ?: return
        if (all.isEmpty()) return
        // Fuera de rango va al más cercano (pedido del usuario, 15-11): 0 → el primero; más que el último → el último
        val ch = all[n.coerceIn(1, all.size) - 1]
        if (ch !== playing) play(ch)
        // Si está cargando, la franja espera a la primera imagen del canal (hideLoadCard); si ya suena, sale al momento
        zapWhenLoaded()
    }

    // Franja del canal que suena (unos segundos): número, logo y nombre; AHORA y A CONTINUACIÓN (sin guía todavía:
    // "En directo" y "Programación")
    private fun showZap(typed: String? = null, chArg: Api.Channel? = null, autoHide: Boolean = true) {
        val ch = chArg ?: playing ?: return
        val box = findViewById<View>(R.id.zap)
        // Al abrir o cambiar de canal la franja sale ABAJO (pedido del usuario, 1.9.44); arriba solo con los recientes
        // (OK o tocar el video). Si venía de arriba, se pasa abajo sin esperar a que termine su salida
        if (!overlay && (box.layoutParams as android.widget.FrameLayout.LayoutParams).gravity != Gravity.BOTTOM) zapToBottom()
        // 1.9.77 (diseño R1): número grande + logo con el nombre del canal debajo; AHORA (horario, programa, barra) y
        // A CONTINUACIÓN (programa, horario) en un solo bloque, con la imagen de fondo del canal al inicio
        // Sin lista todavía (o un canal que no está en ella) no se muestra un «0» (1.9.302)
        findViewById<TextView>(R.id.zapNum).text = typed ?: (all.indexOfFirst { it.id == ch.id } + 1).takeIf { it > 0 }?.toString().orEmpty()
        findViewById<TextView>(R.id.zapChName).text = if (typed != null) "" else ch.name
        val timeTop = findViewById<TextView>(R.id.zapTime); val timeBelow = findViewById<TextView>(R.id.zapTimeBelow)
        val progName = findViewById<TextView>(R.id.zapName)
        // Guía EPG real si la hay (si no, el bloque de 1 hora de siempre)
        val zSlot = if (typed == null) Epg.slotFor(ch) else null
        val zNow = if (zSlot?.now != null) fmtRange(zSlot.now.start, zSlot.now.stop) else slotNow
        timeTop.text = zNow; timeBelow.text = zNow
        progName.text = if (typed != null) "Canal $typed…" else (zSlot?.now?.title ?: "En directo")
        // 1.9.79 (pedido del usuario): si el programa de AHORA cabe en 1 línea, el horario baja bajo el nombre (llena la
        // 2.ª línea); si ocupa 2, va al lado de la etiqueta AHORA. Se decide tras medir (la franja entra con fundido)
        val nextTime = findViewById<TextView>(R.id.zapNextTime); val nextTimeBelow = findViewById<TextView>(R.id.zapNextTimeBelow)
        val nextName = findViewById<TextView>(R.id.zapNextName)
        val zNext = if (zSlot?.next != null) fmtRange(zSlot.next.start, zSlot.next.stop) else slotNext
        nextTime.text = zNext; nextTimeBelow.text = zNext
        nextName.text = zSlot?.next?.title ?: "Programación"
        // 1.9.80: misma regla en A CONTINUACIÓN (el usuario vio el horario muy separado del nombre corto): con 1 línea, el
        // horario va bajo el nombre; con 2, en la fila de abajo (que queda reservada para no mover nada)
        // Tras medir los dos nombres (1.9.82): cada horario va bajo su nombre si este cabe en 1 línea. Y si LOS DOS son
        // cortos (pedido del usuario), la caja del nombre deja de reservar 2 líneas: etiqueta, nombre y horario quedan
        // juntos y bajan (la columna se centra en la franja), sin el hueco antes de la barra. Si alguno ocupa 2 líneas,
        // las cajas vuelven a 70 dp para que las dos columnas queden alineadas
        val nameBox = findViewById<View>(R.id.zapNameBox); val nextBox = findViewById<View>(R.id.zapNextBox)
        nextName.post {
            val shortNow = progName.lineCount <= 1
            val shortNext = nextName.lineCount <= 1
            timeBelow.visibility = if (shortNow) View.VISIBLE else View.GONE
            timeTop.visibility = if (shortNow) View.GONE else View.VISIBLE
            nextTimeBelow.visibility = if (shortNext) View.VISIBLE else View.GONE
            nextTime.visibility = if (shortNext) View.INVISIBLE else View.VISIBLE
            val h = if (shortNow && shortNext) ViewGroup.LayoutParams.WRAP_CONTENT else dp(70)
            if (nameBox.layoutParams.height != h) {
                nameBox.layoutParams = nameBox.layoutParams.apply { height = h }
                nextBox.layoutParams = nextBox.layoutParams.apply { height = h }
            }
        }
        // Imagen: 1.º la del PROGRAMA en curso (EPG); si no, la de fondo del canal (/tv); sin ninguna, no se muestra
        val thumb = findViewById<ImageView>(R.id.zapImage)
        // Si la del programa no carga, la de fondo del canal; si tampoco, no se muestra (1.9.111)
        val zArts = if (typed == null) listOfNotNull(zSlot?.now?.image, ch.image).distinct() else emptyList()
        zapArtId = ch.id
        // La misma imagen que ya tiene el recuadro de arriba (EpgArt, en memoria o en el equipo): sale en el mismo cuadro
        // (1.9.152, pedido del usuario: la guía la tenía y la franja todavía no). Si no está, como antes con Glide
        val zReady = zArts.firstNotNullOfOrNull { u -> if (EpgArt.failed(u)) null else EpgArt.get(u) }
        if (zReady != null) {
            Glide.with(this).clear(thumb); thumb.setImageBitmap(zReady); thumb.visibility = View.VISIBLE
            if (zArts.first().let { EpgArt.get(it) == null && !EpgArt.failed(it) }) EpgArt.fetchNow(zArts.first()) {
                if (zapArtId == ch.id && !isDestroyed) EpgArt.get(zArts.first())?.let { thumb.setImageBitmap(it) } // llegó la del programa
            }
        } else if (zArts.isNotEmpty()) {
            thumb.visibility = View.VISIBLE
            LiveImages.artChain(Glide.with(this), zArts, { LiveImages.zapArt(Glide.with(this), this, it) }) {
                ui.post { if (zapArtId == ch.id && !isDestroyed) { thumb.visibility = View.GONE; Glide.with(this).clear(thumb) } }
            }.into(thumb)
        } else { thumb.visibility = View.GONE; Glide.with(this).clear(thumb) }
        val logo = findViewById<ImageView>(R.id.zapLogo); val ini = findViewById<TextView>(R.id.zapIni)
        if (typed == null && ch.logo != null) { ini.text = ""; LiveImages.zapLogo(Glide.with(this), this, ch).into(logo) }
        else { logo.setImageDrawable(null); ini.text = if (typed != null) "" else initials(ch.name); ini.setTextColor(colorFor(ch)) }
        val track = findViewById<View>(R.id.zapTrack); val bar = findViewById<View>(R.id.zapBar)
        // Avance del programa que está en el aire, según su horario (09-11, pedido del usuario: la barra no mostraba cuánto
        // iba ni cuánto faltaba: usaba los minutos de la hora y fijos desde que se abrió la app). Sin guía, el bloque de 1 h
        val zProg = if (zSlot?.now != null) zSlot.progress.coerceIn(0f, 1f) else nowMin / 60f
        track.post { bar.layoutParams = bar.layoutParams.apply { width = (track.width * zProg).toInt() } }
        // Entra subiendo suave desde abajo mientras aparece (frena al llegar). Si ya estaba, se queda donde está
        if (box.visibility != View.VISIBLE || box.alpha < 1f) {
            if (box.visibility != View.VISIBLE) { box.alpha = 0f; box.translationY = dp(28).toFloat(); box.scaleX = 0.985f; box.scaleY = 0.985f }
            box.visibility = View.VISIBLE
            box.animate().cancel()
            box.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(380).withLayer()
                .setInterpolator(android.view.animation.DecelerateInterpolator(2.2f)).withEndAction(null).start()
        }
        ui.removeCallbacks(hideZap); if (autoHide && !overlay) ui.postDelayed(hideZap, 8000) // dura más (pedido del usuario)
    }

    // ---------- Canales recientes (OK o tocar con el canal a pantalla completa; 1.9.39, pedido del usuario) ----------
    // Arriba la franja del canal marcado y abajo la fila de los vistos hace poco; la hora se esconde mientras tanto.
    // Izquierda/derecha marcan, OK reproduce (o abre la guía en "Ver guía"), Atrás cierra; se cierra sola a los 8 s.
    // Los recientes se guardan en el equipo (SharedPreferences "live", "recent"), sin API.
    private var overlay = false
    private var recentList: List<Api.Channel?> = emptyList() // null = "Ver guía"
    private var recSel = 0
    private val REC_MAX = 9 // canales en la fila de recientes (la app recuerda 10; el que suena no va)
    private val hideOv = Runnable { hideOverlay() }

    private fun rememberRecent(ch: Api.Channel, ed: android.content.SharedPreferences.Editor? = null) {
        val ids = (listOf(ch.id) + prefs.getString("recent", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }.filter { it != ch.id }).take(10)
        if (ed != null) ed.putString("recent", ids.joinToString(",")) else prefs.edit().putString("recent", ids.joinToString(",")).apply()
    }

    // OK antes de que llegue la lista de canales (1.9.302, el usuario: «salía el número 0 y no aparecían los recientes»):
    // la fila no se arma vacía; se abre sola apenas llega la lista, si fue hace menos de 5 s
    private var overlayAskedAt = 0L
    private fun openAskedOverlay() {
        if (all.isEmpty() || overlayAskedAt == 0L) return
        val asked = SystemClock.elapsedRealtime() - overlayAskedAt
        overlayAskedAt = 0L
        if (asked < 5000 && !overlay && guide.visibility != View.VISIBLE && !isFinishing) showOverlay()
    }
    private fun showOverlay() {
        if (all.isEmpty()) { overlayAskedAt = SystemClock.elapsedRealtime(); return }
        val cur = playing ?: return
        val ids = prefs.getString("recent", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
        // El canal que suena no va en la fila (ya está en la franja de arriba; pedido del usuario)
        val seen = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }.filter { it.id != cur.id }.take(REC_MAX)
        // 1.9.290 (el usuario: «al abrir la app se ve vacío; debería tener los primeros canales sin contar el que está
        // reproduciendo, para que no parta vacía»): con menos de REC_MAX vistos, se completa con los primeros canales
        // de la lista (sin el que suena ni los que ya están)
        val chans = if (seen.size >= REC_MAX) seen
            else seen + all.asSequence().filter { c -> c.id != cur.id && seen.none { it.id == c.id } }.take(REC_MAX - seen.size)
        recentList = listOf<Api.Channel?>(null) + chans // "Guía de TV" primero (como la foto de referencia)
        recSel = 0
        overlay = true
        val z = findViewById<View>(R.id.zap)
        ui.removeCallbacks(hideZap)
        z.layoutParams = (z.layoutParams as android.widget.FrameLayout.LayoutParams).apply { gravity = Gravity.TOP; topMargin = dp(10); bottomMargin = 0 } // 10 dp del borde (código para la 1.9.59, pedido del usuario: más arriba, sin pegarla)
        clockShow()
        buildRecents()
        showZap(null, cur, autoHide = false)
        // Entrada (1.9.42: más rápida, ~0,3 s, pedido del usuario): la franja baja desde arriba, la fila sube desde abajo y las sombras suaves aparecen con un fundido
        val ease = android.view.animation.DecelerateInterpolator(2f)
        z.animate().cancel(); z.alpha = 0f; z.translationY = -dp(36).toFloat(); z.scaleX = 1f; z.scaleY = 1f
        z.animate().alpha(1f).translationY(0f).setDuration(300).withLayer().setInterpolator(ease).withEndAction(null).start()
        val rs = findViewById<View>(R.id.recentsScroll)
        rs.animate().cancel(); rs.alpha = 0f; rs.translationY = dp(48).toFloat(); rs.visibility = View.VISIBLE
        rs.animate().alpha(1f).translationY(0f).setDuration(320).withLayer().setInterpolator(ease).withEndAction(null).start()
        for (id in intArrayOf(R.id.ovTopShade, R.id.ovBottomShade)) findViewById<View>(id).apply {
            // Sombra de un solo degradado: el brillo se aplica directo al dibujarla, sin capa aparte (1.9.273)
            if (android.os.Build.VERSION.SDK_INT >= 24) forceHasOverlappingRendering(false)
            animate().cancel(); alpha = 0f; visibility = View.VISIBLE; animate().alpha(1f).setDuration(300).withEndAction(null).start()
        }
        touchOverlay()
    }

    private val clockBack = Runnable { clockShow() }

    // El reloj se ve salvo con los recientes abiertos o mientras el canal carga (1.9.531, pedido del usuario 27-12: «que el
    // reloj no esté en el loading del canal, al abrir o cambiar de canal»); con la guía abierta la carga queda detrás: se ve
    private fun clockShow() {
        LiveClock.show(findViewById(R.id.liveClock), !overlay && (loadFor == null || guide.visibility == View.VISIBLE))
    }

    private fun touchOverlay() { ui.removeCallbacks(hideOv); ui.postDelayed(hideOv, 8000) }

    private fun hideOverlay() {
        if (!overlay) return
        overlay = false
        if (guide.visibility != View.VISIBLE) { ui.removeCallbacks(preloadRun); zapPreloadLater(1500) }
        ui.removeCallbacks(hideOv)
        // Salida (1.9.42: más rápida, ~0,2 s): la franja sube y se desvanece, la fila baja y se desvanece, las sombras se apagan
        val ease = android.view.animation.AccelerateInterpolator(1.4f)
        for (id in intArrayOf(R.id.ovTopShade, R.id.ovBottomShade)) findViewById<View>(id).apply {
            animate().cancel(); animate().alpha(0f).setDuration(220).withEndAction { visibility = View.GONE }.start()
        }
        findViewById<View>(R.id.recentsScroll).apply {
            animate().cancel(); animate().alpha(0f).translationY(dp(48).toFloat()).setDuration(220).withLayer().setInterpolator(ease).withEndAction { visibility = View.GONE }.start()
        }
        val z = findViewById<View>(R.id.zap)
        z.animate().cancel()
        z.animate().alpha(0f).translationY(-dp(36).toFloat()).setDuration(200).withLayer().setInterpolator(ease).withEndAction {
            z.visibility = View.GONE; z.translationY = 0f
            z.layoutParams = (z.layoutParams as android.widget.FrameLayout.LayoutParams).apply { gravity = Gravity.BOTTOM; topMargin = 0; bottomMargin = dp(10) }
            clockShow()
        }.start()
        // El fin de la animación no corre si otra la corta (cambiar de canal, abrir la guía o marcar un número en esos
        // 0,2 s): el reloj quedaba escondido hasta volver a abrir la app. Se muestra igual al terminar el tiempo.
        ui.removeCallbacks(clockBack); ui.postDelayed(clockBack, 230)
    }

    // Fila de abajo como la foto de referencia del usuario (1.9.41): "Guía de TV" primero y cada canal en un recuadro
    // del mismo tamaño, con su logo grande y el nombre debajo; el marcado, más claro y un poco más grande
    // Medidas de la fila de recientes (1.9.99, pedido del usuario: "un poco más grande", ~15 % más que la 1.9.43:
    // recuadros 150x138 → 172x158, el marcado 160x146 → 184x168, logo 88 → 100, nombre 18 → 20 sp)
    private val REC_W = 172; private val REC_H = 158; private val REC_W_ON = 184; private val REC_H_ON = 168; private val REC_LOGO = 100

    private fun buildRecents() {
        val box = findViewById<LinearLayout>(R.id.recents); box.removeAllViews()
        val r = dp(18).toFloat()
        recentList.forEachIndexed { i, ch ->
            val on = i == recSel
            // Como la foto: logo arriba y nombre abajo (el de "Guía de TV", centrado); fondo gris oscuro algo transparente,
            // el marcado gris más claro
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                // "Guía de TV" medido de la foto: el ícono empieza a 1/4 de la altura y el texto queda más abajo
                setPadding(0, if (ch == null) dp(41) else dp(9), 0, 0)
                background = GradientDrawable().apply { cornerRadius = r; setColor(if (on) 0xFA303030.toInt() else 0xF0191919.toInt()) } // colores medidos de la foto de referencia (1.9.43)
            }
            if (ch == null) {
                tile.addView(ImageView(this).apply { setImageResource(R.drawable.ic_guide_list) }, LinearLayout.LayoutParams(dp(66), dp(55)).apply { bottomMargin = dp(23) })
            } else {
                val logoBox = android.widget.FrameLayout(this).apply {
                    clipToOutline = true; background = GradientDrawable().apply { cornerRadius = dp(17).toFloat(); setColor(0x00000000) }
                }
                if (ch.logo != null) {
                    logoBox.clipToOutline = !ch.logoFlat // "No redondear el logo" (/tv): el cuadro no recorta las esquinas
                    val logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                    LiveImages.recLogo(Glide.with(this), this, ch, REC_LOGO).into(logo)
                    logoBox.addView(logo, android.widget.FrameLayout.LayoutParams(-1, -1))
                } else {
                    logoBox.background = GradientDrawable().apply { cornerRadius = dp(17).toFloat(); setColor(colorFor(ch)) }
                    logoBox.addView(TextView(this).apply {
                        text = initials(ch.name); gravity = Gravity.CENTER; textSize = 34f; setTextColor(0xFFFFFFFF.toInt()); setTypeface(typeface, android.graphics.Typeface.BOLD)
                    }, android.widget.FrameLayout.LayoutParams(-1, -1))
                }
                tile.addView(logoBox, LinearLayout.LayoutParams(dp(REC_LOGO), dp(REC_LOGO)))
            }
            tile.addView(TextView(this).apply {
                text = ch?.name ?: "Guía de TV"; textSize = 20f; setTextColor(0xFFF4F4F4.toInt()); gravity = Gravity.CENTER
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(9), dp(if (ch == null) 0 else 5), dp(9), 0) // nombre a la misma altura que "Guía de TV" (1.9.51)
            }, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
            // Táctil: el primer toque marca, el segundo reproduce (como en la guía)
            tile.setOnClickListener { if (i != recSel) moveRec(i - recSel) else activateRec() }
            // 11-12: el recuadro no toma el foco de Android (al tocarlo se hacía «enfocable» solo); las flechas las maneja
            // esta pantalla con la marca propia (recSel)
            tile.isFocusable = false
            box.addView(tile, LinearLayout.LayoutParams(dp(if (on) REC_W_ON else REC_W), dp(if (on) REC_H_ON else REC_H)).apply { marginEnd = (3.5f * resources.displayMetrics.density).toInt() })
        }
        // La fila tampoco toma el foco (11-12): así Android no la desliza ni se queda con una flecha
        findViewById<android.widget.HorizontalScrollView>(R.id.recentsScroll).apply {
            isFocusable = false; descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        // El marcado queda siempre al inicio, alineado con la franja de arriba (48 dp); los anteriores se asoman a la izquierda
        box.setPadding(dp(48), dp(4), resources.displayMetrics.widthPixels, dp(4)) // alineada con la franja, que empieza a 48 dp
        scrollRec()
    }

    // Mover la marca solo repinta los dos recuadros que cambian (1.9.53: antes se rearmaba toda la fila y se volvían a
    // pedir los logos en cada flecha, lo que se notaba lento en la TV)
    private fun moveRec(d: Int) {
        val n = (recSel + d).coerceIn(0, recentList.size - 1)
        if (n == recSel) return
        val box = findViewById<LinearLayout>(R.id.recents)
        val old = recSel; recSel = n
        box.getChildAt(old)?.let { styleRec(it, false) }
        box.getChildAt(n)?.let { styleRec(it, true) }
        recentList.getOrNull(n)?.let { if (Mega.isMega(it.url) || LiveResolve.isPage(it.url)) megaPrefetch(it) else ui.removeCallbacks(megaPre) }
        preloadLater(recentList.getOrNull(n)) // reserva (1.9.114); "Guía de TV" (null) no carga nada
        scrollRec()
        touchOverlay()
    }

    private fun styleRec(tile: View, on: Boolean) {
        (tile.background as? GradientDrawable)?.setColor(if (on) 0xFA303030.toInt() else 0xF0191919.toInt()) // colores medidos de la foto de referencia (1.9.43)
        tile.layoutParams = tile.layoutParams.apply { width = dp(if (on) REC_W_ON else REC_W); height = dp(if (on) REC_H_ON else REC_H) }
    }

    // 1.9.290 (el usuario: «la franja de recientes al navegar con el mando se siente raro»): antes el marcado cambiaba de
    // tamaño al instante (empujando a los demás) y RECIÉN en el cuadro siguiente la fila empezaba a deslizarse con una
    // animación (~0,25 s): un salto y después un deslizamiento, que con la flecha mantenida se quedaba atrás. Ahora la
    // fila se corre en el MISMO cuadro que cambia la marca, a la posición exacta (los de antes del marcado miden todos lo
    // mismo), sin animación: el marcado queda siempre quieto al inicio y la fila pasa por debajo (como el Catálogo y la guía)
    private fun scrollRec() {
        val sc = findViewById<android.widget.HorizontalScrollView>(R.id.recentsScroll)
        val step = dp(REC_W) + (3.5f * resources.displayMetrics.density).toInt()
        sc.scrollTo(recSel * step, 0)
    }

    private fun activateRec() {
        val ch = recentList.getOrNull(recSel)
        hideOverlay()
        if (ch == null) { showGuide(true); return }
        if (ch.id != playing?.id) play(ch)
        zapWhenLoaded()
    }

    // Deja la franja escondida y en su lugar de abajo (sin esperar a que termine la animación de salida de arriba)
    private fun zapToBottom() {
        val z = findViewById<View>(R.id.zap)
        z.animate().cancel(); z.visibility = View.GONE; z.translationY = 0f
        z.layoutParams = (z.layoutParams as android.widget.FrameLayout.LayoutParams).apply { gravity = Gravity.BOTTOM; topMargin = 0; bottomMargin = dp(10) }
        clockShow()
    }

    private fun toggleSubs() {
        val p = player ?: return
        val off = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !off).build()
        Toast.makeText(this, if (off) "Subtítulos: sí" else "Subtítulos: no", Toast.LENGTH_SHORT).show()
    }

    // Salir con doble Atrás (como confirmación): el 1.º muestra el aviso del sistema, el 2.º (antes de 2 s) cierra
    private var backAt = 0L
    private var backToast: Toast? = null
    private fun backToExit() {
        // 13-12: con el Catálogo de base, En vivo está encima: Atrás vuelve al Catálogo sin preguntar
        if (!isTaskRoot) { finish(); return }
        val now = SystemClock.elapsedRealtime()
        if (now - backAt < 2000) { backToast?.cancel(); finish(); return }
        backAt = now
        backToast?.cancel()
        backToast = Toast.makeText(this, "Presiona Atrás otra vez para salir", Toast.LENGTH_SHORT).also { it.show() }
    }

    // ---------- Pausar y retroceder (1.9.300, pedido del usuario: «catchup», «hazlo así, los dos») ----------
    // Canales simulados (sim:): todo es video guardado: pausar, ±30 s, desde el principio del capítulo, capítulos
    // anteriores y volver al vivo; el atraso se recuerda como «cuánto detrás del vivo» y al terminar la lista se sigue
    // igual de atrasado. Canales de verdad: dentro de lo que guarda su servidor y, desde la 1.9.305, de lo ya visto en el
    // equipo (LiveRewind: hasta 1,5 min, en los canales HLS); «desde el principio» solo si el comienzo del programa
    // (de la guía) todavía está guardado. 0 peticiones (en un simulado, saltar a otro capítulo de un bucket = 1 play).
    private lateinit var ts: LiveTimeshift
    private var simShiftNext = 0L       // atraso con que se va a planear el próximo tramo del canal simulado
    private var simBehindAtStop = 0L    // atraso al salir de la app (canal simulado)
    private val TS_KEYS = intArrayOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
    private val LIVE_KEYS = intArrayOf(KeyEvent.KEYCODE_TV) // «En vivo» / «TV» del control
    private val TS_STEP = 30_000L
    // En un canal de verdad no se llega al borde más viejo de lo guardado (el servidor lo borra; lo que el reproductor
    // ya bajó queda en el disco por LiveRewind). 1.9.306: 6 s (antes 10) para poder volver algo desde el principio
    private val TS_MARGIN = 6_000L

    // El usuario entró a diferido A PROPÓSITO (pausó o retrocedió). Sin esto, un atraso por buffering NO cuenta como
    // «atrasado»: no sale el aviso ni se conserva la ventana de diferido (04-12, pedido del usuario)
    private var tsUser = false

    private fun tsState(): LiveTimeshift.State? {
        if (guide.visibility == View.VISIBLE || overlay) return null
        val b = main ?: return null; val p = b.p; val base = playing ?: return null; val c = cur ?: return null
        if (p.playbackState == Player.STATE_IDLE || p.currentTimeline.isEmpty) return null
        val paused = !p.playWhenReady
        val pl = b.src?.sim
        if (pl != null && SimChannel.isSim(c.url)) {
            val idx = p.currentMediaItemIndex.coerceIn(0, (pl.items.size - 1).coerceAtLeast(0))
            val it = pl.items.getOrNull(idx) ?: return null
            val pos = p.currentPosition.coerceAtLeast(0)
            val content = pl.contentStart + pl.items.take(idx).sumOf { x -> x.dur } + pos
            val behind = (SimChannel.now() - content).coerceAtLeast(0)
            return LiveTimeshift.State("T${it.s}:E${it.e} · ${it.title}", paused, behind, true, pos, it.dur, Long.MAX_VALUE, true, tsUser)
        }
        if (!p.isCurrentMediaItemLive || !p.isCurrentMediaItemSeekable) return null
        val w = androidx.media3.common.Timeline.Window()
        p.currentTimeline.getWindow(p.currentMediaItemIndex, w)
        // 1.9.306 (pedido del usuario: «a los segundos de entrar no permite retroceder ni pausar hasta que completa un
        // mínimo de guardado, no debería ser así»): sin mínimo; pausar al instante y volver lo que haya (con LiveRewind
        // crece hasta 1,5 min de lo ya visto). Antes: ventana de 40 s o más
        if (w.durationMs == C.TIME_UNSET) return null
        val livePos = w.defaultPositionMs
        val pos = p.currentPosition
        val behind = (livePos - pos).coerceAtLeast(0)
        val rewind = (livePos - TS_MARGIN).coerceAtLeast(0)
        val slot = Epg.slotFor(base)
        val elapsed = slot?.now?.let { progElapsed(it, slot.progress) }
        return LiveTimeshift.State(slot?.now?.title ?: base.name, paused, behind, false, pos, w.durationMs, rewind,
            elapsed != null && elapsed <= rewind, tsUser)
    }

    // Cuánto lleva el programa de la guía (ms), de su horario y su avance
    private fun progElapsed(pr: Epg.Prog, progress: Float): Long? {
        fun min(hm: String) = hm.split(':').takeIf { it.size == 2 }?.let { (h, m) -> h.toIntOrNull()?.let { hh -> m.toIntOrNull()?.let { hh * 60 + it } } }
        val a = min(pr.start) ?: return null; val z = min(pr.stop) ?: return null
        val len = ((z - a + 1440) % 1440).let { if (it == 0) 1440 else it }
        return (progress.coerceIn(0f, 1f) * len * 60_000L).toLong()
    }

    private fun simReplan(shift: Long) {
        val base = playing ?: return
        simShiftNext = if (shift > 5000) shift else 0L
        play(base, fresh = true)
    }

    private fun tsPause() { main?.p?.let { tsUser = true; it.playWhenReady = !it.playWhenReady } }

    private fun tsBack() {
        tsUser = true
        val st = tsState() ?: return; val p = main?.p ?: return
        if (st.sim) {
            if (st.posMs >= TS_STEP) p.seekTo(p.currentMediaItemIndex, st.posMs - TS_STEP) else simReplan(st.behindMs + TS_STEP)
        } else p.seekTo((p.currentPosition - TS_STEP).coerceAtLeast(p.currentPosition - (st.rewindMs - st.behindMs)))
    }

    private fun tsFwd() {
        val st = tsState() ?: return; val p = main?.p ?: return
        if (st.behindMs - TS_STEP < 5000) { tsLive(); return }
        if (st.sim) {
            if (st.posMs + TS_STEP < st.durMs - 3000) p.seekTo(p.currentMediaItemIndex, st.posMs + TS_STEP) else simReplan(st.behindMs - TS_STEP)
        } else p.seekTo(p.currentPosition + TS_STEP)
    }

    private fun tsFromStart() {
        tsUser = true
        val st = tsState() ?: return; val p = main?.p ?: return
        if (st.sim) p.seekTo(p.currentMediaItemIndex, 0)
        else {
            val slot = playing?.let { Epg.slotFor(it) } ?: return
            val el = slot.now?.let { progElapsed(it, slot.progress) } ?: return
            p.seekTo((p.currentPosition + st.behindMs - el).coerceAtLeast(0))
        }
        p.playWhenReady = true
    }

    private fun tsLive() {
        tsUser = false
        val p = main?.p ?: return
        if (SimChannel.isSim(cur?.url)) { if ((tsState()?.behindMs ?: 0) > 3000 || !p.playWhenReady) simReplan(0L) }
        else { p.seekToDefaultPosition(); p.playWhenReady = true }
    }

    private val tsCallbacks = object : LiveTimeshift.Callbacks {
        override fun state() = tsState()
        override fun pauseToggle() = tsPause()
        override fun back() = tsBack()
        override fun fwd() = tsFwd()
        override fun fromStart() = tsFromStart()
        override fun live() = tsLive()
        override fun pasts(): List<SimChannel.Past>? {
            val st = tsState()?.takeIf { it.sim } ?: return null
            val c = cur ?: return null
            return SimChannel.history(c.url, SimChannel.now() - st.behindMs)
        }
        override fun pickPast(p: SimChannel.Past) { simReplan(SimChannel.now() - p.startedAt) }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) { lastKey = e.keyCode; lastKeyAt = SystemClock.uptimeMillis(); dev.tvchile.app.FrameWatch.key() }
        // Tope al final de las filas y del menú: solo con la guía abierta (11-12, el usuario: «en la barra de abajo con Guía
        // de TV y canales recientes puedo mantener la derecha, pero al mantener la izquierda para volver no deja»). Con la
        // guía cerrada todas las flechas las maneja esta pantalla (recientes, zapping, pausar y retroceder): el tope, que
        // mira dónde dejó Android el foco, podía quedarse con la izquierda (tiene reglas solo para ella)
        if (guide.visibility == View.VISIBLE && FocusWall.blocks(this, e)) return true
        val k = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN
        // Pausar y retroceder (1.9.300): con la barra a la vista, sus teclas; Play/Pausa, Retroceder y Adelantar del control
        // la abren en los canales que lo permiten (en los demás no hacen nada)
        if (guide.visibility != View.VISIBLE && ts.key(e)) return true
        // Botón «En vivo» del control (1.9.301, pedido del usuario): si se está atrasado (pausa o retroceso), vuelve al vivo
        if (guide.visibility != View.VISIBLE && k in LIVE_KEYS) {
            if (down && e.repeatCount == 0) { val st = tsState(); if (st != null && (st.paused || st.behindMs > 3000)) { tsLive(); ts.close(); ts.refresh() } }
            return true
        }
        if (guide.visibility != View.VISIBLE && k in TS_KEYS) {
            if (down && e.repeatCount == 0 && !overlay && tsState() != null) {
                when (k) {
                    KeyEvent.KEYCODE_MEDIA_REWIND -> tsBack()
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> tsFwd()
                    KeyEvent.KEYCODE_MEDIA_PLAY -> main?.p?.playWhenReady = true
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> { tsUser = true; main?.p?.playWhenReady = false }
                    else -> tsPause()
                }
                ts.open()
            }
            return true
        }
        // CH+/CH− cambian de canal siempre; CC, subtítulos
        when (k) {
            KeyEvent.KEYCODE_CHANNEL_UP -> { if (down) zap(+1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (down) zap(-1); return true }
            KeyEvent.KEYCODE_CAPTIONS -> { if (down) toggleSubs(); return true }
        }
        // Atrás (1.9.86, pedido del usuario): con la guía abierta, la cierra y el canal sigue a pantalla completa; con el
        // canal a pantalla completa, avisa "Presiona Atrás otra vez para salir" y solo un 2.º Atrás (en 2 s) cierra la
        // app. Con los recientes abiertos (overlay), Atrás los cierra (más abajo, como antes)
        if (k == KeyEvent.KEYCODE_BACK && !overlay) {
            if (e.action == KeyEvent.ACTION_UP) {
                // 1.9.187 (pedido del usuario con foto): con la franja del canal a la vista, Atrás la cierra primero
                val z = findViewById<View>(R.id.zap)
                val f = window.decorView.findFocus()
                // 04-12 (pedido del usuario): con la guía abierta y el foco en el menú lateral, Atrás cierra el menú
                // (vuelve el foco al canal, el menú se cierra solo al salir), no cierra la guía
                if (guide.visibility == View.VISIBLE && f != null && isInside(f, sidebar)) focusSelected(0)
                else if (guide.visibility == View.VISIBLE && playing != null) showGuide(false)
                else if (z.visibility == View.VISIBLE && z.alpha > 0.05f) { ui.removeCallbacks(hideZap); hideZap.run() }
                else backToExit()
            }
            return true
        }
        // 15-12 (el usuario: «voy por la navbar del Catálogo a En vivo, la navbar se cierra y arriba/abajo me mueven por la
        // navbar y no por la guía»): con el menú CERRADO, arriba/abajo nunca lo recorren: el foco va al canal marcado
        // 15-12, 2.ª vez (el usuario: «enfoca la guía pero como forzado: al moverme enfoca la navbar y rápido la guía»): antes
        // se dejaba que Android moviera el foco (caía en el menú, que está a la izquierda de todo) y después se devolvía.
        // Ahora la flecha se resuelve ANTES: si el foco no está en la lista ni en las categorías, ni en un menú al que se
        // entró a propósito (izquierda o Menú), arriba/abajo van directo al canal marcado: el menú nunca se toca
        if (guide.visibility == View.VISIBLE && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN)) {
            val f = window.decorView.findFocus()
            val chips = findViewById<View>(R.id.chips)
            val inMenu = f != null && isInside(f, sidebar)
            val stray = f == null || (!isInside(f, list) && !isInside(f, chips) && !(inMenu && menuEntered))
            if (stray) { if (down) focusGuideNow(); return true }
            // Desde las categorías: arriba no hay nada (antes subía al menú) y abajo va al canal marcado
            if (isInside(f!!, chips)) { if (down && k == KeyEvent.KEYCODE_DPAD_DOWN) focusGuideNow(); return true }
        }
        if (guide.visibility == View.VISIBLE && wrapList(e)) return true
        // Números con la guía abierta: enfocan ese canal en la guía (1.9.154)
        if (guide.visibility == View.VISIBLE && all.isNotEmpty() && k in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            if (down) {
                digits = (digits + (k - KeyEvent.KEYCODE_0)).takeLast(4)
                showDigits(digits)
                ui.removeCallbacks(goDigits); ui.postDelayed(goDigits, 1500)
            }
            return true
        }
        if (guide.visibility == View.VISIBLE && k == KeyEvent.KEYCODE_GUIDE) { if (down && e.repeatCount == 0) guideKeyInGuide(); return true }
        if (guide.visibility != View.VISIBLE && overlay) {
            when (k) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) moveRec(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) moveRec(+1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { if (e.action == KeyEvent.ACTION_UP) activateRec(); return true }
                KeyEvent.KEYCODE_BACK -> { if (e.action == KeyEvent.ACTION_UP) hideOverlay(); return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) hideOverlay() }
                else -> if (down) hideOverlay()
            }
        }
        if (guide.visibility != View.VISIBLE && all.isNotEmpty()) {
            when (k) {
                // OK con el canal a pantalla completa: los canales recientes (ya no abre la guía; pedido del usuario)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { if (e.action == KeyEvent.ACTION_UP && !overlay) showOverlay(); return true }
                // Flechas como en la guía (1.9.171, pedido del usuario 16-11): abajo = canal siguiente (del 1 al 2),
                // arriba = el anterior (del 1 da la vuelta al último). Antes era al revés
                KeyEvent.KEYCODE_DPAD_UP -> { if (down) zap(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) zap(+1); return true }
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE -> { if (e.action == KeyEvent.ACTION_UP) showGuide(true); return true }
                // Izquierda/derecha con el canal a pantalla completa no hacen nada (1.9.301, pedido del usuario: antes
                // abrían la guía; la guía se abre con Menú o Guía, o desde «Guía de TV» de la fila que sale con OK)
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                    if (down) {
                        digits = (digits + (k - KeyEvent.KEYCODE_0)).takeLast(4)
                        zapAfterLoad = false
                        ui.removeCallbacks(hideZap); findViewById<View>(R.id.zap).apply { animate().cancel(); visibility = View.GONE }
                        showDigits(digits)
                        preheatNumber(digits)
                        ui.removeCallbacks(goDigits); ui.postDelayed(goDigits, 1500)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    // El reloj y las tareas de cada minuto solo corren con la pantalla a la vista (1.9.152: antes seguían en segundo plano)
    override fun onStart() {
        super.onStart()
        setupMonitor() // monitor de recursos (modo prueba), como se eligió en Configuración
        ui.removeCallbacks(freezeWatch); ui.postDelayed(freezeWatch, 1000) // pausar y retroceder (holdCheck)
        // Reloj como se eligió en Configuración (1.9.183): al volver de ahí se aplica al momento
        findViewById<TextView>(R.id.liveClock).let { LiveClock.style(it, inGuide = guide.visibility == View.VISIBLE) }
        clockShow()
        // Fuera de la app más de 1 min (1.9.160, pedido del usuario): el canal se vuelve a cargar al vivo, con la pantalla
        // de carga, en vez de seguir desde donde quedó pausado
        val away = if (stoppedAt > 0) SystemClock.elapsedRealtime() - stoppedAt else 0L
        stoppedAt = 0L // primero «a la vista» (el candado de 1.9.188 deja sonar solo con la pantalla a la vista)
        val base = playing
        // Canal simulado atrasado (pausa o retroceso): al volver sigue igual de atrasado, sumando lo que se estuvo fuera
        if (SimChannel.isSim(cur?.url)) simShiftNext = if (simBehindAtStop > 5000) simBehindAtStop + away else 0L
        if (away > bgMs) Epg.appOpened() // volver a la app = abrirla: la guía se revisa (1.9.301)
        // 16-12 (el usuario: «tras una suspensión anda extremadamente pegada»): al volver después de más de 1 min, lo pesado
        // de fondo (imágenes de la franja y del recuadro de todos los canales, pantallas de carga, logos, la guía por
        // internet) espera a que el canal se vea, como al abrir la app (afterStart). Antes, al volver, todo partía junto con
        // la recarga del canal y las imágenes a la vista
        if (away > bgMs) { heavyOk = false; heavyStaging = false; heavyTimer = false; heavySince = 0L; ui.removeCallbacks(heavyRun); ui.removeCallbacks(heavyStep) }
        startedAt = SystemClock.elapsedRealtime()
        if (surfaceHidden) showSurfaceAfterDraw()
        // 04-12 (el usuario: «sigue glitcheando al ir de Catálogo a En vivo»): la pantalla de carga sale ya, pero el canal se
        // vuelve a abrir recién después del primer cuadro (antes, en el mismo momento en que la pantalla volvía a dibujarse)
        if (away > bgMs && base != null && main != null) {
            showLoadCard(base)
            android.view.Choreographer.getInstance().postFrameCallback { ui.post { if (playing === base && stoppedAt == 0L && !isFinishing) play(base) } }
        }
        // Canal simulado: aunque se haya salido un rato, vuelve al capítulo y segundo que van ahora (como todos)
        else if (away > 3000L && base != null && main != null && SimChannel.isSim(cur?.url)) play(base, fresh = true)
        else player?.playWhenReady = true
        ui.removeCallbacks(bgRelease)
        zapPreloadLater(2000); ui.removeCallbacks(clockTick); clockTick.run()
        stopNetWatch?.invoke(); stopNetWatch = NetWatch.listen(this) { netBack() } // vuelve internet → se retoma el canal
    }
    // 04-12: al volver a En vivo desde el menú de otra sección, el menú llega abierto y se cierra suave (TvSidebar)
    // 04-12: al volver a En vivo desde otra sección, qué traba el hilo de la pantalla esos segundos (solo anota)
    override fun onRestart() { super.onRestart(); dev.tvchile.app.MainWatch.watch(this, "volver-envivo", 4000) }
    private var startedAt = 0L
    private var surfaceHidden = false
    // La capa del video vuelve 2 cuadros después de que la pantalla (con la guía) se dibujó
    private fun showSurfaceAfterDraw() {
        val ch = android.view.Choreographer.getInstance()
        ch.postFrameCallback { ch.postFrameCallback {
            if (!surfaceHidden || isFinishing || stoppedAt != 0L) return@postFrameCallback
            surfaceHidden = false
            video.videoSurfaceView?.visibility = View.VISIBLE
            if (guide.visibility == View.VISIBLE) startBlur()
        } }
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (::sidebar.isInitialized) TvSidebar.arriveFromMenu(this, sidebar, intent)
    }
    private var stoppedAt = 0L
    private var lastKey = 0
    private var lastKeyAt = 0L
    /** El foco entró al menú lateral a propósito (izquierda, Menú o el dedo): ahí arriba/abajo sí recorren el menú */
    private var menuEntered = false
    override fun onStop() {
        rebufAt = 0L; rebufEv = null // un pegón no se mide con la app atrás
        // 04-12 (el usuario: «estoy en Catálogo, retrocedo, vuelvo a la guía y se ve como se cierra la navbar y ahí
        // muestra la guía»): al irse a otra sección desde el menú, En vivo queda debajo con el foco en el menú abierto.
        // Ya tapada, el foco vuelve al canal marcado y el menú se cierra al instante: al volver se ve la guía de una
        val f = window.decorView.findFocus()
        if (f != null && isInside(f, sidebar)) {
            focusSelected(0)
            list.post { TvSidebar.collapseNow(this, sidebar) }
        }
        // 04-12 (el usuario: «al ir por el menú de otra sección a En vivo, primero abre el canal en pantalla completa y luego
        // carga la guía encima»): el video va en su propia capa (SurfaceView) y al volver la TV la mostraba antes de terminar
        // de dibujar la guía. Con la guía abierta, la capa del video se esconde al irse y vuelve recién cuando la guía ya se
        // dibujó (onStart). Tapada, el video no se ve igual (la guía es negra entera). 0 peticiones
        if (guide.visibility == View.VISIBLE) { surfaceHidden = true; video.videoSurfaceView?.visibility = View.INVISIBLE }
        LiveRewind.holding = false
        simBehindAtStop = tsState()?.takeIf { it.sim }?.behindMs ?: 0L
        stoppedAt = SystemClock.elapsedRealtime()
        stopDownSound()
        stopNetWatch?.invoke(); stopNetWatch = null
        LiveBandwidth.save(this)
        LivePreheat.stop(); ui.removeCallbacks(standbyLate); LiveHead.clear(); ui.removeCallbacks(monitorTick); ui.removeCallbacks(freezeWatch); dropPrev()
        super.onStop(); ui.removeCallbacks(zapPreRun); ui.removeCallbacks(previewRun); ui.removeCallbacks(clockTick); player?.pause(); stopBlur(); dropStandby()
        // 29-12: con la guía abierta, su reloj seguía corriendo con la app atrás (30 veces por segundo, para siempre)
        ui.removeCallbacks(guideTick); guideTicking = false
        spare?.p?.release(); spare = null // en segundo plano no se guarda el reproductor de repuesto
        ui.removeCallbacks(bgRelease); ui.postDelayed(bgRelease, bgMs + 5_000L)
    }
    // 1.9.174 (menos RAM): pasado 1 min atrás, al volver el canal se recarga igual (onStart), así que se suelta ya el
    // video guardado y el decodificador (queda el reproductor vacío, listo para volver a cargar)
    // 09-12: memoria cerca del límite (MemWatch) con En vivo tapado: se suelta ya el video del canal, el de repuesto y las
    // pantallas de carga (al volver se recarga al vivo, como tras 1 min atrás). A la vista no se toca nada
    // 14-12 (la TV box de Entel se cerró sin memoria tras 14 h viendo canales; el usuario: «debería ir liberando»): también
    // con En vivo a la vista se suelta todo lo que no es el canal que suena: el anterior estacionado, la reserva, el de
    // repuesto, la precarga liviana y las pantallas de carga armadas (todo se vuelve a armar solo si hace falta)
    private val memFree: () -> Unit = { ui.post {
        if (isFinishing || isDestroyed) return@post
        if (stoppedAt > 0) bgRelease.run()
        dropPrev(); if (previewing == null) dropStandby()
        spare?.p?.release(); spare = null
        LivePreheat.stop(); LiveHead.clear()
        loadBlur.evictAll(); loadSig = ""
    } }
    // 01-01-2027 (la TV box de Entel, sin memoria libre con el Catálogo abierto): en un equipo lento el canal tapado por otra
    // sección suelta su video y su decodificador a los 20 s (antes 65); al volver pasado ese rato se recarga al vivo
    private val bgMs by lazy { if (calmSlow) 15_000L else 60_000L }
    private val bgRelease = Runnable { if (stoppedAt > 0) { player?.stop(); loadBlur.evictAll(); loadSig = ""; WhiteLogos.trim() } }

    // Android pide memoria (1.9.152): se suelta lo que se puede rearmar sin cortar lo que suena ni la reserva
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level < android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return
        spare?.p?.release(); spare = null
        EpgArt.trim(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) loadBlur.evictAll()
        else loadBlur.trimToSize(loadBlur.maxSize() / 2)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) WhiteLogos.trim() // se releen del equipo
        loadSig = "" // lo soltado se vuelve a preparar en la próxima vuelta
    }
    override fun onDestroy() {
        super.onDestroy()
        dev.tvchile.app.MemWatch.unlisten(memFree)
        stopDownSound()
        loadPulse?.cancel()
        ui.removeCallbacksAndMessages(null)
        dropStandby()
        spare?.p?.release(); spare = null
        main.also { main = null }?.p?.release() // 29-12: ya sin principal, un error al soltarlo no hace nada
    }

    // Sin degradado bajo AHORA / A CONTINUACIÓN (1.9.48, el usuario lo quitó)


    private fun isInside(v: View, parent: View): Boolean {
        var p: Any? = v
        while (p is View) { if (p === parent) return true; p = p.parent }
        return false
    }

    // Bloques de 1 hora por defecto (sin EPG real todavía): "Ahora" = la hora en curso, "A continuación" = la que viene
    private val nowHour: Int get() = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) // la hora de AHORA (antes quedaba fija)
    // Minuto de la hora AHORA (antes `by lazy`: quedaba fijo en el de cuando se abrió la app)
    private val nowMin: Int get() = java.util.Calendar.getInstance().get(java.util.Calendar.MINUTE)
    // Horarios en formato de 12 horas (pedido del usuario): "10:00 – 11:00 p. m.", "11:00 p. m. – 12:00 a. m."
    private fun h12(h: Int) = ((h % 24 + 24) % 24).let { if (it % 12 == 0) 12 else it % 12 }
    private fun ampm(h: Int) = if ((h % 24 + 24) % 24 < 12) "a. m." else "p. m."
    private fun slot(h: Int) = if (ampm(h) == ampm(h + 1)) "${h12(h)}:00 – ${h12(h + 1)}:00 ${ampm(h)}"
        else "${h12(h)}:00 ${ampm(h)} – ${h12(h + 1)}:00 ${ampm(h + 1)}"
    private val slotNow get() = slot(nowHour)
    private val slotNext get() = slot(nowHour + 1)

    // Horario real de la EPG en 12 h: "4:45 – 6:15 p. m." (o con los dos sufijos si cruza el mediodía/medianoche)
    private fun hmOf(s: String): Pair<Int, Int> { val i = s.indexOf(':'); return (s.take(i.coerceAtLeast(0)).toIntOrNull() ?: 0) to (if (i >= 0) s.substring(i + 1).toIntOrNull() ?: 0 else 0) }
    // 1.9.277: armado a mano y recordado (los mismos horarios se repiten en todas las filas y en cada minuto; antes
    // String.format en cada uno)
    private val rangeMemo = HashMap<String, String>()
    private fun hm(sb: StringBuilder, h: Int, m: Int) { sb.append(h12(h)).append(':'); if (m < 10) sb.append('0'); sb.append(m) }
    private fun fmtRange(a: String, b: String): String = rangeMemo.getOrPut("$a|$b") {
        if (rangeMemo.size > 512) rangeMemo.clear()
        val (ah, am) = hmOf(a); val (bh, bm) = hmOf(b)
        val sb = StringBuilder(24)
        hm(sb, ah, am)
        if (ampm(ah) != ampm(bh)) sb.append(' ').append(ampm(ah))
        sb.append(" – "); hm(sb, bh, bm); sb.append(' ').append(ampm(bh))
        sb.toString()
    }

    // ---------- Monitor de recursos (1.9.183, solo en modo prueba) ----------
    private var monitorView: TextView? = null
    private fun setupMonitor() = try { setupMonitor0() } catch (_: Throwable) { monitorFailed() }
    private fun setupMonitor0() {
        val root = findViewById<android.widget.FrameLayout>(android.R.id.content)
        if (!LiveMonitor.on(this)) { monitorView?.let { root.removeView(it) }; monitorView = null; ui.removeCallbacks(monitorTick); return }
        if (monitorView == null) monitorView = TextView(this).apply {
            textSize = 16f; setTextColor(0xFFFFFFFF.toInt()); setPadding(dp(14), dp(10), dp(14), dp(10)); elevation = dp(20).toFloat()
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xCC000000.toInt()) }
            root.addView(this, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { leftMargin = dp(48); topMargin = dp(104) })
        }
        ui.removeCallbacks(monitorTick); monitorTick.run()
    }
    private val monitorTick: Runnable = object : Runnable {
        override fun run() {
            val v = monitorView ?: return
            // 1.9.184: lo del reproductor se lee AQUÍ, en el hilo principal (la 1.9.183 lo leía en otro hilo y el
            // reproductor cerraba la app: con el monitor encendido la app se cerraba al abrir). Si algo falla, el
            // monitor se apaga solo en vez de cerrar la app.
            val info = try {
                val b = main
                val f = b?.p?.videoFormat
                val q = if (f != null && f.width > 0) "${f.width}x${f.height}" + (if (f.height >= 2160) " (4K)" else if (f.height >= 1080) " (Full HD)" else if (f.height >= 720) " (HD)" else "") +
                    (if (f.frameRate > 0) " · ${f.frameRate.toInt()} fps" else "") else "—"
                val dec = b?.dec?.let { if (LiveDecoder.isSoftware(it, f?.sampleMimeType)) "$it (software)" else it } ?: "—"
                val start = if (LiveMonitor.lastStartMs >= 0) "%.1f s (%s)".format(LiveMonitor.lastStartMs / 1000f, LiveMonitor.lastStartKind) else "—"
                val pre = if (LivePreheat.on(this@LiveActivity)) "liviana" else "reserva"
                // La resolución del canal en su propia línea (pedido del usuario 17-11)
                "Resolución del canal $q\nÚltimo canal partió en $start\nImágenes botadas ${LiveMonitor.dropped}  ·  Cambios de calidad ${LiveMonitor.qualityChanges}\nDecodificador $dec\nPrecarga del zapping: $pre"
            } catch (e: Throwable) { monitorFailed(); return }
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                val head = try { val (mb, cpu, th) = LiveMonitor.sample(); "Memoria $mb MB  ·  Procesador $cpu %  ·  Hilos $th" } catch (_: Throwable) { "Memoria —" }
                ui.post { if (monitorView === v) v.text = head + "\n" + info }
            }
            ui.postDelayed(this, 2000)
        }
    }
    private fun monitorFailed() {
        LiveMonitor.set(this, false)
        ui.removeCallbacks(monitorTick)
        monitorView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; monitorView = null
    }

    // Hora siempre visible arriba a la derecha (12 horas), se actualiza sola
    private val clockTick = object : Runnable {
        override fun run() {
            val c = java.util.Calendar.getInstance()
            val h = c.get(java.util.Calendar.HOUR_OF_DAY); val m = c.get(java.util.Calendar.MINUTE)
            findViewById<TextView>(R.id.liveClock).text = LiveClock.text(this@LiveActivity, StringBuilder(6).also { hm(it, h, m) }, ampm(h))
            if (heavyOk) megaKeep() // los enlaces de Mega, siempre al día (solo pide algo si uno pasó los 40 min)
            // Cada minuto, con la guía abierta, el programa en curso cambia solo (sin navegar): refresca filas y hero
            if (Epg.ready) afterStart("epg") { LiveImages.preloadArt(this@LiveActivity, all); prefetchHeroArt() } // programa nuevo: su imagen, lista antes de verla
            if (Epg.ready && guide.visibility == View.VISIBLE) {
                (list.adapter as? LiveAdapter)?.refreshEpg()
                shown.getOrNull(selected)?.let { paintHero(it, selected) }
            }
            // Guía nueva cada 1 h aunque la TV quede horas en un canal (1.9.109: antes solo al abrir En vivo; la app mostró
            // «Dale Play» cuando Mega había cambiado su programación por la Teletón). Si no pasó la hora, no hace nada.
            lifecycleScope.launch {
                Epg.ensure(this@LiveActivity, net = heavyOk && SystemClock.elapsedRealtime() - startedAt > 8000) { // 04-12: por internet solo cuando el canal ya arrancó
                    if (Epg.ready && !isFinishing) {
                        (list.adapter as? LiveAdapter)?.refreshEpg()
                        shown.getOrNull(selected)?.let { paintHero(it, selected) }
                    }
                }
            }
            ui.postDelayed(this, (60 - c.get(java.util.Calendar.SECOND)) * 1000L)
        }
    }

    // Recuadro de arriba con ALTO FIJO (1.9.154, pedido del usuario: «no debe cambiar todo el tiempo»): el de un nombre
    // de 2 líneas + 2 de descripción (o 1 línea de nombre + 3 de descripción, lo que sea mayor). La imagen ocupa ese alto
    // siempre; la descripción usa las líneas que dejan libres el nombre (3 con nombre de 1 línea, 2 con nombre de 2)
    private fun fixHeroHeight() {
        val row = heroName.parent.parent as View
        val nameLH = heroName.lineHeight; val descLH = heroDesc.lineHeight
        val head = dp(34) + dp(10) + dp(14)
        val text = maxOf(head + 2 * nameLH + 2 * descLH, head + nameLH + 3 * descLH)
        heroTextH = text
        row.layoutParams = row.layoutParams.apply { height = row.paddingTop + maxOf(text, dp(169)) }
    }
    private var heroTextH = 0
    // Descripción del recuadro de arriba (08-12, pedido del usuario con imagen de referencia): si el texto cabe entero en
    // sus líneas con un ancho más corto (72 %), se usa ese ancho (no llega hasta el borde); si no cabe, usa todo el ancho
    // y se corta en el último punto que cabe (SentenceFit)
    private fun setHeroDesc(text: String) {
        heroDescText = text
        val full = (heroDesc.width.takeIf { it > 0 } ?: heroName.width)
        var pad = 0
        if (full > 0 && text.isNotEmpty()) {
            val narrow = (full * HERO_DESC_NARROW).toInt()
            val lay = android.text.StaticLayout.Builder.obtain(text, 0, text.length, heroDesc.paint, narrow)
                .setIncludePad(heroDesc.includeFontPadding).build()
            if (lay.lineCount <= heroDesc.maxLines) pad = full - narrow
        }
        if (heroDesc.paddingRight != pad) heroDesc.setPadding(0, 0, pad, 0)
        SentenceFit.set(heroDesc, text) // corta en el último punto que cabe
    }
    private val HERO_DESC_NARROW = 0.90f
    private fun descLinesFor(name: String): Int {
        val w = heroName.width - heroName.paddingLeft - heroName.paddingRight
        val nameLines = if (w > 0 && heroName.paint.measureText(name) > w) 2 else 1
        val free = heroTextH - dp(34) - dp(10) - dp(14) - nameLines * heroName.lineHeight
        return (free / heroDesc.lineHeight).coerceIn(1, 3)
    }

    // Mientras se navega rápido, el recuadro de arriba (imagen, nombre y descripción) se actualiza cuando el foco se
    // detiene un momento, no en cada canal que se pasa (1.9.54, rendimiento); un paso suelto lo actualiza al instante
    private var heroPending: Pair<Api.Channel, Int>? = null
    private val heroRun = Runnable { heroPending?.let { (c, i) -> heroPending = null; paintHero(c, i); warmHeroLogos(i); warmHeroArt(i) } }
    // 29-12: la imagen del recuadro de arriba de los vecinos (±2) queda decodificada de fondo (EpgArt.warm): al moverse
    // por la guía sale en el mismo cuadro sin leer ni decodificar nada en el hilo de la pantalla. Primero las más lejanas,
    // así las más cercanas quedan como las más nuevas en la memoria
    private fun heroArtOf(c: Api.Channel) = listOfNotNull(Epg.slotFor(c)?.now?.image, c.image).firstOrNull { !EpgArt.failed(it) }
    private fun warmHeroArt(i: Int) {
        val list = shown
        if (list.isEmpty()) return
        EpgArt.warm(listOf(-2, 2, -1, 1).mapNotNull { d -> list.getOrNull(i + d)?.let { heroArtOf(it) } })
    }
    // 16-12: el logo blanco del recuadro de arriba de los canales vecinos (±3) queda dibujado de fondo a su medida: al
    // moverse por la guía sale en el mismo cuadro (sin leer ni dibujar nada en el hilo de la pantalla)
    private fun heroWlSize(ch: Api.Channel) = dp(200 * ch.whiteLogoScale / 100) to dp(34 * ch.whiteLogoScale / 100)
    private fun warmHeroLogos(i: Int) {
        val list = shown
        if (list.isEmpty()) return
        val jobs = (-3..3).mapNotNull { d -> list.getOrNull(i + d)?.takeIf { it.whiteLogo != null } }.map { c -> heroWlSize(c).let { (w, h) -> Triple(c, w, h) } }
        WhiteLogos.prepareAsync(this, jobs)
    }
    private fun heroLater(ch: Api.Channel, idx: Int) {
        preloadLater(ch) // reserva: si el foco se queda 0,6 s en este canal, se empieza a cargar en silencio (1.9.114)
        previewLater(ch) // y si se queda 7 s, se ve en el recuadro de arriba (09-11)
        ui.removeCallbacks(heroRun)
        // 16-12 (el usuario: «optimiza al máximo la navbar»): al volver del menú lateral (o de las categorías) al MISMO canal,
        // el recuadro de arriba ya lo muestra igual: antes se rearmaba entero (textos, imagen y logo) y eso obligaba a
        // reacomodar toda la guía justo mientras el menú se cerraba
        if (heroPending == null && heroKey(ch) == heroShown) return
        if ((list.layoutManager as? CenterLayoutManager)?.instant == true) { heroPending = ch to idx; ui.postDelayed(heroRun, 160) }
        // Un paso suelto: en el cuadro siguiente (1.9.169), así el cambio de canal en la lista se dibuja primero y no
        // espera a que se arme el recuadro de arriba (imagen, logo y textos)
        else { heroPending = ch to idx; ui.post(heroRun) }
    }

    private var heroArtId: Int? = null
    private val heroBgs = HashMap<Int, GradientDrawable>()
    private var zapArtId: Int? = null
    // Recuadro de arriba sin imagen: el logo del canal (o sus iniciales)
    private fun heroNoArt(ch: Api.Channel) {
        Glide.with(this).clear(heroArt); heroArt.setImageDrawable(null)
        if (ch.logo != null) {
            heroLogo.visibility = View.VISIBLE; heroIni.visibility = View.GONE
            LiveImages.heroLogo(Glide.with(this), this, ch).into(heroLogo)
        } else {
            heroLogo.visibility = View.GONE; heroIni.visibility = View.VISIBLE; heroIni.text = initials(ch.name)
        }
    }

    // Imagen del recuadro de arriba AL INSTANTE (1.9.131, pedido del usuario): sale de EpgArt, ya guardada en el equipo
    // y en memoria, en el mismo cuadro. Si la del programa todavía no está, mientras se baja (va primero en la cola) se
    // ve la de fondo del canal si ya está o, si no, el logo; al llegar se pone sola (si el canal sigue marcado). Si una
    // falla, la siguiente; si fallan todas, el logo (como en la 1.9.111).
    private fun showHeroArt(ch: Api.Channel, arts: List<String>) {
        val first = arts.firstOrNull { !EpgArt.failed(it) } ?: return heroNoArt(ch)
        val bmp = EpgArt.get(first)
        if (bmp != null) { setHeroArt(bmp); return }
        val later = arts.dropWhile { it != first }.drop(1).firstNotNullOfOrNull { if (EpgArt.failed(it)) null else EpgArt.get(it) }
        if (later != null) setHeroArt(later) else heroNoArt(ch)
        EpgArt.fetchNow(first) { if (heroArtId == ch.id && !isDestroyed) showHeroArt(ch, arts) }
    }
    private fun setHeroArt(b: android.graphics.Bitmap) {
        heroLogo.visibility = View.GONE; heroIni.visibility = View.GONE
        if ((heroArt.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap === b) return
        Glide.with(this).clear(heroArt); heroArt.setImageBitmap(b)
    }

    // Adelanto de las imágenes del recuadro de arriba de TODOS los canales: programa actual, el siguiente y el fondo
    // del canal (las ya guardadas no se vuelven a bajar)
    private var heroSig = 0
    private var heroSigAt = 0L
    private fun prefetchHeroArt() {
        if (all.isEmpty()) return
        val urls = LinkedHashSet<String>()
        val nexts = ArrayList<String>()
        for (ch in all) { val s = Epg.slotFor(ch); s?.now?.image?.let { urls.add(it) }; ch.image?.let { urls.add(it) }; s?.next?.image?.let { nexts.add(it) } }
        val warm = HashSet<String>(urls) // al aire + fondos: las que pasan a memoria (las siguientes quedan en el equipo)
        urls.addAll(nexts)
        // Cada minuto: si son las mismas imágenes que la vez anterior, no hay nada nuevo que bajar ni preparar (1.9.152)
        // (cada 30 min se repasa igual: reintenta las que fallaron y las que faltaban)
        val sig = urls.hashCode() * 31 + all.size
        val now = SystemClock.elapsedRealtime()
        if (sig == heroSig && now - heroSigAt < 30 * 60_000L) { prepareLoadCards(); return }
        heroSig = sig; heroSigAt = now
        EpgArt.prefetch(this, urls, warm)
        prepareLoadCards()
    }

    // Lo que muestra el recuadro de arriba: el canal (el mismo objeto de la lista), si suena y el programa al aire
    private var heroShown: List<Any?>? = null
    private fun heroKey(ch: Api.Channel): List<Any?> = listOf(ch, playing?.id == ch.id, Epg.slotFor(ch)?.now)

    private fun paintHero(ch: Api.Channel, idx: Int) {
        heroShown = heroKey(ch)
        // Mega: si el canal queda marcado, su enlace se saca de una vez (al tocarlo ya está listo)
        if ((Mega.isMega(ch.url) || LiveResolve.isPage(ch.url)) && ch !== playing) megaPrefetch(ch) else ui.removeCallbacks(megaPre)
        heroArt.background = heroBgs.getOrPut(colorFor(ch)) { GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(colorFor(ch), 0xFF0B0D10.toInt())) }
        val hSlot = Epg.slotFor(ch)
        // Imagen: 1.º la del PROGRAMA en curso (EPG); si no carga, la de fondo del canal (/tv); si tampoco, el logo
        // (1.9.111, pedido del usuario: si la imagen del programa falla, no quedarse con el fondo de color)
        val arts = listOfNotNull(hSlot?.now?.image, ch.image).distinct()
        heroArtId = ch.id
        showHeroArt(ch, arts)
        heroLabel.text = if (ch.id == playing?.id) "ESTÁS VIENDO" else "EN VIVO"
        // Logo blanco del canal (subido en /tv) a la izquierda de la etiqueta; sin logo, no aparece
        val wl = findViewById<ImageView>(R.id.heroWlogo)
        if (ch.whiteLogo != null) {
            // Tamaño elegido por canal en /tv (100 % = 34 dp de alto, hasta 200 dp de ancho). Blanco y sin recuadro
            // (08-12: el usuario probó el sello blanco de la demo «B» y lo quiso como antes)
            val (w, h) = heroWlSize(ch)
            if (wl.layoutParams.height != h) wl.layoutParams = wl.layoutParams.apply { height = h }
            wl.maxWidth = w
            wl.visibility = View.VISIBLE; WhiteLogos.show(wl, ch, now = false) // 16-12: si no está listo a esta medida, se prepara de fondo
        }
        else { WhiteLogos.clear(wl); wl.visibility = View.GONE }
        // Con guía: en grande el NOMBRE DEL PROGRAMA y debajo el horario (+ la descripción del canal si tiene).
        // Sin guía: el nombre del canal y su descripción (o el texto genérico), como antes.
        heroDesc.maxLines = descLinesFor(if (hSlot?.now != null) hSlot.now.title else ch.name)
        heroDesc.visibility = View.VISIBLE
        if (hSlot?.now != null) {
            heroName.text = hSlot.now.title
            // Solo la descripción del programa (si no tiene, la del canal de /tv); sin la línea del horario (1.9.105,
            // pedido del usuario: el horario ya está en la fila AHORA)
            setHeroDesc(hSlot.now.desc ?: ch.description ?: "")
        } else {
            heroName.text = ch.name
            setHeroDesc(ch.description ?: "Canal en directo · ${ch.category} · $slotNow")
        }
        heroDescCheck()
    }

    // La descripción nunca se ve con una línea cortada por la mitad (08-12, pedido del usuario con foto en un celular
    // en modo TV): el cálculo de líneas usa el alto teórico de cada línea, pero con la letra Inter y su relleno el
    // nombre puede ocupar más. Ya dibujado, se mide cuántas líneas de la descripción caben de verdad dentro del
    // recuadro y, si son menos, se deja en esas (y se vuelve a cortar en el último punto que cabe).
    private fun heroDescCheck(retry: Boolean = true) {
        heroDesc.post {
            val l = heroDesc.layout
            val row = heroName.parent.parent as? android.view.ViewGroup
            if (l == null || row == null || row.height == 0 || !heroDesc.isLaidOut) { if (retry) heroDescCheck(false); return@post }
            val r = android.graphics.Rect(); heroDesc.getDrawingRect(r); row.offsetDescendantRectToMyCoords(heroDesc, r)
            val avail = row.height - row.paddingBottom - r.top - heroDesc.paddingTop
            var fit = 0
            while (fit < minOf(l.lineCount, heroDesc.maxLines) && l.getLineBottom(fit) <= avail) fit++
            if (fit < minOf(l.lineCount, heroDesc.maxLines)) {
                heroDesc.maxLines = fit.coerceAtLeast(1)
                heroDesc.visibility = if (fit == 0) View.INVISIBLE else View.VISIBLE
                val t = heroDescText
                setHeroDesc(t)
            } else if (heroDesc.visibility != View.VISIBLE && fit > 0) heroDesc.visibility = View.VISIBLE
        }
    }
    private var heroDescText = ""

    // ---------- Lista (dos tarjetas: AHORA / A CONTINUACIÓN, bloques de 1 hora) ----------
    inner class LiveAdapter(private val chans: List<Api.Channel>, private val onFocus: (Api.Channel, Int) -> Unit, private val onClick: (Api.Channel) -> Unit) : RecyclerView.Adapter<LiveAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val chanCell: View = v.findViewById(R.id.chanCell)
            val nowCell: View = v.findViewById(R.id.nowCell); val nextCell: View = v.findViewById(R.id.nextCell)
            val prog: TextView = v.findViewById(R.id.prog)
            val num: TextView = v.findViewById(R.id.num); val logo: ImageView = v.findViewById(R.id.logo); val ini: TextView = v.findViewById(R.id.ini)
            val logoBox: View = v.findViewById(R.id.logoBox); val eq: View = v.findViewById<View>(R.id.eq).also { (it as? EqView)?.driven = true }
            val name: TextView = v.findViewById(R.id.name); val time: TextView = v.findViewById(R.id.time)
            val track: View = v.findViewById(R.id.track); val bar: View = v.findViewById(R.id.bar)
            val nameNext: TextView = v.findViewById(R.id.nameNext); val timeNext: TextView = v.findViewById(R.id.timeNext)
            var ch: Api.Channel? = null
            // Fondos creados una sola vez por fila (1.9.54, rendimiento): al moverse solo se les cambia el color
            private val r = dp(14).toFloat() // bloques bien redondeados (pedido del usuario)
            val chanBg = GradientDrawable().apply { cornerRadius = r }
            val nextBg = GradientDrawable().apply { cornerRadius = r }
            val nowOff = GradientDrawable().apply { cornerRadius = r }
            // AHORA del canal elegido (1.9.55, pedido del usuario): mismo azul grisáceo de la fila y borde azul más sutil
            val nowOn = GradientDrawable().apply { cornerRadius = r; setColor(0xFF222933.toInt()); setStroke(dp(2), 0xB31E88E5.toInt()) }
            var painted: Boolean? = null
        }
        fun indexOf(c: Api.Channel?): Int? = chans.indexOfFirst { it.id == c?.id }.takeIf { it >= 0 }
        fun repaint(h: VH) { val pos = h.bindingAdapterPosition; if (pos != RecyclerView.NO_POSITION) paint(h, pos == selected) }

        // AHORA / A CONTINUACIÓN + barra de avance de una fila (guía real si la hay; si no, el bloque de 1 hora)
        fun bindEpg(h: VH) {
            val ch = h.ch ?: return
            val slot = Epg.slotFor(ch)
            // 1.9.169 (rendimiento): los textos solo se tocan si cambian (cambiar un texto vuelve a medir la fila) y la barra
            // de avance se dibuja con escala en vez de cambiarle el ancho: antes cada fila nueva al navegar dejaba pendiente
            // un cambio de ancho que obligaba a rearmar TODA la lista en el cuadro siguiente
            if (slot?.now != null) {
                setIf(h.prog, slot.now.title); setIf(h.time, rangeOf(slot.now))
                setIf(h.nameNext, slot.next?.title ?: "Programación")
                setIf(h.timeNext, slot.next?.let { rangeOf(it) } ?: "")
                h.bar.scaleX = slot.progress
            } else {
                setIf(h.prog, "En directo"); setIf(h.time, slotNow)
                setIf(h.nameNext, "Programación"); setIf(h.timeNext, slotNext)
                h.bar.scaleX = nowMin / 60f
            }
        }
        private fun setIf(tv: TextView, t: String) { if (tv.text.toString() != t) tv.text = t }
        // Horario «10:00 – 11:00 p. m.» de cada programa, armado una sola vez
        private val ranges = HashMap<Epg.Prog, String>()
        private fun rangeOf(p: Epg.Prog) = ranges.getOrPut(p) { fmtRange(p.start, p.stop) }
        // Número de cada canal en la lista completa, calculado una vez (antes se buscaba en toda la lista en cada fila)
        private val numOf: Map<Int, String> = HashMap<Int, String>().also { m -> all.forEachIndexed { i, c -> m[c.id] = (i + 1).toString() } }

        // Rehace AHORA / A CONTINUACIÓN de las filas visibles (sin tocar el foco): se llama cada minuto para que el
        // programa cambie solo al cruzar la hora, sin tener que navegar.
        fun refreshEpg() {
            for (i in 0 until list.childCount) (list.getChildViewHolder(list.getChildAt(i)) as? VH)?.let { bindEpg(it) }
        }
        // Tamaños fijos puestos una sola vez (1.9.54): todas las filas miden lo mismo que la elegida (1.9.50, pedido del
        // usuario: 90 dp, letra y logo grandes). Así, al moverse por la guía no se vuelve a medir nada
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_row2, parent, false)).also { h ->
            h.itemView.layoutParams = h.itemView.layoutParams.apply { height = dp(90) }
            h.name.textSize = 21f; h.prog.textSize = 22f; h.time.textSize = 18f // 1.9.107: un poco más grandes (pedido del usuario)
            // Número del canal en blanco, negrita y más grande en todas las filas (1.9.55, foto de referencia del usuario)
            h.num.textSize = 22f; h.num.setTextColor(0xFFFFFFFF.toInt()); h.num.setTypeface(h.num.typeface, android.graphics.Typeface.BOLD)
            h.num.layoutParams = h.num.layoutParams.apply { width = dp(38) }
            h.nameNext.textSize = 22f; h.timeNext.textSize = 18f
            h.logoBox.layoutParams = h.logoBox.layoutParams.apply { width = dp(66); height = width }
            h.chanCell.background = h.chanBg; h.nextCell.background = h.nextBg; h.nowCell.background = h.nowOff
            h.bar.layoutParams = h.bar.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
            h.bar.pivotX = 0f; h.bar.scaleX = 0f
            // Escuchas creadas UNA vez por fila (1.9.169): antes se creaban de nuevo en cada fila que aparecía al navegar
            h.itemView.setOnFocusChangeListener { _, has ->
                val pos = h.bindingAdapterPosition
                if (has && pos != RecyclerView.NO_POSITION && pos != selected) {
                    selected = pos
                    repaintVisible() // todas las filas a la vista, no solo la anterior: siempre UN solo canal marcado (07-11)
                }
                paint(h, h.bindingAdapterPosition == selected)
                val ch = h.ch
                if (has && ch != null && pos != RecyclerView.NO_POSITION) onFocus(ch, pos)
            }
            // Pantalla táctil: el primer toque solo marca el canal (y lo centra); tocar de nuevo el marcado lo reproduce.
            // Con el control, las flechas ya marcan el canal (foco), así que OK lo reproduce (pedido del usuario)
            h.itemView.setOnClickListener {
                val pos = h.bindingAdapterPosition
                val ch = h.ch
                if (pos == RecyclerView.NO_POSITION || ch == null) return@setOnClickListener
                if (pos != selected) {
                    // 1.9.162 (pedido del usuario: «sigue enfocando y después centrando»; usa un celular en modo TV con el
                    // dedo): PRIMERO se centra la fila tocada y DESPUÉS se marca, en el mismo cuadro (antes se marcaba y el
                    // centrado iba al cuadro siguiente con post)
                    val v = h.itemView
                    val center = (list.paddingTop + list.height - list.paddingBottom) / 2
                    val dy = v.top + v.height / 2 - center
                    if (dy != 0) { list.stopScroll(); list.scrollBy(0, dy) }
                    selected = pos
                    repaintVisible() // todas las filas a la vista, no solo la anterior: siempre UN solo canal marcado (07-11)
                    paint(h, true); onFocus(ch, pos)
                    return@setOnClickListener
                }
                onClick(ch)
            }
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = chans[position]
            val same = holder.ch === ch // la misma fila vuelve con el mismo canal: logo y nombre ya están puestos
            holder.ch = ch
            // El número es el del canal en la lista completa (el mismo que se marca con los números del control)
            setIf(holder.num, numOf[ch.id] ?: "")
            setIf(holder.name, ch.name)
            bindEpg(holder) // AHORA / A CONTINUACIÓN + barra (guía real si la hay; si no, bloque de 1 hora)
            if (!same) {
                if (ch.logo != null) {
                    holder.ini.text = ""; holder.logoBox.backgroundTintList = android.content.res.ColorStateList.valueOf(0x00000000) // 1.9.84: sin fondo blanco (asomaba en las esquinas de logos ya redondeados)
                    // "No redondear el logo" (/tv): el cuadro no recorta las esquinas y el logo va entero (sin estirarlo a
                    // llenar el cuadro). Se pone en cada fila porque las filas se reusan entre canales.
                    holder.logoBox.clipToOutline = !ch.logoFlat
                    holder.logo.scaleType = if (ch.logoFlat) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                    LiveImages.rowLogo(Glide.with(holder.itemView), holder.itemView.context, ch).into(holder.logo)
                } else {
                    Glide.with(holder.itemView).clear(holder.logo)
                    holder.logoBox.clipToOutline = true
                    holder.logo.setImageDrawable(null); holder.ini.text = initials(ch.name)
                    holder.logoBox.backgroundTintList = android.content.res.ColorStateList.valueOf(colorFor(ch))
                }
            }
            paint(holder, position == selected)
        }
        // Tres tarjetas negras: CANAL | AHORA | A CONTINUACIÓN (el canal no se mezcla con la programación). El canal elegido (tenga o no el foco: en el celular en modo TV no hay foco) marca TODA la fila:
        // las tres tarjetas se aclaran (#262626) y solo el programa actual (AHORA) lleva borde blanco, más el número en
        // blanco y las barritas de "sonando" (pedido del usuario, 05-11).
        // Repinta todas las filas a la vista según "selected". Antes solo se despintaba la anterior si se encontraba en ese
        // momento; con la lista moviéndose rápido a veces no estaba y quedaban varias marcadas (pedido del usuario, 07-11:
        // "solo 1 canal debe estar enfocado, nunca varios")
        fun repaintVisible() {
            for (i in 0 until list.childCount) {
                val vh = list.getChildViewHolder(list.getChildAt(i)) as? VH ?: continue
                paint(vh, vh.bindingAdapterPosition == selected)
            }
        }
        // Las filas que vuelven de la reserva de la lista (recién salidas de pantalla) no pasan por onBind: se repintan al
        // volver, así nunca reaparece una fila con la marca vieja
        override fun onViewAttachedToWindow(holder: VH) {
            super.onViewAttachedToWindow(holder)
            paint(holder, holder.bindingAdapterPosition == selected)
        }

        private fun paint(holder: VH, on: Boolean) {
            // Barritas: en el canal que está sonando de fondo (no en el que solo está marcado)
            val eqVis = if (holder.ch?.id == playing?.id) View.VISIBLE else View.GONE
            if (holder.eq.visibility != eqVis) { holder.eq.visibility = eqVis; guideLayers?.refresh() }
            if (holder.painted == on) return // nada cambió: no se toca nada (1.9.54, rendimiento)
            holder.painted = on
            // Canal elegido: azul grisáceo de la foto de referencia del usuario (#222933, 1.9.55; antes gris #262626)
            val bg = if (on) 0xFF222933.toInt() else 0xFF141414.toInt()
            // Bloque del canal redondeado en sus cuatro esquinas, también al inicio (pedido del usuario, 1.9.33)
            holder.chanBg.setColor(bg); holder.nextBg.setColor(bg); holder.nowOff.setColor(bg)
            // AHORA del canal elegido: más claro que el resto de la fila, borde blanco y texto en negrita (opción 2 elegida)
            holder.nowCell.background = if (on) holder.nowOn else holder.nowOff
            // La línea de la barrita se aclara en la fila elegida para que se siga viendo sobre el fondo más claro
            holder.track.setBackgroundColor(if (on) 0xFF5A5A5A.toInt() else 0xFF3A3A3A.toInt())
            holder.prog.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        override fun getItemCount() = chans.size
    }

    private fun initials(name: String) = name.split(SPACES).mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString("").uppercase()
    private fun colorFor(ch: Api.Channel): Int {
        val colors = intArrayOf(0xFF2563EB.toInt(), 0xFF16A34A.toInt(), 0xFFE11D48.toInt(), 0xFFDB2777.toInt(), 0xFFF97316.toInt(), 0xFF7C3AED.toInt(), 0xFF0EA5E9.toInt())
        return colors[(ch.id.coerceAtLeast(0)) % colors.size]
    }
}

// Lista que deja el canal enfocado siempre al centro; en los primeros y últimos canales no puede pasar del borde,
// así que ahí queda arriba o abajo (pedido del usuario).
class CenterLayoutManager(ctx: android.content.Context) : LinearLayoutManager(ctx) {
    /** true mientras se navega rápido: el centrado es instantáneo (sin animación que se quede atrás). */
    var instant = false
    private var pendingCenter = -1
    private var rowH = 0
    /** Deja la fila `pos` al centro en la próxima vez que la lista se acomode (antes de dibujarse) */
    fun centerOn(pos: Int, row: Int) { pendingCenter = pos; rowH = row; requestLayout() }
    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        if (pendingCenter >= 0 && height > 0 && state.itemCount > 0) {
            val off = ((height - paddingTop - paddingBottom - rowH) / 2).coerceAtLeast(0)
            val p = pendingCenter.coerceIn(0, state.itemCount - 1); pendingCenter = -1
            scrollToPositionWithOffset(p, off)
        }
        super.onLayoutChildren(recycler, state)
    }
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        val parentCenter = (parent.paddingTop + parent.height - parent.paddingBottom) / 2
        val childCenter = getDecoratedTop(child) + getDecoratedMeasuredHeight(child) / 2
        val dy = childCenter - parentCenter
        if (dy == 0) return false
        // Siempre al instante, sin animación de desplazamiento (1.9.153, pedido del usuario: no le gusta el «scroll» al
        // navegar la guía); `instant` sigue sirviendo para demorar el recuadro de arriba al navegar rápido
        parent.stopScroll(); parent.scrollBy(0, dy)
        return true
    }
}

private const val WARM_ROWS = 16
// Arranque tranquilo (17-12): cuánto anda el canal antes de lo de fondo, el tope si no parte y el espacio entre tareas
private const val CALM_SLOW_MS = 15_000L
private const val CALM_MS = 3_000L
private const val CALM_MAX_SLOW_MS = 40_000L
private const val CALM_MAX_MS = 12_000L
private const val HEAVY_GAP_SLOW_MS = 3_000L
private const val HEAVY_GAP_MS = 800L
// En orden: lo que se ve primero al usar la guía o el zapping (imágenes y logos), después lo de la red y al final lo que es
// para otra sección (el banner del Catálogo)
private val HEAVY_ORDER = listOf("epg", "vecinos", "logos", "dns", "epgnet", "mega", "page", "banner")
private const val UA = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/130 Mobile Safari/537.36 TVChileApp"
