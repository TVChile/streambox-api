package dev.tvchile.app.tv

import android.os.SystemClock
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// 11-12 (el usuario: «sigue pegándose» con la 1.9.424): los reportes `vivo-trabado` de la TV box de Entel mostraron
// que el servidor de video de GTD que le toca (tv-cdn02.gtd.cl, una sola dirección) deja de contestar ~30 s seguidos
// («failed to connect to tv-cdn02.gtd.cl/190.215.204.90 (port 443)»): ni el colchón de 20 s alcanza. GTD tiene 8
// servidores de video iguales (tv-cdn01…08, en dos redes: 190.215.204.x y 179.57.76.x, todos Broadpeak) y su
// redirector (tv-mgmt.gtd.cl) manda siempre al mismo. Ahora, si un pedido a uno de ellos no conecta, se cuelga o
// responde con error, ESE MISMO pedido se hace a otro servidor hermano en el momento: el reproductor no se entera (la
// dirección que ve es la de siempre), no se rearma nada, no hay pantalla negra ni carga (no es una «reconexión» del
// canal: es el mismo trozo pedido a otro servidor). El que funcionó se sigue usando mientras ande; el que falló
// descansa 1 min. Si el redirector mismo no contesta, se va directo a un servidor de video con la misma ruta.
// 0 peticiones a la API; a GTD, solo los pedidos que fallaron se repiten (1–2 más por falla).
object LiveEdges {
    /** Un grupo de servidores iguales: el redirector ([front]) y los servidores de video ([edges], en el orden en que
     *  se prueban: se alternan las dos redes, así una caída de una red no se lleva todos los intentos). */
    class Family(val front: Set<String>, val edges: List<String>)

    @Volatile var families: List<Family> = listOf(
        Family(setOf("tv-mgmt.gtd.cl"), listOf(
            "tv-cdn02.gtd.cl", "tv-cdn04.gtd.cl", "tv-cdn01.gtd.cl", "tv-cdn05.gtd.cl",
            "tv-cdn03.gtd.cl", "tv-cdn06.gtd.cl", "tv-cdn07.gtd.cl", "tv-cdn08.gtd.cl",
        )),
    )

    /** Cabecera interna de la respuesta con el servidor que de verdad respondió (la lee OkDataSource si la lectura
     *  del trozo falla a mitad, para que el siguiente pedido no vuelva a ese servidor). */
    const val HEADER = "X-TvChile-Edge"
    private const val DOWN_MS = 60_000L        // no conecta, se cuelga o 5xx: descansa 1 min
    // Un hermano que no tiene el canal (403/404): 3 h. En la TV box de Entel, tv-cdn06/07/08 responden siempre 403
    // (no atienden a esa conexión): con 10 min se les volvía a preguntar en cada corte (1.9.426)
    private const val NO_STREAM_MS = 3 * 60 * 60_000L
    // Conectar con un hermano: 2 s (están en Chile: una conexión sana tarda < 0,2 s). Con los 5 s de siempre, un corte
    // de toda la red de GTD gastaba 5 s por hermano antes de que el reproductor supiera del error (1.9.426)
    private const val SIBLING_CONNECT_S = 2
    private const val MAX_TRIES = 3
    private const val FRONT_EVERY_MS = 2_000L
    private const val MAX_REPORTS = 10

    private val downUntil = ConcurrentHashMap<String, Long>()
    private val noStreamUntil = ConcurrentHashMap<String, Long>()
    private val good = ConcurrentHashMap<Family, String>()
    private val log = ArrayList<String>()
    @Volatile var switches = 0; private set
    @Volatile private var reports = 0
    /** Avisa cada cambio de servidor (máx. 10 por apertura) al reporte de tiempos (`servidor-cambiado`). */
    @Volatile var reporter: ((JSONObject) -> Unit)? = null
    /** Lo llama En vivo al abrirse (con el contexto de la app, no el de la pantalla). */
    fun install(ctx: android.content.Context) {
        val app = ctx.applicationContext
        reporter = { ev -> dev.tvchile.app.TimingReport.add(app, "servidor-cambiado", ev) }
    }

    private fun now() = SystemClock.elapsedRealtime()
    private fun familyOfEdge(host: String) = families.firstOrNull { host in it.edges }
    private fun familyOfFront(host: String) = families.firstOrNull { host in it.front }
    private fun isDown(h: String) = (downUntil[h] ?: 0L) > now()
    private fun noStream(h: String) = (noStreamUntil[h] ?: 0L) > now()

    /** Un servidor que no conecta, se cuelga o da 5xx descansa 1 min; si era el que se estaba usando, se deja. */
    fun markDown(host: String, why: String) {
        val f = familyOfEdge(host) ?: return
        downUntil[host] = now() + DOWN_MS
        good.remove(f, host)
        note("$host falló ($why)")
    }
    private fun markNoStream(host: String, code: Int) {
        val f = familyOfEdge(host) ?: return
        noStreamUntil[host] = now() + NO_STREAM_MS
        good.remove(f, host)
        note("$host no lo tiene (HTTP $code)")
    }
    /** La lectura de un trozo falló a mitad (OkDataSource): el siguiente pedido va a otro servidor. */
    fun readFailed(resp: Response?, e: IOException) {
        val h = resp?.header(HEADER) ?: return
        if (Thread.currentThread().isInterrupted) return
        markDown(h, "lectura: ${e.javaClass.simpleName}")
    }

    private fun note(s: String) = synchronized(log) {
        log.add(s.take(90)); while (log.size > 6) log.removeAt(0)
    }
    /** Para los reportes: cuántas veces se cambió de servidor, cuál se usa y lo último que pasó. */
    fun summary(): String = synchronized(log) {
        val now = good.values.joinToString(",").ifEmpty { "-" }
        if (switches == 0 && log.isEmpty()) "" else "cambios $switches · ahora $now · " + log.joinToString(" | ")
    }

    /** En qué orden se prueba: el que anda, el pedido y los hermanos (sin los caídos ni los que no tienen el canal).
     *  Si no queda ninguno, el pedido igual (como antes: el reproductor reintenta ahí). */
    internal fun order(f: Family, asked: String?): List<String> {
        val out = LinkedHashSet<String>()
        good[f]?.let { if (!isDown(it) && !noStream(it)) out.add(it) }
        if (asked != null && !isDown(asked)) out.add(asked)
        f.edges.forEach { if (!isDown(it) && !noStream(it)) out.add(it) }
        if (out.isEmpty()) out.add(asked ?: f.edges.first())
        return out.take(MAX_TRIES)
    }

    private fun down(code: Int) = code >= 500 || code == 429
    private fun missing(code: Int) = code == 403 || code == 404 || code == 410
    private fun failed(code: Int) = down(code) || missing(code)

    /** El servidor de la familia que aparece en el error (el redirector manda a uno y ese no contestó). */
    private fun edgeIn(e: Throwable, f: Family): String? {
        var t: Throwable? = e; var n = 0
        while (t != null && n++ < 6) {
            val m = t.message
            if (m != null) f.edges.firstOrNull { m.contains(it) }?.let { return it }
            t = t.cause
        }
        return null
    }

    private fun switched(f: Family, from: String, to: String, why: String) {
        good[f] = to
        switches++
        note("$from → $to")
        val r = reporter ?: return
        if (reports >= MAX_REPORTS) return
        reports++
        runCatching { r(JSONObject().put("de", from).put("a", to).put("por", why.take(120)).put("cambios", switches)) }
    }

    private fun reason(e: IOException) = (e.javaClass.simpleName + ": " + (e.message ?: "")).take(120)

    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val host = req.url().host()
        val edgeFam = familyOfEdge(host)
        val frontFam = if (edgeFam == null) familyOfFront(host) else null
        when {
            edgeFam != null -> viaEdges(chain, req, edgeFam, host)
            frontFam != null -> viaFront(chain, req, frontFam)
            else -> chain.proceed(req)
        }
    }

    private fun to(req: Request, host: String): Request = req.newBuilder().url(req.url().newBuilder().host(host).build()).build()
    private fun canceled(chain: Interceptor.Chain) = runCatching { chain.call().isCanceled }.getOrDefault(false)

    /** Una respuesta con error se guarda leída (es chica) y cerrada: así se puede pedir a otro servidor y, si ninguno
     *  anda, el reproductor recibe el error de siempre. */
    private fun buffered(r: Response): Response {
        val type = r.body()?.contentType()
        val bytes = runCatching { r.body()?.bytes() }.getOrNull() ?: ByteArray(0)
        runCatching { r.close() }
        return r.newBuilder().body(okhttp3.ResponseBody.create(type, bytes)).build()
    }

    /** Pedido a un servidor de video: se prueba el que anda (o el pedido) y, si falla, los hermanos. La respuesta
     *  vuelve con la dirección pedida (el reproductor no ve el cambio) y la cabecera con el servidor real. */
    private fun viaEdges(chain: Interceptor.Chain, req: Request, f: Family, asked: String): Response {
        var keep: Response? = null   // la primera respuesta con error, por si ninguno anda
        var lastErr: IOException? = null
        var askedErr: IOException? = null // el error del servidor de siempre: es el que se le cuenta al reproductor
        val from = good[f] ?: asked
        for (h in order(f, asked)) {
            if (canceled(chain)) break
            val r = try {
                if (h == asked) chain.proceed(req)
                else chain.withConnectTimeout(SIBLING_CONNECT_S, TimeUnit.SECONDS).proceed(to(req, h))
            } catch (e: IOException) {
                if (canceled(chain)) throw e
                lastErr = e; if (h == asked) askedErr = e; markDown(h, reason(e)); continue
            }
            val code = r.code()
            if (failed(code)) {
                // El pedido mismo con 403/404 (un trozo que aún no llega, un 403 pasajero) no lo deja descansando:
                // solo se prueba otro servidor esta vez. Un hermano con 403/404 no tiene el canal.
                if (down(code)) markDown(h, "HTTP $code") else if (h != asked) markNoStream(h, code)
                val b = buffered(r)
                if (keep == null) keep = b
                continue
            }
            if (h != from) switched(f, from, h, lastErr?.let { reason(it) } ?: keep?.let { "HTTP ${it.code()}" } ?: "falló hace poco")
            return r.newBuilder().request(req).header(HEADER, h).build()
        }
        // 29-12 (TVN 66 s pegado: el servidor pedido respondía 404/403 a todo y los hermanos también, mientras el redirector
        // contestaba en 47 ms): se le pregunta al redirector por la misma ruta; él dice qué servidor la tiene AHORA
        if (keep != null && !canceled(chain)) viaRedirector(chain, req, f, asked)?.let { keep.close(); return it }
        // Si el de siempre no contestó y los hermanos solo dijeron «no lo tengo», el reproductor recibe el error del de
        // siempre (no un 403 de un hermano: el reporte decía «HTTP 403» cuando en verdad era un corte de red)
        if (askedErr != null && keep != null && keep.request().url().host() != asked) {
            keep.close(); throw askedErr
        }
        keep?.let { return it.newBuilder().request(req).build() }
        throw lastErr ?: IOException("Canceled")
    }

    private val askedFrontAt = ConcurrentHashMap<Family, Long>()
    /** Ningún servidor de video lo tiene: el redirector manda al que corresponde ahora. null = tampoco. Como mucho 1 vez
     *  cada 2 s (el reproductor repite el trozo cada 1 s). */
    private fun viaRedirector(chain: Interceptor.Chain, req: Request, f: Family, asked: String): Response? {
        val front = f.front.firstOrNull() ?: return null
        val last = askedFrontAt[f]
        if (last != null && now() - last < FRONT_EVERY_MS) return null
        askedFrontAt[f] = now()
        val r = try { chain.withConnectTimeout(SIBLING_CONNECT_S, TimeUnit.SECONDS).proceed(to(req, front)) } catch (_: IOException) { return null }
        val got = r.request().url().host()
        if (failed(r.code())) { note("redirector → $got: HTTP ${r.code()}"); runCatching { r.close() }; return null }
        if (got in f.edges) { noStreamUntil.remove(got); downUntil.remove(got); if (got != asked) switched(f, asked, got, "redirector") }
        return r.newBuilder().request(req).header(HEADER, got).build()
    }

    /** Pedido al redirector: como siempre; si no contesta (él o el servidor al que manda), se va directo a un servidor
     *  de video con la misma ruta (como si el redirector hubiera mandado ahí: el reproductor ve esa dirección). */
    private fun viaFront(chain: Interceptor.Chain, req: Request, f: Family): Response {
        var keep: Response? = null
        val first: IOException = try {
            val r = chain.proceed(req)
            val got = r.request().url().host()
            if (!failed(r.code())) return if (got in f.edges) r.newBuilder().header(HEADER, got).build() else r
            if (got in f.edges) { if (down(r.code())) markDown(got, "HTTP ${r.code()}") }
            keep = buffered(r)
            IOException("HTTP ${r.code()} en $got")
        } catch (e: IOException) {
            if (canceled(chain)) throw e
            edgeIn(e, f)?.let { markDown(it, reason(e)) }
            e
        }
        var lastErr: IOException = first
        for (h in order(f, null).take(2)) {
            if (canceled(chain)) break
            val r = try { chain.proceed(to(req, h)) } catch (e: IOException) {
                if (canceled(chain)) throw e
                lastErr = e; markDown(h, reason(e)); continue
            }
            if (failed(r.code())) {
                if (down(r.code())) markDown(h, "HTTP ${r.code()}") else markNoStream(h, r.code())
                runCatching { r.close() }; continue
            }
            switched(f, req.url().host(), h, reason(first))
            return r.newBuilder().header(HEADER, h).build()
        }
        keep?.let { return it }
        throw lastErr
    }

    /** Solo pruebas: vuelve a empezar. */
    internal fun resetForTests() { downUntil.clear(); noStreamUntil.clear(); good.clear(); askedFrontAt.clear(); synchronized(log) { log.clear() }; switches = 0; reports = 0 }
}
