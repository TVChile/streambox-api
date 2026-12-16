package dev.tvchile.app

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process

/**
 * Hilos de fondo SIN crearlos en el hilo de la pantalla (16-12, el usuario: «la APK en TV al abrirla es muy lenta…
 * que no se pegue en toda la app»).
 *
 * Los reportes de trabas de la TV box de Entel mostraron el hilo de la pantalla detenido 0,7–2,4 s DENTRO de
 * `Thread.start()` (crear un hilo: `Thread.nativeCreate`), al abrir la app y al navegar: al pedir algo de fondo (una
 * imagen a Glide, un trabajo de corrutinas, un aviso), el hilo que lo pide es el que crea el hilo nuevo si no hay uno
 * libre, y en ese equipo crear un hilo a veces tarda segundos (memoria justa y muchos hilos naciendo a la vez).
 *
 * Aquí: un hilo «hilos» (creado una vez, de fondo, al abrir) que es el ÚNICO que arranca hilos pedidos desde la
 * pantalla. [BgThread] es un Thread normal cuyo `start()`, si se llama desde el hilo de la pantalla, se hace en «hilos»
 * (la pantalla sigue de inmediato); desde otro hilo, como siempre. Lo usan las fábricas de hilos de la app (Glide,
 * logos, imágenes de la guía, avisos…). No cambia lo que hace cada trabajo: solo quién paga crear su hilo.
 * En las pruebas (Robolectric) todo arranca directo, como antes.
 */
object Bg {
    private val robo = android.os.Build.FINGERPRINT == "robolectric"
    @Volatile private var spawner: Handler? = null

    /** Lo llama el arranque (App, en su hilo de fondo): deja listo «hilos» sin que lo pague la pantalla. */
    fun init() {
        if (robo || spawner != null) return
        synchronized(this) {
            if (spawner == null) spawner = Handler(HandlerThread("hilos", Process.THREAD_PRIORITY_DEFAULT).also { it.start() }.looper)
        }
    }

    internal fun onMain() = Looper.myLooper() === Looper.getMainLooper()

    /** Corre [r] en «hilos» si se pide desde la pantalla y ya está listo; si no, aquí mismo. */
    internal fun spawn(r: Runnable) {
        val h = spawner
        // Desde «hilos», un error al crear el hilo (memoria) no puede cerrar la app: queda en el registro
        if (!robo && h != null && onMain()) h.post { try { r.run() } catch (e: Throwable) { android.util.Log.w("Bg", "no se pudo arrancar un hilo: $e") } } else r.run()
    }

    /** Arranca un hilo de fondo con nombre y prioridad de Android (`Process.THREAD_PRIORITY_*`). */
    fun thread(name: String, prio: Int = Process.THREAD_PRIORITY_BACKGROUND, body: () -> Unit): Thread =
        BgThread({ runCatching { Process.setThreadPriority(prio) }; body() }, name).apply { isDaemon = true }.also { it.start() }

    /** Fábrica de hilos para executors: cada hilo con [prio] y su arranque fuera de la pantalla. */
    fun factory(name: String, prio: Int = Process.THREAD_PRIORITY_BACKGROUND): java.util.concurrent.ThreadFactory =
        java.util.concurrent.ThreadFactory { r -> BgThread({ runCatching { Process.setThreadPriority(prio) }; r.run() }, name).apply { isDaemon = true } }
}

/** Un hilo cuyo `start()` desde el hilo de la pantalla se hace en «hilos» (ver [Bg]). */
open class BgThread(r: Runnable?, name: String) : Thread(r, name) {
    constructor(r: Runnable) : this(r, "fondo")
    private fun realStart() = super.start()
    override fun start() = Bg.spawn { realStart() }
}
