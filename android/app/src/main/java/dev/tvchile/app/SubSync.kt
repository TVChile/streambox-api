package dev.tvchile.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Calzar solo un subtítulo de afuera con las voces del video (28-12, el usuario: «la idea es que lo calce automáticamente
 * siempre»). Un subtítulo se hizo para OTRA copia: puede ir corrido (−18 s en una de Shrek) o a otra velocidad (25 cuadros
 * contra 23,976). Se compara cuándo HABLAN en el video con cuándo hay texto en el subtítulo:
 *  1. Del sonido sale una medida de «voz» cada 40 ms ([Voice]): la energía del centro (lo igual en los dos canales, donde va
 *     el diálogo) entre 300 y 3000 Hz, menos la de los costados (música y efectos).
 *  2. Se prueba correr el subtítulo de −90 a +90 s con las 7 velocidades posibles y gana donde mejor coinciden ([align]).
 *     Solo se acepta si gana por harto al segundo lugar ([Fit.sure]); si no, ese subtítulo no es de esta copia.
 * 29-12: la voz la reconoce además [VoiceNet], una red chica que corre en el equipo: con pedazos de ~15 s repartidos por la
 * película, ~100 s calzan el 88 % (antes, el 8 %), sin ninguno equivocado en tres películas. Sin ella, sirve igual con más sonido.
 * Medido el 28-12 con el doblaje latino de El caballero oscuro y Shrek contra 32 subtítulos: con 8 tramos de 75 s acepta los
 * buenos y ninguno equivocado. Sirve igual con el sonido en otro idioma: los turnos de habla son los mismos.
 * El mismo cálculo está en webos/js/subsync.js (LG, Samsung y la web): si se cambia uno, cambiar el otro.
 */
object SubSync {
    const val HOP_MS = 40
    const val MIN_SURE = 1.7   // cuántas veces mejor que el segundo lugar
    // Sin correrlo casi nada (±3 s, a cualquier velocidad) basta menos ventaja: casi todos los buenos caen ahí
    const val NEAR = 3.0
    const val NEAR_SURE = 1.25
    const val MIN_Z = 0.1

    class Cue(val s: Double, val e: Double, val text: String)
    /** Un tramo de sonido: [t0] segundo del video en que empieza, [v] la voz cada 40 ms y [q] lo que dijo VoiceNet (si estaba). */
    class Win(val t0: Double, val v: FloatArray, val q: FloatArray? = null) { internal val p: DoubleArray by lazy { prefix(v, q) }; val sec get() = v.size * HOP_MS / 1000.0 }
    class Fit(val z: Double, val second: Double, val rate: Double, val offset: Double, private val need: Double = MIN_SURE) {
        val sure get() = z >= MIN_Z && z >= second * need
        fun at(t: Double) = t * rate + offset
    }

    /** Pasa el sonido (16 bits, cualquier cantidad de canales) a una medida de voz cada 40 ms. */
    class Voice(rate: Int, private val chans: Int, private val sink: (Float) -> Unit) {
        // Baja a ~12–16 kHz juntando muestras: menos trabajo y no se pierde nada de la voz
        private val dec = max(1, rate / 14_000)
        private val sr = rate.toDouble() / dec
        private val hop = sr * HOP_MS / 1000
        private var next = hop
        private var n = 0L
        private var am = 0f; private var asd = 0f; private var k = 0
        private var em = 0.0; private var es = 0.0; private var c = 0
        private val m1 = Biquad(true, 300.0, sr); private val m2 = Biquad(false, 3000.0, sr)
        private val s1 = Biquad(true, 300.0, sr); private val s2 = Biquad(false, 3000.0, sr)
        fun add(b: java.nio.ShortBuffer) {
            val frames = b.remaining() / chans; val at = b.position()
            for (i in 0 until frames) {
                val o = at + i * chans
                val l = b.get(o) / 32768f
                val r = if (chans > 1) b.get(o + 1) / 32768f else l
                // 5.1 y más: el diálogo va en el canal del centro (el 3.º)
                if (chans >= 6) { am += b.get(o + 2) / 32768f; asd += (l + r) / 2 } else { am += (l + r) / 2; asd += (l - r) / 2 }
                if (++k < dec) continue
                val m = m2.next(m1.next((am / dec).toDouble())); val s = s2.next(s1.next((asd / dec).toDouble()))
                am = 0f; asd = 0f; k = 0
                em += m * m; es += s * s; c++; n++
                if (n >= next) {
                    next += hop
                    sink((max(log10(em / c + 1e-7), -5.0) - 0.7 * max(log10(es / c + 1e-7), -6.5)).toFloat())
                    em = 0.0; es = 0.0; c = 0
                }
            }
        }
    }

    private class Biquad(high: Boolean, f: Double, sr: Double) {
        private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
        init {
            val w = 2 * PI * f / sr; val co = cos(w); val a = sin(w) / 1.414; val a0 = 1 + a
            val n0 = if (high) (1 + co) / 2 else (1 - co) / 2
            b0 = n0 / a0; b1 = (if (high) -(1 + co) else 1 - co) / a0; b2 = n0 / a0; a1 = -2 * co / a0; a2 = (1 - a) / a0
        }
        fun next(x: Double): Double { val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2; x2 = x1; x1 = x; y2 = y1; y1 = y; return y }
    }

    // La voz comparada con lo que hay ±8 s alrededor (una escena fuerte no pesa más que una callada), en suma acumulada
    private fun prefix(v: FloatArray, q: FloatArray?): DoubleArray {
        val n = v.size; val w = 8000 / HOP_MS
        val sum = DoubleArray(n + 1); for (i in 0 until n) sum[i + 1] = sum[i] + v[i]
        val r = DoubleArray(n) { i -> val a = max(0, i - w); val b = min(n, i + w); v[i] - (sum[b] - sum[a]) / (b - a) }
        fun sd() = sqrt(r.sumOf { it * it } / max(1, n)).let { if (it > 0) it else 1.0 }
        var d = sd(); for (i in r.indices) r[i] = (r[i] / d).coerceIn(-2.0, 2.0)
        val m = r.sum() / max(1, n); for (i in r.indices) r[i] -= m
        d = sd(); for (i in r.indices) r[i] /= d
        if (q != null && q.size >= n) {
            val mq = (0 until n).sumOf { q[it].toDouble() } / max(1, n); val dq = sqrt((0 until n).sumOf { (q[it] - mq) * (q[it] - mq) } / max(1, n))
            for (i in r.indices) r[i] = (if (dq > 0.05) (q[i] - mq) / dq else 0.0) + 0.5 * r[i]
            val mr = r.sum() / max(1, n); for (i in r.indices) r[i] -= mr
            d = sd(); for (i in r.indices) r[i] /= d
        }
        val p = DoubleArray(n + 1); for (i in 0 until n) p[i + 1] = p[i] + r[i]
        return p
    }

    private val RATES = doubleArrayOf(1.0, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25.0 / 24, 24.0 / 25)
    private const val STEP = 0.12

    private fun score(wins: List<Win>, s: DoubleArray, e: DoubleArray, rate: Double, off: Double): Double {
        var num = 0.0; var on = 0; var all = 0
        for (w in wins) {
            val n = w.v.size; all += n; val p = w.p
            val from = (w.t0 - off) / rate - 12; val to = (w.t0 + w.sec - off) / rate
            var lo = 0; var hi = s.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (s[m] < from) lo = m + 1 else hi = m }
            var last = 0; var i = lo
            while (i < s.size && s[i] < to) {
                val a = max(last, ((s[i] * rate + off - w.t0) * 1000 / HOP_MS).roundToInt())
                val b = min(n, ((e[i] * rate + off - w.t0) * 1000 / HOP_MS).roundToInt())
                if (b > a) { num += p[b] - p[a]; on += b - a; last = b }
                i++
            }
        }
        // Con casi nada de texto en esos tramos (o todo lleno) no dice nada
        return if (on > all * 0.05 && on < all * 0.95) num / sqrt(on.toDouble() * (all - on) / all) / sqrt(all.toDouble()) else 0.0
    }

    /** Dónde calza [cues] en el video. [near]: solo cerca de un calce que ya se tenía (misma velocidad, ± [span] s). */
    fun align(wins: List<Win>, cues: List<Cue>, near: Fit? = null, span: Double = 90.0): Fit {
        // Las líneas que son puro sonido («[música]», «♪ … ♪») no son voces; un texto que se queda de más tampoco cuenta entero
        val use = cues.filterNot { SOUND.matches(it.text.trim()) }
        val s = DoubleArray(use.size) { use[it].s }; val e = DoubleArray(use.size) { min(use[it].e, use[it].s + 0.6 + 0.07 * use[it].text.length) }
        if (wins.isEmpty() || use.isEmpty()) return Fit(0.0, 0.0, 1.0, 0.0)
        val mid = near?.offset ?: 0.0; val steps = (span / STEP).toInt()
        val rates = if (near != null) doubleArrayOf(near.rate) else RATES
        val z = Array(rates.size) { r -> DoubleArray(steps * 2 + 1) { score(wins, s, e, rates[r], mid + (it - steps) * STEP) } }
        // El segundo lugar tiene que ser OTRO calce de verdad: a más de 4 s de este en la mitad de lo escuchado
        val center = wins.sumOf { it.t0 + it.sec / 2 } / wins.size
        fun best(lim: Double, need: Double): Fit {
            var br = -1; var bi = 0
            for (r in rates.indices) for (i in z[r].indices) if (abs(i - steps) * STEP <= lim && (br < 0 || z[r][i] > z[br][bi])) { br = r; bi = i }
            var top = z[br][bi]; val coarse = mid + (bi - steps) * STEP; var off = coarse
            var d = -0.2; while (d <= 0.2) { val x = score(wins, s, e, rates[br], coarse + d); if (x > top) { top = x; off = coarse + d }; d += 0.02 }
            fun place(r: Int, o: Double) = o + rates[r] * ((center - off) / rates[br])
            var second = 0.0
            for (r in rates.indices) for (i in z[r].indices) if (z[r][i] > second && abs(place(r, mid + (i - steps) * STEP) - center) > 4) second = z[r][i]
            return Fit(top, second, rates[br], off, need)
        }
        val all = best(1e9, if (near != null) 1.6 else MIN_SURE)
        if (all.sure || near != null) return all
        return best(NEAR, NEAR_SURE).takeIf { it.sure } ?: all
    }
    // ---------- calce al instante (29-12) ----------
    // «Tarda una barbaridad… tiene que ser prácticamente instantáneo». Las copias que hay de un título se hicieron para los
    // mismos pocos masters: las que coinciden entre sí en los tiempos llevan la hora de la película de verdad. Se compara cada
    // una con las demás (español e inglés juntos: los turnos de habla son los mismos), tal cual y pasada de 25 a 23,976 cuadros,
    // y va primero la que más respaldo tiene y cabe en el largo del video. Se muestra AL TIRO; el sonido solo la confirma o la
    // corrige ([refine]). Medido el 29-12 con 20 títulos: 15 a menos de 1 s sin escuchar nada; otros 4 quedan bien
    // con 1 a 3 pedazos de 15 s y uno (una edición más larga) no tiene ninguno que sirva. De otra película: 0 de 225 aceptados. Lo mismo en webos/js/subsync.js (guess y refine).
    private const val PAL = 25 / 23.976
    const val SURE = 4.0
    const val WEAK = 2.5
    private const val FAR = 2.2
    class Text(val lang: String, val url: String, val cues: List<Cue>)
    /** Un subtítulo a una velocidad, con su respaldo [w] (cuántos otros van a la misma hora). [d]: segundos que entra ya corrido (lo dicen los demás textos). */
    class Hyp(val x: Text, val rate: Double, var w: Double, val d: Double = 0.0, internal val fit: Boolean = true) {
        internal var starts: DoubleArray? = null; var v = 0.0; internal set
        private val use by lazy { x.cues.filterNot { SOUND.matches(it.text.trim()) } }
        internal val a by lazy { DoubleArray(use.size) { use[it].s + d / rate } }
        internal val b by lazy { DoubleArray(use.size) { min(use[it].e, use[it].s + 0.6 + 0.07 * use[it].text.length) + d / rate } }
    }
    /** Lo que se ve: [h] a la velocidad [r] corrido [o] s. [t]: parecido con las voces; [s]: eso más el respaldo. */
    class Pick(val h: Hyp, val r: Double, val o: Double, val t: Double = 0.0, val s: Double = 0.0) { val rate get() = h.rate * r; val off get() = o + h.d * r }

    // Qué parte de los comienzos de a tiene uno de b a menos de tol
    private fun hit(a: DoubleArray, b: DoubleArray, o: Double, tol: Double): Double {
        var j = 0; var n = 0
        for (x in a) { val t = x + o; while (j < b.size && b[j] < t - tol) j++; if (j < b.size && b[j] <= t + tol) n++ }
        return n.toDouble() / max(1, min(a.size, b.size))
    }

    /** Cuánto hay que correr [a] para que caiga sobre [b] (±95 s; la hora que más se repite entre los comienzos) y qué parte calza ahí. */
    internal fun shift(a: DoubleArray, b: DoubleArray): Pair<Double, Double> {
        val n = 760; val h = IntArray(n + 1); var j = 0
        for (x in a) { while (j < b.size && b[j] < x - 95) j++; var k = j; while (k < b.size && b[k] < x + 95) { h[((b[k] - x + 95) * 4).toInt().coerceIn(0, n)]++; k++ } }
        var bi = 0; for (i in 0 until n) if (h[i] + h[i + 1] > h[bi] + h[bi + 1]) bi = i
        val o = (bi + 1) / 4.0 - 95; return o to hit(a, b, o, 0.4)
    }

    /** Las posibles en [lang], la mejor primero. */
    fun guess(texts: List<Text>, lang: String, dur: Double): List<Hyp> {
        val all = ArrayList<Hyp>()
        for (x in texts) {
            if (x.cues.size < 40) continue
            val end = x.cues.last().s
            for (r in doubleArrayOf(1.0, PAL)) if (end * r > dur * 0.6 && end * r < dur * 1.25)
                all += Hyp(x, r, 0.0, 0.0, end * r < dur + (if (r == 1.0) 60 else 5)).apply { starts = DoubleArray(x.cues.size) { x.cues[it].s * r } }
        }
        // La Bella y la Bestia (29-12): el único en español de esa copia venía 34 s corrido (sin el logo del comienzo). Comparado con
        // los demás textos se sabe al tiro: entra también corrido lo que diga la mayoría
        val moved = ArrayList<Hyp>()
        for (h in all) {
            if (h.x.lang != lang) continue
            val seen = ArrayList<DoubleArray>()
            for (g in all) {
                if (g.x === h.x || g.rate != 1.0) continue
                val (o, q) = shift(h.starts!!, g.starts!!); if (abs(o) < 5 || q < 0.5) continue
                seen.firstOrNull { abs(it[0] - o) < 1.5 }?.let { it[1] += q } ?: seen.add(doubleArrayOf(o, q))
            }
            for (y in seen.sortedByDescending { it[1] }.take(2)) {
                val end = h.starts!!.last() + y[0]; if (y[1] < 1 || end > dur + 5 || end < dur * 0.6) continue
                moved += Hyp(h.x, h.rate, 0.0, y[0]).apply { starts = DoubleArray(h.starts!!.size) { h.starts!![it] + y[0] } }
            }
        }
        for (h in all + moved) {
            if (!h.fit) continue
            val hs = h.starts!!
            for (g in all) if (g.x !== h.x && (g.fit || h.d != 0.0)) h.w += max(0.0, (hit(hs, g.starts!!, 0.0, 0.5) - 0.35) / 0.65) * (if (g.rate == 1.0) 1.0 else 0.4)
            if (h.d != 0.0) h.w *= 0.6 // corrida, tiene que ganar claro
            if (h.rate != 1.0) { h.w -= 0.5; continue }
            if (hs.last() > dur + 5) h.w = h.w * 0.3 - 0.5 // sigue hablando después del final
            // Existe la misma a velocidad de cine y también cabe: esta es de una copia acelerada
            if (h.d != 0.0 || hs.last() * PAL >= dur + 5) continue
            val a = DoubleArray(hs.size) { hs[it] * PAL }; var m = 0.0
            for (g in all) if (g.x !== h.x && g.rate == 1.0) for (i in -3..3) m = max(m, hit(a, g.starts!!, i * 0.5, 0.3))
            if (m > 0.4) h.w *= 0.3
        }
        // Con el mismo respaldo, en español gana la que suena latina
        return (all + moved).filter { it.fit && it.x.lang == lang }.onEach { it.v = it.w + (if (lang == "es") latinScore(it.x.cues).coerceIn(-20.0, 20.0) / 40 else 0.0); it.starts = null }
            .sortedByDescending { it.v }.take(8)
    }

    /**
     * Con lo escuchado hasta ahora: ¿sigue siendo la que se ve ([cur]), un poco corrida, u otra? Correrla poco cuesta poco;
     * saltar a otra hora distinta, harto. → lo que hay que mostrar, la mejor de todas y cuánto le gana esa a la misma puesta en otra hora.
     */
    fun refine(wins: List<Win>, hyps: List<Hyp>, dur: Double, cur: Pick): Triple<Pick, Pick, Double> {
        val k = sqrt(wins.sumOf { it.sec }); val mid = wins.sumOf { (it.t0 + it.sec / 2) * it.sec } / max(1e-9, wins.sumOf { it.sec })
        fun rate(h: Hyp, r: Double, o: Double): Pick {
            val t = score(wins, h.a, h.b, h.rate * r, o) * k; val gap = max(abs(o + (r - 1) * dur / 2), abs(o + (r - 1) * mid)) // también donde se escuchó
            return Pick(h, r, o, t, t + min(h.w, 4.0) * 0.35 - (if (gap <= 5.5) min(1.5, gap * 0.4) else FAR) - (if (r != 1.0) 0.3 else 0.0))
        }
        var best: Pick? = null
        val seen = ArrayList<Pick>(hyps.size * 320)
        fun see(x: Pick) { seen += x; if (best == null || x.s > best!!.s) best = x }
        for (h in hyps) {
            for (r in doubleArrayOf(1.0, 0.999, 1.001)) for (i in -25..25) see(rate(h, r, i * 0.2))
            for (i in 0..80) { val o = 6 + i * 0.3; see(rate(h, 1.0, -o)); see(rate(h, 1.0, o)) }
        }
        val b = best ?: cur; val now = rate(cur.h, cur.r, cur.o)
        val far = if (cur.h === b.h) abs((b.r - now.r) * dur / 2 + b.o - now.o) > 2 else now.t < b.t - 1
        return (if (b.s > now.s + (if (far) 1.5 else 0.5)) b else now).let { n ->
            val at = b.o + b.r * mid; Triple(n, b, b.s - (seen.filter { it.h === b.h && abs(it.o + it.r * mid - at) > 1 }.maxOfOrNull { it.s } ?: -9.0)) }
    }

    /**
     * La hora fina de un calce ya elegido (±0,6 s), sin la preferencia por «no correrlo». Lo que se confirma es SIEMPRE la mejor
     * que se encontró, no la que estaba en pantalla (29-12, el usuario: «al cambiar a inglés cambia de fuente y queda
     * desincronizado»: la copia en inglés de Bambi 2 quedaba «confirmada» en 0 s cuando la mejor decía −3,4).
     */
    fun polish(wins: List<Win>, p: Pick): Pick {
        var o = p.o; var z = -1e9
        for (i in -15..15) { val x = p.o + i * 0.04; val v = score(wins, p.h.a, p.h.b, p.rate, x); if (v > z) { z = v; o = x } }
        return Pick(p.h, p.r, o, p.t, p.s)
    }

    private val SOUND = Regex("""^[\[(♪#][\s\S]*[])♪#]$""")

    private val TIME = Regex("""(?:(\d+):)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})""")
    /** VTT o SRT → frases en orden. */
    fun parse(text: String): List<Cue> {
        fun sec(x: String) = TIME.find(x)?.groupValues?.let { (it[1].toIntOrNull() ?: 0) * 3600.0 + it[2].toInt() * 60 + it[3].toInt() + it[4].padEnd(3, '0').toInt() / 1000.0 }
        val out = ArrayList<Cue>()
        for (b in text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split(Regex("\n[ \t]*\n+"))) {
            val lines = b.split('\n'); val i = lines.indexOfFirst { it.contains("-->") }; if (i < 0) continue
            val s = sec(lines[i].substringBefore("-->")) ?: continue; val e = sec(lines[i].substringAfter("-->")) ?: continue
            val t = lines.drop(i + 1).joinToString("\n") { it.trim() }.replace(TAGS, "").trim()
            if (t.isNotEmpty() && e > s && !AD.containsMatchIn(t)) out += Cue(s, e, t)
        }
        return out.sortedBy { it.s }
    }
    private val TAGS = Regex("""\{\\?[^}]*\}|</?[a-zA-Z][^>]*>""")
    // Avisos de los sitios de subtítulos metidos como una frase más
    private val AD = Regex("""opensubtitles|subdivx|subscene|tusubtitulo|addic7ed|yify|yts\.|www\.|https?://|sincronizad[oa] por|subt[ií]tulos? (?:por|de|descargados?)|traducid[oa] por|synced|subtitles? by|corrected by""", RegexOption.IGNORE_CASE)

    /** Qué tan latino es el texto: positivo latino, negativo de España, por cada 1000 frases. */
    fun latinScore(cues: List<Cue>): Double {
        var x = 0
        for (c in cues) { if (SPAIN.containsMatchIn(c.text)) x--; if (LATIN.containsMatchIn(c.text)) x++ }
        return x * 1000.0 / max(1, cues.size)
    }
    private val SPAIN = Regex("""\b(vosotr[oa]s|vuestr[oa]s?|os|sois|estáis|habéis|tenéis|queréis|podéis|sabéis|vais|tíos?|joder|gilipollas|vale|coged?|cógel[oa]|coño|ordenador|móvil|\p{L}+(?:áis|éis))\b""", RegexOption.IGNORE_CASE)
    private val LATIN = Regex("""\b(ustedes|carajo|demonios|maldito sea|celular|computadora|auto|carro|apúrense|vengan|miren|oigan|esperen|están listos|chicos|okey|enojad[oa])\b""", RegexOption.IGNORE_CASE)
}
