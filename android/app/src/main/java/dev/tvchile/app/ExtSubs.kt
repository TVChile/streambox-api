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
 * El subtítulo de afuera que se está viendo: lo busca (NetSubs), junta el sonido (VoiceScout y VoiceTap), lo calza (SubSync) y
 * lo dibuja al ritmo del video. No toca al reproductor: elegirlo o corregirlo no corta nada. Mientras se ve, cada 45 s compara
 * lo último que sonó y corrige solo si se fue corriendo (una copia con una escena de más o de menos).
 */
@OptIn(UnstableApi::class)
class ExtSubs(private val ctx: Context, private val view: SubtitleView, private val tap: VoiceTap, private val pos: () -> Long,
    private val shared: (String) -> org.json.JSONObject? = { null }, private val share: (org.json.JSONObject) -> Unit = {}, private val status: (Status, Int) -> Unit) {
    enum class Status { WORKING, READY, NONE }
    private val ui = Handler(Looper.getMainLooper())
    private val wins = ArrayList<SubSync.Win>()
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor(Bg.factory("subs-calce"))
    private var scout: VoiceScout? = null
    private var makeScout: ((Int, (SubSync.Win) -> Unit, () -> Unit) -> VoiceScout?)? = null
    private var scoutDone = false
    private var told = false // ya se avisó que van a tardar
    private var key: String? = null
    private var copy = ""
    private var gen = 0
    private var busy = false
    private var tried = 0.0
    private var asked = 0L
    private var cands: List<Pair<NetSubs.Cand, List<SubSync.Cue>>>? = null
    var lang: String? = null; private set
    private var cues: List<SubSync.Cue>? = null
    private var fit: SubSync.Fit? = null
    private var shown = -1
    private var lastFix = 0L
    private var durSec = 0.0
    val on get() = lang != null
    val showing get() = cues != null

    /** Se abrió otro video: [copyId] lo identifica (misma copia = mismo calce). [scoutOf] arma el que escucha aparte, o null. */
    fun onVideo(key: String?, copyId: String, durMs: Long, scoutOf: (Int, (SubSync.Win) -> Unit, () -> Unit) -> VoiceScout?) {
        if (this.key == key && copy == copyId && durMs / 1000 == durSec.toLong()) return
        stop(); tap.takeIf { this.key != key }?.forget()
        wins.clear(); scoutDone = false
        this.key = key; copy = copyId; durSec = durMs / 1000.0; makeScout = scoutOf
    }
    /** Se cerró el enlace: lo escuchado era de esa copia. */
    fun onLinkClosed() { stop(); copy = ""; tap.forget(); wins.clear() }

    fun choose(l: String) {
        stop(); lang = l; told = false
        val k = key ?: return
        val g = ++gen
        asked = System.currentTimeMillis()
        val saved = prefs().getString("$k|$l|$copy|${durSec.toInt()}", null)?.split('|')
        val common = "$k|$copy|${durSec.toInt()}"; tap.deep = true
        status(Status.WORKING, 0)
        pool.execute {
            VoiceNet.load { ctx.assets.open("voz.bin") }
            // Ya se calzó antes con esta misma copia del video (aquí o en otro equipo): al instante
            val known = saved?.takeIf { it.size == 3 } ?: runCatching { shared(common)?.optJSONArray(l)?.let { a -> listOf(a.getString(0), "" + a.getDouble(1), "" + a.getDouble(2)) } }.getOrNull()
            if (known != null) NetSubs.cues(known[0])?.takeIf { it.isNotEmpty() }?.let { c ->
                ui.post { if (g == gen) ready(c, SubSync.Fit(1.0, 0.0, known[1].toDouble(), known[2].toDouble()), known[0]) }
                return@execute
            }
            val list = NetSubs.list(k)?.get(l).orEmpty()
            val dl = java.util.concurrent.Executors.newFixedThreadPool(4, Bg.factory("subs-textos"))
            val got = try { list.map { c -> dl.submit<Pair<NetSubs.Cand, List<SubSync.Cue>>?> { NetSubs.cues(c.url)?.let { c to it } } }.mapNotNull { runCatching { it.get() }.getOrNull() } } finally { dl.shutdownNow() }
            // Uno muy corto o que termina a la mitad no es de la película entera
            val use = got.filter { (_, c) -> c.size >= 40 && c.last().s > durSec * 0.6 && c.last().s < durSec * 1.25 + 120 }
            ui.post {
                if (g != gen) return@post
                if (use.isEmpty()) { none(); return@post }
                cands = use
                if (!scoutDone && scout == null) {
                    scout = makeScout?.invoke(wins.size, { w -> wins += w; attempt() }, { scoutDone = true; scout = null; attempt() })
                    if (scout == null) scoutDone = true else scout!!.start()
                }
                attempt()
            }
        }
    }

    // Con lo escuchado hasta ahora, ¿alguna copia calza sin dudas?
    private fun attempt() {
        val c = cands ?: return
        if (busy || cues != null) return
        // Los pedazos bajados traen su hora exacta; lo que va sonando (calculada con el reloj del reproductor) solo si no hay de esos
        val all = if (wins.size >= 3 || !scoutDone) wins.toList() else wins + tap.windows()
        val sec = all.sumOf { it.sec }
        // Con VoiceNet bastan ~90 s bien repartidos; sin él (o solo con lo que va sonando, todo junto) hacen falta casi 4 min
        val min = if (wins.size >= 5 && VoiceNet.ready) 90 else 220
        if (sec < min || (sec < tried + 28 && !(scoutDone && tried < sec))) return giveUp(sec)
        tried = sec; busy = true
        val g = gen; val es = lang == "es"
        pool.execute {
            val fits = c.map { (cand, q) -> if (g != gen) return@execute; Triple(cand, q, SubSync.align(all, q)) }.filter { it.third.sure }
            val top = fits.maxOfOrNull { it.third.z } ?: 0.0
            // Entre los que calzan bien, en español gana el que suena latino
            val best = fits.filter { it.third.z >= top * 0.75 }.maxByOrNull { it.third.z + if (es) SubSync.latinScore(it.second).coerceIn(-20.0, 20.0) / 400 else 0.0 }
            ui.post {
                if (g != gen) return@post
                busy = false
                if (best != null) {
                    val f = best.third; ready(best.second, f, best.first.url)
                    runCatching { share(org.json.JSONObject().put("k", "$key|$copy|${durSec.toInt()}").put("lang", lang).put("u", best.first.url).put("r", f.rate).put("o", f.offset)) }
                } else giveUp(sec)
            }
        }
    }
    private fun giveUp(sec: Double) {
        if (!scoutDone) return
        // Con el sonido aparte ya escuchado entero no va a mejorar; si solo se cuenta con lo que va sonando, hasta 15 min
        if (wins.sumOf { it.sec } >= 200 || sec > 900) none()
        else if (!told) { told = true; status(Status.WORKING, -1) }
    }
    private fun none() { val l = lang; stop(); status(Status.NONE, if (l == "en") 1 else 0) }

    private fun ready(c: List<SubSync.Cue>, f: SubSync.Fit, from: String) {
        cues = c; fit = f; shown = -1; tap.deep = false; lastFix = System.currentTimeMillis()
        scout?.stop(); scout = null
        save(from, f)
        status(Status.READY, 100)
        draw.run()
    }
    private var url: String? = null
    private fun save(u: String, f: SubSync.Fit) {
        url = u
        val p = prefs(); val e = p.edit()
        if (p.all.size > 200) e.clear()
        e.putString("$key|$lang|$copy|${durSec.toInt()}", "$u|${f.rate}|${f.offset}").apply()
    }
    private fun prefs() = ctx.getSharedPreferences("subsync", Context.MODE_PRIVATE)

    private val draw = object : Runnable {
        override fun run() {
            val c = cues ?: return; val f = fit ?: return
            val t = (pos() / 1000.0 - f.offset) / f.rate
            var lo = 0; var hi = c.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (c[m].s <= t) lo = m + 1 else hi = m }
            val live = (maxOf(0, lo - 4) until lo).filter { c[it].e > t }
            val id = if (live.isEmpty()) 0 else live.first() * 8 + live.size
            if (id != shown) { shown = id; view.setCues(live.map { Cue.Builder().setText(c[it].text).build() }) }
            ui.postDelayed(this, 80)
        }
    }

    /** Cuánto va lo que se escucha aparte: casi siempre bastan 6 o 7 pedazos, así que hasta ahí avanza parejo y después lento. */
    fun progress() {
        val h = scout?.heard ?: return; if (cues != null) return
        status(Status.WORKING, (if (h < 7) h * 12 else 84 + (h - 7) * 1.2).toInt().coerceIn(1, 95))
    }

    /** Cada ~0,5 s con el video andando. */
    fun tick() {
        tap.mark(pos())
        if (lang == null) return
        val now = System.currentTimeMillis()
        val c = cues
        if (c == null) { if (now - asked > 5000) attempt(); return }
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
        gen++; lang = null; tap.deep = false; cues = null; fit = null; cands = null; busy = false; tried = 0.0; shown = -1
        ui.removeCallbacks(draw); scout?.stop(); scout = null
        view.setCues(emptyList())
    }
    fun release() { stop(); tap.release(); pool.shutdownNow() }
}
