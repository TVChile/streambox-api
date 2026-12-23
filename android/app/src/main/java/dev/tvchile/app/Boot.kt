package dev.tvchile.app

import android.app.Application
import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Arranque en UN solo hilo de fondo (16-12, el usuario: «la APK en TV al abrirla es muy lenta… que sea extremadamente
 * rápida, sobre todo al iniciar»).
 *
 * Los reportes de la TV box de Entel (`traba` y `arranque`): al abrir, la app lanzaba más de 30 hilos a la vez (uno para
 * leer los ajustes que a su vez creaba 21 hilos de lectura, otro para la red, otro para los decodificadores, otro para
 * las clases, otro para los logos, otro para borrar actualizaciones viejas…). En un equipo de 4 núcleos lentos con poca
 * memoria eso dejó al hilo de la pantalla esperando hasta 2,7 s en App.onCreate (esperando el candado de los ajustes,
 * que Android tiene tomado mientras crea el hilo de lectura de cada archivo) y 2,4 s en la primera pantalla.
 *
 * Ahora:
 * 1) Al abrir, un hilo «arranque» hace EN ORDEN lo que la primera pantalla necesita pronto: los pocos ajustes que usa,
 *    la red, las clases del reproductor, la lista de decodificadores, los hilos de imágenes y de corrutinas ya creados
 *    (así la pantalla nunca tiene que crearlos: ver [Bg]), el guardado de «retroceder» de En vivo y la letra Inter.
 * 2) Lo que puede esperar (los demás ajustes, limpiar actualizaciones viejas, cosas que se recuerdan…) corre en ese
 *    mismo hilo recién cuando la pantalla ya se dibujó y pasaron unos segundos ([uiShown]), con prioridad baja.
 * Nada de lo que se ve ni de lo que hace la app cambia: solo el orden y quién lo paga. 0 peticiones.
 */
object Boot {
    private val robo = android.os.Build.FINGERPRINT == "robolectric"
    private val glideReady = CountDownLatch(1)
    private val uiReady = CountDownLatch(1)
    @Volatile private var started = false
    private val later = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()

    /** Ajustes que la primera pantalla lee enseguida (el resto se lee después, de fondo, o al usarlos). */
    private val FIRST = listOf("tv", "player", "fam", "live", "liveAlt", "net", "logomirror", "liveproxy", "livemaster", "livehosts",
        "liveresolve", "mega", "imgdisk", "edits", "crashlog", "presence", "mylist", "backpick", "search", "epg_etags")
    private val REST = listOf("srcmem", "plan", "lastgood", "trackshow", "update", "netmirror", "nuvebad", "optimize", "slowhosts",
        "vimeos", "hlsindep", "spapick", "tgwhere")

    /** Lo llama App.onCreate (hilo de la pantalla) al comenzar. */
    fun start(app: Application) {
        if (started) return
        started = true
        if (robo) return // en las pruebas, cada pieza se arma al usarla (como siempre)
        Thread({ run(app) }, "arranque").apply { priority = Thread.NORM_PRIORITY }.start()
    }

    /** Glide ya quedó armado en el hilo de la pantalla (el hilo de arranque recién ahí cambia su cargador). */
    fun glideDone() = glideReady.countDown()

    /** La primera pantalla ya se dibujó (lo avisa StartupReport): lo que puede esperar empieza unos segundos después. */
    fun uiShown() = uiReady.countDown()

    /** Algo para hacer de fondo cuando la app ya se ve (o al instante si ya pasó ese momento). */
    fun afterUi(job: () -> Unit) {
        if (robo || laterOpen) { Bg.thread("despues") { runCatching(job) }; return }
        later.add(job)
        if (laterOpen) while (true) { val j = later.poll() ?: break; Bg.thread("despues") { runCatching(j) } } // llegó justo al terminar
    }

    private fun step(name: String, f: () -> Unit) {
        try { f() } catch (e: Throwable) { android.util.Log.w("Boot", "$name: $e") }
    }

    private fun run(app: Application) {
        val t0 = SystemClock.elapsedRealtime()
        // 1) Lo que la primera pantalla necesita pronto
        step("hilos") { Bg.init() } // el que arranca los hilos que pide la pantalla
        // De a uno y esperando que cada uno se lea (contains): Android crea un hilo de lectura por archivo con su candado
        // global tomado; de a uno hay un solo hilo naciendo a la vez y la pantalla casi no espera ese candado
        step("ajustes") { for (n in FIRST) app.getSharedPreferences(n, Context.MODE_PRIVATE).contains("") }
        step("espejos") { dev.tvchile.app.tv.LogoMirror.init(app); dev.tvchile.app.tv.LiveProxy.init(app) }
        step("red") { Net.install(app) }
        step("cuadros") { FrameWatch.prepare() }
        // Trabajadores de corrutinas ya creados (aquí y no en la pantalla, que los crearía al pedir algo de fondo)
        step("corrutinas") { Warmup.workers() }
        step("clases") { Warmup.classes() }
        step("glide") {
            if (glideReady.await(5, TimeUnit.SECONDS)) {
                OkGlide.install(com.bumptech.glide.Glide.get(app))
                App.prestartGlide()
            }
        }
        step("logos-apk") { dev.tvchile.app.tv.LogoMirror.warmBundled() }
        step("posters") { dev.tvchile.app.tv.PosterMirror.init(app) }
        step("codecs") { Codecs.warmNow() }
        if (isTv(app)) {
            step("retroceder") { dev.tvchile.app.tv.LiveRewind.cache(app) } // el guardado de En vivo (abrirlo tarda en la TV box)
            step("letra") { dev.tvchile.app.tv.Fonts.warm(app) }
        }
        StartupReport.bootMs = SystemClock.elapsedRealtime() - t0
        // 2) Lo que puede esperar: cuando la pantalla ya se ve + 3 s (como mucho 12 s desde el arranque), con prioridad baja
        runCatching { uiReady.await(12, TimeUnit.SECONDS) }
        SystemClock.sleep(3000)
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        step("ajustes-resto") { for (n in REST) app.getSharedPreferences(n, Context.MODE_PRIVATE).contains("") }
        step("actualizar") { Updater.init(app) }
        step("av1") { App.forgetAv1Failures(app) }
        step("4k") { Codecs.warmUhd() }
        // 23-12: prueba de MovieBox desde la casa, una vez por versión (solo mira; resultado a /v1/diag «moviebox»)
        if (!robo) step("moviebox") { MovieBoxProbe.autoOnce(app) }
        while (true) { val j = later.poll() ?: break; step("despues") { j() } }
        // Lo que llegue más tarde corre en un hilo propio (ya no hay apuro)
        laterOpen = true
        while (true) { val j = later.poll() ?: break; step("despues") { j() } }
    }
    @Volatile private var laterOpen = false

    /** ¿La app va a abrir la interfaz de TV? (lo elegido en Configuración o, si nada, si el equipo es una TV). */
    private fun isTv(c: Context): Boolean = runCatching {
        when (Device.mode(c)) { "tv" -> true; "phone" -> false; else ->
            (c.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
                c.packageManager.hasSystemFeature("android.software.leanback") }
    }.getOrDefault(true)
}
