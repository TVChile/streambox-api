package dev.tvchile.app

import android.app.Application
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.load.engine.cache.DiskLruCacheFactory
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator
import java.io.File

// Ajustes de Glide para que logos e imágenes salgan al instante (1.9.110, pedido del usuario):
// - Disco en filesDir/glide (500 MB): no está en la caché del sistema, así que Android no lo borra cuando falta
//   espacio; lo bajado una vez queda (Glide solo descarta lo más viejo si se llena).
// - Memoria: el doble de pantallas que el valor por defecto, para que entren los logos de toda la guía.
class App : Application() {
    companion object {
        // Los hilos de Glide (se dejan creados de fondo al abrir: Boot.run → prestartGlide)
        private var diskExec: com.bumptech.glide.load.engine.executor.GlideExecutor? = null
        private var sourceExec: com.bumptech.glide.load.engine.executor.GlideExecutor? = null

        // 16-12: los hilos de imágenes de Glide se crean en el hilo de arranque (de fondo) y no cuando la pantalla pide la
        // primera imagen (ThreadPoolExecutor crea el hilo en quien pide el trabajo: era la pantalla). Un trabajo vacío por
        // hilo; si ya hay un hilo libre, el trabajo vacío solo se pone en la fila (no hace nada)
        // 17-12 (cierre real en la 1.9.485: «ClassCastException: prestartGlide$noop cannot be cast to DecodeJob»): la fila de
        // Glide ordena sus trabajos comparándolos entre sí y el de Glide solo sabe compararse con otro de Glide: si el
        // trabajo vacío quedaba esperando en la fila (hilos ocupados) y llegaba una imagen, la app se cerraba. Ahora no se
        // pone nada en la fila: se le pide al ThreadPoolExecutor de adentro que cree sus hilos (prestartCoreThread)
        internal fun prestartGlide() {
            diskExec?.let { e -> poolOf(e)?.let { t -> repeat(3) { runCatching { t.prestartCoreThread() } } } }
            sourceExec?.let { e -> poolOf(e)?.let { t -> repeat(4) { runCatching { t.prestartCoreThread() } } } }
        }
        /** El ThreadPoolExecutor que GlideExecutor lleva adentro (por tipo: los nombres de Glide cambian al achicar la app). */
        private fun poolOf(e: Any): java.util.concurrent.ThreadPoolExecutor? = runCatching {
            var c: Class<*>? = e.javaClass
            while (c != null && c != Any::class.java) {
                for (f in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(f.modifiers) || !java.util.concurrent.Executor::class.java.isAssignableFrom(f.type)) continue
                    f.isAccessible = true
                    (f.get(e) as? java.util.concurrent.ThreadPoolExecutor)?.let { return@runCatching it }
                }
                c = c.superclass
            }
            null
        }.getOrNull()

        // 1.9.262: hasta la 1.9.261 el AV1 de 10 bits de Nuve+ no se veía en equipos sin AV1 propio; lo que se recordó por esos
        // fallos (otra fuente «que funcionó», enlaces de Nuve+ marcados como malos) se olvida una vez, para volver a Nuve+
        internal fun forgetAv1Failures(app: Application) = runCatching {
            val flag = app.getSharedPreferences("player", MODE_PRIVATE)
            if (flag.getBoolean("av1Forgot", false)) return@runCatching
            app.getSharedPreferences("nuvebad", MODE_PRIVATE).edit().clear().apply()
            for (name in listOf("lastgood", "plan", "srcmem")) {
                val p = app.getSharedPreferences(name, MODE_PRIVATE)
                val e = p.edit()
                p.all.keys.filter { it.contains("tt0185906") }.forEach { e.remove(it) }
                e.apply()
            }
            flag.edit().putBoolean("av1Forgot", true).apply()
        }
    }

    override fun onCreate() {
        StartupReport.appStart = android.os.SystemClock.elapsedRealtime() // 22-11: medición del arranque
        FrameWatch.wake() // 16-12: los primeros 20 s también se miden aparte (`inicio` en el reporte de fluidez)
        // 16-12: los trabajadores de corrutinas quedan 10 min dormidos (antes 60 s) antes de apagarse: cada uno nuevo es un
        // hilo que crea quien pide el trabajo (muchas veces la pantalla) y en la TV box de Entel crear un hilo llegó a trabar
        // la pantalla 2,4 s. Se lee al crear el despachador (antes de cualquier uso de corrutinas)
        System.setProperty("kotlinx.coroutines.scheduler.keep.alive.sec", "600")
        super.onCreate()
        // 16-12 (el usuario: «la APK en TV al abrirla es muy lenta»): TODO lo de fondo del arranque va en UN hilo y en orden
        // (Boot): antes eran más de 30 hilos a la vez y el hilo de la pantalla quedaba esperando hasta 2,7 s aquí (el candado de
        // los ajustes) y 2,4 s en la primera pantalla. Lo que puede esperar corre recién con la pantalla ya dibujada
        Boot.start(this)
        MainWatch.watch(this, "arranque", 15_000) // 04-12: qué traba el hilo de la pantalla al abrir (solo anota)
        // 04-12: ¿el proceso nació para abrir una pantalla (100) o por otra cosa (una actualización recién instalada)?
        runCatching { StartupReport.importance = android.app.ActivityManager.RunningAppProcessInfo().also { android.app.ActivityManager.getMyMemoryState(it) }.importance }
        StartupReport.appStep("ajustes")
        if (BuildConfig.DEBUG) android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder()
            .detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build()) // solo al desarrollar: avisa en el registro
        if (android.os.Build.FINGERPRINT == "robolectric") Codecs.warm() // en las pruebas no hace nada (como siempre)
        TextSize.install(this) // 1.9.231: tamaño de letra de toda la app
        installDex()
        MemWatch.install(this) // 09-12: vigila la memoria, suelta lo que se pueda y avisa si se acerca al límite
        CrashLog.install(this) // 1.9.229: si la app se cierra por un error, la causa llega al registro al volver a abrirla
        StartupReport.appStep("codecs-letra-cierres")
        dev.tvchile.app.tv.ApiNet.init(this) // 22-11: HTTP/3 para la API (solo en modo prueba)
        GnulaNet.init(this) // 1.9.198: GnulaHD por el motor de Chrome si el proveedor la bloquea
        ExtraTrust.init(this) // 1.9.408: raíces de la app y eslabones aprendidos (se leen recién si un certificado falla)
        dev.tvchile.app.tv.LogoMirror.attach(this) // logos dentro de la APK (lo demás de los espejos, en el arranque de fondo)
        dev.tvchile.app.tv.Presence.init(this) // 15-12: conectado / desconectado e historial (panel /familias)
        if (android.os.Build.FINGERPRINT == "robolectric") { // en las pruebas, como antes (sin hilo de arranque)
            dev.tvchile.app.tv.PosterMirror.init(this); dev.tvchile.app.tv.LogoMirror.init(this); dev.tvchile.app.tv.LiveProxy.init(this)
            runCatching { Net.install(this) }; Updater.init(this)
        }
        StartupReport.appStep("red-espejos")
        val mem = MemorySizeCalculator.Builder(this).setMemoryCacheScreens(4f).build()
        // 1.9.174 (pedido del usuario: «optimizar el uso de RAM»): con topes fijos. «4 pantallas» en una TV que dice ser
        // 4K eran ~130 MB; los logos de toda la guía caben de sobra en 24 MB (12 en equipos de poca RAM). Las imágenes
        // reusables (bitmap pool), como mucho 8 MB (4)
        val weak = dev.tvchile.app.tv.LiveLight.weakDevice(this)
        // 05-12: en un objeto chico (BackSize): tocar CatalogUi aquí cargaba toda esa clase y las corrutinas en el hilo de la
        // pantalla al abrir (reportes de trabas: 0,77 s en el TV box)
        if (weak) dev.tvchile.app.tv.BackSize.small() // 1.9.235
        // 1.9.263: AV1 por software más liviano en equipos de poca RAM o de 4 núcleos o menos (los TV box)
        androidx.media3.decoder.av1.Dav1dLight.light = weak || Runtime.getRuntime().availableProcessors() <= 4
        // 1.9.180 (pedido del usuario 17-11: «tiene que ser extremadamente lite»): 12 MB y 4 MB en todos los equipos (antes
        // 24 y 8; en poca RAM ya eran 12 y 4). Lo que no quepa se vuelve a leer del disco de Glide en milisegundos
        // 1.9.193: 16 MB (antes 12): los fondos ahora se leen a 1280x720 (~3,7 MB en vez de ~8), así caben varios y volver a
        // un título no lo vuelve a leer del disco; en total se usa menos memoria que antes
        // 08-12 (el usuario: «las imágenes, el logo y la portada tardan mucho en cargar»): con 16 MB, los fondos grandes de
        // la portada dejaban poco para los pósters y al volver a una fila se leían otra vez del disco. 32 MB y 8 MB
        // reusables en los equipos normales; en los de poca RAM sigue 16 y 4
        val memCap = (if (weak) 16L else 32L) * 1024 * 1024
        val poolCap = (if (weak) 4L else 8L) * 1024 * 1024
        // 16-12: los hilos de Glide se arrancan fuera del hilo de la pantalla (Bg) con la misma prioridad que antes (fondo
        // + un poco más favorable, la de Glide)
        val glidePrio = android.os.Process.THREAD_PRIORITY_BACKGROUND + android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE
        // 1.9.234 (pedido del usuario: «se pega al iniciar… carga de nuevo los logos»): al abrir la app la memoria de
        // imágenes está vacía y TODO lo que se ve (logos, pósters, fondos) se lee del disco. Glide lo hacía con UN
        // solo hilo, uno detrás de otro (en una TV lenta, segundos con logos y pósters en blanco). Ahora 2 hilos
        // (3 en equipos con 4 núcleos o más), de prioridad baja: la mitad de espera, sin quitarle nada al video
        val disk = com.bumptech.glide.load.engine.executor.GlideExecutor.newDiskCacheBuilder()
            .setThreadCount(if (Runtime.getRuntime().availableProcessors() >= 4) 3 else 2)
            .setThreadFactory(Bg.factory("glide-disco", glidePrio)).build()
        // 12-12 (el usuario: «las imágenes tardan demasiado en cargar… los posters, un exceso»): Glide baja cada imagen
        // por internet en su propio hilo y por defecto tenía 4 (o menos): con los fondos grandes del banner y las
        // fichas que se dejan listas, los pósters a la vista esperaban en la fila. Bajar es casi todo esperar la red
        // (el hilo no usa el procesador), así que 8 a la vez (6 en equipos de poca RAM); cada hilo con prioridad de
        // fondo, como siempre (no le quita procesador a la pantalla ni al video)
        val source = com.bumptech.glide.load.engine.executor.GlideExecutor.newSourceBuilder()
            .setThreadCount(if (weak) 6 else 8).setThreadFactory(Bg.factory("glide-red", glidePrio)).build()
        diskExec = disk; sourceExec = source
        Glide.init(this, GlideBuilder()
            .setDiskCache(DiskLruCacheFactory({ File(filesDir, "glide") }, 500L * 1024 * 1024))
            .setDiskCacheExecutor(disk)
            .setSourceExecutor(source)
            .setMemoryCache(LruResourceCache(minOf(mem.memoryCacheSize.toLong(), memCap)))
            .setBitmapPool(com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool(minOf(mem.bitmapPoolSize.toLong(), poolCap)))
            // Imágenes con la mitad de memoria (1.9.152): RGB_565 en las que no tienen transparencia; Glide pasa solo a
            // ARGB_8888 en los logos con fondo transparente. Los fondos a pantalla completa piden ARGB (sin bandas)
            .setDefaultRequestOptions(com.bumptech.glide.request.RequestOptions().format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565)))
        StartupReport.appStep("glide")
        // 22-11: imágenes directo por OkHttp (sin la capa de HttpURLConnection). 04-12: de fondo: cambiar el cargador obliga a
        // Glide a armar ya su registro entero (todos los decodificadores), que en un TV box pesa cientos de ms en el hilo de la
        // pantalla justo al abrir. Si una imagen se pide antes de que termine, Glide espera ese registro (lo arma una vez) y
        // usa el cargador de siempre: misma imagen. 16-12: en el hilo de arranque (Boot), no en uno propio
        if (android.os.Build.FINGERPRINT == "robolectric") Thread({ runCatching { OkGlide.install(Glide.get(this)) } }, "glide-ok").start()
        Boot.glideDone()
        StartupReport.appDone = android.os.SystemClock.elapsedRealtime()
    }

    // Con la app atrás, se sueltan las imágenes guardadas en memoria (se vuelven a leer del equipo al volver) (1.9.174).
    // Glide suelta las suyas solo
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            dev.tvchile.app.tv.EpgArt.trim(level)
            dev.tvchile.app.tv.WhiteLogos.trim()
        }
    }

    // 03-12: Samsung DeX. Al volver a una pantalla, y al entrar o salir de DeX con la app abierta (llega como cambio de
    // configuración, sin rearmar la pantalla), se pasa a la interfaz que corresponde (Device.enforce). 0 peticiones
    private var resumed: java.lang.ref.WeakReference<android.app.Activity>? = null
    /** La pantalla a la vista (o null): la usa el actualizador para ofrecer «Instalar» donde se esté. */
    internal fun front(): android.app.Activity? = resumed?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
    @Volatile private var started = 0
    /** Cuántas pantallas de la app están a la vista (0 = la app está atrás o cerrada): la usa la actualización sola. */
    internal fun visibleScreens() = started
    private var backAt = 0L // cuándo se dejó la app (ninguna pantalla a la vista)
    private fun installDex() {
        dev.tvchile.app.tv.OfflineBadge.install(this) // aviso «Sin internet» arriba a la derecha (1.9.354)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: android.app.Activity) { resumed = java.lang.ref.WeakReference(a); Device.enforce(a); Device.lockPortrait(a); FrameWatch.resumed(a); Updater.onResumed(a)
                runCatching { dev.tvchile.app.family.FamilyActivity.gateIfNeeded(a) } } // 14-12: PIN del perfil al abrir la app
            override fun onActivityPaused(a: android.app.Activity) { if (resumed?.get() === a) resumed = null; FrameWatch.paused(a) }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) { Device.lockPortrait(a) } // antes de dibujar
            override fun onActivityStarted(a: android.app.Activity) {
                // 16-12: la app vuelve a la vista después de un rato fuera (suspensión de la TV box): fuera las conexiones
                // guardadas (murieron con el wifi dormido) y se mide qué traba esos primeros segundos y cómo se dibuja
                // 17-12: quién usa el procesador los primeros 30 s (al abrir la app y al volver a ella tras un rato fuera)
                if (started == 0) CpuWatch.visible(this@App, if (backAt > 0) android.os.SystemClock.elapsedRealtime() - backAt else 0L)
                if (started == 0 && backAt > 0 && android.os.SystemClock.elapsedRealtime() - backAt > 30_000L) {
                    Net.wakeFresh(); FrameWatch.wake()
                    MainWatch.watch(a, "despertar", 12_000)
                }
                if (started == 0 && backAt > 0 && android.os.SystemClock.elapsedRealtime() - backAt >= dev.tvchile.app.tv.HomeHold.LONG_MS) dev.tvchile.app.tv.HomeHold.longBackAt = android.os.SystemClock.elapsedRealtime()
                started++; MemWatch.started()
                dev.tvchile.app.tv.Presence.screenStarted(a); dev.tvchile.app.tv.Presence.appStarted() }
            // 04-12: al dejar la app (ninguna pantalla a la vista) se manda lo que quedó juntado del reporte de tiempos. Antes
            // solo salía cada 3 min o al salir del reproductor: lo anotado al abrir (canal, trabas) se perdía si se cerraba
            // antes. Como mucho 1 petición por salida, y solo si hay algo (flush no hace nada con la cola vacía)
            override fun onActivityStopped(a: android.app.Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0 && !a.isChangingConfigurations) backAt = android.os.SystemClock.elapsedRealtime()
                MemWatch.stopped()
                dev.tvchile.app.tv.Presence.screenStopped(a)
                if (started == 0 && !a.isChangingConfigurations) dev.tvchile.app.tv.Presence.appStopped()
                if (started == 0 && !a.isChangingConfigurations) runCatching { TimingReport.flush(this@App) }
                if (started == 0 && !a.isChangingConfigurations) runCatching { Updater.onLeft(this@App) } // 1.9.493: actualizar sola
            }
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        registerComponentCallbacks(object : android.content.ComponentCallbacks {
            override fun onConfigurationChanged(c: android.content.res.Configuration) {
                // Después de que la pantalla recibió su nueva configuración
                android.os.Handler(android.os.Looper.getMainLooper()).post { resumed?.get()?.let { Device.enforce(it) } }
            }
            override fun onLowMemory() {}
        })
    }
}
