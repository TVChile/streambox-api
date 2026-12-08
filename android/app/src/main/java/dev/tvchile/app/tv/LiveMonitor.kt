package dev.tvchile.app.tv

import android.content.Context
import android.os.Debug
import android.os.SystemClock

// Monitor de recursos (1.9.183, pedido del usuario 17-11: medir en la TV real antes y después de cada optimización).
// Solo en modo prueba (Configuración → Modo prueba → Monitor de recursos). Un recuadro chico en En vivo con: memoria de
// la app, procesador que usa la app, hilos, imágenes botadas por el video, cuánto tardó en verse el último canal (y con
// qué precarga partió), la calidad que suena y su decodificador. Se mide cada 2 s en un hilo de fondo; apagado no
// mide nada. 0 peticiones.
object LiveMonitor {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
    fun on(ctx: Context) = prefs(ctx).getBoolean("testMode", false) && prefs(ctx).getBoolean("monitor", false)
    fun set(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("monitor", v).apply() }

    // Lo que avisa la pantalla de En vivo
    @Volatile var dropped = 0L
    @Volatile var qualityChanges = 0 // cambios de resolución del video (cada uno puede ser un parpadeo en algunas TV)
    @Volatile var unfrozen = 0 // veces que se reabrió una imagen pegada (1.9.185)
    @Volatile var lastStartMs = -1L
    @Volatile var lastStartKind = ""
    @Volatile private var startAt = 0L
    @Volatile private var startKind = ""
    @Volatile var startName = "" // 1.9.253: el canal (para el reporte de tiempos)
    fun started(kind: String, name: String = "") { startAt = SystemClock.elapsedRealtime(); startKind = kind; startName = name; phases.clear() }
    /** Primera imagen del canal: cuánto tardó (ms), o -1 si no se estaba esperando ninguna. */
    fun firstFrame(): Long {
        if (startAt <= 0) return -1
        lastStartMs = SystemClock.elapsedRealtime() - startAt; lastStartKind = startKind; startAt = 0
        lastPhases = HashMap(phases)
        return lastStartMs
    }

    // 1.9.278: cada paso del arranque del canal (ms desde que se eligió), para el reporte «canal»: enlace (Mega/page: el
    // enlace con permiso), lista (la 1.ª lista m3u8 bajada) y su duración, trozo1 (el 1.er trozo de video bajado), sus KB y
    // su duración, y deco (decodificador de video encendido) y cuánto tardó en encenderse. Solo el primero de cada uno
    private val phases = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile var lastPhases: Map<String, Long> = emptyMap(); private set
    /** Cómo partió el canal que se está abriendo (reserva, precarga liviana, sin precarga). */
    fun currentKind(): String = startKind
    /** Los pasos del arranque que va (aunque no haya llegado la primera imagen), para el reporte de canal caído. */
    fun lastPhasesNow(): Map<String, Long> = HashMap(phases).also { m -> if (startAt > 0) m["esperaMs"] = SystemClock.elapsedRealtime() - startAt }
    /** Suma 1 a un contador del arranque (p. ej. `reconecto`, 08-12). */
    fun bump(name: String) { if (startAt > 0) phases.merge(name, 1L) { x, y -> x + y } }
    fun mark(name: String, value: Long? = null) {
        val at = startAt
        if (at <= 0) return
        phases.putIfAbsent(name, value ?: (SystemClock.elapsedRealtime() - at))
    }

    private var lastCpu = -1L
    private var lastWall = 0L
    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    /** Memoria (MB, PSS de la app), procesador (% del total del equipo) e hilos. Llamar fuera del hilo principal. */
    fun sample(): Triple<Int, Int, Int> {
        val mi = Debug.MemoryInfo(); Debug.getMemoryInfo(mi)
        val mb = mi.totalPss / 1024
        val cpu = runCatching {
            val f = java.io.File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
            val ticks = f[11].toLong() + f[12].toLong() // utime + stime (campos 14 y 15)
            val now = SystemClock.elapsedRealtime()
            val pct = if (lastCpu >= 0 && now > lastWall) ((ticks - lastCpu) * 10_000 / (now - lastWall) / cores).toInt() else 0 // tick = 10 ms
            lastCpu = ticks; lastWall = now
            pct.coerceIn(0, 100)
        }.getOrDefault(0)
        val threads = runCatching {
            java.io.File("/proc/self/status").readLines().firstOrNull { it.startsWith("Threads:") }?.substringAfter(':')?.trim()?.toInt() ?: 0
        }.getOrDefault(0)
        return Triple(mb, cpu, threads)
    }
}
