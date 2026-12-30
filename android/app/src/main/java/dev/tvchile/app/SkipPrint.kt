package dev.tvchile.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Huella del sonido para «Omitir intro» (02-12, pedido del usuario: «que cubra todo»). La intro de una serie es el
 * mismo sonido en todos los capítulos: comparando huellas se sabe dónde está, aunque ninguna base de tiempos tenga la
 * serie (novelas, series turcas…) y aunque nuestra copia vaya corrida respecto de otras.
 *
 * Huella: 10 por segundo (una cada 100 ms), 32 bits cada una, al estilo de Haitsma-Kalker (la base de los
 * reconocedores de canciones): el sonido en mono a ~5,5 kHz, ventana de 2048 muestras (~0,37 s), 33 bandas entre 300 y
 * 2000 Hz en escala logarítmica, y cada bit dice si la diferencia de energía entre dos bandas vecinas subió o bajó
 * respecto de la huella anterior. No depende del volumen ni de la compresión del video: dos copias del mismo sonido dan
 * huellas casi iguales (pocos bits distintos) y sonidos distintos, la mitad de los bits distintos.
 *
 * Se saca del sonido que YA está sonando (un paso más del reproductor, [Tap]): no se baja nada extra. Solo trabaja en
 * los primeros 12 min y los últimos 5 min de un capítulo (el resto del tiempo solo copia el sonido). Una FFT de 2048
 * puntos 10 veces por segundo: menos procesador que las barritas de En vivo.
 */
object SkipPrint {
    const val VERSION = 1
    const val HOP_MS = 100L
    const val HEAD_MS = 12 * 60_000L
    const val TAIL_MS = 5 * 60_000L
    const val HEAD_SLOTS = (HEAD_MS / HOP_MS).toInt()
    const val TAIL_SLOTS = (TAIL_MS / HOP_MS).toInt()
    /** Bits distintos que todavía cuentan como «el mismo sonido» (de 32). */
    const val MAX_BITS = 10

    private const val N = 2048
    private const val BANDS = 33
    private const val LO_HZ = 300.0
    private const val HI_HZ = 2000.0

    /** Saca huellas de muestras en mono ya bajadas a ~5,5 kHz. Una por cada [hop] muestras. */
    class Hasher(val fs: Int) {
        val hop = (fs * HOP_MS / 1000.0).roundToInt().coerceAtLeast(1)
        private val ring = FloatArray(N)
        private var pos = 0
        private var filled = 0
        private var sinceHop = 0
        private val re = DoubleArray(N)
        private val im = DoubleArray(N)
        private val edges = IntArray(BANDS + 1).also { e ->
            for (b in 0..BANDS) {
                val hz = exp(ln(LO_HZ) + (ln(HI_HZ) - ln(LO_HZ)) * b / BANDS)
                e[b] = (hz * N / fs).roundToInt().coerceIn(1, N / 2 - 1)
            }
        }
        private val energy = DoubleArray(BANDS)
        private val prev = DoubleArray(BANDS)
        private var hasPrev = false

        fun reset() { pos = 0; filled = 0; sinceHop = 0; hasPrev = false }

        /** Agrega una muestra; si toca, devuelve la huella (0 = no tocaba; una huella nunca vale 0). */
        fun add(x: Float): Int {
            ring[pos] = x; pos = (pos + 1) and (N - 1)
            if (filled < N) filled++
            if (++sinceHop < hop || filled < N) return 0
            sinceHop = 0
            return frame()
        }

        private fun frame(): Int {
            for (i in 0 until N) { re[i] = ring[(pos + i) and (N - 1)] * WINDOW[i]; im[i] = 0.0 }
            fft(re, im)
            for (b in 0 until BANDS) {
                var s = 0.0
                for (k in edges[b] until maxOf(edges[b] + 1, edges[b + 1])) s += re[k] * re[k] + im[k] * im[k]
                energy[b] = s
            }
            var h = 0
            if (hasPrev) for (m in 0 until 32) {
                val d = (energy[m] - energy[m + 1]) - (prev[m] - prev[m + 1])
                if (d > 0) h = h or (1 shl m)
            }
            System.arraycopy(energy, 0, prev, 0, BANDS)
            val first = !hasPrev
            hasPrev = true
            return if (first) 0 else if (h == 0) 1 else h
        }
    }

    private val WINDOW = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
    private val REV = IntArray(N).also { r -> var j = 0; for (i in 0 until N) { r[i] = j; var bit = N shr 1; while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }; j = j or bit } }
    private val COS = DoubleArray(N / 2) { cos(-2 * PI * it / N) }
    private val SIN = DoubleArray(N / 2) { sin(-2 * PI * it / N) }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until N) { val j = REV[i]; if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t } }
        var len = 2
        while (len <= N) {
            val half = len / 2; val step = N / len
            var i = 0
            while (i < N) {
                var k = 0
                for (j in i until i + half) {
                    val wr = COS[k]; val wi = SIN[k]
                    val xr = re[j + half] * wr - im[j + half] * wi
                    val xi = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - xr; im[j + half] = im[j] - xi
                    re[j] += xr; im[j] += xi
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Cuántas muestras del original se juntan en una (queda entre ~5 y ~6 kHz). */
    fun decimation(rate: Int) = (rate / 5512.0).roundToInt().coerceAtLeast(1)

    /**
     * Paso del reproductor que mira el sonido sin cambiarlo. Las huellas salen con el número de muestra (desde el
     * último salto) y [segment] (cambia en cada salto o cambio de formato); [SkipIntro] las pone en su segundo.
     */
    class Tap : BaseAudioProcessor() {
        @Volatile var enabled = false
        @Volatile var segment = 0; private set
        @Volatile var framesIn = 0L; private set
        @Volatile var rate = 0; private set
        private var chans = 0
        private var decim = 1
        private var acc = 0f; private var accN = 0
        private var hasher: Hasher? = null
        private val outLock = Any()
        private var out = LongArray(256); private var outN = 0 // segmento (16 bits) · muestra (32 bits) / huella aparte
        private var outH = IntArray(256)

        override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            if (f.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
            chans = f.channelCount; rate = f.sampleRate
            decim = decimation(rate)
            hasher = Hasher(rate / decim)
            return f
        }

        override fun onFlush() { segment++; framesIn = 0; acc = 0f; accN = 0; hasher?.reset() }
        override fun onReset() { chans = 0; rate = 0; hasher = null }

        override fun queueInput(input: ByteBuffer) {
            val n = input.remaining()
            if (n == 0) return
            val c = chans
            val frames = if (c > 0) n / (2 * c) else 0
            val h = hasher
            if (enabled && h != null && c > 0) {
                val sb = input.order(ByteOrder.nativeOrder()).asShortBuffer()
                var f0 = framesIn
                val inv = 1f / (32768f * c)
                for (i in 0 until frames) {
                    var s = 0
                    for (ch in 0 until c) s += sb.get(i * c + ch)
                    acc += s * inv; accN++
                    if (accN == decim) {
                        val hash = h.add(acc / decim)
                        acc = 0f; accN = 0
                        // La huella corresponde a la mitad de la ventana analizada
                        if (hash != 0) emit(f0 + i - (N / 2L) * decim, hash)
                    }
                }
            }
            framesIn += frames
            val o = replaceOutputBuffer(n)
            o.put(input)
            o.flip()
        }

        private fun emit(frame: Long, hash: Int) = synchronized(outLock) {
            if (outN == out.size) { out = out.copyOf(outN * 2); outH = outH.copyOf(outN * 2) }
            out[outN] = (segment.toLong() shl 40) or (frame.coerceAtLeast(0) and 0xFFFFFFFFFFL)
            outH[outN] = hash; outN++
        }

        /** Saca las huellas juntadas: (segmento, muestra, huella). */
        fun drain(sink: (seg: Int, frame: Long, hash: Int) -> Unit) {
            val a: LongArray; val b: IntArray; val n: Int
            synchronized(outLock) { a = out.copyOf(outN); b = outH.copyOf(outN); n = outN; outN = 0 }
            for (i in 0 until n) sink((a[i] ushr 40).toInt(), a[i] and 0xFFFFFFFFFFL, b[i])
        }
    }

    // ---------- Comparar ----------

    private fun same(x: Int, y: Int) = x != 0 && y != 0 && Integer.bitCount(x xor y) <= MAX_BITS

    /** Tramo en común: en [a] de [start] a [end] (excluido); en [b] desplazado [shift] (índice b = índice a + shift). */
    data class Run(val start: Int, val end: Int, val shift: Int) { val length get() = end - start }

    /**
     * El tramo más largo que suena igual en [a] y [b] (dos capítulos), con cualquier corrimiento hasta [maxShift].
     * Primero se prueban todos los corrimientos mirando 1 de cada 4 huellas y después los mejores con todas.
     * [minLen]: largo mínimo en huellas (más corto no cuenta: logos, «ta-dum»).
     */
    fun commonRun(a: IntArray, b: IntArray, maxShift: Int = maxOf(a.size, b.size), minLen: Int = 80): Run? {
        val top = IntArray(4) { Int.MIN_VALUE }; val topScore = IntArray(4)
        for (d in -minOf(maxShift, a.size - 1)..minOf(maxShift, b.size - 1)) {
            val i0 = maxOf(0, -d); val i1 = minOf(a.size, b.size - d)
            var sc = 0; var i = i0
            while (i < i1) { if (same(a[i], b[i + d])) sc++; i += 4 }
            if (sc > topScore[3]) {
                var k = 3
                while (k > 0 && sc > topScore[k - 1]) { topScore[k] = topScore[k - 1]; top[k] = top[k - 1]; k-- }
                topScore[k] = sc; top[k] = d
            }
        }
        var best: Run? = null
        val seen = HashSet<Int>()
        for (t in 0 until 4) {
            if (top[t] == Int.MIN_VALUE || topScore[t] < minLen / 8) continue
            for (d in top[t] - 3..top[t] + 3) {
                if (!seen.add(d)) continue
                val r = runAt(a, b, d) ?: continue
                if (r.length >= minLen && (best == null || r.length > best.length)) best = r
            }
        }
        return best
    }

    /**
     * El tramo seguido más largo en que a[i] y b[i+d] suenan igual (con ventana de 2 s para no cortarse por ruido).
     * 30-12 (el usuario: «en Heidi solo avanza un poco siendo que hasta el 1:20 es pura intro»): un rato SIN datos
     * (pausa, carga, salto: huellas en 0) no corta el tramo, y un rato que suena distinto tampoco si dura 3 s o menos
     * ([GAP_SLOTS]) y después sigue igual con el mismo corrimiento. Antes un hueco partía la intro en pedazos y quedaba
     * el más largo (en Heidi, los primeros 26 s de 80).
     */
    fun runAt(a: IntArray, b: IntArray, d: Int): Run? {
        val i0 = maxOf(0, -d); val i1 = minOf(a.size, b.size - d)
        if (i1 - i0 < 20) return null
        val n = i1 - i0
        val hit = BooleanArray(n) { same(a[i0 + it], b[i0 + it + d]) }
        val known = BooleanArray(n) { a[i0 + it] != 0 && b[i0 + it + d] != 0 }
        val w = 20
        var hits = 0; var knowns = 0
        val state = ByteArray(n) // 1 = suena igual, -1 = suena distinto, 0 = sin datos
        for (i in 0 until n) {
            if (hit[i]) hits++; if (known[i]) knowns++
            if (i >= w) { if (hit[i - w]) hits--; if (known[i - w]) knowns-- }
            state[i] = if (knowns < 6) 0 else if (hits * 10 >= knowns * 3) 1 else -1 // ≥ 30 % iguales (al azar: 0,25 %)
        }
        var bestS = -1; var bestE = -1
        var s = -1; var last = -1; var off = 0
        fun close() { if (s >= 0 && last + 1 - s > bestE - bestS) { bestS = s; bestE = last + 1 }; s = -1; off = 0 }
        for (i in 0 until n) {
            when (state[i].toInt()) {
                1 -> { if (s < 0) s = i; last = i; off = 0 }
                -1 -> if (s >= 0 && ++off > GAP_SLOTS) close()
            }
        }
        close()
        if (bestS < 0) return null
        // La ventana corre el comienzo hacia adelante: se ajustan los bordes a la primera y última huella igual
        var st = maxOf(0, bestS - w)
        while (st < bestE && !hit[st]) st++
        var en = bestE - 1
        while (en > st && !hit[en]) en--
        if (en <= st) return null
        return Run(i0 + st, i0 + en + 1, d)
    }

    private const val GAP_SLOTS = 30

    /**
     * En el momento: ¿las últimas huellas [live] están dentro de la huella [print]? Devuelve en qué huella de la
     * intro va el comienzo de [live] (puede ser negativo: [live] empezó antes de la intro), o null.
     */
    fun locate(live: IntArray, print: IntArray): Int? {
        val known = live.count { it != 0 }
        if (known < 15) return null
        var best: Int? = null; var bestSc = 0
        for (k in -(live.size - 15)..(print.size - 15)) {
            var sc = 0
            for (j in live.indices) { val p = k + j; if (p in print.indices && same(live[j], print[p])) sc++ }
            if (sc > bestSc) { bestSc = sc; best = k }
        }
        return if (bestSc >= maxOf(10, known * 35 / 100)) best else null
    }

    fun encode(a: IntArray, from: Int = 0, to: Int = a.size): String {
        val bb = ByteBuffer.allocate((to - from) * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in from until to) bb.putInt(a[i])
        return android.util.Base64.encodeToString(bb.array(), android.util.Base64.NO_WRAP)
    }

    fun decode(s: String?): IntArray? = runCatching {
        val bytes = android.util.Base64.decode(s ?: return null, android.util.Base64.DEFAULT)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        IntArray(bytes.size / 4) { bb.getInt() }
    }.getOrNull()
}
