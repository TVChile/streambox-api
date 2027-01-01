package dev.tvchile.app

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Un trozo de video que se pide ENTERO (servidores que no respetan las partes: Vidara, el de GnulaHD) y se lee A MEDIDA que
 * llega (31-12, el usuario: «Gnula podría abrir un poco más rápido… además se pega»).
 *
 * Los reportes: casi todas las trabadas de GnulaHD eran a los 2–7 s de partir. Desde Chile cada trozo de Vidara tarda 3–6 s en
 * empezar a llegar y varios más en bajar; el reproductor no recibía nada hasta tenerlo ENTERO y los siguientes recién se pedían
 * después de eso: partía con un trozo de 4–5 s y se quedaba esperando el segundo desde cero. Y si la conexión se quedaba
 * goteando, no se pedía otra vez.
 *
 * Ahora cada trozo se baja una sola vez para todos (reproductor, los que vienen, adelanto al disco y ficha) y cada uno lee lo
 * que ya llegó. Si no llega nada o va mucho más lento de lo normal, se pide otra vez por otra conexión: las dos llenan el mismo
 * búfer (son los mismos bytes), así lo que ya llegó no se pierde. Se corta solo cuando nadie lo necesita. 0 pedidos nuevos.
 */
@UnstableApi
internal class WholeStream private constructor(private val spec: DataSpec, private val ua: String, private val headers: Map<String, String>, @Volatile private var prio: Int) {
    companion object {
        private const val MAX_TRIES = 3
        private val live = HashMap<String, WholeStream>()
        // Lo normal de cada servidor: [ms hasta que empieza a llegar, ms en total]
        private val normal = ConcurrentHashMap<String, DoubleArray>()
        private val pool = Executors.newCachedThreadPool(Bg.factory("trozo"))
        private val clock by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "trozo-reloj").apply { isDaemon = true } } }
        private fun nowMs() = System.nanoTime() / 1_000_000
        private fun domain(h: String?) = h.orEmpty().split('.').takeLast(2).joinToString(".")

        /** ¿Este trozo viene en camino ahora? (quien lo pida lee lo que ya llegó, no hace falta esperar a que termine) */
        fun active(url: String): Boolean = synchronized(live) { live.containsKey(url) }

        /** Se suma a la bajada de ese trozo (o la empieza). Siempre se termina con [release]. */
        fun join(s: DataSpec, ua: String, headers: Map<String, String>, prio: Int): WholeStream {
            val key = s.uri.toString()
            val (w, fresh) = synchronized(live) {
                val old = live[key]
                val w = old ?: WholeStream(s.buildUpon().setPosition(0).setLength(androidx.media3.common.C.LENGTH_UNSET.toLong()).build(), ua, headers, prio).also { live[key] = it }
                w.users++
                if (prio < w.prio) w.prio = prio
                w to (old == null)
            }
            if (fresh) w.start()
            return w
        }
        internal fun forget() = normal.clear() // pruebas

        /**
         * 01-01 («Gnula está ultramega pegado»: 1 Mb/s por conexión, trozos de 10 s que tardan 12–38 s): cuánto hay que esperar (ms)
         * para que lo que viene en camino llegue antes de que le toque verse. [ahead]: dirección, en cuánto empieza y cuánto dura (ms).
         */
        fun holdMs(ahead: List<Triple<String, Long, Long>>): Long {
            val w = synchronized(live) { ahead.mapNotNull { a -> live[a.first]?.let { it to a } } }
            return w.maxOfOrNull { (s, a) -> s.etaMs() - a.second - a.third }?.coerceAtLeast(0L) ?: 0L
        }
    }

    private val key = spec.uri.toString()
    private val host = spec.uri.host
    private val lock = Object()
    private var users = 0 // con candado `live`
    private var buf: ByteArray? = null
    private var filled = 0
    private var total = -1 // tamaño; se sabe con las cabeceras
    private var done = false
    private var error: IOException? = null
    private var tries = 0
    private var running = 0
    private var denials = 0
    private var startedAt = nowMs()
    private var firstAt = 0L
    private var movedAt = nowMs()
    private var askedAt = 0L // el último pedido
    @Volatile private var closed = false
    @Volatile private var player = false // lo está leyendo el reproductor (no el adelanto)
    private val conns = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    private var watch: java.util.concurrent.ScheduledFuture<*>? = null

    fun forPlayer() { player = true }
    /** Cuánto falta (ms) para tenerlo entero, al ritmo que va. */
    private fun etaMs(): Long = synchronized(lock) {
        val t = nowMs()
        if (done || error != null) 0L
        else if (filled == 0 || t - firstAt < 300) ((normal[domain(host)]?.get(1) ?: 6_000.0).toLong() - (t - startedAt)).coerceAtLeast(1_000L)
        else ((total - filled).toDouble() * (t - firstAt) / filled).toLong()
    }

    private fun start() {
        launch()
        watch = clock.scheduleWithFixedDelay({ runCatching { check() } }, 500, 500, TimeUnit.MILLISECONDS)
    }

    private fun over() = closed || synchronized(lock) { done || error != null }

    private fun launch(after: Long = 0) {
        synchronized(lock) { if (done || error != null) return; tries++; running++; movedAt = nowMs() + after; askedAt = movedAt }
        pool.execute {
            runCatching { android.os.Process.setThreadPriority(ParallelHttpDataSource.nice(prio)) }
            if (after > 0) try { Thread.sleep(after) } catch (_: InterruptedException) {}
            var slot: HostGate.Slot? = null
            try {
                slot = HostGate.acquire(host, prio)
                if (over()) return@execute
                val s = slot
                val t0 = nowMs()
                val out = ParallelHttpDataSource.fetchWhole(spec, ua, headers, { c -> if (over()) throw InterruptedIOException(); conns.add(c); s.onCut { c.disconnect() } }) { ins, size -> fill(ins, size, t0) }
                if (!over()) put(out) // vino de otra forma (comprimido, sin tamaño, o solo una parte): ya está todo leído
                HostGate.ok(s)
            } catch (e: Exception) { failed(e, slot) } catch (e: OutOfMemoryError) { failed(IOException("sin memoria para el trozo"), slot) } finally {
                slot?.let { HostGate.release(it) }
                synchronized(lock) { running--; (lock as Object).notifyAll() }
            }
        }
    }

    // Lee al búfer compartido. Un segundo pedido parte de cero, pero son los mismos bytes: avanza el que va más adelante
    private fun fill(ins: InputStream, size: Int, t0: Long) {
        val b = synchronized(lock) {
            if (buf == null || (total != size && filled == 0)) { buf = ByteArray(size); total = size; lock.notifyAll() }
            if (total != size) throw IOException("el trozo cambió de tamaño ($total y $size)")
            buf!!
        }
        var at = 0
        while (at < size) {
            val r = ins.read(b, at, minOf(size - at, 32 * 1024))
            if (r < 0) throw IOException("trozo cortado ($at de $size)")
            at += r
            synchronized(lock) {
                if (at > filled) {
                    if (firstAt == 0L) firstAt = nowMs()
                    ParallelHttpDataSource.received.addAndGet((at - filled).toLong())
                    filled = at; movedAt = nowMs(); lock.notifyAll()
                }
                if (done) return
            }
            if (closed) throw InterruptedIOException()
        }
        synchronized(lock) { if (!done) { done = true; lock.notifyAll(); if (size > 100 * 1024) note() } }
        finish()
    }

    private fun put(out: ByteArray?) {
        if (out == null) return
        synchronized(lock) { if (!done) { ParallelHttpDataSource.received.addAndGet((out.size - filled).coerceAtLeast(0).toLong()); buf = out; total = out.size; filled = out.size; done = true; lock.notifyAll() } }
        finish()
    }

    // Lo normal se aprende solo de lo que bajó sin ayuda
    private fun note() {
        if (tries > 1) return
        val first = (firstAt - startedAt).toDouble(); val all = (nowMs() - startedAt).toDouble()
        normal.compute(domain(host)) { _, o -> if (o == null) doubleArrayOf(first, all) else doubleArrayOf(o[0] * 0.7 + first * 0.3, o[1] * 0.7 + all * 0.3) }
    }

    private fun failed(e: Exception, slot: HostGate.Slot?) {
        if (over()) return
        if (slot?.preempted == true) { synchronized(lock) { tries-- }; launch(); return } // le cedió su lugar a algo más urgente
        val code = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        if (code != null && slot != null) {
            var rest = -1L
            if (code in setOf(403, 429, 503) && !HostGate.firm(host, code)) { HostGate.refused(slot); rest = HostGate.denied(slot, denials) }
            if (rest >= 0) { denials++; synchronized(lock) { tries-- }; launch(rest * (if (prio > 0) 2 else 1)); return }
            fail(e, always = true); return // de verdad no está: repetirlo no sirve
        }
        val again = synchronized(lock) { running <= 1 && tries < MAX_TRIES }
        if (again) launch() else fail(e as? IOException ?: IOException(e), always = false)
    }
    private fun fail(e: Exception, always: Boolean) {
        synchronized(lock) {
            if (done || error != null || (!always && running > 1)) return // otro pedido de este trozo sigue en camino
            error = e as? IOException ?: IOException(e); lock.notifyAll()
        }
        finish()
    }

    // ¿Se colgó o gotea? No empieza a llegar, dejó de llegar, o ya pasó el doble de lo normal y le falta harto: otra conexión
    private fun check() {
        if (over()) { finish(); return }
        val n = normal[domain(host)]
        val t = nowMs()
        // 01-01: el reproductor lo espera con poco video por delante y a este le falta harto: se corre con otra conexión y sirve la
        // que vaya más adelante (en ese servidor una tarda 12 s y otra 38 por lo mismo)
        val race = player && ParallelHttpDataSource.behind && etaMs() > maxOf(6_000.0, (n?.get(1) ?: 0.0) * 0.6)
        val more = synchronized(lock) {
            if (tries >= MAX_TRIES || running == 0) false else if (race && filled > 0 && t - firstAt > 1_500 && (tries == 1 || t - askedAt > 2_500)) true else {
                val urgent = ParallelHttpDataSource.urgent || prio == 0
                val quiet = t - movedAt
                val since = t - startedAt
                val wait = maxOf(if (urgent) 5_000.0 else 8_000.0, (n?.get(0) ?: 0.0) * 2) // lo que se le da a un pedido para empezar a llegar
                if (filled == 0) quiet > wait
                else if (tries > 1 && t - askedAt < wait) false // el último recién se pidió
                else quiet > (if (urgent) 2_500 else 4_000) ||
                    // gotea: al ritmo que va, lo que falta tarda más que pedirlo de nuevo
                    (since > maxOf(6_000.0, (n?.get(1) ?: 6_000.0) * 2) * tries &&
                        (total - filled).toDouble() * (t - firstAt).coerceAtLeast(1) / filled > maxOf(4_000.0, n?.get(1) ?: 6_000.0))
            }
        }
        if (more) launch()
    }

    private fun finish() {
        watch?.cancel(false)
        cutAll()
        val e = synchronized(lock) { error }
        if (e != null) synchronized(live) { if (live[key] === this) live.remove(key) } // el próximo que lo pida empieza de nuevo
    }
    private fun cutAll() { val l = ArrayList(conns); conns.removeAll(l.toSet()); if (l.isNotEmpty()) pool.execute { l.forEach { c -> runCatching { c.disconnect() } } } }

    fun release() {
        val last = synchronized(live) { users--; (users <= 0).also { if (it && live[key] === this) live.remove(key) } }
        if (last) { closed = true; watch?.cancel(false); cutAll(); synchronized(lock) { lock.notifyAll() } }
    }

    private inline fun await(ready: () -> Boolean) {
        try { while (!ready()) { error?.let { throw it }; lock.wait(1_000) } } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
    }
    /** Cuánto pesa (espera las cabeceras). */
    fun size(): Long = synchronized(lock) { await { total >= 0 }; total.toLong() }
    /** Lo que ya llegó desde [pos] (espera si no hay nada); -1 al final. */
    fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
        await { (total >= 0 && pos >= total) || filled > pos || done }
        if (pos >= filled) return -1
        val n = minOf(len.toLong(), filled - pos).toInt()
        System.arraycopy(buf!!, pos.toInt(), dst, off, n); n
    }
    /** El trozo completo. */
    fun all(): ByteArray = synchronized(lock) { await { done }; buf!! }
}
