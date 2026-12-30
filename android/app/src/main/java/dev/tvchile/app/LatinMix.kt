package dev.tvchile.app

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Prueba (29-12, idea del usuario: «usar el video en inglés y el audio español de otra fuente»): el video de una copia en inglés
 * de mejor imagen con el sonido latino de la copia que ya suena. Aquí se calcula cuánto va corrida una respecto de la otra: la
 * música y los efectos son los mismos en los dos idiomas, así que se comparan pedazos de sonido de varias partes de la película
 * (cuándo sube cada tono, 50 veces por segundo). Si los tres dicen lo mismo, calzan de principio a fin; si no (otra versión,
 * otra velocidad), no se mezclan. Medido con Matrix, El origen, Duna 2, Shrek y El caballero oscuro: diferencia fija (±0,1 s).
 */
@OptIn(UnstableApi::class)
object LatinMix {
    /** Una copia en HLS: dónde está, cómo se pide y (la latina) cómo se llama su audio. */
    class Copy(val url: String, val sources: DataSource.Factory, val audio: String? = null, val english: Boolean = false)
    /** [final]: las copias son distintas de verdad (se recuerda); si no, puede ser pasajero. */
    class No(message: String, val final: Boolean = false) : Exception(message)
    /** Una copia con su lista ya leída. */
    class Opened internal constructor(internal val c: Copy, internal val k: Any, val dur: Double)
    fun open(c: Copy): Opened { val k = track(c); return Opened(c, k, k.dur) }
    fun master(c: Copy): String = insist { DataSourceInputStream(c.sources.createDataSource(), DataSpec.Builder().setUri(c.url).setFlags(DataSpec.FLAG_ALLOW_GZIP).build()).use { it.readBytes() } }.toString(Charsets.UTF_8)

    private class Seg(val spec: DataSpec, val t: Double, val d: Double, val key: String? = null, val iv: ByteArray? = null)
    private class Track(val init: DataSpec?, val segs: List<Seg>) { val dur get() = segs.last().let { it.t + it.d } }
    internal class Pcm(val t0: Double, val a: FloatArray)

    /** Esos servidores a ratos responden 502 y a la vuelta entregan bien (GOAT, 29-12): se insiste antes de darse por vencido. */
    internal var pauseMs = 700L
    internal fun <T> insist(f: () -> T): T {
        for (i in 1..4) try { return f() } catch (e: IOException) { if (Thread.interrupted() || (e is java.io.InterruptedIOException && e !is java.net.SocketTimeoutException)) throw e; Thread.sleep(pauseMs * i) }
        return f()
    }
    private fun bytes(c: Copy, spec: DataSpec): ByteArray = insist { DataSourceInputStream(c.sources.createDataSource(), spec).use { it.readBytes() } }

    /** Un trozo; si la lista trae la clave (AES-128, lo normal en HLS), descifrado como lo hace cualquier reproductor. */
    private fun bytes(c: Copy, s: Seg): ByteArray {
        val b = bytes(c, s.spec); val u = s.key ?: return b
        val k = keys.getOrPut(u) { bytes(c, DataSpec.Builder().setUri(u).build()) }
        return javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(k, "AES"), javax.crypto.spec.IvParameterSpec(s.iv ?: ByteArray(16))) }.doFinal(b)
    }
    private val keys = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    internal fun iv(hex: String): ByteArray = hex.lowercase().removePrefix("0x").padStart(32, '0').takeLast(32).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun list(c: Copy, u: Uri) = insist { DataSourceInputStream(c.sources.createDataSource(), DataSpec.Builder().setUri(u).setFlags(DataSpec.FLAG_ALLOW_GZIP).build()).use { HlsPlaylistParser().parse(u, it) } }
    private fun track(c: Copy): Track {
        val uri = Uri.parse(c.url)
        fun read(u: Uri) = list(c, u)
        val m = read(uri)
        val p = if (m is HlsMultivariantPlaylist) {
            // Sonido en lista aparte; si va dentro del video, la calidad más liviana (el sonido es el mismo)
            val aud = m.audios.filter { it.url != null }
            val a = aud.firstOrNull { c.audio != null && it.format.label == c.audio } ?: aud.firstOrNull { it.format.language?.startsWith(if (c.english) "en" else "es") == true }
            if (aud.isNotEmpty() && a == null) throw No(if (c.english) "sin inglés" else "sin latino")
            read(a?.url ?: m.variants.filter { it.format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 }.minByOrNull { it.format.bitrate }?.url ?: throw No("lista vacía"))
        } else m
        if (p !is HlsMediaPlaylist || p.segments.size < 8) throw No("lista corta")
        fun spec(u: String, o: Long, n: Long) = DataSpec.Builder().setUri(UriUtil.resolveToUri(p.baseUri, u)).setPosition(o).setLength(if (n >= 0) n else C.LENGTH_UNSET.toLong()).build()
        if (p.segments.any { it.drmInitData != null }) throw No("cifrado", true)
        return Track(p.segments[0].initializationSegment?.let { spec(it.url, it.byteRangeOffset, it.byteRangeLength) },
            p.segments.map { Seg(spec(it.url, it.byteRangeOffset, it.byteRangeLength), it.relativeStartTimeUs / 1e6, it.durationUs / 1e6,
                it.fullSegmentEncryptionKeyUri?.let { u -> UriUtil.resolve(p.baseUri, u) }, it.encryptionIV?.let { x -> iv(x) }) })
    }

    /** El sonido entre [from] y [to] (segundos de la película), a 8 kHz y un canal. */
    private fun hear(c: Copy, k: Track, from: Double, to: Double, got: Map<String, ByteArray>? = null): Pcm {
        val l = k.segs.filter { it.t + it.d > from && it.t < to }
        if (l.isEmpty()) throw No("fuera de la película")
        val parts = l.map { got?.get(it.spec.uri.toString() + it.spec.position) ?: bytes(c, it) } // de a uno: liviano en todos los equipos (pedido del usuario)
        val mono = Mono(((l.last().t + l.last().d - l[0].t) * RATE).toInt() + RATE)
        val lead: Double
        if (k.init != null) {
            val f = Frames(); f.read(bytes(c, k.init) + parts.reduce { a, b -> a + b })
            val t = f.audio ?: throw No("sin sonido"); val fmt = t.format!!
            VoiceDirect.decodeAac(fmt.initializationData.firstOrNull() ?: throw No("sonido ${fmt.sampleMimeType}"), fmt.sampleRate, fmt.channelCount, t.frames.size, { i, b -> b.put(t.frames[i]); t.frames[i].size }, mono::add)
            lead = (t.first - f.anchor) / 1e6
        } else {
            val s = VoiceDirect.Sound()
            for (b in parts) { s.begin(); s.feed(b, b.size) }
            VoiceDirect.decoder(s, mono::add)
            lead = s.shift
        }
        return Pcm(l[0].t + (if (abs(lead) < 3) lead else 0.0), mono.done())
    }

    /** Pasa lo decodificado a un canal de 8 kHz (promediando). */
    internal class Mono(max: Int) {
        private var out = FloatArray(max); private var n = 0; private var pos = 0.0; private var sum = 0.0; private var cnt = 0
        fun add(b: ShortBuffer, hz: Int, ch: Int) {
            val step = RATE.toDouble() / hz
            while (b.remaining() >= ch) {
                var x = 0; for (i in 0 until ch) x += b.get()
                sum += x.toDouble() / ch; cnt++; pos += step
                if (pos >= 1) { pos -= 1; if (n == out.size) out = out.copyOf(n * 2); out[n++] = (sum / cnt).toFloat(); sum = 0.0; cnt = 0 }
            }
        }
        fun done() = out.copyOf(n)
    }

    /** Los cuadros de sonido de un pedazo fMP4, con el lector de Media3. */
    private class Frames : ExtractorOutput {
        var anchor = C.TIME_UNSET // la hora de lo primero que trae: el reproductor pone ESO en la hora de la lista
        inner class T(val type: Int) : TrackOutput {
            var format: Format? = null; val frames = ArrayList<ByteArray>(); var first = C.TIME_UNSET
            private var buf = java.io.ByteArrayOutputStream()
            override fun format(f: Format) { format = f }
            override fun sampleData(i: DataReader, n: Int, end: Boolean, part: Int): Int { val b = ByteArray(minOf(n, 16_384)); val r = i.read(b, 0, b.size); if (r < 0) { if (end) return r; throw java.io.EOFException() }; if (type == C.TRACK_TYPE_AUDIO) buf.write(b, 0, r); return r }
            override fun sampleData(d: ParsableByteArray, n: Int, part: Int) { val b = ByteArray(n); d.readBytes(b, 0, n); if (type == C.TRACK_TYPE_AUDIO) buf.write(b) }
            override fun sampleMetadata(t: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
                if (anchor == C.TIME_UNSET) anchor = t
                first = if (first == C.TIME_UNSET) t else minOf(first, t)
                if (type == C.TRACK_TYPE_AUDIO) { val a = buf.toByteArray(); val to = a.size - offset; frames += a.copyOfRange(to - size, to); buf = java.io.ByteArrayOutputStream(); if (offset > 0) buf.write(a, to, offset) }
            }
        }
        private val all = HashMap<Int, T>()
        val audio get() = all.values.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.frames.isNotEmpty() && it.format != null }
        override fun track(id: Int, type: Int) = all.getOrPut(id) { T(type) }
        override fun endTracks() {}
        override fun seekMap(m: SeekMap) {}
        fun read(b: ByteArray) {
            var at = 0
            val src = DataReader { o, off, n -> if (at >= b.size) C.RESULT_END_OF_INPUT else minOf(n, b.size - at).also { System.arraycopy(b, at, o, off, it); at += it } }
            val x = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED); x.init(this)
            val input = DefaultExtractorInput(src, 0, b.size.toLong()); val pos = PositionHolder()
            while (true) { val r = x.read(input, pos); if (r == Extractor.RESULT_END_OF_INPUT) break; if (r == Extractor.RESULT_SEEK) throw IOException("fMP4 con saltos") }
        }
    }

    // ---------- Comparar ----------
    private const val RATE = 8000
    private const val HOP = 160 // 50 por segundo
    private const val FPS = RATE / HOP
    private const val WIN = 512
    private val EDGES = (0..16).map { (3 * (256.0 / 3).pow(it / 16.0)).toInt() }.distinct()
    internal val BANDS = EDGES.size - 1

    /** Cuánto sube cada tono respecto de 40 ms antes (parejo por tono): lo que suena de golpe, igual en los dos idiomas. */
    internal fun shape(a: FloatArray): FloatArray {
        val n = (a.size - WIN) / HOP; if (n < 100) throw No("poco sonido")
        val e = FloatArray(n * BANDS); val re = DoubleArray(WIN); val im = DoubleArray(WIN)
        for (i in 0 until n) {
            for (j in 0 until WIN) { re[j] = a[i * HOP + j] * HANN[j]; im[j] = 0.0 }
            fft(re, im)
            for (b in 0 until BANDS) { var s = 0.0; for (j in EDGES[b] until EDGES[b + 1]) s += re[j] * re[j] + im[j] * im[j]; e[i * BANDS + b] = ln(s + 1e3).toFloat() }
        }
        val m = n - 2; val d = FloatArray(m * BANDS)
        for (b in 0 until BANDS) {
            var s = 0.0; var q = 0.0
            for (i in 0 until m) { val v = maxOf(0f, e[(i + 2) * BANDS + b] - e[i * BANDS + b]); d[i * BANDS + b] = v; s += v; q += v * v }
            val avg = s / m; val sd = sqrt(maxOf(0.0, q / m - avg * avg)) + 1e-6
            for (i in 0 until m) d[i * BANDS + b] = ((d[i * BANDS + b] - avg) / sd).toFloat()
        }
        return d
    }
    private val HANN = DoubleArray(WIN) { 0.5 - 0.5 * cos(2 * Math.PI * it / (WIN - 1)) }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size; var j = 0
        for (i in 1 until n) { var bit = n shr 1; while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }; j = j xor bit; if (i < j) { val r = re[i]; re[i] = re[j]; re[j] = r } }
        var len = 2
        while (len <= n) {
            val w = -2 * Math.PI / len; val h = len / 2
            for (k in 0 until h) { val c = cos(w * k); val s = sin(w * k); var i = k; while (i < n) {
                val r = re[i + h] * c - im[i + h] * s; val q = re[i + h] * s + im[i + h] * c
                re[i + h] = re[i] - r; im[i + h] = im[i] - q; re[i] += r; im[i] += q; i += len
            } }
            len = len shl 1
        }
    }

    /** Dónde (segundos) cae [b] dentro de [a], cuánto se parece y cuánto el segundo mejor lugar. */
    internal fun place(a: FloatArray, b: FloatArray): Triple<Double, Double, Double> {
        val lags = (a.size - b.size) / BANDS; if (lags < 100) throw No("poco sonido")
        val c = DoubleArray(lags) { l -> var s = 0f; val o = l * BANDS; for (i in b.indices) s += a[o + i] * b[i]; s.toDouble() }
        val avg = c.average(); val sd = sqrt(c.sumOf { (it - avg) * (it - avg) } / lags) + 1e-9
        val at = c.indices.maxBy { c[it] }
        val second = c.indices.filter { abs(it - at) > FPS / 2 }.maxOf { c[it] }
        return Triple(at.toDouble() / FPS, (c[at] - avg) / sd, (second - avg) / sd)
    }

    /**
     * Cuántos segundos más tarde va [en] que [lat] (hora de la inglesa = hora de la latina + esto). Lanza [No] si no calzan.
     * [say] cuenta cada parte (para el registro).
     */
    fun offset(lat: Copy, en: Copy, say: (String) -> Unit = {}): Double = offset(open(lat), open(en), 1, say)

    /** [par] > 1: las dos copias se bajan a la vez, y las dos últimas partes también (3 veces más rápido). */
    fun offset(lat: Opened, en: Opened, par: Int, say: (String) -> Unit = {}): Double {
        val a = lat.k as Track; val b = en.k as Track
        // Los créditos del doblaje o el resumen del comienzo cambian el largo 1 o 2 min aunque sea la misma versión (Fundación,
        // Stranger Things): decide el sonido en tres partes. Solo se descarta de una lo que no puede ser
        val gap = abs(a.dur - b.dur)
        if (gap > maxOf(150.0, a.dur * 0.05)) throw No("otra versión: ${(a.dur / 60).toInt()} y ${(b.dur / 60).toInt()} min", true)
        fun <T> go(f: () -> T) = java.util.concurrent.FutureTask(java.util.concurrent.Callable { f() }).also { t -> if (par <= 1) t.run() else Bg.thread("mejor-imagen") { t.run() } }
        fun <T> out(t: java.util.concurrent.FutureTask<T>): T = try { t.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
        fun at(f: Double, near: Double?, wide: Double = 15.0): Part {
            val from = a.dur * f; val room = if (near == null) wide else 8.0
            // La inglesa se puede ir bajando mientras llega la latina: se sabe más o menos dónde cae (±1 trozo)
            val early = if (par > 1) go { b.segs.filter { it.t + it.d > from + (near ?: 0.0) - room && it.t < from + (near ?: 0.0) + 24 + room }.let { l -> l.map { s -> go { bytes(en.c, s) } }.map { out(it) }.zip(l).associate { (x, s) -> s.spec.uri.toString() + s.spec.position to x } } } else null
            val x = hear(lat.c, a, from, from + 24, if (par > 1) a.segs.filter { it.t + it.d > from && it.t < from + 24 }.let { l -> l.map { s -> go { bytes(lat.c, s) } }.map { out(it) }.zip(l).associate { (x, s) -> s.spec.uri.toString() + s.spec.position to x } } else null); val sx = shape(x.a).let { if (it.size > PIECE * BANDS) it.copyOf(PIECE * BANDS) else it }
            val y = hear(en.c, b, maxOf(0.0, x.t0 + (near ?: 0.0) - room), x.t0 + (near ?: 0.0) + sx.size / BANDS / FPS + room, early?.let { out(it) })
            val (at, s, z) = place(shape(y.a), sx); val off = y.t0 + at - x.t0
            say("${(f * 100).toInt()}%: ${"%.2f".format(java.util.Locale.ROOT, off)} s (${"%.1f".format(java.util.Locale.ROOT, s)}/${"%.1f".format(java.util.Locale.ROOT, z)})")
            return Part(off, s, z)
        }
        // Votan varias partes (29-12: Matilda y X-Men se descartaban por UNA escena casi sin música): vale la hora en que caen al
        // menos dos, y la suma de lo que se parecen tiene que ser clara. Que dos coincidan por azar a ±0,3 s es 1 en 50
        // 30-12 (el usuario: «yo esperaba que fuera instantáneo»): primero dos partes alejadas A LA VEZ. Si las dos son claras y caen
        // en la misma hora, nada cambió entre medio: listo (la mitad de lo que se bajaba y en una sola vuelta)
        val got = ArrayList<Part>()
        fun clear(p: Part) = p.s >= 7 && p.s >= p.z * 1.5
        fun agree(): List<Part> = got.map { p -> got.filter { abs(it.off - p.off) <= 0.3 && it.s >= 4 } }.maxByOrNull { l -> l.sumOf { it.s } }.orEmpty()
        fun done(): Boolean = agree().let { l -> l.size >= 3 && l.sumOf { it.s } >= 14 }
        got += listOf(PLACES[0], PLACES[2]).map { p -> go { at(p, null) } }.map { out(it) }
        if (got.all(::clear)) {
            if (abs(got[0].off - got[1].off) <= 0.3) return got.sumOf { it.off * it.s } / got.sumOf { it.s }
            if (abs(got[0].off - got[1].off) > 0.6) throw No("cambia a lo largo de la película", true)
        }
        val c = got.filter(::clear).maxByOrNull { it.s }
        if (c == null && gap > 12) { // ninguna clara: puede ir corrida lo que duran de más
            val wide = minOf(gap + 12, 160.0); got.clear()
            got += PLACES.slice(0..2).map { p -> go { at(p, null, wide) } }.map { out(it) }
        } else got += at(PLACES[1], c?.off)
        if (!done()) { val near = agree().takeIf { it.size >= 2 }?.map { it.off }?.average(); got += PLACES.slice(3..4).map { p -> go { at(p, near) } }.map { out(it) } }
        val l = agree()
        if (l.size < 3 || l.sumOf { it.s } < 14) {
            // Partes claras pero en horas distintas: la copia trae escenas de más o de menos
            throw No(if (got.count { it.s >= 9 } >= 2) "cambia a lo largo de la película" else "no se parecen", true)
        }
        // Una parte muy clara en otra hora: ahí el sonido iría corrido
        if (got.any { p -> p.s >= 10 && p.s >= p.z * 2 && abs(p.off - l[0].off) > 0.6 }) throw No("cambia a lo largo de la película", true)
        return l.sumOf { it.off * it.s } / l.sumOf { it.s }
    }
    private class Part(val off: Double, val s: Double, val z: Double)
    private val PLACES = doubleArrayOf(0.3, 0.62, 0.88, 0.46, 0.75)
    private const val PIECE = 24 * FPS

    /** Megabits por segundo que da su servidor AQUÍ con la calidad de ~1080p (baja un trozo del medio). */
    fun speed(en: Copy, enough: Double = 0.0): Double {
        val u = Uri.parse(en.url)
        fun read(x: Uri) = list(en, x)
        val m = read(u) as? HlsMultivariantPlaylist ?: throw No("lista rara")
        val v = m.variants.filter { it.format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 && tall(it.format.width, it.format.height) <= 1088 }.maxByOrNull { it.format.width } ?: throw No("sin 1080p")
        val p = read(v.url) as? HlsMediaPlaylist ?: throw No("lista rara")
        // Como baja el reproductor: varios trozos a la vez (~4 MB en total). De a uno, los trozos chicos de 5 s medían la distancia al
        // servidor y no lo que entrega. Hasta 2 veces: la primera además abre las conexiones
        val mid = p.segments.size / 2; val each = maxOf(100_000.0, v.format.bitrate / 8.0 * p.segments[mid].durationUs / 1e6)
        val n = Math.ceil(4e6 / each).toInt().coerceIn(2, 8); var best = 0.0
        for (k in 0 until 2) {
            val l = (0 until n).map { p.segments[minOf(mid + k * n + it, p.segments.size - 1)] }.distinct()
            val t = System.nanoTime()
            val jobs = l.map { g -> val spec = DataSpec.Builder().setUri(UriUtil.resolveToUri(p.baseUri, g.url)).setPosition(g.byteRangeOffset).setLength(if (g.byteRangeLength >= 0) g.byteRangeLength else C.LENGTH_UNSET.toLong()).build()
                java.util.concurrent.FutureTask(java.util.concurrent.Callable { bytes(en, spec).size }).also { f -> Bg.thread("mejor-imagen") { f.run() } } }
            val got = jobs.sumOf { try { it.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
            best = maxOf(best, got * 8e3 / (System.nanoTime() - t))
            if (best >= enough) break
        }
        return best
    }

    /** Las calidades de una lista principal: alto contado en 16:9 (1920x800 = 1080) y bits por segundo. */
    fun sizes(master: String): List<Pair<Int, Int>> = master.lineSequence().filter { it.startsWith("#EXT-X-STREAM-INF") }.mapNotNull { l ->
        SIZE.find(l)?.let { tall(it.groupValues[1].toInt(), it.groupValues[2].toInt()) to (BPS.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0) } }.toList()
    fun tall(w: Int, h: Int) = maxOf(h, w * 9 / 16)
    /**
     * ¿Se ve mejor de verdad? Las dos MEDIDAS con [real] (alto de la imagen, bits por segundo). 30-12 (el usuario: «muchas veces VidRock
     * se ve peor que la fuente reemplazada»): se comparaba lo que declara cada lista, y es falso: NetMirror dice «1080p 1 Mb/s» para
     * todo (Matilda: 2 Mb/s de verdad y se ve mejor; Volver al Futuro: 540p) y VidRock dice 5,8 y da 2,2. Más imagen vale solo si
     * además trae más peso; con la misma imagen, el doble.
     */
    fun better(had: Pair<Int, Int>, other: Pair<Int, Int>): Boolean = had.first > 0 && had.second > 0 && other.second > 0 &&
        ((other.first >= had.first * 1.3 && other.second >= had.second * 1.4) || (other.first >= had.first * 0.97 && other.second >= had.second * 2.0))

    /** La mejor calidad de la copia (hasta [top]) medida de verdad: alto de la imagen según el video mismo y bits por segundo según lo que
     *  pesan trozos de toda la película. Solo pregunta tamaños y lee el comienzo de un trozo (~0,2 MB). null = no se pudo. */
    fun real(c: Copy, top: Int, par: Int): Pair<Int, Int>? {
        val m = list(c, Uri.parse(c.url)); var said = 0
        val p = (if (m is HlsMultivariantPlaylist) {
            val vs = m.variants.filter { it.format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 }
            val v = vs.filter { tall(it.format.width, it.format.height) <= top + 8 }.maxByOrNull { tall(it.format.width, it.format.height) * 100_000_000L + it.format.bitrate } ?: vs.minByOrNull { it.format.bitrate } ?: return null
            said = tall(v.format.width, v.format.height); list(c, v.url)
        } else m) as? HlsMediaPlaylist ?: return null
        val n = p.segments.size; if (n < 8) return null
        fun spec(g: HlsMediaPlaylist.SegmentBase, len: Long = g.byteRangeLength) = DataSpec.Builder().setUri(UriUtil.resolveToUri(p.baseUri, g.url)).setPosition(g.byteRangeOffset).setLength(if (len >= 0) len else C.LENGTH_UNSET.toLong()).build()
        fun <T> go(f: () -> T) = java.util.concurrent.FutureTask(java.util.concurrent.Callable { runCatching { f() }.getOrNull() }).also { t -> if (par <= 1) t.run() else Bg.thread("mejor-imagen") { t.run() } }
        val picks = (1..8).map { p.segments[n * it / 9] }.distinct()
        val high = go { val g = picks[picks.size / 2]; val i = g.initializationSegment
            if (i != null) sps(insist { DataSourceInputStream(c.sources.createDataSource(), spec(i)).use { it.readBytes() } }, false) else {
                var b = insist { val s = c.sources.createDataSource(); try { s.open(spec(g)); val o = ByteArray(188 * 1024); var at = 0; while (at < o.size) { val r = s.read(o, at, o.size - at); if (r < 0) break; at += r }; o.copyOf(at) } finally { runCatching { s.close() } } }
                g.fullSegmentEncryptionKeyUri?.let { u -> val k = keys.getOrPut(UriUtil.resolve(p.baseUri, u)) { bytes(c, DataSpec.Builder().setUri(UriUtil.resolve(p.baseUri, u)).build()) }
                    b = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding").apply { init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(k, "AES"), javax.crypto.spec.IvParameterSpec(g.encryptionIV?.let { iv(it) } ?: ByteArray(16))) }.doFinal(b, 0, b.size / 16 * 16) }
                sps(b, true) } }
        // 30-12 (La Bella y la Bestia: «VidRock no se pudo medir»): a ratos su servidor no dice cuánto pesa el trozo (ni con rango ni con
        // HEAD). Entonces se baja y se cuenta, pero solo uno de cada dos (~6 MB en vez de 12)
        val sizes = picks.mapIndexed { n, g -> g to go { if (g.byteRangeLength > 0) g.byteRangeLength else insist { val s = c.sources.createDataSource(); try {
            val len = s.open(spec(g))
            if (len >= 0) len else if (n % 2 == 1) 0L else { val o = ByteArray(64 * 1024); var sum = 0L; while (true) { val r = s.read(o, 0, o.size); if (r < 0) break; sum += r }; sum }
        } finally { runCatching { s.close() } } } } }
            .mapNotNull { (g, t) -> t.get()?.takeIf { it > 0 }?.let { it to g.durationUs } }
        if (sizes.size < 4) return null
        val h = high.get() ?: said; if (h <= 0) return null
        return h to (sizes.sumOf { it.first } * 8e6 / sizes.sumOf { it.second }).toInt()
    }

    /** El alto (en 16:9) que dice el video mismo (H.264): lo que la lista declara puede ser mentira. */
    internal fun sps(b: ByteArray, ts: Boolean): Int? {
        fun parse(d: ByteArray, at: Int): Int? = runCatching { androidx.media3.container.NalUnitUtil.parseSpsNalUnit(d, at, d.size).let { tall(it.width, it.height) } }.getOrNull()?.takeIf { it in 16..5000 }
        if (!ts) {
            val k = "avcC".toByteArray(); val at = (0..b.size - 16).firstOrNull { i -> k.indices.all { b[i + it] == k[it] } } ?: return null
            return parse(b.copyOfRange(at + 12, b.size), 0)
        }
        val by = HashMap<Int, java.io.ByteArrayOutputStream>(); var i = (0 until minOf(188, b.size)).firstOrNull { o -> (0..3).all { o + it * 188 < b.size && b[o + it * 188] == 0x47.toByte() } } ?: return null
        while (i + 188 <= b.size) {
            val pid = (b[i + 1].toInt() and 0x1f shl 8) or (b[i + 2].toInt() and 0xff); val af = b[i + 3].toInt() shr 4 and 3
            val from = i + 4 + if (af and 2 != 0) 1 + (b[i + 4].toInt() and 0xff) else 0
            if (af and 1 != 0 && from < i + 188) by.getOrPut(pid) { java.io.ByteArrayOutputStream() }.write(b, from, i + 188 - from)
            i += 188
        }
        for (o in by.values) { val d = o.toByteArray(); for (x in 0 until d.size - 8) if (d[x].toInt() == 0 && d[x + 1].toInt() == 0 && d[x + 2].toInt() == 1 && d[x + 3].toInt() and 0x9f == 7) parse(d, x + 3)?.let { return it } }
        return null
    }
    private val SIZE = Regex("RESOLUTION=(\\d+)x(\\d+)")
    private val BPS = Regex("[:,]BANDWIDTH=(\\d+)")
}
