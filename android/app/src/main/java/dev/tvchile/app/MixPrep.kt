package dev.tvchile.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import dev.tvchile.app.tv.LiveLight
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * La copia en inglés de mejor imagen para una película (LatinMix), buscada y calzada DESDE LA FICHA (29-12, el usuario: «la idea
 * que sea instantáneo, que ya reproduzca con la mejor calidad de la fuente en inglés»): al tocar Reproducir parte de una con ella.
 * Antes se buscaba recién con la película andando (61 s en su celular, una cosa detrás de otra). Ahora las fuentes se preguntan a
 * la vez, las partes se comparan a la vez y lo que un equipo ya calzó (o ya supo que no calza) lo saben los demás (/v1/mixfit).
 * Si se toca Reproducir antes de que termine, parte la latina como siempre y la otra toma el relevo sin corte (PlayerActivity).
 * Consumo: 0–1 play a la API y 1 lectura de kv por película; 1 escritura por copia nueva; ~5 MB si ya está calzada, ~40 si no.
 */
@OptIn(UnstableApi::class)
object MixPrep {
    /** La copia latina de la que sale el sonido. */
    class Latin(val url: String, val headers: Map<String, String>, val ua: String, val audio: String?, val source: String?, val sourceId: String?)
    class Got(val latin: Latin, val url: String, val headers: Map<String, String>, val ua: String, val name: String, val height: Int, val offMs: Long, val steps: String) { val at = SystemClock.elapsedRealtime() }
    private class Job(val latinUrl: String, val task: FutureTask<Got>, val dead: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean()) { val at = SystemClock.elapsedRealtime() }

    const val MIN_MBPS = 9.0
    private const val NO = "no2: "
    private const val FRESH_MS = 20 * 60_000L
    private val jobs = ConcurrentHashMap<String, Job>()
    // 30-12: títulos cuya copia mejor ya CALZÓ (solo falta medir el internet y dejarla lista): al tocar Reproducir, solo con estos
    // vale la pena esperar un poco
    private val near = ConcurrentHashMap.newKeySet<String>()
    private val hosts = ConcurrentHashMap<String, Pair<java.lang.ref.WeakReference<Activity>, JSONObject>>()
    /** El reproductor dice si le sobra lo guardado; con la ficha a la vista no hay nada sonando. */
    @Volatile var playerCalm = false
    // Se tocó Reproducir y se la está esperando: todavía no suena nada, puede usar todo el internet
    @Volatile private var waiting = false

    /** Encendida, con wifi o cable, y sin haberse devuelto 2 veces en un día. */
    fun on(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE).getBoolean("mixLatino", true) && VideoStart.unmetered(ctx) &&
        ctx.getSharedPreferences("mezcla", Context.MODE_PRIVATE).let { it.getInt("fallas", 0) < 2 || System.currentTimeMillis() - it.getLong("fallaAt", 0) !in 0 until 86_400_000L }

    /** La ficha a la vista de este título (o el reproductor, preparando el capítulo que sigue): apenas haya copia latina lista se busca su mejor imagen. */
    fun host(a: Activity, item: String, req: JSONObject) {
        if (req.optBoolean("live") || !on(a)) return
        hosts.entries.removeAll { it.value.first.get()?.isFinishing != false }
        hosts[item] = java.lang.ref.WeakReference(a) to req
    }

    /** La copia latina quedó lista (Prep). */
    fun kick(item: String, r: Prep.Ready) {
        val (ref, req) = hosts[item] ?: return; val a = ref.get()?.takeIf { !it.isFinishing && !it.isDestroyed } ?: return
        if (!r.hls || !r.url.startsWith("http") || r.sourceId == "app.nuvehub.plus") return
        if (SourceMemory.pinned(a, req.optString("path"))?.let { it != r.sourceId } == true) return
        jobs[item]?.let { if (it.latinUrl == r.url && !it.task.isCancelled && !it.interrupted() && SystemClock.elapsedRealtime() - it.at < FRESH_MS) return }
        val lat = Latin(r.url, r.headers, r.ua, r.latino, r.source, r.sourceId)
        val t0 = SystemClock.elapsedRealtime(); val steps = java.util.Collections.synchronizedList(ArrayList<String>())
        // Desde el reproductor (el capítulo que sigue) solo mientras a lo que suena le sobre lo guardado
        val seen = { if (a is PlayerActivity) playerCalm else (a as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true }
        val dead = java.util.concurrent.atomic.AtomicBoolean()
        // Uno a la vez: al pasar por varios capítulos sigue solo el último
        jobs.values.filter { !it.task.isDone }.forEach { it.dead.set(true); it.task.cancel(true) }
        val job = Job(r.url, FutureTask(Callable {
            var ok: Got? = null; var why: String? = null
            try { find(a, item, req, lat, null, steps, ok = { seen() || playerCalm || waiting }, stop = { dead.get() || a.isFinishing || a.isDestroyed }, window = seen).also { ok = it } }
            catch (e: Throwable) { why = e.message ?: e.javaClass.simpleName; throw e }
            finally { if (!dead.get()) report(a, ok, why, steps, t0, true, req, lat) }
        }), dead)
        jobs[item] = job
        near.remove(item)
        Bg.thread("mejor-imagen") {
            job.task.run()
            // Lo primero que va a bajar el reproductor, ya en el disco
            runCatching { job.task.get() }.getOrNull()?.let { g -> if (seen()) VideoStart.precache(a.applicationContext, g.url, true, g.headers, g.ua, req.optDouble("start", 0.0), null, 2160, stop = { !seen() }) }
        }
    }
    // Se cortó a medias (se salió de la ficha, falló la red): no es un «no»
    private fun Job.interrupted() = task.isDone && runCatching { task.get() }.exceptionOrNull().let { it is ExecutionException && it.cause !is LatinMix.No }
    private fun fresh(j: Job): Got? = if (!j.task.isDone) null else runCatching { j.task.get() }.getOrNull()?.takeIf { SystemClock.elapsedRealtime() - it.at < FRESH_MS }

    /** Al tocar Reproducir: la copia mejor ya calzada, o null. */
    fun ready(item: String): Got? = jobs[item]?.let { fresh(it) }
    /** Al tocar Reproducir antes de que termine: se la espera un poco para partir de una con ella (30-12, el usuario: «que ya se abra con
     *  la calidad buena, no que después cambie»). Bloquea.
     *  30-12, más tarde (el usuario: «que parta lo más rápido posible, idealmente instantánea»): solo si la copia mejor YA CALZÓ (falta
     *  poco); si todavía se está buscando o calzando, no se espera nada: parte la latina al instante y la mejor queda para la próxima
     *  vez (no cambia a mitad). Antes se esperaba hasta 6 s con la pantalla de carga */
    fun await(item: String, ms: Long): Got? {
        val j = jobs[item] ?: return null
        fresh(j)?.let { return it }
        if (j.task.isDone || item !in near) return null
        waiting = true
        try { j.task.get(ms, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: Exception) { if (e is InterruptedException) throw e } finally { waiting = false }
        return fresh(j)
    }
    /** El comienzo de la latina no le quita el internet mientras se decide. true = ya hay copia mejor (la latina no hace falta). */
    fun settle(item: String, ms: Long, stop: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (jobs[item]?.task?.isDone == false && SystemClock.elapsedRealtime() < end && !stop()) Thread.sleep(50)
        return ready(item) != null
    }
    internal fun put(item: String, g: Got, afterMs: Long = 0, calzada: Boolean = true) { if (calzada) near.add(item) else near.remove(item); jobs[item] = Job(g.latin.url, FutureTask(Callable { if (afterMs > 0) Thread.sleep(afterMs); g }).also { t -> if (afterMs > 0) Bg.thread("mejor-imagen") { t.run() } else t.run() }) } // [afterMs], [calzada]: pruebas
    fun forget(item: String) { near.remove(item); jobs.remove(item)?.let { it.dead.set(true); it.task.cancel(true) } }
    /** Lo que se está buscando (o ya se supo) para esta misma copia latina; null si nadie la buscó. Bloquea. Lanza lo que dijo. */
    fun join(item: String, latinUrl: String): Got? {
        val j = jobs[item]?.takeIf { it.latinUrl == latinUrl } ?: return null
        return try { j.task.get(); fresh(j) } catch (e: ExecutionException) { val c = e.cause; if (c is LatinMix.No) throw c else null } catch (e: java.util.concurrent.CancellationException) { null }
    }

    fun report(ctx: Context, g: Got?, why: String?, steps: List<String>, t0: Long, ficha: Boolean, req: JSONObject, lat: Latin) = TimingReport.add(ctx, "mezcla", JSONObject().put("ok", g != null).put("de", g?.name).put("alto", g?.height).put("corrido", g?.offMs)
        .put("ms", TimingReport.since(t0)).put("ficha", ficha).put("porque", why).put("pasos", synchronized(steps) { steps.joinToString(" | ") }.take(600)).put("fuente", lat.source).put("titulo", req.optString("title").ifEmpty { req.optString("path") }.take(80)))

    fun uhd(ctx: Context): Boolean {
        val m = runCatching { @Suppress("DEPRECATION") (ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.mode }.getOrNull() ?: return false
        return minOf(m.physicalHeight, m.physicalWidth) >= 2160 && "h264" in Codecs.uhd.split(',')
    }

    /**
     * Busca la copia y la calza. [had]: (alto, bits por segundo) de la latina si ya se sabe; [ok]: ¿se puede usar internet ahora?;
     * [window]: ¿se puede abrir la página escondida? Lanza [LatinMix.No] si nadie la tiene mejor o no calza.
     */
    fun find(a: Activity, item: String, req: JSONObject, lat: Latin, had: Pair<Int, Int>?, steps: MutableList<String>, ok: () -> Boolean, stop: () -> Boolean, window: () -> Boolean = { true }): Got {
        // Con la ficha a la vista no hay nada sonando: también en un equipo débil todo a la vez (de a uno tardaba más de 1 min)
        val weak = LiveLight.weakDevice(a) && a is PlayerActivity; val uhd = uhd(a); val top = if (uhd) 2160 else 1080
        // 30-12 (TV box de Entel, la app «anda pegada»): en un equipo lento, sin la página escondida de VidNest (encender el navegador
        // congelaba la pantalla 1,9 s) y, con la ficha a la vista, sin bajar nada mientras se está moviendo con el control
        val slow = LiveLight.weakDevice(a) || FrameWatch.slowUi(a)
        fun free() = a is PlayerActivity || !slow || waiting || FrameWatch.sinceKey() > 1_200
        NetMirror.init(a.applicationContext)
        val t0 = SystemClock.elapsedRealtime()
        fun http(ua: String, h: Map<String, String>) = OkDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8000).setReadTimeoutMs(20000).setDefaultRequestProperties(h).setGate(1)
        fun gate(up: DataSource.Factory) = VoiceScout.gate(up) { if (stop()) throw java.io.InterruptedIOException("ya no hace falta"); ok() && free() }
        val latin = LatinMix.Copy(lat.url, gate(VideoStart.wrap(a, http(lat.ua, lat.headers))), SpaPick.known(lat.url) ?: lat.audio)
        fun <T> go(f: () -> T): FutureTask<T> = FutureTask(Callable { f() }).also { t -> if (!weak) Bg.thread("mejor-imagen") { t.run() } } // en un equipo débil, de a uno y recién al necesitarlo
        fun <T> FutureTask<T>.out(): T = try { if (weak) run(); get() } catch (e: ExecutionException) { throw e.cause ?: e }

        val opened = go { LatinMix.open(latin) }
        val measured = go { LatinMix.real(latin, 2160, if (weak) 1 else 3) }
        val mine by lazy { (measured.out() ?: throw LatinMix.No("no se pudo medir la copia latina")).let { if (had != null && had.first > 0) had.first to it.second else it }
            .also { steps += "tenía ${it.first}p ${it.second / 1000} kb/s de verdad" } }

        val key = req.optString("key").takeIf { it.isNotEmpty() }?.let { "&key=" + URLEncoder.encode(it, "UTF-8") } ?: ""

        val reasons = ArrayList<String>() // por qué no sirvió cada una, para el botón «Fuente»
        class Cand(val name: String, val url: String, val headers: Map<String, String>, val ua: String, val master: String)
        // VidRock va por IMDb, contesta al tiro y tiene casi todo: con ella no hace falta preguntarle nada a la API
        val tt = req.optString("path").substringAfterLast('/')
        val own = if (req.has("season")) req.optInt("season") to req.optInt("episode") else null
        val rock = go { VidRock.master(tt, own)?.let { Cand("VidRock", VidRock.url(tt, own), emptyMap(), VidRock.UA, it) } }
        val shared = go { runCatching { call(req, "/v1/mixfit?k=" + URLEncoder.encode(shareKey(req, lat, opened.out()), "UTF-8") + key, null)?.optJSONObject("fits") }.getOrNull() }

        fun bad(who: String, why: String) { reasons.removeAll { it.startsWith("$who ") }; reasons += "$who $why" }
        fun attempt(who: String, t: FutureTask<Cand?>): Got? {
            val c = try { t.out() } catch (e: Exception) { if (stop()) throw e; bad(who, if (e is NetMirror.NotFound) "no tiene este título" else "no responde"); steps += "$who: ${e.message?.take(90)}"; return null }
            if (c == null) { bad(who, "no tiene este título"); steps += "$who: sin video"; return null }
            val hs = LatinMix.sizes(c.master); val said = hs.filter { it.first <= top + 8 }.maxByOrNull { it.first } ?: (0 to 0)
            val en = LatinMix.Copy(c.url, gate(http(c.ua, c.headers)), english = true)
            val best = try { LatinMix.real(en, top, if (weak) 1 else 3) } catch (e: Exception) { if (stop()) throw e; null }
            steps += "${c.name} ${hs.map { it.first }.sorted()} (${(SystemClock.elapsedRealtime() - t0) / 1000} s)"
            if (best == null) { steps += "${c.name}: no se pudo medir"; bad(who, "no se pudo medir"); return null }
            val had1 = try { mine } catch (e: LatinMix.No) { steps += e.message!!; throw e }
            steps += "${c.name} ${best.first}p ${best.second / 1000} kb/s de verdad"
            if (!LatinMix.better(had1, best)) { steps += "${c.name}: no mejora"; bad(who, "no se ve mejor (${best.first}p ${mb(best.second)}, la latina ${had1.first}p ${mb(had1.second)})"); return null }
            // El internet de la casa tiene que alcanzar con holgura para el 1080p más la copia latina
            val need = if (best.second > 0) minOf(MIN_MBPS, best.second * 1.6e-6 + 1.0) else MIN_MBPS
            try {
                val x = opened.out(); val y = LatinMix.open(en)
                val off = shift(a, req, lat, x, y, c.name, key, weak, steps) { shared.out() }
                near.add(item)
                // Después de calzar, no a la vez: compitiendo con esas bajadas daba 3 Mb/s en un internet que alcanza (La Bella y la Bestia)
                val mbps = HostSpeed.known(c.url)?.let { it / 1e6 }?.takeIf { it >= need } ?: LatinMix.speed(en, need); steps += "${mbps.toInt()} Mb/s"
                if (mbps < need) throw LatinMix.No("el internet no alcanza (${mbps.toInt()} Mb/s)")
                startHigh(c.url, hs)
                steps += "listo en ${(SystemClock.elapsedRealtime() - t0) / 1000.0} s"
                return Got(lat, c.url, c.headers, c.ua, c.name, minOf(best.first, said.first), off, "")
            } catch (e: Exception) { steps += "${c.name}: ${e.message?.take(90)}"; if (stop()) throw e; bad(who, if (e is LatinMix.No) (e.message ?: "no calza") else "no responde") }
            return null
        }
        if (!uhd) attempt("VidRock", rock)?.let { return it }

        fun list(j: JSONObject) = listOf(j) + (j.optJSONArray("race")?.let { r -> (0 until r.length()).mapNotNull { r.optJSONObject(it) } } ?: emptyList())
        var all = Prep.plan(a, item).orEmpty()
        // fresh=1: sin él la API se salta las fuentes que «no tienen latino», justo las que aquí sirven (1.9.556: «nadie la tiene»)
        if (VidNest.id(all) == null || (lat.sourceId != "netmirror" && all.none { it.has("netmirror") })) call(req, "/v1${req.optString("path")}/play${own?.let { "/${it.first}/${it.second}" } ?: ""}?attempt=0&nm=1&np=1&vr=1&gn=1&va=1&md=1&hs=2&fresh=1$key", null)?.let { all = list(it) }

        val nest = if (slow) null else VidNest.id(all)?.let { id -> { val v = VidNest.video(a, id, stop = { stop() || !window() }); if (v == null) null else Cand("VidNest", v.url, v.headers, CineCalidad.UA, v.master) } }
        // Si la latina ya es de NetMirror, su copia en inglés es el mismo video
        val mirror = if (lat.sourceId == "netmirror") null else all.firstNotNullOfOrNull { it.optJSONObject("netmirror") }?.let { nm -> { val v = NetMirror.video(nm, any = true); v.master?.let { Cand("NetMirror", v.url, v.headers, NetMirror.UA, it) } } }
        val asked = (if (uhd) listOf("VidNest" to nest, "NetMirror" to mirror) else listOf("NetMirror" to mirror, "VidNest" to nest)).filter { it.second != null }.map { (n, f) -> n to go(f!!) }
        // La serie se numera distinto en TMDB (Futurama): lo de antes era otro capítulo (el sonido no calzó); ahora el que es
        VidNest.episode(all)?.takeIf { own != null && it != own }?.let { ep -> attempt("VidRock", go { VidRock.master(tt, ep)?.let { Cand("VidRock", VidRock.url(tt, ep), emptyMap(), VidRock.UA, it) } })?.let { return it } }
        for ((n, t) in if (uhd) asked.take(1) + ("VidRock" to rock) + asked.drop(1) else asked) attempt(n, t)?.let { return it }
        if (!slow && !window()) throw java.io.IOException("se dejó la ficha antes de abrir la página")
        throw LatinMix.No(if (reasons.isEmpty()) "nadie la tiene con mejor imagen" else reasons.joinToString("; "))
    }

    // Cuántos ms más tarde va [y] que [x]: lo ya calzado (aquí o en otro equipo) o se calza ahora. Lanza [LatinMix.No] si no calzan
    private fun shift(a: Context, req: JSONObject, lat: Latin, x: LatinMix.Opened, y: LatinMix.Opened, name: String, key: String, weak: Boolean, steps: MutableList<String>, shared: () -> JSONObject?): Long {
        val id = "${name.filter { it in 'A'..'Z' || it in 'a'..'z' }.ifEmpty { "otra" }.take(20).lowercase()}:${y.dur.toInt()}"; val saved = a.getSharedPreferences("mezcla", Context.MODE_PRIVATE); val local = "3|${shareKey(req, lat, x)}|$id"
        val known = saved.getString(local, null) ?: shared()?.optString(id)?.takeIf { it.toLongOrNull() != null || it.startsWith(NO) } // los «no» de antes pedían demasiado: no valen
        if (known != null) return known.toLongOrNull()?.also { steps += "ya calzada $it ms" } ?: throw LatinMix.No(known.removePrefix(NO))
        return try { (LatinMix.offset(x, y, if (weak) 1 else 3) { steps += it } * 1000).toLong().also { keep(saved, req, lat, x, local, id, it.toString(), key) } }
        catch (e: LatinMix.No) { if (e.final) keep(saved, req, lat, x, local, id, NO + (e.message ?: "no calza"), key); throw e }
    }

    /** Dos copias ya conocidas del mismo título (la latina que suena y otra en inglés): cuánto va corrida la inglesa (ms) y si se ve mejor. */
    fun pair(a: Activity, req: JSONObject, lat: Latin, en: Latin, ok: () -> Boolean): Pair<Long, Boolean> {
        val weak = LiveLight.weakDevice(a)
        fun copy(l: Latin, english: Boolean) = LatinMix.Copy(l.url, VoiceScout.gate(VideoStart.wrap(a, OkDataSource.Factory().setUserAgent(l.ua).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8000).setReadTimeoutMs(20000).setDefaultRequestProperties(l.headers).setGate(1)), ok), if (english) null else SpaPick.known(l.url) ?: l.audio, english)
        val key = req.optString("key").takeIf { it.isNotEmpty() }?.let { "&key=" + URLEncoder.encode(it, "UTF-8") } ?: ""
        val e = copy(en, true); val other = FutureTask(Callable { LatinMix.open(e) }).also { t -> Bg.thread("mejor-imagen") { t.run() } }
        val x = LatinMix.open(copy(lat, false)); val y = try { other.get() } catch (z: ExecutionException) { throw z.cause ?: z }
        // Se miden mientras se calzan, no después: al elegir el idioma se espera poco (30-12)
        val had = FutureTask(Callable { LatinMix.real(copy(lat, false), 2160, if (weak) 1 else 3) }); val its = FutureTask(Callable { LatinMix.real(e, 1080, if (weak) 1 else 3) })
        if (!weak) for (t in listOf(had, its)) Bg.thread("mejor-imagen") { t.run() }
        val off = shift(a, req, lat, x, y, en.sourceId ?: en.source ?: "otra", key, weak, ArrayList()) { runCatching { call(req, "/v1/mixfit?k=" + URLEncoder.encode(shareKey(req, lat, x), "UTF-8") + key, null)?.optJSONObject("fits") }.getOrNull() }
        if (weak) { had.run(); its.run() }
        val best = runCatching { its.get() }.getOrNull(); val mine = runCatching { had.get() }.getOrNull()
        val win = best != null && mine != null && LatinMix.better(mine, best)
        if (win) startHigh(en.url, LatinMix.sizes(LatinMix.master(e)))
        return off to win
    }

    /** Parte en 1080p aunque la lista declare de más (El Exorcista decía 6,0 Mb/s y partía en 720p). */
    private fun startHigh(url: String, declared: List<Pair<Int, Int>>) { MasterTrim.startAt[url] = maxOf(6_500_000L, (declared.filter { it.first <= 1088 }.maxOfOrNull { it.second } ?: 0) + 1L) }
    /** La copia en inglés entera también parte en 1080p, salvo que su servidor aquí ya se haya visto lento (30-12: partía en 360p). */
    fun high(url: String) { if ((HostSpeed.known(url) ?: Long.MAX_VALUE) >= 5_000_000L) startHigh(url, emptyList()) }
    private fun mb(bps: Int) = "%.1f Mb/s".format(java.util.Locale.ROOT, bps / 1e6)
    private fun shareKey(req: JSONObject, lat: Latin, x: LatinMix.Opened) = "${if (req.has("season")) "series" else "movie"}/${req.optString("path").substringAfterLast('/')}${if (req.has("season")) ":${req.optInt("season")}:${req.optInt("episode")}" else ""}|${lat.sourceId ?: Uri.parse(lat.url).host}|${x.dur.toInt()}"
    private fun keep(p: android.content.SharedPreferences, req: JSONObject, lat: Latin, x: LatinMix.Opened, local: String, id: String, v: String, key: String) {
        p.edit().putString(local, v).apply()
        Bg.thread("mejor-imagen-api") { runCatching { call(req, "/v1/mixfit?$key".replace("?&", "?"), JSONObject().put("k", shareKey(req, lat, x)).put("id", id).put("v", v)) } }
    }
    private fun call(req: JSONObject, path: String, body: JSONObject?): JSONObject? {
        val c = URL(req.optString("api").trimEnd('/').ifEmpty { return null } + path).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", Prep.UA)
        return try {
            if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toString().toByteArray()) } }
            if (c.responseCode == 200) JSONObject(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)) else null
        } finally { c.disconnect() }
    }
}
