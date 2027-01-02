package dev.tvchile.app

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * «Omitir intro» como Netflix (02-12, pedido del usuario: «haz todo lo más conveniente para que cubra todo»).
 *
 * Un capítulo de serie: al empezar se piden sus tiempos a la API (`/v1/skip`: bases públicas de intros + lo aprendido
 * por otros equipos, con las huellas del sonido de la temporada). Mientras se ve:
 *  - con la huella de la intro, se reconoce EN EL MOMENTO dónde está en ESTA copia ([SkipPrint.locate]): el botón sale
 *    a los ~4 s de empezar la intro y salta justo a donde termina, aunque la copia vaya corrida;
 *  - si no hay huella o todavía no se reconoce, los tiempos de las bases;
 *  - los créditos (huella o bases) adelantan la tarjeta de «Siguiente episodio» al momento en que empiezan.
 * Y aprende: guarda la huella de los primeros 12 min y los últimos 5 min; si la API mandó la de otro capítulo de la
 * temporada (`peer`), las compara de fondo y manda lo que se repite (intro y créditos, con su huella). Así una serie
 * que ninguna base tiene (novelas, turcas…) tiene el botón desde que alguien de la casa vio 2 capítulos.
 *
 * Nunca salta solo: el botón lo aprieta la persona (OK en la TV, el dedo en el celular). Sin datos, no aparece.
 * Consumo: 1 petición a la API por capítulo (+1 al terminar, solo mientras falte aprender). Fuentes y Nuve+: nada.
 */
class SkipIntro(
    private val a: Activity,
    private val root: ViewGroup,
    val tap: SkipPrint.Tap,
    private val api: String,
    private val key: String,
    val id: String,
    val season: Int,
    val episode: Int,
    /** 30-12: una película (solo tiempos de las bases: intro y «Omitir créditos»; sin huellas ni aprendizaje). */
    val movie: Boolean = false,
    private val onSkip: (Long) -> Unit,
) {
    companion object {
        /** Los créditos, como mucho en los últimos 6 min del capítulo (02-01-2027). */
        const val CREDITS_WINDOW_MS = 6 * 60_000L
        /** El sonido que entra al paso va por delante de lo que se oye (lo que espera en la salida de sonido). */
        private const val LAT_MS = 300.0
        private const val LIVE_SLOTS = 40 // 4 s de huellas para reconocer la intro en el momento
        private const val HIDE_BEFORE_END_MS = 1500L

        /** Serie con id de IMDb: «/series/tt0903747» → «tt0903747». */
        fun seriesId(path: String?): String? = Regex("^/series/(tt\\d+)$").find(path ?: "")?.groupValues?.get(1)

        /** Película con id de IMDb: «/movies/tt0371746» → «tt0371746». */
        fun movieId(path: String?): String? = Regex("^/movies?/(tt\\d+)$").find(path ?: "")?.groupValues?.get(1)

        /** Tramo [s, e) en ms; e null = hasta el final. */
        data class Span(val s: Long, val e: Long?)

        internal fun span(o: JSONObject?): Span? {
            o ?: return null
            if (!o.has("s")) return null
            val s = o.optLong("s", -1).takeIf { it >= 0 } ?: return null
            val e = if (o.isNull("e")) null else o.optLong("e", -1).takeIf { it > s }
            return Span(s, e)
        }
    }

    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    /** El botón, abajo a la derecha. En la TV, con el botón a la vista, OK lo aprieta. */
    val button = TextView(a).apply {
        textSize = 17f; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFF000000.toInt())
        gravity = Gravity.CENTER; isFocusable = true; isClickable = true
        setPadding(dp(24), 0, dp(24), 0); visibility = View.GONE
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0xFFFFFFFF.toInt()) }
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        setOnClickListener { press() }
    }

    init {
        root.addView(button, FrameLayout.LayoutParams(-2, dp(48), Gravity.BOTTOM or Gravity.END).apply { marginEnd = dp(32); bottomMargin = dp(40) })
    }

    // ---------- Datos de la API ----------
    @Volatile private var dbIntro: Span? = null
    @Volatile private var dbRecap: Span? = null
    @Volatile private var dbCredits: Span? = null
    // 30-12 («Omitir créditos»): tramos de créditos con una escena después (durante o tras los créditos). El botón salta
    // al final del tramo, donde empieza la escena. Vienen de las bases (API `scenes`), ya revisados con el largo de esta copia
    @Volatile var scenes: List<Span> = emptyList(); private set
    @Volatile private var introPrints: List<IntArray> = emptyList()
    @Volatile private var creditPrints: List<IntArray> = emptyList()
    @Volatile private var want = false
    @Volatile private var peerE = 0
    @Volatile private var peerHead: IntArray? = null
    @Volatile private var peerTail: IntArray? = null
    @Volatile var asked = false; private set
    // 1.9.333 (el usuario: «faltan muchos títulos con omitir intro»): semillas = el sonido del tramo que una base marcó
    // como intro en OTRO capítulo de la serie. Si este capítulo repite ese sonido, se aprende la intro (para toda la
    // serie). Y si este capítulo tiene la intro de una base y la serie no tiene huella, se manda su sonido como semilla
    @Volatile private var seeds: List<IntArray> = emptyList()
    @Volatile private var wantSeed = false
    @Volatile private var seedOut: JSONObject? = null
    @Volatile private var seedCompared = false

    // ---------- Huellas de este capítulo, en su segundo ----------
    val head = IntArray(SkipPrint.HEAD_SLOTS)
    val tail = IntArray(SkipPrint.TAIL_SLOTS)
    @Volatile var durMs = 0L; private set
    private val tailAt get() = (durMs - SkipPrint.TAIL_MS).coerceAtLeast(0)
    private val anchors = HashMap<Int, ArrayList<Double>>()
    private val pending = ArrayList<Triple<Int, Long, Int>>()
    private var lastSeekAt = 0L

    // ---------- Lo reconocido / aprendido ----------
    @Volatile var printIntro: Span? = null; private set
    @Volatile var printCredits: Span? = null; private set
    @Volatile private var foundIntro: JSONObject? = null
    @Volatile private var foundCredits: JSONObject? = null
    @Volatile private var headCompared = false
    @Volatile private var tailCompared = false
    private var lastDetect = 0L
    private var sent = false
    private var target: Long? = null

    /** Dónde empiezan los créditos (para adelantar «Siguiente episodio»), si se sabe. */
    fun creditsStart(): Long? {
        if (scenes.isNotEmpty()) return null // con escena después de los créditos, la tarjeta no se adelanta (la taparía)
        val d = durMs.takeIf { it > 0 } ?: return null
        val s = printCredits?.s ?: dbCredits?.s ?: return null
        // 02-01-2027 (el usuario: «a veces aparece antes de que termine el capítulo y tapa la pantalla»): antes valía
        // cualquier punto desde la mitad del capítulo, y una huella aprendida de otra copia o un dato equivocado de una
        // base la adelantaba a pleno capítulo. Ahora los créditos tienen que caer en el tramo final: los últimos 6 min
        // como mucho, y nunca antes del 80 % del capítulo
        return s.takeIf { it >= d - minOf(CREDITS_WINDOW_MS, d / 5) && it < d - 5_000 }
    }

    val shown get() = button.visibility == View.VISIBLE

    /** ¿Falta todavía una escena después de los créditos? Mientras tanto «Siguiente episodio» espera (no la tapa). */
    fun sceneAhead(posMs: Long) = scenes.any { posMs < it.e!! }

    fun onSeek() { lastSeekAt = System.currentTimeMillis() }

    fun press() {
        val t = target ?: return
        hide()
        onSkip(t)
    }

    fun focus() { if (shown) button.requestFocus() }

    /** Los controles a la vista: el botón sube para no taparlos. */
    fun controlsShown(visible: Boolean) {
        button.animate().translationY(if (visible) shownY() else 0f).setDuration(150).start()
    }

    // Con los controles a la vista: en el celular el botón queda a media altura, al lado de pausa y ±10 (06-12, pedido
    // del usuario: «Omitir intro debe quedar centrada al estar el overlay»); en la TV sube sobre la fila de íconos
    private fun shownY(): Float {
        if (dev.tvchile.app.PlayerOptions.tvUi(a)) return -dp(150).toFloat()
        val h = root.height.takeIf { it > 0 } ?: return -dp(150).toFloat()
        val bh = button.height.takeIf { it > 0 } ?: dp(48)
        return -(h / 2f - dp(40) - bh / 2f)
    }

    /** Quita el botón (otro capítulo o salir). */
    fun detach() { hide(); (button.parent as? ViewGroup)?.removeView(button) }

    private var lastPos = -1L
    private fun hide() { if (button.visibility != View.GONE) button.visibility = View.GONE; target = null }

    /** Cada ~0,5 s desde el reproductor. */
    fun tick(posMs: Long, duration: Long, playing: Boolean) {
        if (duration > 0 && durMs != duration) durMs = duration
        if (!asked && durMs > 0) ask()
        if (movie) { tap.enabled = false; updateButton(posMs); return }
        // Un salto que no pasó por onSeek (barra, otra tecla): no ubicar el sonido con la posición vieja
        if (lastPos >= 0 && kotlin.math.abs(posMs - lastPos) > 3_000) onSeek()
        lastPos = posMs
        tap.enabled = posMs < SkipPrint.HEAD_MS + 3_000 || (durMs > 0 && posMs > tailAt - 3_000)
        calibrate(posMs, playing)
        collect()
        val now = System.currentTimeMillis()
        if (now - lastDetect >= 1000) { lastDetect = now; detect(posMs) }
        learn(posMs)
        updateButton(posMs)
    }

    // El sonido que entra al paso se ubica en el video comparando con la posición del reproductor (mientras suena
    // seguido: tras un salto se espera 1,5 s). Error esperado: menos de medio segundo
    private fun calibrate(posMs: Long, playing: Boolean) {
        val rate = tap.rate
        if (!playing || rate <= 0 || System.currentTimeMillis() - lastSeekAt < 1500) return
        val seg = tap.segment
        val est = posMs + LAT_MS - tap.framesIn * 1000.0 / rate
        val list = anchors.getOrPut(seg) { ArrayList() }
        if (list.size < 15) list.add(est)
        if (anchors.size > 30) anchors.keys.filter { it < seg - 20 }.forEach { anchors.remove(it) }
    }

    private fun anchor(seg: Int): Double? = anchors[seg]?.takeIf { it.size >= 2 }?.sorted()?.let { it[it.size / 2] }

    private fun collect() {
        val rate = tap.rate
        tap.drain { seg, frame, hash -> pending.add(Triple(seg, frame, hash)) }
        if (rate <= 0 || pending.isEmpty()) return
        val left = ArrayList<Triple<Int, Long, Int>>()
        for (p in pending) {
            val an = anchor(p.first)
            if (an == null) { if (p.first >= tap.segment - 1) left.add(p); continue }
            put(an + p.second * 1000.0 / rate, p.third)
        }
        pending.clear()
        if (left.size < 20_000) pending.addAll(left)
    }

    internal fun put(ms: Double, hash: Int) {
        val slot = Math.round(ms / SkipPrint.HOP_MS).toInt()
        if (slot in head.indices) head[slot] = hash
        if (durMs > 0) {
            val t = slot - (tailAt / SkipPrint.HOP_MS).toInt()
            if (t in tail.indices) tail[t] = hash
        }
    }

    // ---------- Reconocer en el momento ----------
    private fun detect(posMs: Long) {
        val cur = (posMs / SkipPrint.HOP_MS).toInt() - 3 // las últimas huellas ya ubicadas
        if (printIntro == null && introPrints.isNotEmpty() && cur in LIVE_SLOTS..head.size) {
            val live = head.copyOfRange(cur - LIVE_SLOTS, cur)
            for (p in introPrints) {
                val k = SkipPrint.locate(live, p) ?: continue
                val start = (cur - LIVE_SLOTS - k).toLong() * SkipPrint.HOP_MS
                printIntro = Span(start.coerceAtLeast(0), start + p.size * SkipPrint.HOP_MS)
                break
            }
        }
        if (printCredits == null && creditPrints.isNotEmpty() && durMs > 0) {
            val tcur = cur - (tailAt / SkipPrint.HOP_MS).toInt()
            if (tcur in LIVE_SLOTS..tail.size) {
                val live = tail.copyOfRange(tcur - LIVE_SLOTS, tcur)
                for (p in creditPrints) {
                    val k = SkipPrint.locate(live, p) ?: continue
                    val start = tailAt + (tcur - LIVE_SLOTS - k).toLong() * SkipPrint.HOP_MS
                    printCredits = Span(start, null)
                    break
                }
            }
        }
    }

    /** Con el panel de episodios abierto el botón no se muestra (06-12, pedido del usuario: no debe quedar encima). */
    var suspended = false
        set(v) { field = v; if (v) hide() }

    private fun updateButton(posMs: Long) {
        if (suspended) { hide(); return }
        val intro = printIntro ?: dbIntro
        val (label, end) = when {
            intro != null && intro.e != null && posMs >= intro.s - 300 && posMs < intro.e - HIDE_BEFORE_END_MS -> "Omitir intro" to intro.e
            dbRecap?.let { r -> r.e != null && posMs >= r.s - 300 && posMs < r.e - HIDE_BEFORE_END_MS } == true -> "Omitir resumen" to dbRecap!!.e!!
            else -> scenes.firstOrNull { posMs >= it.s - 300 && posMs < it.e!! - HIDE_BEFORE_END_MS }?.let { "Omitir créditos" to it.e!! } ?: run { hide(); return }
        }
        target = end
        if (button.text != label) button.text = label
        if (button.visibility != View.VISIBLE) {
            button.alpha = 0f; button.visibility = View.VISIBLE
            button.animate().alpha(1f).setDuration(200).start()
        }
    }

    // ---------- Aprender comparando con otro capítulo ----------
    private fun headDone(posMs: Long) = posMs >= minOf(SkipPrint.HEAD_MS, durMs.takeIf { it > 0 } ?: SkipPrint.HEAD_MS) - 1_000
    private fun tailDone(posMs: Long) = durMs > 0 && posMs >= durMs - 3_000

    private fun learn(posMs: Long) {
        if (!headCompared && peerHead != null && headDone(posMs)) { headCompared = true; compareHead() }
        if (!seedCompared && seeds.isNotEmpty() && introPrints.isEmpty() && headDone(posMs)) { seedCompared = true; compareSeeds() }
        makeSeed(posMs)
        if (!tailCompared && peerTail != null && tailDone(posMs)) { tailCompared = true; compareTail() }
    }

    private val learners = ArrayList<Thread>()
    private fun background(f: () -> Unit) {
        val t = Thread { runCatching(f) }.apply { priority = Thread.MIN_PRIORITY }
        synchronized(learners) { learners.add(t) }
        t.start()
    }
    private fun compareHead() { val mine = head.copyOf(); background { compareHeadNow(mine) } }
    private fun compareTail() { val mine = tail.copyOf(); val at = tailAt; background { compareTailNow(mine, at) } }

    private fun compareSeeds() { val mine = head.copyOf(); val list = seeds; background { compareSeedsNow(mine, list) } }

    /** ¿Este capítulo repite el sonido de una semilla? Lo que se repite (8 s o más, la mayor parte de la semilla) es la intro. */
    internal fun compareSeedsNow(mine: IntArray, list: List<IntArray>) {
        if (foundIntro != null) return
        for (seed in list) {
            val r = SkipPrint.commonRun(mine, seed) ?: continue
            if (r.length < 80 || r.length * 10 < seed.size * 6) continue
            val len = r.length * SkipPrint.HOP_MS
            if (len > 240_000) continue
            val s = r.start * SkipPrint.HOP_MS
            foundIntro = JSONObject().put("a", JSONArray().put(s).put(s + len)).put("h", SkipPrint.encode(mine, r.start, r.end))
            if (printIntro == null) printIntro = Span(s, s + len)
            return
        }
    }

    /** Pasada la intro que marcó una base: su sonido en ESTA copia (sin 1 s de cada borde, por si va un poco corrida). */
    private fun makeSeed(posMs: Long) {
        if (seedOut != null || !wantSeed || introPrints.isNotEmpty()) return
        val i = dbIntro ?: return
        val e = i.e ?: return
        if (posMs < e + 2_000) return
        val from = (i.s / SkipPrint.HOP_MS).toInt() + 10
        val to = minOf((e / SkipPrint.HOP_MS).toInt() - 10, head.size)
        if (to - from !in 80..2400) { wantSeed = false; return }
        if (coverage(head.copyOfRange(from, to), to - from) < 0.8) { wantSeed = false; return }
        seedOut = JSONObject().put("h", SkipPrint.encode(head, from, to)).put("a", JSONArray().put(from * SkipPrint.HOP_MS).put(to * SkipPrint.HOP_MS))
    }

    private fun compareHeadNow(mine: IntArray) {
        val other = peerHead ?: return
        val r = SkipPrint.commonRun(mine, other) ?: return
        val len = r.length * SkipPrint.HOP_MS
        if (len !in 8_000..240_000) return
        val s = r.start * SkipPrint.HOP_MS
        val bs = (r.start + r.shift) * SkipPrint.HOP_MS
        foundIntro = JSONObject().put("a", JSONArray().put(s).put(s + len)).put("b", JSONArray().put(bs).put(bs + len))
            .put("h", SkipPrint.encode(mine, r.start, r.end))
        if (printIntro == null) printIntro = Span(s, s + len) // ya sirve en este capítulo si se vuelve atrás
    }

    private fun compareTailNow(mine: IntArray, at: Long) {
        val other = peerTail ?: return
        val r = SkipPrint.commonRun(mine, other) ?: return
        val len = r.length * SkipPrint.HOP_MS
        if (len < 8_000) return
        val s = at + r.start * SkipPrint.HOP_MS
        // Llega hasta el final: créditos hasta que termina
        val e: Any = if (r.end >= mine.size - 30) JSONObject.NULL else s + len
        foundCredits = JSONObject().put("a", JSONArray().put(s).put(e)).put("h", SkipPrint.encode(mine, r.start, minOf(r.end, r.start + 1200)))
        if (printCredits == null) printCredits = Span(s, null)
    }

    // ---------- API ----------
    private fun ask() {
        asked = true
        val dur = durMs / 1000
        BgThread {
            runCatching {
                val q = if (movie) "m=1" else "s=$season&e=$episode"
                val u = "${api.trimEnd('/')}/v1/skip?id=$id&$q&dur=$dur&key=${URLEncoder.encode(key, "UTF-8")}"
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 12000
                val o = c.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                c.disconnect()
                apply(o)
                askHome(o.optString("ask"))
            }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    // 30-12: theintrodb le niega a la API (límite de las direcciones de Cloudflare) y desde la casa responde. Si la API
    // lo pide (`ask`), se le pregunta desde aquí y se le manda la respuesta: queda guardada para todos y vuelve recalculada
    private fun askHome(url: String) {
        if (!url.startsWith("https://api.theintrodb.org/")) return
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Accept", "application/json")
            if (c.responseCode != 200) { c.disconnect(); return }
            val t = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            if (t.length > 60_000) return
            val body = JSONObject().put("id", id).put("dur", durMs / 1000).put("tidb", JSONObject(t))
            if (movie) body.put("m", 1) else body.put("s", season).put("e", episode)
            val p = URL("${api.trimEnd('/')}/v1/skip?key=${URLEncoder.encode(key, "UTF-8")}").openConnection() as HttpURLConnection
            p.requestMethod = "POST"; p.doOutput = true; p.connectTimeout = 8000; p.readTimeout = 12000
            p.setRequestProperty("Content-Type", "application/json")
            p.outputStream.use { it.write(body.toString().toByteArray()) }
            val o = p.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            p.disconnect()
            if (o.has("v")) apply(o)
        }
    }

    internal fun apply(o: JSONObject) {
        dbIntro = span(o.optJSONObject("intro"))
        dbRecap = span(o.optJSONObject("recap"))
        dbCredits = span(o.optJSONObject("credits"))
        scenes = o.optJSONArray("scenes")?.let { arr -> (0 until arr.length()).mapNotNull { span(arr.optJSONObject(it))?.takeIf { x -> x.e != null } } } ?: emptyList()
        if (movie) return
        fun prints(k: String) = o.optJSONObject("prints")?.optJSONArray(k)?.let { arr ->
            (0 until arr.length()).mapNotNull { SkipPrint.decode(arr.optString(it))?.takeIf { p -> p.size >= 50 } }
        } ?: emptyList()
        introPrints = prints("intro")
        seeds = o.optJSONArray("seeds")?.let { arr -> (0 until arr.length()).mapNotNull { SkipPrint.decode(arr.optString(it))?.takeIf { p -> p.size >= 80 } } } ?: emptyList()
        wantSeed = o.optBoolean("seed")
        creditPrints = prints("credits")
        want = o.optBoolean("want")
        o.optJSONObject("peer")?.let { p ->
            if (o.optInt("fp") == SkipPrint.VERSION) {
                peerE = p.optInt("e")
                peerHead = SkipPrint.decode(p.optString("head").ifEmpty { null })?.takeIf { it.size == SkipPrint.HEAD_SLOTS }
                peerTail = SkipPrint.decode(p.optString("tail").ifEmpty { null })?.takeIf { it.size == SkipPrint.TAIL_SLOTS }
            }
        }
    }

    private fun coverage(a: IntArray, upTo: Int) = if (upTo <= 0) 0.0 else a.take(upTo).count { it != 0 }.toDouble() / upTo

    /** Al dejar el capítulo (otro capítulo, salir o terminar): manda la huella y lo aprendido, una vez. */
    fun finish(posMs: Long) {
        if (sent || !asked) return
        sent = true
        hide()
        if (movie) return
        tap.enabled = false
        // Lo pendiente de comparar (se salió justo al terminar)
        if (!headCompared && peerHead != null && headDone(posMs)) { headCompared = true; compareHead() }
        if (!tailCompared && peerTail != null && tailDone(posMs)) { tailCompared = true; compareTail() }
        if (!seedCompared && seeds.isNotEmpty() && introPrints.isEmpty() && headDone(posMs)) { seedCompared = true; compareSeeds() }
        val headSlots = minOf(head.size, (durMs / SkipPrint.HOP_MS).toInt().takeIf { it > 0 } ?: head.size)
        val body = JSONObject().put("id", id).put("s", season).put("e", episode).put("fp", SkipPrint.VERSION).put("dur", durMs / 1000)
        var useful = false
        if (want && coverage(head, headSlots) >= 0.3) {
            body.put("head", SkipPrint.encode(head))
            if (durMs > 0 && coverage(tail, tail.size) >= 0.3) body.put("tail", SkipPrint.encode(tail)).put("tailAt", tailAt)
            useful = true
        }
        // La huella de la temporada no se reconoció (otra música en esta copia) y no hubo otra forma de saber la intro
        if (introPrints.isNotEmpty() && printIntro == null && dbIntro == null && headDone(posMs)) { body.put("miss", 1); useful = true }
        seedOut?.let { body.put("seed", it); useful = true }
        val waitFor = synchronized(learners) { learners.toList() }
        if (!useful && waitFor.isEmpty() && foundIntro == null && foundCredits == null) return
        val u = "${api.trimEnd('/')}/v1/skip?key=${URLEncoder.encode(key, "UTF-8")}"
        BgThread {
            runCatching {
                for (t in waitFor) t.join(8_000) // la comparación de fondo (menos de 1 s casi siempre)
                val found = JSONObject()
                foundIntro?.let { found.put("intro", it) }
                foundCredits?.let { found.put("credits", it) }
                if (found.length() > 0) body.put("found", found.put("peer", peerE))
                else if (!useful) return@runCatching
                post(u, body)
            }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    internal var post: (String, JSONObject) -> Unit = { u, body ->
        val c = URL(u).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 8000; c.readTimeout = 12000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        c.responseCode
        c.disconnect()
    }
}
