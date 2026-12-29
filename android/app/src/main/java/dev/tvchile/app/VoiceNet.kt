package dev.tvchile.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Reconoce si alguien habla, aunque haya música o ruido (29-12, el usuario: «¿y títulos aún más pesados? Debes mejorar la forma»
 * y «no debería depender de ello» —de un servicio con límite diario—). Es Silero VAD (red chica y libre, licencia MIT, (c)
 * Silero Team) con código propio y sus pesos en assets/voz.bin (252 KB): corre entero en el equipo, sin internet ni librerías.
 * Con esto un subtítulo se calza con ~100 s de sonido en vez de ~4 min. Lo mismo está en webos/js/subsync.js.
 */
object VoiceNet {
    private const val FLOATS = 2433
    private class Conv(val ins: Int, val outs: Int, val st: Int, val w: FloatArray, val b: FloatArray)
    private class Net(val c: List<Conv>, val ih: FloatArray, val hh: FloatArray, val b: FloatArray, val o: FloatArray, val ob: Float)
    @Volatile private var net: Net? = null
    val ready get() = net != null

    /** Lee los pesos una vez (fuera del hilo de la pantalla). Sin ellos todo sigue andando, pidiendo más sonido. */
    @Synchronized fun load(open: () -> java.io.InputStream) {
        if (net != null) return
        runCatching {
            val b = open().use { it.readBytes() }; require(b.size == 251_780)
            val fl = FloatArray(FLOATS).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
            var a = 0; var q = FLOATS * 4
            fun take(n: Int) = fl.copyOfRange(a, a + n).also { a += n }
            fun mat(rows: Int, cols: Int, s: FloatArray) = FloatArray(rows * cols) { b[q + it] * s[it / cols] }.also { q += rows * cols }
            val dims = listOf(Triple(129, 128, 1), Triple(128, 64, 2), Triple(64, 64, 2), Triple(64, 128, 1))
            val sc = dims.map { take(it.second) to take(it.second) }; val si = take(512); val sh = take(512); val bias = take(512); val o = take(128); val ob = take(1)[0]
            val c = dims.mapIndexed { i, d -> Conv(d.first, d.second, d.third, mat(d.second, d.first * 3, sc[i].first), sc[i].second) }
            net = Net(c, mat(512, 128, si), mat(512, 128, sh), bias, o, ob)
        }
    }

    private val COS = FloatArray(128) { cos(2 * PI * it / 256).toFloat() }
    private val SIN = FloatArray(128) { -sin(2 * PI * it / 256).toFloat() }
    private val HANN = FloatArray(256) { (0.5 - 0.5 * cos(2 * PI * it / 256)).toFloat() }
    private val REV = IntArray(256) { Integer.reverse(it) ushr 24 }
    private fun sig(x: Float) = (1 / (1 + exp(-x.toDouble()))).toFloat()

    /** Escucha de corrido: 512 muestras a 16 kHz → qué tan seguro es que hablan (0 a 1). */
    class Ears {
        private val n = net!!
        private val h = FloatArray(128); private val c = FloatArray(128); private val x = FloatArray(640)
        private val re = FloatArray(256); private val im = FloatArray(256); private val g = FloatArray(512); private val spec = FloatArray(129 * 4)
        private val ys = arrayOf(FloatArray(128 * 4), FloatArray(64 * 2), FloatArray(64), FloatArray(128))
        fun next(s: FloatArray): Float {
            System.arraycopy(x, 512, x, 0, 64); System.arraycopy(s, 0, x, 64, 512)
            for (i in 0 until 64) x[576 + i] = x[574 - i]
            for (i in 0 until 4) mags(i * 128, i)
            conv(spec, 4, n.c[0], ys[0]); conv(ys[0], 4, n.c[1], ys[1]); conv(ys[1], 2, n.c[2], ys[2]); conv(ys[2], 1, n.c[3], ys[3])
            System.arraycopy(s, 448, x, 512, 64)
            val y = ys[3]
            for (i in 0 until 512) { var v = n.b[i]; val r = i * 128; for (j in 0 until 128) v += n.ih[r + j] * y[j] + n.hh[r + j] * h[j]; g[i] = v }
            var o = n.ob
            for (i in 0 until 128) { c[i] = sig(g[128 + i]) * c[i] + sig(g[i]) * tanh(g[256 + i]); h[i] = sig(g[384 + i]) * tanh(c[i]); if (h[i] > 0) o += n.o[i] * h[i] }
            return sig(o)
        }
        private fun mags(at: Int, col: Int) {
            for (i in 0 until 256) { val j = REV[i]; re[j] = x[at + i] * HANN[i]; im[j] = 0f }
            var hf = 1; var st = 128
            while (hf < 256) {
                var s = 0
                while (s < 256) {
                    for (k in 0 until hf) { val a = s + k; val b = a + hf; val co = COS[k * st]; val si = SIN[k * st]
                        val r = re[b] * co - im[b] * si; val i = re[b] * si + im[b] * co; re[b] = re[a] - r; im[b] = im[a] - i; re[a] += r; im[a] += i }
                    s += hf shl 1
                }
                hf = hf shl 1; st = st shr 1
            }
            for (i in 0 until 129) spec[i * 4 + col] = sqrt(re[i] * re[i] + im[i] * im[i])
        }
        // Filtro de 3, relleno 1, y lo negativo a cero. x: canales × len
        private fun conv(a: FloatArray, len: Int, k: Conv, y: FloatArray) {
            val m = (len - 1) / k.st + 1; val w = k.w; var p = 0
            for (o in 0 until k.outs) {
                for (t in 0 until m) {
                    var s = k.b[o]; val c0 = t * k.st; var q = p; var xi = c0; val l = c0 > 0; val r = c0 + 1 < len
                    for (i in 0 until k.ins) { if (l) s += w[q] * a[xi - 1]; s += w[q + 1] * a[xi]; if (r) s += w[q + 2] * a[xi + 1]; q += 3; xi += len }
                    y[o * m + t] = if (s > 0) s else 0f
                }
                p += k.ins * 3
            }
        }
    }

    /** El sonido tal como sale del decodificador (16 bits, cualquier velocidad y canales) → [Ears]. */
    class Talk(rate: Int, private val chans: Int) {
        private val step = rate / 16000.0
        private val ears = Ears(); private val buf = FloatArray(512); private var n = 0
        private var next = step; private var seen = 0L; private var sum = 0f; private var k = 0
        private var p = FloatArray(512); private var size = 0
        fun add(b: java.nio.ShortBuffer) {
            val at = b.position()
            for (i in 0 until b.remaining() / chans) {
                val o = at + i * chans
                // 5.1 y más: el diálogo va en el canal del centro
                sum += if (chans >= 6) b.get(o + 2) / 32768f else if (chans > 1) (b.get(o) + b.get(o + 1)) / 65536f else b.get(o) / 32768f
                k++; seen++
                while (seen >= next) { next += step; if (k > 0) { last = sum / k; sum = 0f; k = 0 }; buf[n++] = last; if (n == 512) { n = 0; push(ears.next(buf)) } }
            }
        }
        private var last = 0f
        @Synchronized private fun push(v: Float) { if (size == p.size) p = p.copyOf(size * 2); p[size++] = v }
        /** Lo escuchado hasta ahora, cada 40 ms ([m] valores). Null si todavía no hay casi nada. */
        @Synchronized fun hops(m: Int): FloatArray? {
            if (size * 32 < m * 20) return null
            return FloatArray(m) { i -> val u = ((i + 0.5) * SubSync.HOP_MS / 32 - 0.5).coerceIn(0.0, size - 1.0); val f = u.toInt(); val c = p[f]; val d = p[minOf(f + 1, size - 1)]; (c + (u - f) * (d - c)).toFloat() }
        }
    }
}
