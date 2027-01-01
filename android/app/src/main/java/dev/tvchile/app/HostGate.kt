package dev.tvchile.app

import android.content.Context
import android.content.SharedPreferences
import java.io.InterruptedIOException
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap

/**
 * Cuántas conexiones a la vez acepta cada servidor de video (29-12, el usuario: «arregla todos y que no vuelva a suceder
 * con ninguna fuente, que no se vuelvan a pegar»).
 *
 * El reporte: One Piece en mp4upload, 22 rechazos (403), «disco 0» y cuatro trabadas de hasta 32 s. El reproductor (hasta 4
 * conexiones) y el adelanto al disco (hasta 8) no se ponían de acuerdo: el servidor rechazaba las que sobraban, el
 * reproductor quedaba con UNA conexión, el adelanto daba cada pedazo por perdido tras 2 rechazos y se quedaba sin colchón.
 *
 * Aquí todo lo que baja video de un servidor (reproductor, adelanto, comienzo guardado) pide un lugar antes de conectar:
 *  - sin rechazos, cada capa abre las suyas como siempre (nunca más de 20 en total);
 *  - si un servidor rechaza (403/429/503) habiendo VARIAS conexiones, no es que el video no esté: son demasiadas. El tope de
 *    ese servidor baja a las que sí quedaron andando, esa parte se vuelve a pedir en un momento y el reproductor ni se entera;
 *  - con tope, lo que el reproductor necesita ya va primero (y si hace falta le quita el lugar al adelanto);
 *  - el tope sube de a uno si pasa un rato sin rechazos (hasta donde rechazó, recién a los 5 min) y se recuerda un día.
 * Un rechazo con UNA sola conexión es de verdad (el enlace venció): se avisa enseguida, como siempre.
 * Nunca Nuve+ (REGLA 4: va por una sola conexión y no pasa por aquí). 0 peticiones nuevas.
 */
object HostGate {
    const val FREE = 20 // lo más que se le abre a un servidor que no se queja (16 del reproductor en modo ancho y algún respaldo)
    private const val LIMITED = 16
    /**
     * 01-01-2027 (el usuario en la TV box de Entel: «puse una película y comenzó con tirones, no por internet, sino por memoria o
     * procesador»; su reporte de ese momento: 82 MB bajados en 30 s, 18 conexiones y 8 trozos del adelanto peleándole los 4
     * núcleos al decodificador). Cuántas a la vez conviene abrir AHORA en este equipo: en uno débil, con la película andando,
     * harto guardado y un servidor que entrega de sobra, no hacen falta tantas (lo pone el reproductor, PlayerActivity.easeUp).
     * No es un tope del servidor: no corta lo que ya va en camino ni frena un pedido de respaldo. [FREE] = como siempre.
     */
    @Volatile var ease = FREE
        set(v) { field = v; easeAt = now() }
    @Volatile private var easeAt = 0L
    @Volatile internal var easeTtl = 3_000L // el reproductor lo renueva cada 0,5 s: si se cerró sin avisar, deja de valer solo
    private fun eased(h: Host, prio: Int) = ease.let { e -> e < FREE && now() - easeAt < easeTtl && (if (prio == 0) h.active.count { it.prio == 0 } >= e else h.active.size >= maxOf(1, e - 1)) }
    private const val KEEP_MS = 24 * 3600_000L
    private val WAITS = longArrayOf(700, 1_500, 2_500, 4_000)
    // Servidores ya conocidos: con cuántas parten (y desde cuántas rechazan)
    private val KNOWN = mapOf("mp4upload.com" to intArrayOf(3, 6),
        // 31-12: medido (supercdn.ws responde 429 con 11 o más a la vez) y visto en los reportes de la casa (dropcdn.io, 13–17)
        "supercdn.ws" to intArrayOf(8, 11), "dropcdn.io" to intArrayOf(10, 13))

    class Slot internal constructor(val host: String, val prio: Int) {
        @Volatile var preempted = false; internal set
        @Volatile private var cut: (() -> Unit)? = null
        /** Cómo cortar este pedido si el reproductor necesita el lugar. */
        fun onCut(f: () -> Unit) { cut = f; if (preempted) f() }
        internal fun preempt() { preempted = true; cut?.let { f -> cutter.execute { runCatching { f() } } } }
        internal var done = false
        internal var refused = false
    }

    private class Limit(@Volatile var max: Int, @Volatile var bad: Int, @Volatile var at: Long)
    private class Waiter(val prio: Int, val seq: Long) : Comparable<Waiter> {
        override fun compareTo(other: Waiter) = if (prio != other.prio) prio.compareTo(other.prio) else seq.compareTo(other.seq)
    }
    private class Host {
        val active = ArrayList<Slot>()
        val waiting = PriorityQueue<Waiter>()
        val seen = ArrayDeque<LongArray>() // [cuándo, cuántas a la vez]: lo de los últimos segundos
        var seq = 0L
        var lastOk = 0L; var lastDenied = 0L; var oks = 0
        var burstAt = 0L; var burstMax = FREE; var burstBad = FREE
        var calmUntil = 0L
        val closed = ArrayList<Long>() // cuándo se cerraron las últimas que sí andaban
        var deadAt = 0L // el último rechazo de verdad
        val no = ArrayList<Long>() // los rechazos de los últimos segundos
        var row = 0 // rechazos seguidos sin que llegue nada
    }
    private val hosts = ConcurrentHashMap<String, Host>()
    private val limits = ConcurrentHashMap<String, Limit>()
    private val cutter by lazy { java.util.concurrent.Executors.newSingleThreadExecutor(Bg.factory("ceder")) }
    @Volatile private var prefs: SharedPreferences? = null

    private fun now() = System.nanoTime() / 1_000_000
    private fun domain(h: String) = if (h.all { it.isDigit() || it == '.' }) h else h.split('.').takeLast(2).joinToString(".")
    private fun lim(h: String): Limit? {
        val d = domain(h)
        limits[d]?.let { if (System.currentTimeMillis() - it.at < KEEP_MS) return it else limits.remove(d) }
        return KNOWN[d]?.let { k -> limits.getOrPut(d) { Limit(k[0], k[1], System.currentTimeMillis()) } }
    }
    /** Cuántas conexiones a la vez para este servidor ([FREE] = no se ha quejado). */
    fun limit(host: String?): Int = if (host.isNullOrEmpty()) FREE else lim(host.lowercase())?.max ?: FREE
    fun limited(host: String?) = limit(host) < LIMITED
    /** Cuántas puede usar el adelanto dejándole siempre una al reproductor. */
    fun room(host: String?, playerLoading: Boolean): Int = limit(host).let { if (it >= LIMITED) FREE else if (it > 1) it - 1 else if (playerLoading) 0 else 1 }

    fun init(ctx: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val p = ctx.applicationContext.getSharedPreferences("hostgate", Context.MODE_PRIVATE)
            for ((k, v) in p.all) {
                val a = (v as? String)?.split(',')?.mapNotNull { it.toLongOrNull() } ?: continue
                if (a.size == 3 && System.currentTimeMillis() - a[2] in 0..KEEP_MS) limits.putIfAbsent(k, Limit(a[0].toInt().coerceIn(1, FREE), a[1].toInt(), a[2]))
                else p.edit().remove(k).apply()
            }
            prefs = p
        }
    }
    private fun save(h: String, l: Limit) { l.at = System.currentTimeMillis(); prefs?.edit()?.putString(domain(h), "${l.max},${l.bad},${l.at}")?.apply() }

    /** Espera un lugar en ese servidor (al instante si no tiene tope). Se puede interrumpir. */
    fun acquire(host: String?, prio: Int): Slot {
        val name = host.orEmpty().lowercase()
        val h = hosts.getOrPut(name) { Host() }
        synchronized(h) {
            val w = Waiter(prio, h.seq++)
            h.waiting.add(w)
            try {
                while (true) {
                    val t = now()
                    val first = h.waiting.peek() === w
                    if (first && h.active.size + closing(h, name, t) < limit(name) && (prio == 0 || t >= h.calmUntil) && !eased(h, prio)) break
                    if (first && prio == 0 && h.active.size >= limit(name) && h.active.none { it.preempted }) h.active.lastOrNull { it.prio > 0 }?.preempt()
                    (h as Object).wait(if (first && closing(h, name, t) > 0) 40 else 250)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            } finally { h.waiting.remove(w); (h as Object).notifyAll() }
            return take(h, name, prio)
        }
    }
    // En un servidor con tope, un lugar recién cerrado se usa pasados 150 ms (el servidor todavía lo cuenta)
    private fun closing(h: Host, name: String, t: Long) = if (limited(name)) h.closed.count { t - it < 150 } else 0

    /** Un lugar solo si hay uno libre ahora (pedido de respaldo). */
    fun tryAcquire(host: String?, prio: Int): Slot? {
        val name = host.orEmpty().lowercase()
        val h = hosts.getOrPut(name) { Host() }
        synchronized(h) { return if (h.active.size < limit(name) && (h.waiting.isEmpty() || limit(name) >= LIMITED)) take(h, name, prio) else null }
    }
    private fun take(h: Host, name: String, prio: Int) = Slot(name, prio).also {
        h.active.add(it)
        h.seen.addLast(longArrayOf(now(), h.active.size.toLong()))
        while (h.seen.size > 64) h.seen.removeFirst()
    }

    fun release(s: Slot) {
        val h = hosts[s.host] ?: return
        synchronized(h) { if (!s.done) { s.done = true; h.active.remove(s); if (!s.refused) { h.closed.add(now()); if (h.closed.size > 64) h.closed.removeAt(0) }; h.seen.addLast(longArrayOf(now(), h.active.size.toLong())); (h as Object).notifyAll() } }
    }

    /** Llegó bien. */
    fun ok(s: Slot) {
        val h = hosts[s.host] ?: return
        synchronized(h) {
            h.lastOk = now(); h.row = 0
            val l = lim(s.host) ?: return
            val calm = now() - h.lastDenied
            if (++h.oks >= 12 && l.max < FREE && calm > (if (l.max + 1 < l.bad) 30_000 else 300_000)) {
                h.oks = 0; h.lastDenied = now(); l.max++; l.bad = maxOf(l.bad, l.max + 1); save(s.host, l); (h as Object).notifyAll()
            }
        }
    }

    /**
     * El servidor rechazó este pedido (403/429/503): deja su lugar y, si quedaron otros andando, ese es el tope (8 pedidos, 5
     * rechazados → 3). Va junto con soltar el lugar: si no, otro pedido lo tomaba antes de bajar el tope.
     */
    fun refused(s: Slot) {
        val h = hosts[s.host] ?: return
        synchronized(h) {
            if (h.burstAt == 0L || h.lastOk > h.burstAt) { h.burstAt = now(); lim(s.host).let { h.burstMax = it?.max ?: FREE; h.burstBad = it?.bad ?: FREE } }
            h.active.remove(s)
            // Una conexión recién cerrada el servidor la sigue contando un momento: esas también ocupaban lugar. Si con ellas no se
            // pasó del tope, solo se espera; si insiste rechazando sin que llegue nada, el tope baja de a una
            val t = now()
            h.closed.removeAll { t - it > 1_000 }
            h.row++
            var others = h.active.size + h.closed.size
            if (h.row >= 6 && h.active.size > 0 && t - h.lastOk > 3_000) { others = minOf(others, limit(s.host) - 1); h.row = 0 }
            // Un rechazo suelto en un servidor sin tope puede ser pasajero: se pide de nuevo y nada más; con dos seguidos, tope
            h.no.removeAll { t - it > 5_000 }; h.no.add(t)
            val loose = lim(s.host) == null && h.no.size < 2
            if (others > 0 && !loose && !(h.deadAt > h.lastOk && t - h.deadAt < 10_000)) { // con el enlace vencido no se aprende nada
                val l = lim(s.host) ?: limits.getOrPut(domain(s.host)) { Limit(FREE, FREE, 0) }
                if (others < l.max) { l.max = others; l.bad = others + 1; save(s.host, l); android.util.Log.w("HostGate", "${s.host}: rechazó con ${others + 1} a la vez; tope $others") }
            }
            h.lastDenied = now(); h.oks = 0
            s.refused = true
            h.active.add(s) // release lo saca y avisa
        }
        release(s)
    }

    /** 29-12: un 403 de Backblaze no es por muchas conexiones: es su tope diario de descarga (o el enlace vencido). Insistir no sirve. */
    fun firm(host: String?, code: Int): Boolean = code == 403 && host.orEmpty().endsWith("backblazeb2.com")

    /** Después de refused(): cuánto esperar antes de pedirlo otra vez, o -1 si el rechazo es de verdad. */
    fun denied(s: Slot, tries: Int): Long {
        val h = hosts[s.host] ?: return -1
        synchronized(h) {
            val t = now()
            while (h.seen.size > 1 && t - h.seen.first()[0] > 4_000) h.seen.removeFirst()
            val together = maxOf(h.active.size.toLong(), h.seen.maxOfOrNull { it[1] } ?: 1L).toInt()
            val never = h.lastOk == 0L
            val since = t - h.burstAt
            // Una sola conexión, o insistiendo con pocas no llega nada: no son demasiadas, es el enlace
            if ((together <= 1 && (never || tries >= 1)) || tries >= WAITS.size || (h.lastOk <= h.burstAt && since > 4_000)) {
                if (h.lastOk <= h.burstAt) lim(s.host)?.let { it.max = h.burstMax; it.bad = h.burstBad; save(s.host, it) }
                h.lastDenied = t; h.deadAt = t
                return -1
            }
            h.calmUntil = t + 3_000 // lo que viene más adelante espera; lo que se necesita ya, no
            return WAITS[tries]
        }
    }

    @androidx.annotation.VisibleForTesting internal fun forget() { ease = FREE; easeTtl = 3_000L; limits.clear(); hosts.clear(); prefs?.edit()?.clear()?.apply() }
}
