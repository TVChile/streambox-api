package dev.tvchile.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import kotlin.math.abs

/**
 * El subtítulo de afuera que se está viendo: lo busca (NetSubs) y lo dibuja AL TIRO con la hora que dicen los demás (SubSync.guess);
 * por detrás junta el sonido (VoiceScout y VoiceTap) y lo confirma o lo corrige. No toca al reproductor: elegirlo o corregirlo no corta nada. Mientras se ve, cada 45 s compara
 * lo último que sonó y corrige solo si se fue corriendo (una copia con una escena de más o de menos).
 */
@OptIn(UnstableApi::class)
class ExtSubs(private val ctx: Context, private val view: SubtitleView, private var tap: VoiceTap, private val pos: () -> Long,
    private val shared: (String) -> org.json.JSONObject? = { null }, private val share: (org.json.JSONObject) -> Unit = {}, private val translate: (List<String>) -> org.json.JSONObject? = { null }, private val status: (Status, Int) -> Unit) {
    enum class Status { WORKING, READY, NONE }
    private val ui = Handler(Looper.getMainLooper())
    private val wins = ArrayList<SubSync.Win>()
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor(Bg.factory("subs-calce", VoiceScout.PRIO))
    private var scout: VoiceScout? = null
    private var makeScout: ((Int, (SubSync.Win) -> Unit, () -> Unit) -> VoiceScout?)? = null
    private var scoutDone = false
    private var key: String? = null
    private var copy = ""
    private var gen = 0
    private var busy = false
    private var tried = 0.0
    private var again = false
    private var asked = 0L
    @Volatile private var top: SubSync.Pick? = null // el que más se parece a las voces de todos
    private var hyps: List<SubSync.Hyp>? = null // mientras se confirma con el sonido
    private var cur: SubSync.Pick? = null
    var lang: String? = null; private set
    private var src = "es" // el idioma del texto que se calza: el inglés si nadie lo tiene en español (SubTr lo traduce)
    private var tr: SubTr? = null
    private var told1 = false
    private var cues: List<SubSync.Cue>? = null
    private var fit: SubSync.Fit? = null
    private var shown = -1
    private var lastFix = 0L
    private var durSec = 0.0
    val on get() = lang != null
    val showing get() = cues != null && told1

    /** Se abrió otro video: [copyId] lo identifica (misma copia = mismo calce). [scoutOf] arma el que escucha aparte, o null. */
    fun onVideo(key: String?, copyId: String, durMs: Long, scoutOf: (Int, (SubSync.Win) -> Unit, () -> Unit) -> VoiceScout?) {
        if (this.key == key && copy == copyId && durMs / 1000 == durSec.toLong()) return
        stop(); tap.takeIf { this.key != key }?.forget()
        wins.clear(); scoutDone = false
        this.key = key; copy = copyId; durSec = durMs / 1000.0; makeScout = scoutOf
    }
    /** Se cerró el enlace: lo escuchado era de esa copia. */
    fun onLinkClosed() { stop(); copy = ""; tap.forget(); wins.clear() }

    /** Se eligió uno y todavía se busca o se confirma con el sonido. */
    val pending get() = lang != null && (cues == null || hyps != null)
    /** El video siguió con otra copia sin cortarse (el relevo de la imagen): el mismo subtítulo sigue puesto, [offSec] después. */
    fun moved(copyId: String, durMs: Long, offSec: Double, newTap: VoiceTap, fresh: Boolean = false, scoutOf: (Int, (SubSync.Win) -> Unit, () -> Unit) -> VoiceScout?) {
        val l = lang; val f = fit; val c = cues
        val u = if (hyps != null) cur?.h?.x?.url else url
        if (l == null || f == null || c == null) stop() else {
            if (hyps != null) told("sin confirmar, cambió de copia")
            gen++; busy = false; again = false; scout?.stop(); scout = null; hyps = null; cur = null; top = null; tried = 0.0
        }
        tap.release(); tap = newTap; wins.clear(); scoutDone = false
        copy = copyId; durSec = durMs / 1000.0; makeScout = scoutOf; lastFix = System.currentTimeMillis()
        if (l == null) return
        // Otra copia sin saber cuánto va corrida (el cambio de idioma): sigue puesto y se confirma de nuevo con su sonido
        if (f == null || c == null || fresh) { choose(l); return }
        fit = SubSync.Fit(f.z, f.second, f.rate, f.offset + offSec); u?.let { save(it, fit!!) }
    }

    /** Todo el texto en inglés que se traduciría (para saber si ya está traducido). Bloquea. */
    fun english(k: String, sec: Double): List<String> = prefs().getString("$k|en|$copy|${sec.toInt()}", null)?.substringBefore('|')?.let { NetSubs.cues(it) }.orEmpty()
        .ifEmpty { SubSync.guess(NetSubs.warm(k), "en", sec).firstOrNull()?.x?.cues.orEmpty() }.map { it.text }
    fun choose(l: String) = choose(l, false)
    private fun choose(l: String, noSpanish: Boolean) {
        stop(); lang = l; src = l
        val k = key ?: return
        chosenAt = android.os.SystemClock.elapsedRealtime()
        val g = ++gen
        val common = "$k|$copy|${durSec.toInt()}"; val here = copy; val sec = durSec.toInt(); tap.deep = true
        status(Status.WORKING, 0)
        Bg.thread("subs-pronto") { runCatching { NetSubs.warm(k) } } // los textos, a la vez que se pregunta por el calce ya hecho
        pool.execute {
            // Ya se calzó antes con esta misma copia del video (aquí o en otro equipo)
            val others by lazy { runCatching { quick { shared(common) } }.getOrNull() }
            fun known(x: String) = prefs().getString("$k|$x|$here|$sec", null)?.split('|')?.takeIf { it.size == 3 } ?: runCatching { others?.optJSONArray(x)?.let { a -> listOf(a.getString(0), "" + a.getDouble(1), "" + a.getDouble(2)) } }.getOrNull()
            var s = l; var known = if (noSpanish) null else known(l)
            if (known == null && l == "es") NetSubs.list(k)?.let { if ((noSpanish || it["es"].isNullOrEmpty()) && !it["en"].isNullOrEmpty()) { s = "en"; known = known("en") } }
            known?.let { f -> NetSubs.cues(f[0])?.takeIf { it.isNotEmpty() }?.let { c ->
                ui.post { if (g == gen) { src = s; ready(c, SubSync.Fit(1.0, 0.0, f[1].toDouble(), f[2].toDouble())); settle(f[0], false) } }
                return@execute
            } }
            // Al tiro, el que calza según los demás; después se escucha para confirmarlo o corregirlo
            val texts = NetSubs.warm(k); var h = SubSync.guess(texts, s, durSec)
            if (h.isEmpty() && l == "es" && s == "es") { s = "en"; h = SubSync.guess(texts, s, durSec) }
            ui.post {
                if (g != gen) return@post
                if (h.isEmpty()) { none(); return@post }
                src = s; hyps = h; cur = SubSync.Pick(h[0], 1.0, 0.0)
                // La misma copia otra vez (se salió y se volvió): sigue donde iba, con lo ya escuchado
                kept?.takeIf { it.id == "$common|$l" }?.let { x ->
                    h.filter { it.x.url == x.url }.minByOrNull { abs(x.offset - it.d) }?.let { cur = SubSync.Pick(it, x.rate / it.rate, x.offset - it.d * x.rate / it.rate) }
                    if (wins.isEmpty()) wins += x.wins
                }
                put()
            }
            VoiceNet.load { ctx.assets.open("voz.bin") }
            ui.post {
                if (g != gen || hyps == null) return@post
                if (!scoutDone && scout == null) {
                    scout = makeScout?.invoke(wins.size, { w -> wins += w; check() }, { scoutDone = true; scout = null; check() })
                    if (scout == null) scoutDone = true else scout!!.start()
                }
                check()
            }
        }
    }

    // Si la API demora, no se la espera: se sigue sin ella
    private fun <T> quick(f: () -> T): T? { val j = java.util.concurrent.FutureTask { f() }; Bg.thread("subs-api") { j.run() }; return runCatching { j.get(1500, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull() }

    // Se cambia lo que se ve solo si es otro texto o se corre más de 0,15 s en alguna parte
    private fun put() {
        val p = cur ?: return; val f = fit
        if (f == null || cues !== p.h.x.cues || abs(p.off - f.offset) > 0.15 || abs((p.rate - f.rate) * durSec + p.off - f.offset) > 0.15) ready(p.h.x.cues, SubSync.Fit(1.0, 0.0, p.rate, p.off))
    }

    // Con lo escuchado hasta ahora, ¿es la que se ve, un poco corrida, u otra?
    private fun check() {
        val h = hyps ?: return; val now = cur ?: return
        if (busy) { again = true; return }
        // Con 3 pedazos bajados (traen su hora exacta) basta; mientras tanto cuenta también lo que va sonando. 29-12 (el usuario
        // con Phineas y Ferb: a los 2 min seguía 9 s corrido): si el que escucha aparte no entregaba nada, se lo esperaba para
        // siempre sin mirar lo que sonaba, que en ese capítulo lo corrige a los 20 s
        val own = wins.size >= 3; val all = if (own) wins.toList() else wins + tap.windows()
        val sec = all.sumOf { it.sec }
        if (sec < 10 || sec < tried + (if (wins.size > 0) 5 else 10)) return finish(sec)
        tried = sec; busy = true
        val g = gen; val big = own && wins.size % 8 == 0 // con 2 min y nada claro, puede que todos vengan corridos: ±90 s
        pool.execute {
            val (next, best, clear) = SubSync.refine(all, h, durSec, now); top = best
            // Con pedazos seguidos (lo que suena), los turnos de una sola escena calzan en varias horas parecidas: tiene que ganar claro
            var sure: SubSync.Pick? = if (if (own) sec >= 40 && best.s > SubSync.SURE else sec >= 100 && best.s > SubSync.SURE + 1 && clear > 1.5) SubSync.polish(all, best) else null
            if (sure == null && big && best.t < SubSync.WEAK) h.map { it.x }.distinct().map { x -> if (g != gen) return@execute; x to SubSync.align(all, x.cues) }.filter { it.second.sure }.maxByOrNull { it.second.z }
                ?.let { (x, f) -> sure = SubSync.Pick(SubSync.Hyp(x, f.rate, 0.0), 1.0, f.offset) }
            ui.post {
                if (g != gen) return@post
                busy = false; cur = sure ?: next; put()
                if (sure != null) settle(sure!!.h.x.url, true) else if (again) { again = false; check() } else finish(sec)
            }
        }
    }
    // Escuchado todo y no se parece a ninguna voz: no se deja uno corrido
    private fun finish(sec: Double) {
        if (!scoutDone) return
        if (sec >= (if (wins.size >= 3) 200 else 400) && (top?.s ?: 9.0) < 2) none() else if (sec > 900 || wins.size >= 3) {
            val b = top?.takeIf { it.s >= 3.2 }?.let { SubSync.polish(if (wins.size >= 3) wins else wins + tap.windows(), it) }
            if (b != null) { cur = b; put() }
            settle(b?.h?.x?.url, false)
        }
    }
    private fun none() {
        val l = lang; told("no calza"); hyps = null
        // Ninguno en español es de esta copia: queda el inglés traducido
        if (l == "es" && src == "es" && !key?.let { NetSubs.known(it) }?.get("en").isNullOrEmpty()) { choose("es", true); return }
        stop(); status(Status.NONE, if (l == "en") 1 else 0)
    }

    // Cómo terminó cada calce, para saber qué pasa en los equipos de verdad (va en el paquete de reportes: 0 pedidos)
    private fun told(how: String) {
        if (chosenAt == 0L) return
        TimingReport.add(ctx, "calce", org.json.JSONObject().put("como", how).put("ms", android.os.SystemClock.elapsedRealtime() - chosenAt).put("de", key).put("copia", copy).put("lang", lang).put("texto", src)
            .put("corrido", fit?.offset).put("vel", fit?.rate).put("pedazos", wins.size).put("sonado", tap.windows().sumOf { it.sec }.toInt()).put("parecido", top?.s).put("escucha", scout?.state() ?: if (scoutDone) "terminó" else "no partió"))
        chosenAt = 0L
    }
    private var chosenAt = 0L
    private class Kept(val id: String, val url: String, val rate: Double, val offset: Double, val wins: List<SubSync.Win>)
    private companion object { @Volatile var kept: Kept? = null }

    // Ya no hay nada más que revisar aparte: se guarda y se comparte (desde aquí solo la corrección de cada 45 s)
    private fun settle(u: String?, tell: Boolean) {
        if (hyps != null) told(if (tell) "confirmado" else "sin confirmar")
        hyps = null; cur = null; tap.deep = false; lastFix = System.currentTimeMillis(); scout?.stop(); scout = null
        val f = fit ?: return; save(u ?: return, f)
        if (tell && !NetSubs.lent(u)) runCatching { share(org.json.JSONObject().put("k", "$key|$copy|${durSec.toInt()}").put("lang", src).put("u", u).put("r", f.rate).put("o", f.offset)) }
    }

    private fun ready(c: List<SubSync.Cue>, f: SubSync.Fit) {
        cues = c; fit = f; shown = -1
        if (lang == "es" && src == "en") { if (tr?.cues !== c) tr = SubTr(c, translate) } else if (!told1) { told1 = true; status(Status.READY, 100) }
        ui.removeCallbacks(draw); draw.run()
    }
    private var url: String? = null
    private fun save(u: String, f: SubSync.Fit) {
        url = u
        val p = prefs(); val e = p.edit()
        if (p.all.size > 200) e.clear()
        e.putString("$key|$src|$copy|${durSec.toInt()}", "$u|${f.rate}|${f.offset}").apply()
    }
    private fun prefs() = ctx.getSharedPreferences("subsync3", Context.MODE_PRIVATE)

    private val draw = object : Runnable {
        override fun run() {
            val c = cues ?: return; val f = fit ?: return
            val t = (pos() / 1000.0 - f.offset) / f.rate
            var lo = 0; var hi = c.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (c[m].s <= t) lo = m + 1 else hi = m }
            val live = (maxOf(0, lo - 4) until lo).filter { c[it].e > t }
            val x = tr
            if (x != null) { x.want(t); when (x.ready(t)) { true -> if (!told1) { told1 = true; status(Status.READY, 100) }; null -> if (!told1 || x.off) { stop(); status(Status.NONE, 0); return }; else -> {} } }
            val say = live.mapNotNull { i -> if (x == null) c[i].text else x.text(i)?.takeIf { it.isNotEmpty() } }
            val id = if (say.isEmpty()) 0 else live.first() * 64 + live.size * 8 + say.size
            if (id != shown) { shown = id; view.setCues(if (say.isEmpty()) emptyList() else listOf(SubLines.one(say))) }
            ui.postDelayed(this, 80)
        }
    }

    /** Cada ~0,5 s con el video andando. */
    fun tick() {
        tap.mark(pos())
        if (lang == null) return
        val now = System.currentTimeMillis()
        val c = cues ?: return
        if (hyps != null) { if ((scoutDone || wins.size < 3) && now - asked > 3000) { asked = now; check() }; return }
        if (busy || now - lastFix < 45_000) return
        lastFix = now
        val f = fit ?: return; val at = pos() / 1000.0
        val w = tap.windows(at - 480, at + 5); if (w.sumOf { it.sec } < 200) return
        busy = true; val g = gen
        pool.execute {
            val n = SubSync.align(w, c, f, 25.0)
            ui.post {
                if (g != gen) return@post
                busy = false
                if (n.sure && abs(n.offset - f.offset) > 0.3) { fit = n; url?.let { save(it, n) } }
            }
        }
    }

    fun off() { stop() }
    private fun stop() {
        if (hyps != null && chosenAt > 0 && android.os.SystemClock.elapsedRealtime() - chosenAt > 30_000) told("no alcanzó")
        chosenAt = 0L
        cur?.let { c -> if (hyps != null && copy.isNotEmpty()) kept = Kept("$key|$copy|${durSec.toInt()}|$lang", c.h.x.url, c.rate, c.off, wins.toList()) }
        gen++; lang = null; tr = null; told1 = false; tap.deep = false; cues = null; fit = null; hyps = null; cur = null; busy = false; again = false; top = null; tried = 0.0; shown = -1
        ui.removeCallbacks(draw); scout?.stop(); scout = null
        view.setCues(emptyList())
    }
    fun release() { stop(); tap.release(); pool.shutdownNow() }
}
