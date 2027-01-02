package dev.tvchile.app.phone

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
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
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.LiveAudio
import dev.tvchile.app.tv.LiveRenderersFactory
import dev.tvchile.app.tv.LiveGain
import dev.tvchile.app.tv.PlayLauncher
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import dev.tvchile.app.Mega
import dev.tvchile.app.LiveResolve
import dev.tvchile.app.LiveWarm
import dev.tvchile.app.tv.LiveKeyStart
import android.os.SystemClock

// "En vivo" en el celular (1.9.32+, pedido del usuario con foto de referencia, con nuestro diseño): el canal suena
// arriba (imagen estirada, calidad fija, sin opción para cambiarla) y debajo su nombre y descripción, las categorías y
// la guía con los bloques de la TV (CANAL con número, logo y nombre | AHORA | A CONTINUACIÓN). Tocar un canal lo pone
// a sonar arriba sin salir; el botón de pantalla completa abre el reproductor de siempre. El último canal se recuerda
// en el equipo (SharedPreferences "live", lastId, igual que en la TV).
// Consumo: un solo canal a la vez, directo del servidor del canal al equipo; 0 peticiones a la API por canal.
@OptIn(UnstableApi::class)
class PhoneLiveActivity : ComponentActivity(), dev.tvchile.app.tv.Presence.Watching {
    // 15-12: el canal que suena, para el panel /familias (conectado / viendo e historial)
    override fun watching(): dev.tvchile.app.tv.Presence.Item? = playing?.let { dev.tvchile.app.tv.Presence.Item("l", "canal:${it.id}", it.name) }
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) } // 1.9.231: tamaño de letra
    private var all: List<Api.Channel> = emptyList()
    private var filter = "Todos"
    private var playing: Api.Channel? = null
    // Enlaces de respaldo (09-11): `cur` es el enlace que suena de `playing` (el principal o un respaldo, índice `alt`)
    private var cur: Api.Channel? = null
    private var alt = 0
    private var everReady = false
    private fun failover(): Boolean {
        val base = playing ?: return false
        dev.tvchile.app.tv.LiveFallback.next(base, alt) ?: return false
        play(base, altIdx = alt + 1)
        return true
    }
    private var player: ExoPlayer? = null
    private var http: OkDataSource.Factory? = null
    // Mega (mega:<id>): el enlace con token lo saca el equipo (Mega.kt); si vence a mitad, se pide otro (3 cada 10 min)
    private var megaJob: Job? = null
    private val megaRetries = ArrayDeque<Long>()
    private var pagePost: Pair<Int, String>? = null
    private lateinit var video: PlayerView
    private val prefs by lazy { getSharedPreferences("live", MODE_PRIVATE) }
    private val rows = mutableListOf<Pair<Api.Channel, View>>()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    // Horarios en 12 horas, bloques de 1 hora (sin guía de programación todavía)
    private val nowHour: Int get() = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) // la hora de AHORA (antes quedaba fija)
    private val nowMin: Int get() = java.util.Calendar.getInstance().get(java.util.Calendar.MINUTE) // el minuto de AHORA (antes quedaba fijo)
    private fun h12(h: Int) = ((h % 24 + 24) % 24).let { if (it % 12 == 0) 12 else it % 12 }
    private fun ampm(h: Int) = if ((h % 24 + 24) % 24 < 12) "a. m." else "p. m."
    private fun slot(h: Int) = if (ampm(h) == ampm(h + 1)) "${h12(h)}:00 – ${h12(h + 1)}:00 ${ampm(h)}"
        else "${h12(h)}:00 ${ampm(h)} – ${h12(h + 1)}:00 ${ampm(h + 1)}"
    // Horario real de la EPG en 12 h: "4:45 – 6:15 p. m." (o con los dos sufijos si cruza el mediodía/medianoche)
    private fun hmOf(s: String): Pair<Int, Int> { val i = s.indexOf(':'); return (s.take(i.coerceAtLeast(0)).toIntOrNull() ?: 0) to (if (i >= 0) s.substring(i + 1).toIntOrNull() ?: 0 else 0) }
    private fun fmtRange(a: String, b: String): String {
        val (ah, am) = hmOf(a); val (bh, bm) = hmOf(b)
        // 1.9.287: armado a mano (String.format leía el formato en cada fila de la guía); mismo texto
        return if (ampm(ah) == ampm(bh)) "${h12(ah)}:${mm(am)} – ${h12(bh)}:${mm(bm)} ${ampm(ah)}"
        else "${h12(ah)}:${mm(am)} ${ampm(ah)} – ${h12(bh)}:${mm(bm)} ${ampm(bh)}"
    }
    private fun mm(m: Int) = if (m in 0..9) "0$m" else m.toString()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.tvchile.app.tv.Epg.appOpened() // la guía se revisa en cada apertura (1.9.301)
        dev.tvchile.app.StartupReport.first(this, "envivo-cel") // 22-11: medición del arranque
        dev.tvchile.app.tv.LiveEdges.install(this) // 11-12: aviso de cada cambio a otro servidor de GTD
        // Que la pantalla no se apague mientras se ve TV (pedido del usuario: se apagaba por inactividad)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_phone_live)
        video = findViewById(R.id.liveVideo)
        // El video ocupa el ancho en 16:9
        video.layoutParams = video.layoutParams.apply { height = portraitVideoHeight() }
        findViewById<View>(R.id.back).setOnClickListener { if (isFull) setFull(false) else finish() }
        // 02-12 (el usuario: «al poner en pantalla completa un canal en vivo como que abre de nuevo el canal, no mantiene
        // el mismo»): antes abría OTRO reproductor (PlayerActivity) con el mismo canal y se volvía a cargar desde cero.
        // Ahora la pantalla completa es este mismo video agrandado: gira a horizontal y esconde la guía y las barras
        // del sistema; el canal sigue sonando sin cortarse. Atrás o el botón vuelven a la vista normal
        findViewById<View>(R.id.full).setOnClickListener { setFull(!isFull) }
        fsInit()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (fsGuideOpen) fsGuide(false) else if (isFull) setFull(false) else finish() }
        })
        // 03-12 (pedido del usuario): la barra de abajo también en En vivo; tocar «En vivo» otra vez sube la guía
        PhoneNav.attach(this, PhoneNav.Tab.LIVE) { findViewById<android.widget.ScrollView>(R.id.liveList).smoothScrollTo(0, 0) }
        // Abierta con el celular ya girado: pantalla completa de una
        if (isPhone() && resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) setFull(true, byRotation = true)
        LiveAudio.active = true // las barritas siempre se ven en el celular
        dev.tvchile.app.tv.LiveMaster.init(this) // 02-01-2027: listas principales de Mega recordadas, como en la TV
        prefs.getString("megaLast", null)?.let { Mega.prefetch(this, it) } // Mega: adelantar el token
        prefs.getString("pageLast", null)?.let { LiveResolve.prefetch(this, it) }
        // Último canal page: (TeleClásica): abrir ya su sesión, en paralelo a cargar la lista (LiveWarm, 1.9.96)
        prefs.getString("warmPage", null)?.let { pg -> LiveResolve.known(this, pg)?.let { LiveWarm.warm(it, LiveResolve.UA, LiveResolve.headers(pg)) } }
        // Último canal: empieza a sonar YA con lo guardado en el equipo, sin esperar la lista de la API (1.9.113)
        Api.channelFrom(prefs.getString("lastCh", null))?.let { play(it) }
        lifecycleScope.launch {
            Api.ensureConfig(this@PhoneLiveActivity)
            all = try { Api.live(this@PhoneLiveActivity) } catch (e: Exception) { emptyList() }
            dev.tvchile.app.tv.WhiteLogos.preload(this@PhoneLiveActivity, all) // logos blancos: guardados en el equipo
            dev.tvchile.app.tv.LiveImages.preloadLogos(this@PhoneLiveActivity, all, tv = false) // logos al instante
            // Mega: su enlace se saca en segundo plano apenas se abre En vivo (1.9.62, el usuario lo quiere instantáneo):
            // al elegir el canal ya está listo. Se reusa 1 h, así que abrir la app seguido no recarga la página
            megaKeep() // 02-01-2027: todos los de Mega, de a uno (antes solo el primero)
            // page: con m3u8 guardado en el servidor, se recuerda en el equipo; solo se saca por adelantado si no hay ninguno
            all.filter { LiveResolve.isPage(it.url) }.forEach { ch ->
                val r = ch.resolved
                if (r != null) LiveResolve.remember(this@PhoneLiveActivity, LiveResolve.pageOf(ch.url), r)
                else LiveResolve.prefetch(this@PhoneLiveActivity, LiveResolve.pageOf(ch.url))
            }
            if (all.isEmpty()) {
                findViewById<TextView>(R.id.empty).apply { text = "No hay canales."; visibility = View.VISIBLE }
                return@launch
            }
            val last = prefs.getInt("lastId", -1)
            buildChips()
            playOrAdopt(all.firstOrNull { it.id == last } ?: all[0])
            show()
            // Guía EPG (archivos estáticos de la web): aparte para no demorar los canales; al llegar, se repinta
            // Primero la guía guardada en el equipo (al instante) y después la recién bajada, en silencio (1.9.98)
            lifecycleScope.launch {
                dev.tvchile.app.tv.Epg.ensure(this@PhoneLiveActivity, all) {
                    if (dev.tvchile.app.tv.Epg.ready && !isFinishing) { show(); playing?.let { setHero(it) } }
                }
            }
        }
    }

    // ---------- Reproductor ----------
    private var keyStart: LiveKeyStart? = null
    private val gain = LiveGain() // volumen del canal (09-11)
    private var warmFor: Int? = null // canal que empezó con una sesión precargada (LiveWarm)
    private fun ensurePlayer(): ExoPlayer = player ?: run {
        val http = OkDataSource.Factory().setLive().setUserAgent(UA).setAllowCrossProtocolRedirects(true).setTransferListener(dev.tvchile.app.tv.LiveRedirect.listener)
            .setConnectTimeoutMs(5000).setReadTimeoutMs(20000) // 11-12: conectar, 5 s como máximo (antes 15; ver LiveActivity)
        this.http = http
        ExoPlayer.Builder(this, LiveRenderersFactory(this, gain))
            .experimentalSetDynamicSchedulingEnabled(true) // 1.9.182: el motor solo despierta cuando tiene algo que hacer
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(dev.tvchile.app.tv.SimMaster.wrap(dev.tvchile.app.tv.LiveMaster.wrap(dev.tvchile.app.tv.LiveHead.wrap(http)), dev.tvchile.app.tv.SimMaster.files(UA, http, null))).setLoadErrorHandlingPolicy(policy).setDrmSessionManagerProvider(dev.tvchile.app.tv.LiveDrm.provider(http)))
            // Arrancar antes: mostrar la imagen con ~1 s guardado (antes 2,5 s), sin achicar el búfer que
            // protege de los cortes (min/máx se quedan grandes: el usuario rechazó achicarlo en la 1.9.26)
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(50000, 50000, 1000, 2000).setTargetBufferBytes(dev.tvchile.app.tv.GatedLoadControl.LIVE_BUFFER_BYTES).build())
            // ABR con estimación inicial baja: arranca bajo y sube solo, entre segmentos y sin pausa (1.9.72)
            .setBandwidthMeter(dev.tvchile.app.tv.LiveBandwidth.get(this)) // una sola medición, recordada (1.9.163)
            // Menos cambios de calidad (1.9.185): sube igual, pero solo baja si le quedan menos de 8 s de video
            .setTrackSelector(androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this,
                androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.Factory(10_000, 8_000, 25_000, 0.75f)))
            .build().also { p ->
                // Candado (1.9.188): con la pantalla atrás (pantalla completa, una película, otra app) el canal no suena
                p.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying && stoppedAt > 0) p.playWhenReady = false }
                })
                keyStart = LiveKeyStart(p) // empezar en la primera imagen completa (1.9.94)
                // Subtítulos apagados; la calidad la maneja el reproductor solo (ABR), sube sin pausa
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).setMinVideoSize(854, 480).build() // nunca bajo 480p
                p.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { fsPeekDone() } // pantalla completa: se va la carga del canal nuevo
                    override fun onPlaybackStateChanged(state: Int) {
                        findViewById<View>(R.id.videoLoading).visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                        // Canal simulado 24/7 (29-11): se acabó la lista → se calcula qué va ahora
                        if (state == Player.STATE_ENDED && dev.tvchile.app.tv.SimChannel.isSim(cur?.url)) {
                            val b0 = playing ?: return
                            val wait = if (android.os.SystemClock.elapsedRealtime() - simStartedAt < 5000) 2000L else 0L
                            ui.postDelayed({ if (playing === b0 && !isFinishing && player?.playbackState == Player.STATE_ENDED) play(b0, fresh = true) }, wait)
                        }
                        if (state == Player.STATE_READY) {
                            policy.startup = false // ya se ve: el reproductor aguanta solo los cortes (LiveErrorPolicy)
                            hideDown()
                            // Enlaces de respaldo: este funcionó (si es un respaldo, se recuerda 3 h)
                            if (!everReady) { everReady = true; val b0 = playing; val c0 = cur; if (b0 != null && c0 != null) dev.tvchile.app.tv.LiveFallback.worked(this@PhoneLiveActivity, b0, alt, c0.url) }
                            pagePost?.let { (id, m) -> pagePost = null; lifecycleScope.launch { Api.saveResolved(id, m) } }
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        // Sin internet (1.9.197): no está caído; se espera y se retoma solo cuando vuelve la conexión
                        if (!dev.tvchile.app.tv.NetWatch.online(this@PhoneLiveActivity)) {
                            waitingNet = true; p.stop()
                            findViewById<View>(R.id.videoLoading).visibility = View.GONE
                            showDown(playing, offline = true)
                            return
                        }
                        // Tras un corte largo quedó detrás de lo que guarda el servidor: sigue en el vivo, mismo reproductor
                        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { keyStart?.arm(); p.seekToDefaultPosition(); p.prepare(); return }
                        // 29-12: un trozo que el servidor ya botó (404): lo mismo, ver LiveActivity
                        if (everReady && cur?.let { !dev.tvchile.app.tv.SimChannel.isSim(it.url) } == true && dev.tvchile.app.tv.LiveErrorPolicy.goneSegment(error) && goneSkip.take()) {
                            keyStart?.arm(); p.seekToDefaultPosition(); p.prepare(); return
                        }
                        // Sesión precargada que ya no servía: se vuelve a la lista maestra (sin sacar nada de la página)
                        val wc = cur
                        if (wc != null && warmFor == wc.id && wc.resolved != null) { warmFor = null; start(p, wc.resolved, LiveResolve.UA, LiveResolve.headers(LiveResolve.pageOf(wc.url))); return }
                        // Dirección final recordada (salto del redirector) que ya no sirve: se olvida y se abre la original (1.9.163)
                        if (wc != null && !everReady && dev.tvchile.app.tv.LiveRedirect.has(wc.url)) { dev.tvchile.app.tv.LiveRedirect.forget(wc.url); start(p, wc.url, wc.userAgent() ?: UA, wc.extraHeaders(), wc.drm); return }
                        val base = playing
                        val ch = cur
                        // Enlaces de respaldo (09-11): si el enlace NO llegó a arrancar, se pasa enseguida al siguiente
                        val more = base != null && dev.tvchile.app.tv.LiveFallback.next(base, alt) != null
                        val special = ch != null && (Mega.isMega(ch.url) || LiveResolve.isPage(ch.url))
                        if (more && !everReady && !special && failover()) return
                        // Mega: lo más probable es que el token venció al recargar la lista en vivo: se saca uno nuevo
                        if (base != null && special && megaRetry()) { play(base, fresh = true); return }
                        // 11-12 (pedido del usuario: «quitarle todas las reconexiones, que solo reconecte cuando se va el
                        // internet y vuelve»): ya no se reabre el mismo enlace (antes hasta 2 veces por minuto). El reproductor
                        // ya insistió solo (LiveErrorPolicy): el siguiente enlace del canal o, si no hay, el aviso de caído
                        val fault = dev.tvchile.app.tv.LiveErrorPolicy.appFault(error) // 25-12: ver seenRetry
                        val seen = everReady
                        if (!(fault && seen) && failover()) return
                        if (base != null && seen && seenRetry()) {
                            reportReopen(base, error)
                            if (fault) Runtime.getRuntime().gc()
                            ui.post { if (playing === base && !isFinishing) play(base, fresh = special) }
                            return
                        }
                        if (fault && seen && failover()) return
                        base?.let { dev.tvchile.app.tv.LiveFallback.forget(this@PhoneLiveActivity, it) }
                        findViewById<View>(R.id.videoLoading).visibility = View.GONE
                        lastErr = error
                        showDown(playing)
                    }
                })
                video.player = p
                player = p
            }
    }

    // Llegó la lista: si el canal que ya suena es el mismo (arrancado con lo guardado), solo se toma su versión al
    // día sin cortarlo; si no, se reproduce el de la lista
    private fun playOrAdopt(ch: Api.Channel) {
        val cur = playing
        if (cur != null && Api.samePlayback(cur, ch)) {
            playing = ch
            gain.setChannel(ch.volume, smooth = true) // si cambió el volumen en /tv, se toma sin cortar
            prefs.edit().putString("lastCh", Api.channelJson(ch)).apply()
            findViewById<TextView>(R.id.videoName).text = ch.name
            setHero(ch)
            for ((c, v) in rows) paint(v, c.id == ch.id)
        } else play(ch)
    }

    private val policy = dev.tvchile.app.tv.LiveErrorPolicy()
    private fun megaKeep() = Mega.prefetchAll(this, all.filter { Mega.isMega(it.url) }.map { Mega.idOf(it.url) })
    // 02-01-2027: al empezar a deslizar hacia un canal mega: o page:, su comienzo a la memoria (LiveHead)
    private fun preheat(base: Api.Channel) {
        val ch = dev.tvchile.app.tv.LiveFallback.pick(this, base).second
        val app = applicationContext
        if (Mega.isMega(ch.url)) {
            val id = Mega.idOf(ch.url); Mega.prefetch(this, id)
            dev.tvchile.app.tv.LivePreheat.warm(listOf(dev.tvchile.app.tv.LivePreheat.Spec(ch.url, Mega.UA, Mega.headers(), link = { Mega.instant(app, id) }, seg = true)))
        } else if (LiveResolve.isPage(ch.url)) ch.resolved?.let { r ->
            dev.tvchile.app.tv.LivePreheat.warm(listOf(dev.tvchile.app.tv.LivePreheat.Spec(ch.url, LiveResolve.UA, LiveResolve.headers(LiveResolve.pageOf(ch.url)), link = { r }, seg = true)))
        }
    }

    // `base` es el canal de la lista; `altIdx`, qué enlace usar (0 = principal, 1.. = respaldos). Sin `altIdx`: si es el
    // mismo canal (reintento) sigue con el mismo enlace; si no, el respaldo que funcionó hace poco o el principal
    private fun play(base: Api.Channel, fresh: Boolean = false, altIdx: Int? = null) {
        val again = playing === base
        if (!again || altIdx != null) megaRetries.clear()
        playing = base
        alt = altIdx ?: if (again) alt else dev.tvchile.app.tv.LiveFallback.pick(this, base).first
        val ch = base.variants().getOrElse(alt) { alt = 0; base } // el enlace que se va a reproducir (mismo id y nombre)
        cur = ch
        dev.tvchile.app.tv.LiveFallback.setActive(base, ch, alt) // la guía sigue al enlace que suena
        everReady = false
        gain.setChannel(ch.volume) // volumen del canal (el de /tv)
        prefs.edit().putInt("lastId", ch.id).putString("lastCh", Api.channelJson(base)).apply()
        hideDown()
        findViewById<TextView>(R.id.videoName).text = ch.name
        // Logo blanco del canal (subido en /tv): al lado de "EN VIVO", en vez del nombre; sin logo, el nombre como antes
        val wl = findViewById<ImageView>(R.id.videoWlogo)
        if (ch.whiteLogo != null) {
            wl.visibility = View.VISIBLE; findViewById<TextView>(R.id.videoName).visibility = View.GONE
            // Tamaño elegido por canal en /tv (100 % = 28 dp de alto, hasta 180 dp de ancho)
            val d = resources.displayMetrics.density
            val h = (28 * ch.whiteLogoScale / 100f * d).toInt(); val w = (180 * ch.whiteLogoScale / 100f * d).toInt()
            if (wl.layoutParams.height != h) wl.layoutParams = wl.layoutParams.apply { height = h }
            wl.maxWidth = w
            dev.tvchile.app.tv.WhiteLogos.show(wl, ch) // guardado en el equipo: sale al instante
        } else {
            dev.tvchile.app.tv.WhiteLogos.clear(wl); wl.visibility = View.GONE
            findViewById<TextView>(R.id.videoName).visibility = View.VISIBLE
        }
        setHero(ch)
        if (isFull && fsVisible) fsBind()
        val p = ensurePlayer()
        megaJob?.cancel(); megaJob = null
        pagePost = null
        warmFor = null
        dev.tvchile.app.tv.LivePreheat.stop()
        // Para precargar la sesión al volver a abrir En vivo: solo si el último canal es page: (LiveWarm)
        if (LiveResolve.isPage(ch.url)) prefs.edit().putString("warmPage", LiveResolve.pageOf(ch.url)).apply()
        else prefs.edit().remove("warmPage").apply()
        if (LiveResolve.isPage(ch.url) && !fresh && ch.resolved != null) {
            // page: m3u8 ya guardado por otra app (para todos): al instante
            prefs.edit().putString("pageLast", LiveResolve.pageOf(ch.url)).apply()
            LiveResolve.remember(this, LiveResolve.pageOf(ch.url), ch.resolved)
            // Si la sesión del canal ya se abrió por adelantado (LiveWarm, 1.9.96), se entra directo a la lista
            // real (se salta el primer paso del servidor, que tarda de 1 a 20 s). Si se está abriendo, se espera
            val m3u8 = ch.resolved
            val hdr = LiveResolve.headers(LiveResolve.pageOf(ch.url))
            LiveWarm.warm(m3u8, LiveResolve.UA, hdr) // sin precarga: se abre aquí (con pedido doble si tarda)
            if (LiveWarm.pending(m3u8)) p.stop()
            megaJob = lifecycleScope.launch {
                val u = LiveWarm.take(m3u8)
                if (cur !== ch || isFinishing) return@launch
                warmFor = if (u != null) ch.id else null
                start(p, u ?: m3u8, LiveResolve.UA, hdr)
            }
            maybeRefreshPage(ch)
        } else if (dev.tvchile.app.tv.SimChannel.isSim(ch.url)) {
            // Canal simulado 24/7 (sim:<nombre>, 29-11): el capítulo que va según el reloj, desde su segundo
            p.stop()
            findViewById<View>(R.id.videoLoading).visibility = View.VISIBLE
            megaJob = lifecycleScope.launch {
                val pl = dev.tvchile.app.tv.SimChannel.plan(this@PhoneLiveActivity, ch.url)
                if (cur !== ch || isFinishing) return@launch
                if (pl == null) {
                    if (failover()) return@launch
                    findViewById<View>(R.id.videoLoading).visibility = View.GONE
                    downWhy = "no se pudo armar el canal simulado"; showDown(playing ?: ch)
                    return@launch
                }
                http?.setUserAgent(pl.ua ?: UA)?.setDefaultRequestProperties(pl.headers)
                policy.failFast = false; policy.startup = true
                simStartedAt = android.os.SystemClock.elapsedRealtime()
                p.setMediaItems(pl.urls.map { androidx.media3.common.MediaItem.fromUri(it) }, 0, pl.startMs); p.prepare(); p.playWhenReady = true
            }
        } else if (Mega.isMega(ch.url) || LiveResolve.isPage(ch.url)) {
            if (Mega.isMega(ch.url)) prefs.edit().putString("megaLast", Mega.idOf(ch.url)).apply()
            else prefs.edit().putString("pageLast", LiveResolve.pageOf(ch.url)).apply()
            // 02-01-2027: con el enlace ya listo parte en este mismo momento, como cualquier canal
            val now = if (!fresh && Mega.isMega(ch.url)) Mega.instant(this, Mega.idOf(ch.url)) else null
            if (now != null) { Mega.used(Mega.idOf(ch.url), now); start(p, now, Mega.UA, Mega.headers()) }
            else {
            // El enlace se saca aquí, en el equipo (unos segundos)
            p.stop()
            findViewById<View>(R.id.videoLoading).visibility = View.VISIBLE
            megaJob = lifecycleScope.launch {
                val u = if (Mega.isMega(ch.url)) Mega.resolve(this@PhoneLiveActivity, Mega.idOf(ch.url), fresh)
                        else LiveResolve.resolve(this@PhoneLiveActivity, LiveResolve.pageOf(ch.url), fresh)
                if (cur !== ch || isFinishing) return@launch
                if (u == null) {
                    if (failover()) return@launch // no se pudo sacar el enlace: se sigue con el respaldo
                    findViewById<View>(R.id.videoLoading).visibility = View.GONE
                    downWhy = "no se pudo sacar el enlace"; showDown(playing ?: ch)
                    return@launch
                }
                val ua = if (Mega.isMega(ch.url)) Mega.UA else LiveResolve.UA
                val hdr = if (Mega.isMega(ch.url)) Mega.headers() else LiveResolve.headers(LiveResolve.pageOf(ch.url))
                if (LiveResolve.isPage(ch.url) && alt == 0) pagePost = ch.id to u // un respaldo page: no pisa el del principal
                start(p, u, ua, hdr)
            }
            }
        } else start(p, dev.tvchile.app.tv.LiveRedirect.use(ch.url) ?: ch.url, ch.userAgent() ?: UA, ch.extraHeaders(), ch.drm) // con las cabeceras del canal (09-11); sin el salto del redirector si ya se conoce (1.9.163)
        for ((c, v) in rows) paint(v, c.id == ch.id)
    }

    // Arriba: con guía, el NOMBRE DEL PROGRAMA en grande y debajo el horario (+ la descripción del canal si tiene);
    // sin guía, el nombre del canal y su descripción (o el texto genérico), como antes.
    private fun setHero(ch: Api.Channel) {
        val s = dev.tvchile.app.tv.Epg.slotFor(ch)
        if (s?.now != null) {
            findViewById<TextView>(R.id.heroName).text = s.now.title
            // Horario y, debajo, la descripción del programa si tiene; si no, la del canal (/tv)
            dev.tvchile.app.tv.SentenceFit.set(findViewById(R.id.heroDesc), fmtRange(s.now.start, s.now.stop) + ((s.now.desc ?: ch.description)?.let { "\n$it" } ?: ""))
        } else {
            findViewById<TextView>(R.id.heroName).text = ch.name
            dev.tvchile.app.tv.SentenceFit.set(findViewById(R.id.heroDesc), ch.description ?: "Canal en directo · ${ch.category} · ${slot(nowHour)}")
        }
    }

    private fun maybeRefreshPage(ch: Api.Channel) {
        if (System.currentTimeMillis() - ch.resolvedAt < 24 * 60 * 60_000L) return
        lifecycleScope.launch {
            val u = LiveResolve.resolveHttpOnly(LiveResolve.pageOf(ch.url)) ?: return@launch
            if (u != ch.resolved) Api.saveResolved(ch.id, u)
        }
    }

    private fun start(p: ExoPlayer, url: String, ua: String, headers: Map<String, String>, drm: org.json.JSONObject? = null) {
        http?.setUserAgent(ua)?.setDefaultRequestProperties(headers)
        policy.failFast = cur?.let { Mega.isMega(it.url) } == true // solo Mega se rinde al instante ante un 403 (1.9.118)
        policy.startup = true // hasta que se vea, un canal muerto no se reintenta una y otra vez (como la TV)
        // La calidad la sube el reproductor solo (ABR), sin pausa; no se fuerza ni se escalona a mano
        // .mpd (DASH) o .m3u8 (HLS), con DRM si el canal lo trae (ClearKey/Widevine/PlayReady, 1.9.85)
        val item = dev.tvchile.app.tv.LiveDrm.mediaItem(url, drm)
        keyStart?.arm()
        p.setMediaItem(item); p.prepare(); p.playWhenReady = true
    }


    // 25-12 (el usuario: «marca Canales temporalmente sin señal siendo que se estaba reproduciendo bien y si salgo y vuelvo
    // sigue funcionando»): un canal que YA se veía y cuyo reproductor se detuvo con un error de verdad (por falta de memoria
    // de la app, o el siguiente enlace no existe) se vuelve a abrir solo, lo mismo que salir y volver; el aviso de caído sale
    // solo si al reabrirlo tampoco se ve. NO es un vigilante: el reproductor ya se rindió y si no quedaría el aviso puesto.
    // Hasta 2 veces cada 5 min
    private val goneSkip = dev.tvchile.app.tv.LiveErrorPolicy.Budget(2, 60_000L)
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

    // ---------- Categorías ----------
    private fun buildChips() {
        val box = findViewById<LinearLayout>(R.id.chips); box.removeAllViews()
        val cats = listOf("Todos") + all.map { it.category }.distinct()
        for (c in cats) {
            val on = c == filter
            val chip = TextView(this).apply {
                text = c; textSize = 17f; gravity = Gravity.CENTER; includeFontPadding = false
                setPadding(dp(18), 0, dp(18), 0); isClickable = true
                background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(if (on) 0xFFFFFFFF.toInt() else 0xFF1A1A1A.toInt()) }
                setTextColor(if (on) 0xFF000000.toInt() else 0xFFEDEDED.toInt())
                setOnClickListener { filter = c; buildChips(); show() }
            }
            box.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginEnd = dp(8) })
        }
    }

    // ---------- Guía ----------
    // AHORA cae entero en la pantalla y A CONTINUACIÓN solo se asoma (pedido del usuario), en cualquier ancho:
    // pantalla − margen (16) − canal (112) − separaciones (8 + 8) − lo que se asoma (30)
    private val nowW by lazy {
        val screenDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        dp((screenDp - 16 - 112 - 8 - 8 - 30).toInt().coerceIn(150, 320))
    }

    private fun show() {
        findViewById<View>(R.id.hdNow).layoutParams = findViewById<View>(R.id.hdNow).layoutParams.apply { width = nowW + dp(8) }
        val box = findViewById<LinearLayout>(R.id.channels); box.removeAllViews(); rows.clear()
        for (ch in all.filter { filter == "Todos" || it.category == filter }) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_phone_live_row, box, false)
            row.findViewById<View>(R.id.nowCell).layoutParams = row.findViewById<View>(R.id.nowCell).layoutParams.apply { width = nowW }
            row.findViewById<TextView>(R.id.num).text = (all.indexOfFirst { it.id == ch.id } + 1).toString()
            row.findViewById<TextView>(R.id.name).text = ch.name
            bindRowEpg(ch, row) // AHORA / A CONTINUACIÓN + barra (guía real si la hay; si no, bloque de 1 hora)
            // Logo sin ficha (pedido del usuario); sin logo, las iniciales en el color del canal
            val logo = row.findViewById<ImageView>(R.id.logo); val ini = row.findViewById<TextView>(R.id.ini)
            if (ch.logo != null) { ini.text = ""; dev.tvchile.app.tv.LiveImages.phoneLogo(Glide.with(this), this, ch).into(logo) }
            else { ini.text = initials(ch.name); ini.setTextColor(colorFor(ch)) }
            paint(row, ch.id == playing?.id)
            row.setOnClickListener { if (ch.id != playing?.id) play(ch) }
            box.addView(row); rows.add(ch to row)
        }
    }

    // AHORA / A CONTINUACIÓN + barra de avance de una fila (guía real si la hay; si no, el bloque de 1 hora)
    // 29-12 (rendimiento, como la guía de la TV en la 1.9.169): la barra de avance se dibuja con escala (no cambiándole
    // el ancho después de medir: cada fila dejaba pendiente un cambio que obligaba a volver a medir TODA la guía, al
    // abrirla, al cambiar de categoría y cada minuto) y los textos solo se tocan si cambian
    private fun bindRowEpg(ch: Api.Channel, row: View) {
        val bar = row.findViewById<View>(R.id.bar)
        if (bar.tag == null) { bar.tag = true; bar.pivotX = 0f; bar.layoutParams = bar.layoutParams.apply { width = android.view.ViewGroup.LayoutParams.MATCH_PARENT } }
        val slot = dev.tvchile.app.tv.Epg.slotFor(ch)
        if (slot?.now != null) {
            setIf(row, R.id.prog, slot.now.title)
            setIf(row, R.id.time, fmtRange(slot.now.start, slot.now.stop))
            setIf(row, R.id.nameNext, slot.next?.title ?: "Programación")
            setIf(row, R.id.timeNext, slot.next?.let { fmtRange(it.start, it.stop) } ?: "")
            bar.scaleX = slot.progress.coerceIn(0f, 1f)
        } else {
            setIf(row, R.id.prog, "En directo")
            setIf(row, R.id.time, slot(nowHour))
            setIf(row, R.id.nameNext, "Programación")
            setIf(row, R.id.timeNext, slot(nowHour + 1))
            bar.scaleX = (nowMin / 60f).coerceIn(0f, 1f)
        }
    }
    private fun setIf(row: View, id: Int, t: String) { val v = row.findViewById<TextView>(id); if (v.text.toString() != t) v.text = t }

    // Cada minuto refresca AHORA / A CONTINUACIÓN de las filas y el hero, para que el programa cambie solo
    private val epgTick = object : Runnable {
        override fun run() {
            megaKeep() // los enlaces de Mega, al día (solo pide algo si uno pasó los 40 min)
            if (dev.tvchile.app.tv.Epg.ready) {
                for ((c, v) in rows) bindRowEpg(c, v)
                playing?.let { setHero(it) }
                if (fsVisible) fsBind()
            }
            // Guía nueva cada 1 h aunque la pantalla quede abierta (1.9.109); si no pasó la hora, no hace nada
            lifecycleScope.launch {
                dev.tvchile.app.tv.Epg.ensure(this@PhoneLiveActivity) {
                    if (dev.tvchile.app.tv.Epg.ready && !isFinishing) { for ((c, v) in rows) bindRowEpg(c, v); playing?.let { setHero(it) } }
                }
            }
            val c = java.util.Calendar.getInstance()
            ui.postDelayed(this, (60 - c.get(java.util.Calendar.SECOND)) * 1000L)
        }
    }

    // Bloques negros redondeados en sus cuatro esquinas. El canal que suena: la fila más clara y
    // más alta, AHORA con borde blanco y texto en negrita, número en blanco y las barritas azules
    // 29-12 (rendimiento): solo se repinta la fila que cambia de estado. Antes, al cambiar de canal se repintaban las ~86
    // filas (3 fondos nuevos y otro alto cada una: toda la guía se volvía a medir); ahora, la que deja de sonar y la nueva
    private fun paint(row: View, on: Boolean) {
        if (row.getTag(R.id.chanCell) == on) return
        row.setTag(R.id.chanCell, on)
        val r = dp(14).toFloat()
        val bg = if (on) 0xFF262626.toInt() else 0xFF141414.toInt()
        // Bloque del canal redondeado en sus cuatro esquinas, también al inicio (pedido del usuario)
        row.findViewById<View>(R.id.chanCell).background = GradientDrawable().apply { cornerRadius = r; setColor(bg) }
        row.findViewById<View>(R.id.nowCell).background = GradientDrawable().apply {
            cornerRadius = r; setColor(if (on) 0xFF383838.toInt() else bg); if (on) setStroke(dp(3), 0xFFFFFFFF.toInt())
        }
        row.findViewById<View>(R.id.nextCell).background = GradientDrawable().apply { cornerRadius = r; setColor(bg) }
        row.findViewById<View>(R.id.eq).visibility = if (on) View.VISIBLE else View.GONE
        row.findViewById<View>(R.id.track).setBackgroundColor(if (on) 0xFF5A5A5A.toInt() else 0xFF3A3A3A.toInt())
        row.findViewById<TextView>(R.id.num).setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFFB5B5B5.toInt())
        row.findViewById<TextView>(R.id.prog).setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        row.layoutParams = row.layoutParams.apply { height = dp(if (on) 98 else 84) }
    }

    override fun onStart() {
        if (lock != Lock.NONE && tilt.canDetectOrientation()) tilt.enable()
        super.onStart()
        if (!fsBusy) layerX(0f) // 15-12: el video nunca queda corrido fuera de la pantalla al volver (sonido sin imagen)
        // Fuera más de 1 min (1.9.160, pedido del usuario): el canal se vuelve a cargar al vivo, no sigue lo de antes
        val away = if (stoppedAt > 0) android.os.SystemClock.elapsedRealtime() - stoppedAt else 0L
        stoppedAt = 0L // primero «a la vista» (candado 1.9.188)
        val base = playing
        if (away > 60_000L) dev.tvchile.app.tv.Epg.appOpened() // la guía se revisa al volver (1.9.301)
        if (away > 60_000L && base != null && player != null) play(base)
        else if (away > 3000L && base != null && player != null && dev.tvchile.app.tv.SimChannel.isSim(cur?.url)) play(base, fresh = true) // simulado: al segundo que va
        else player?.playWhenReady = true
        // Vuelve internet (1.9.197): si el canal quedó sin conexión, con aviso o con error, se vuelve a abrir solo
        stopNetWatch?.invoke(); stopNetWatch = dev.tvchile.app.tv.NetWatch.listen(this) {
            val b = playing; val p = player
            if (stoppedAt == 0L && !isFinishing && b != null && (waitingNet || downShown() || p == null || p.playerError != null || p.playbackState == androidx.media3.common.Player.STATE_IDLE)) {
                waitingNet = false
                ui.postDelayed({ if (stoppedAt == 0L && !isFinishing && playing === b) play(b, fresh = true) }, 1500)
            }
        }
        ui.removeCallbacks(epgTick); ui.post(epgTick)
    }
    // ---- Pantalla completa dentro de la misma pantalla (02-12): mismo reproductor, sin volver a abrir el canal ----
    private var isFull = false
    private fun portraitVideoHeight() = resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) } * 9 / 16

    // 03-12 (pedido del usuario: «al girar en horizontal el celular, el reproductor quede en pantalla completa»):
    // girar el celular entra a pantalla completa y volver a pararlo sale, como YouTube. Con el botón, la pantalla se
    // queda en esa posición hasta que el celular de verdad quede así (si no, al salir con el celular acostado volvería
    // a entrar sola); ahí vuelve a seguir el giro. Solo en celulares (en una tablet acostada se sigue viendo la guía).
    private enum class Lock { NONE, LANDSCAPE, PORTRAIT }
    private var lock = Lock.NONE
    private fun isPhone() = resources.configuration.smallestScreenWidthDp < 600
    // 12-12 (el usuario: «a veces cuando aprieto el botón de ampliar, se gira horizontalmente y luego vuelve a vertical»):
    // antes, a la PRIMERA lectura del sensor con el celular de lado se le devolvía el giro a Android (UNSPECIFIED). Si
    // el celular tiene la rotación automática apagada, Android lo ponía vertical al tiro (y la app salía de pantalla
    // completa); y con la rotación encendida, Android todavía no se convencía del giro (espera que se estabilice) y
    // también volvía un momento a vertical. Ahora el giro se le devuelve solo si el celular quedó así 0,7 s seguidos
    // (TILT_SETTLE_MS) y, para dejar la pantalla acostada, solo con la rotación automática encendida; con la rotación
    // apagada se queda en pantalla completa hasta tocar el botón (como YouTube). 0 peticiones
    private var tiltDeg = -1
    private var tiltPending = false
    private fun autoRotate() = runCatching {
        android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
    }.getOrDefault(false)
    private fun tiltWants(deg: Int): Boolean {
        if (deg < 0) return false
        val upright = deg <= 25 || deg >= 335 || deg in 155..205
        val lying = deg in 65..115 || deg in 245..295
        return (lock == Lock.LANDSCAPE && lying) || (lock == Lock.PORTRAIT && upright)
    }
    private val tiltCheck = Runnable {
        tiltPending = false
        if (lock == Lock.NONE || !tiltWants(tiltDeg)) return@Runnable
        if (lock == Lock.LANDSCAPE && !autoRotate()) return@Runnable // rotación apagada: acostada hasta el botón
        lock = Lock.NONE
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    private val tilt by lazy {
        object : android.view.OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN || lock == Lock.NONE) return
                tiltDeg = deg
                if (tiltWants(deg)) { if (!tiltPending) { tiltPending = true; ui.postDelayed(tiltCheck, TILT_SETTLE_MS) } }
                else if (tiltPending) { tiltPending = false; ui.removeCallbacks(tiltCheck) }
            }
        }
    }

    private fun setFull(on: Boolean, byRotation: Boolean = false) {
        isFull = on
        val ctl = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        findViewById<View>(R.id.liveList).visibility = if (on) View.GONE else View.VISIBLE
        PhoneNav.hide(this, on)
        findViewById<android.widget.ImageButton>(R.id.full).setImageResource(if (on) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        findViewById<View>(R.id.full).contentDescription = if (on) "Salir de pantalla completa" else "Pantalla completa"
        if (on) {
            ctl.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            ctl.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        if (!byRotation) {
            val landNow = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            when {
                on && !landNow -> { lock = Lock.LANDSCAPE; requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
                !on && landNow && isPhone() -> { lock = Lock.PORTRAIT; requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT }
                else -> { lock = Lock.NONE; requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            }
            tiltDeg = -1; tiltPending = false; ui.removeCallbacks(tiltCheck)
            if (lock != Lock.NONE && tilt.canDetectOrientation()) tilt.enable()
        }
        fsEnter(on)
        fitVideo()
    }

    // Alto del video: toda la pantalla en pantalla completa; si no, 16:9 del ancho del celular parado
    private fun fitVideo() {
        findViewById<View>(R.id.videoBox).layoutParams = findViewById<View>(R.id.videoBox).layoutParams.apply {
            height = if (isFull) android.view.ViewGroup.LayoutParams.MATCH_PARENT else android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        }
        video.layoutParams = video.layoutParams.apply { height = if (isFull) android.view.ViewGroup.LayoutParams.MATCH_PARENT else portraitVideoHeight() }
    }

    // La pantalla no se rearma al girar (configChanges en el manifiesto): solo se acomoda el alto del video
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Girar el celular entra o sale de pantalla completa (salvo mientras el botón dejó la pantalla fija)
        if (lock == Lock.NONE && isPhone()) {
            val land = newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            if (land != isFull) { setFull(land, byRotation = true); return }
        }
        fitVideo()
    }


    // ===== Pantalla completa (06-12, demo «A · Estilo TV, arriba y abajo» elegida por el usuario) =====
    // Lo normal es ver solo el canal. Un toque muestra arriba volver, número, logo, EN VIVO y hora, y abajo el programa
    // con su avance, lo que sigue, la guía y salir; se esconden solos a los 4 s. Deslizar a los lados cambia de canal
    // (pedido del usuario: «deslizar hacia los lados»): a la izquierda el siguiente, a la derecha el anterior; el canal
    // sale con el dedo y entra el otro con su imagen y su logo, que quedan de pantalla de carga hasta la primera imagen.
    // Consumo: 0 peticiones (los datos salen de la lista, la guía guardada y las imágenes que ya usa la guía).
    private var fsVisible = false
    private val fsHide = Runnable { fsShow(false) }
    private var fsTarget: Api.Channel? = null
    private var fsPeekAt = 0L
    private var fsBusy = false

    private fun fsInit() {
        val exit = View.OnClickListener { setFull(false) }
        findViewById<View>(R.id.fsBack).setOnClickListener(exit)
        findViewById<View>(R.id.fsExit).setOnClickListener(exit)
        findViewById<View>(R.id.fsGuide).setOnClickListener { fsGuide(true) } // guía sin salir de pantalla completa
        findViewById<View>(R.id.fsGuidePanel).setOnClickListener { fsGuide(false) } // tocar fuera la cierra
        findViewById<View>(R.id.fsPrev).setOnClickListener { fsSwitch(-1) }
        findViewById<View>(R.id.fsNext).setOnClickListener { fsSwitch(+1) }
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var x0 = 0f; var y0 = 0f; var dragging = false
        var vt: android.view.VelocityTracker? = null
        findViewById<View>(R.id.fsTouch).setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; dragging = false
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e)
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - x0
                    if (!dragging && !fsBusy && kotlin.math.abs(dx) > slop * 2 && kotlin.math.abs(dx) > kotlin.math.abs(e.rawY - y0) * 1.5f) {
                        dragging = true; fsShow(false); v.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) fsDrag(dx)
                }
                android.view.MotionEvent.ACTION_UP -> {
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vt?.recycle(); vt = null
                    if (dragging) fsRelease(e.rawX - x0, vx)
                    else if (!fsBusy) { if (fsVisible) fsShow(false) else fsShow(true) }
                    dragging = false
                }
                android.view.MotionEvent.ACTION_CANCEL -> { vt?.recycle(); vt = null; if (dragging) fsRelease(0f, 0f); dragging = false }
            }
            true
        }
    }

    private fun fsShow(on: Boolean, anim: Boolean = true) {
        val o = findViewById<View>(R.id.fsOverlay)
        ui.removeCallbacks(fsHide)
        if (on) { fsBind(); ui.postDelayed(fsHide, FS_HIDE_MS) }
        fsVisible = on
        o.animate().cancel()
        if (on) {
            if (o.visibility != View.VISIBLE) { o.alpha = 0f; o.visibility = View.VISIBLE }
            if (anim) o.animate().alpha(1f).setDuration(180).withLayer().start() else o.alpha = 1f
        } else if (o.visibility == View.VISIBLE) {
            if (anim) o.animate().alpha(0f).setDuration(220).withLayer().withEndAction { if (!fsVisible) o.visibility = View.GONE }.start()
            else o.visibility = View.GONE
        }
    }

    // Datos del canal que suena: número, logo blanco (o el nombre), hora, programa con su avance y lo que sigue
    private fun fsBind() {
        val ch = playing ?: return
        val n = all.indexOfFirst { it.id == ch.id } + 1
        findViewById<TextView>(R.id.fsNum).apply { text = if (n > 0) n.toString() else ""; visibility = if (n > 0) View.VISIBLE else View.GONE }
        val wl = findViewById<ImageView>(R.id.fsLogo); val nm = findViewById<TextView>(R.id.fsName)
        nm.text = ch.name
        if (ch.whiteLogo != null) {
            val d = resources.displayMetrics.density
            val h = (30 * ch.whiteLogoScale / 100f * d).toInt()
            if (wl.layoutParams.height != h) wl.layoutParams = wl.layoutParams.apply { height = h }
            wl.maxWidth = (170 * ch.whiteLogoScale / 100f * d).toInt()
            wl.visibility = View.VISIBLE; nm.visibility = View.GONE
            dev.tvchile.app.tv.WhiteLogos.show(wl, ch)
        } else { dev.tvchile.app.tv.WhiteLogos.clear(wl); wl.visibility = View.GONE; nm.visibility = View.VISIBLE }
        val c = java.util.Calendar.getInstance()
        val hh = c.get(java.util.Calendar.HOUR_OF_DAY)
        findViewById<TextView>(R.id.fsClock).text = "${h12(hh)}:${mm(c.get(java.util.Calendar.MINUTE))} ${ampm(hh)}"
        val s = dev.tvchile.app.tv.Epg.slotFor(ch)
        val bar = findViewById<View>(R.id.fsBar); bar.pivotX = 0f
        if (s?.now != null) {
            findViewById<TextView>(R.id.fsNowLabel).text = "AHORA"
            findViewById<TextView>(R.id.fsProg).text = s.now.title
            findViewById<TextView>(R.id.fsStart).text = clock(s.now.start)
            findViewById<TextView>(R.id.fsEnd).text = clock(s.now.stop)
            findViewById<View>(R.id.fsTimeRow).visibility = View.VISIBLE
            bar.scaleX = s.progress.coerceIn(0f, 1f)
            findViewById<TextView>(R.id.fsUpNext).text = s.next?.let { nx ->
                val t = android.text.SpannableStringBuilder("A continuación:  ")
                val a = t.length; t.append(nx.title)
                t.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), a, t.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                t.setSpan(android.text.style.ForegroundColorSpan(0xFFFFFFFF.toInt()), a, t.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                t.append("  ·  ${clock(nx.start)}")
            } ?: ""
        } else {
            // Sin guía: el nombre del canal y su categoría
            findViewById<TextView>(R.id.fsNowLabel).text = "EN DIRECTO"
            findViewById<TextView>(R.id.fsProg).text = ch.name
            findViewById<View>(R.id.fsTimeRow).visibility = View.GONE
            findViewById<TextView>(R.id.fsUpNext).text = ch.category
        }
        val more = all.size > 1
        findViewById<View>(R.id.fsPrev).visibility = if (more) View.VISIBLE else View.GONE
        findViewById<View>(R.id.fsNext).visibility = if (more) View.VISIBLE else View.GONE
    }
    private fun clock(hm: String): String { val (h, m) = hmOf(hm); return "${h12(h)}:${mm(m)} ${ampm(h)}" }

    // El canal de al lado en el orden de la lista (el mismo número que en la guía), dando la vuelta en los extremos
    private fun neighbor(step: Int): Api.Channel? {
        if (all.size < 2) return null
        val i = all.indexOfFirst { it.id == playing?.id }.coerceAtLeast(0)
        return all[((i + step) % all.size + all.size) % all.size]
    }

    // ===== Guía en pantalla completa (06-12, pedido del usuario: «el botón de guía debería funcionar en pantalla completa»):
    // panel a la derecha con todos los canales (número, logo, nombre y lo que dan ahora); tocar uno lo pone a sonar con
    // su pantalla de carga y cierra el panel; tocar fuera o Atrás lo cierra. 0 peticiones (lista, guía y logos ya están).
    private var fsGuideOpen = false
    private fun fsGuide(on: Boolean) {
        val p = findViewById<View>(R.id.fsGuidePanel)
        val box = findViewById<View>(R.id.fsGuideBox)
        fsGuideOpen = on
        p.animate().cancel(); box.animate().cancel()
        if (on) {
            fsShow(false)
            val w = (resources.displayMetrics.widthPixels * 0.5f).toInt().coerceIn(dp(280).toInt(), dp(380).toInt())
            if (box.layoutParams.width != w) box.layoutParams = box.layoutParams.apply { width = w }
            val list = findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.fsGuideList)
            if (list.layoutManager == null) list.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
            list.adapter = FsGuideAdapter(all)
            val cur = all.indexOfFirst { it.id == playing?.id }
            if (cur >= 0) (list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).scrollToPositionWithOffset(cur, dp(120).toInt())
            p.alpha = 0f; p.visibility = View.VISIBLE
            box.translationX = w.toFloat()
            p.animate().alpha(1f).setDuration(180).start()
            box.animate().translationX(0f).setDuration(220).start()
        } else if (p.visibility == View.VISIBLE) {
            p.animate().alpha(0f).setDuration(180).withEndAction { if (!fsGuideOpen) p.visibility = View.GONE }.start()
            box.animate().translationX(box.width.toFloat()).setDuration(200).start()
        }
    }

    private inner class FsGuideAdapter(val items: List<Api.Channel>) : androidx.recyclerview.widget.RecyclerView.Adapter<FsGuideAdapter.VH>() {
        inner class VH(val row: android.widget.LinearLayout, val num: TextView, val logo: ImageView, val name: TextView, val now: TextView) : androidx.recyclerview.widget.RecyclerView.ViewHolder(row)
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
            val row = android.widget.LinearLayout(parent.context).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, dp(64).toInt())
                setPadding(dp(14).toInt(), 0, dp(14).toInt(), 0)
                isClickable = true; isFocusable = true
            }
            val num = TextView(parent.context).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD); minWidth = dp(34).toInt() }
            val logo = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            row.addView(num); row.addView(logo, android.widget.LinearLayout.LayoutParams(dp(56).toInt(), dp(40).toInt()).apply { marginEnd = dp(12).toInt() })
            val texts = android.widget.LinearLayout(parent.context).apply { orientation = android.widget.LinearLayout.VERTICAL }
            val name = TextView(parent.context).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            val now = TextView(parent.context).apply { setTextColor(0xFFC2C6D0.toInt()); textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            texts.addView(name); texts.addView(now)
            row.addView(texts, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            return VH(row, num, logo, name, now)
        }
        override fun onBindViewHolder(h: VH, pos: Int) {
            val ch = items[pos]
            val on = ch.id == playing?.id
            h.row.setBackgroundColor(if (on) 0xFF222933.toInt() else 0)
            h.num.text = (pos + 1).toString()
            h.name.text = ch.name
            val s = dev.tvchile.app.tv.Epg.slotFor(ch)
            h.now.text = s?.now?.title ?: ch.category
            if (ch.logo != null) { h.logo.visibility = View.VISIBLE; dev.tvchile.app.tv.LiveImages.phoneLogo(Glide.with(h.logo), h.logo.context, ch).into(h.logo) }
            else { Glide.with(h.logo).clear(h.logo); h.logo.visibility = View.INVISIBLE }
            h.row.setOnClickListener {
                fsGuide(false)
                if (ch.id == playing?.id) return@setOnClickListener
                val w = video.width.toFloat().takeIf { it > 0 } ?: return@setOnClickListener
                fsPeekBind(ch)
                val peek = findViewById<View>(R.id.fsPeek)
                peek.visibility = View.VISIBLE; peek.alpha = 1f; peek.translationX = w
                fsCommit(ch, -w)
            }
        }
    }

    // Pantalla de carga del canal que entra: su imagen (la del programa o la del canal) oscurecida y desenfocada
    // (leída muy chica y estirada), el logo blanco y «número · nombre»
    // Canal caído (07-12, como en la TV): imagen del programa nítida y oscura, logo blanco tenue y un aviso claro.
    // Sirve en la vista chica y en pantalla completa (el tamaño sigue al alto del video)
    private var downCh: Api.Channel? = null
    private var downOff = false
    private var downSized = 0
    private val downResize = View.OnLayoutChangeListener { _, _, t, _, bt, _, ot, _, ob ->
        // Al entrar o salir de pantalla completa con el aviso a la vista, se vuelve a medir
        if (bt - t != ob - ot && bt - t != downSized && findViewById<View>(R.id.downCard).visibility == View.VISIBLE) video.post { showDown(downCh, downOff) }
    }
    // Reporte «caido» también desde el celular (08-12, el usuario: «no llegan los reportes de señal caída»; antes solo
    // lo mandaba la TV): por qué se marcó el canal como caído. Una vez por aviso (no al volver a medirlo al girar).
    private var lastErr: PlaybackException? = null
    private var downWhy = ""
    private fun reportDown(c: Api.Channel) {
        val ev = org.json.JSONObject().put("canal", c.name.take(60)).put("por", downWhy.ifEmpty { "error" })
            .put("enlace", alt).put("enlaces", c.variants().size).put("ui", "celular")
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
            }
        }
        player?.let { pl -> ev.put("estado", pl.playbackState).put("cargadoMs", pl.totalBufferedDuration) }
        dev.tvchile.app.TimingReport.add(this, "caido", ev)
        downWhy = ""; lastErr = null
    }

    private fun showDown(ch: Api.Channel?, offline: Boolean = false) {
        if (!offline && ch != null && !(downCh === ch && !downOff && findViewById<View>(R.id.downCard).visibility == View.VISIBLE)) reportDown(ch)
        downCh = ch; downOff = offline
        video.removeOnLayoutChangeListener(downResize); video.addOnLayoutChangeListener(downResize)
        findViewById<View>(R.id.videoLoading).visibility = View.GONE
        findViewById<View>(R.id.videoMsg).visibility = View.GONE
        val card = findViewById<View>(R.id.downCard)
        val c = ch ?: run { card.visibility = View.GONE; return }
        val art = findViewById<ImageView>(R.id.downArt)
        dev.tvchile.app.tv.LiveImages.loadInto(art, card, c)
        val logo = findViewById<ImageView>(R.id.downLogo); val name = findViewById<TextView>(R.id.downName)
        if (c.whiteLogo != null) { logo.visibility = View.VISIBLE; name.visibility = View.GONE; dev.tvchile.app.tv.WhiteLogos.show(logo, c) }
        else { dev.tvchile.app.tv.WhiteLogos.clear(logo); logo.visibility = View.GONE; name.text = c.name; name.visibility = View.VISIBLE }
        findViewById<TextView>(R.id.downTitle).text = if (offline) "Sin conexión a internet" else "Señal temporalmente caída"
        findViewById<TextView>(R.id.downText).text = if (offline) "${c.name} vuelve solo apenas regrese la conexión."
            else "${c.name} no está funcionando en este momento.\nPrueba con otro canal o vuelve más tarde."
        // Más grande en pantalla completa: escala según el alto del video (vista chica = 220 dp)
        val d = resources.displayMetrics.density
        downSized = video.height
        val s = ((video.height.takeIf { it > 0 } ?: (220 * d).toInt()) / (220 * d)).coerceIn(1f, 1.8f)
        logo.layoutParams = logo.layoutParams.apply { height = (40 * d * s).toInt() }
        logo.maxWidth = (160 * d * s).toInt()
        name.textSize = 18f * s
        findViewById<TextView>(R.id.downTitle).textSize = 19f * s
        findViewById<TextView>(R.id.downText).textSize = 14f * s
        card.animate().cancel(); card.translationX = 0f; card.alpha = 1f; card.visibility = View.VISIBLE
    }
    private fun hideDown() {
        findViewById<View>(R.id.videoMsg).visibility = View.GONE
        findViewById<View>(R.id.downCard).visibility = View.GONE
    }
    private fun downShown() = findViewById<View>(R.id.downCard).visibility == View.VISIBLE || findViewById<View>(R.id.videoMsg).visibility == View.VISIBLE

    private fun fsPeekBind(ch: Api.Channel) {
        if (fsTarget?.id == ch.id) return
        fsTarget = ch
        preheat(ch)
        val art = findViewById<ImageView>(R.id.fsPeekArt)
        dev.tvchile.app.tv.LiveImages.loadInto(art, findViewById(R.id.fsPeek), ch)
        val lg = findViewById<ImageView>(R.id.fsPeekLogo)
        if (ch.whiteLogo != null) { lg.visibility = View.VISIBLE; sizePeekLogo(lg, ch); dev.tvchile.app.tv.WhiteLogos.show(lg, ch) }
        else { dev.tvchile.app.tv.WhiteLogos.clear(lg); lg.visibility = View.GONE }
        val n = all.indexOfFirst { it.id == ch.id } + 1
        findViewById<TextView>(R.id.fsPeekName).text = if (n > 0) "$n · ${ch.name}" else ch.name
    }

    // 15-12 (el usuario con fotos: «el TVN se ve gigante en comparación con CHV»): todos los logos medían 64 dp de alto,
    // así uno ancho (TVN, Mega) ocupaba el doble que uno casi cuadrado (CHV). Ahora todos ocupan más o menos la misma
    // superficie (≈ 80x80 dp), como los logos de la carga de películas (PlayerActivity.sizeLoadLogo): uno cuadrado queda
    // de 80 dp de alto y uno ancho más bajo; nunca más de 80 de alto ni 170 de ancho. Si el logo aún no está guardado,
    // el tamaño de siempre
    private fun sizePeekLogo(lg: ImageView, ch: Api.Channel) {
        val b = dev.tvchile.app.tv.WhiteLogos.cached(this, ch)
        val r = if (b != null && b.width > 0 && b.height > 0) b.width.toFloat() / b.height else 0f
        val (w, h) = if (r <= 0f) -2 to dp(64) else {
            var wd = minOf(170f, kotlin.math.sqrt(6400f * r)); if (wd / r > 80f) wd = 80f * r
            dp(wd.toInt().coerceAtLeast(1)) to dp((wd / r).toInt().coerceAtLeast(1))
        }
        lg.maxWidth = if (w > 0) w else dp(190)
        lg.layoutParams = lg.layoutParams.apply { width = w; height = h }
    }

    // El canal que sale: el video con su aviso y su ruedita
    private val layer by lazy { listOf(video, findViewById<View>(R.id.downCard), findViewById<View>(R.id.videoLoading)) }
    private fun layerX(x: Float) { for (v in layer) { v.animate().cancel(); v.translationX = x } }
    private fun layerAnim(x: Float, ms: Long) { for (v in layer) v.animate().translationX(x).setDuration(ms).start() }

    private fun fsDrag(dx: Float) {
        if (fsBusy) return // 15-12: mientras entra un canal no se empieza a arrastrar otro
        val w = video.width.toFloat().takeIf { it > 0 } ?: return
        val t = neighbor(if (dx < 0) +1 else -1) ?: return
        fsPeekBind(t)
        val peek = findViewById<View>(R.id.fsPeek)
        peek.visibility = View.VISIBLE; peek.alpha = 1f
        val x = dx.coerceIn(-w, w)
        layerX(x)
        peek.translationX = if (x < 0) w + x else -w + x
    }

    private fun fsRelease(dx: Float, vx: Float) {
        if (fsBusy) return
        val w = video.width.toFloat().takeIf { it > 0 } ?: return
        val t = fsTarget
        val fling = kotlin.math.abs(vx) > dp(900) && (vx < 0) == (dx < 0)
        if (t != null && dx != 0f && (kotlin.math.abs(dx) > w * 0.3f || fling)) fsCommit(t, if (dx < 0) -w else w)
        else {
            val peek = findViewById<View>(R.id.fsPeek)
            layerAnim(0f, 200)
            peek.animate().translationX(if (dx < 0) w else -w).setDuration(200).withEndAction { if (!fsBusy && peekHold == 0L) { peek.visibility = View.GONE; fsTarget = null } }.start()
        }
    }

    // Botones ◀ ▶ (o deslizar hasta pasar la mitad): el canal sale hacia un lado y entra el otro
    private fun fsSwitch(step: Int) {
        val t = neighbor(step) ?: return
        val w = video.width.toFloat().takeIf { it > 0 } ?: return
        fsPeekBind(t)
        val peek = findViewById<View>(R.id.fsPeek)
        peek.visibility = View.VISIBLE; peek.alpha = 1f; peek.translationX = if (step > 0) w else -w
        fsShow(false)
        fsCommit(t, if (step > 0) -w else w)
    }

    private var peekHold = 0L
    // 15-12 (el usuario: «quedó la app en negro» viendo canales, con sonido y sin imagen): al deslizar dos canales seguidos,
    // la primera imagen del canal anterior llegaba en medio de la entrada del siguiente, fsPeekDone cortaba esa animación
    // y su final no corría nunca: el video quedaba corrido fuera de la pantalla (sonaba, no se veía) y fsBusy quedaba
    // encendido (no se podía volver a deslizar). Ahora: al empezar a entrar un canal se olvida la carga del anterior
    // (peekHold = 0, su primera imagen ya no toca nada), y el final corre UNA vez aunque la animación se corte (a los
    // 400 ms como mucho, finishCommit con su ficha)
    private var commitToken = 0
    private fun fsCommit(t: Api.Channel, out: Float) {
        if (fsBusy) return
        fsBusy = true
        peekHold = 0L; ui.removeCallbacks(peekWatch)
        val token = ++commitToken
        val peek = findViewById<View>(R.id.fsPeek)
        layerAnim(out, 220)
        peek.animate().translationX(0f).setDuration(220).withEndAction { finishCommit(token, t) }.start()
        ui.postDelayed({ finishCommit(token, t) }, 400)
    }
    private fun finishCommit(token: Int, t: Api.Channel) {
        if (token != commitToken || !fsBusy) return
        fsBusy = false
        findViewById<View>(R.id.fsPeek).apply { animate().cancel(); translationX = 0f; alpha = 1f }
        layerX(0f)
        peekHold = SystemClock.elapsedRealtime()
        play(t)
        fsShow(true)
        ui.removeCallbacks(peekWatch); ui.postDelayed(peekWatch, 400)
    }

    // La pantalla de carga se va con la primera imagen del canal nuevo; si falla (aviso) o tarda más de 15 s, también
    private val peekWatch = object : Runnable {
        override fun run() {
            if (peekHold == 0L) return
            val el = SystemClock.elapsedRealtime() - peekHold
            // canales sin imagen (solo sonido): listos y 1,5 s sin primera imagen
            val gone = downShown() || el > 15_000L || (el > 1500L && player?.playbackState == Player.STATE_READY && player?.videoFormat == null)
            if (gone) fsPeekDone() else ui.postDelayed(this, 400)
        }
    }
    private fun fsPeekDone() {
        if (peekHold == 0L || fsBusy) return // 15-12: nunca en medio de la entrada de otro canal
        peekHold = 0L; ui.removeCallbacks(peekWatch)
        val peek = findViewById<View>(R.id.fsPeek)
        peek.animate().cancel()
        peek.animate().alpha(0f).setDuration(250).withLayer().withEndAction { if (peekHold == 0L && !fsBusy) { peek.visibility = View.GONE; peek.alpha = 1f; fsTarget = null } }.start()
    }

    // Al entrar a pantalla completa: los controles un momento y, las 2 primeras veces, la pista de cómo usarla
    private fun fsEnter(on: Boolean) {
        findViewById<View>(R.id.fsTouch).visibility = if (on) View.VISIBLE else View.GONE
        for (id in intArrayOf(R.id.back, R.id.smallInfo, R.id.smallScrim, R.id.full)) findViewById<View>(id).visibility = if (on) View.GONE else View.VISIBLE
        val hint = findViewById<View>(R.id.fsHint)
        if (on) {
            fsShow(true, anim = false)
            val seen = prefs.getInt("fsHint", 0)
            if (seen < 2) {
                prefs.edit().putInt("fsHint", seen + 1).apply()
                hint.postDelayed({ if (isFull) { hint.alpha = 0f; hint.visibility = View.VISIBLE; hint.animate().alpha(1f).setDuration(200).start()
                    hint.postDelayed({ hint.animate().alpha(0f).setDuration(300).withEndAction { hint.visibility = View.GONE }.start() }, 3000) } }, FS_HIDE_MS + 300)
            }
        } else {
            fsShow(false, anim = false)
            fsGuideOpen = false; findViewById<View>(R.id.fsGuidePanel).visibility = View.GONE
            hint.visibility = View.GONE
            layerX(0f)
            peekHold = 0L; ui.removeCallbacks(peekWatch); fsBusy = false
            findViewById<View>(R.id.fsPeek).apply { animate().cancel(); visibility = View.GONE }
            fsTarget = null
        }
    }

    private var stoppedAt = 0L
    private var simStartedAt = 0L
    private var waitingNet = false
    private var stopNetWatch: (() -> Unit)? = null
    override fun onStop() { tilt.disable(); tiltPending = false; ui.removeCallbacks(tiltCheck); stopNetWatch?.invoke(); stopNetWatch = null; stoppedAt = android.os.SystemClock.elapsedRealtime(); dev.tvchile.app.tv.LiveBandwidth.save(this); super.onStop(); player?.pause(); ui.removeCallbacks(epgTick); dev.tvchile.app.tv.LivePreheat.stop(); dev.tvchile.app.tv.LiveHead.clear() } // al abrir la pantalla completa o salir, se pausa
    // 29-12: las tareas pendientes de esta pantalla se quitan al cerrarla (la vigilancia de la carga al deslizar se repetía
    // cada 0,4 s y dejaba viva la pantalla cerrada)
    override fun onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null); player?.release(); player = null }

    private val RX_SPACES = Regex("\\s+") // 1.9.287: armada una vez (se usaba en cada fila)
    private fun initials(name: String) = name.split(RX_SPACES).mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString("").uppercase()
    private fun colorFor(ch: Api.Channel): Int {
        val colors = intArrayOf(0xFF2563EB.toInt(), 0xFF16A34A.toInt(), 0xFFE11D48.toInt(), 0xFFDB2777.toInt(), 0xFFF97316.toInt(), 0xFF7C3AED.toInt(), 0xFF0EA5E9.toInt())
        return colors[(ch.id.coerceAtLeast(0)) % colors.size]
    }

    companion object {
        private const val FS_HIDE_MS = 4000L
        private const val TILT_SETTLE_MS = 700L // el celular tiene que quedar así este rato antes de devolverle el giro a Android
        private const val UA = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/130 Mobile Safari/537.36 TVChileApp"
    }
}
