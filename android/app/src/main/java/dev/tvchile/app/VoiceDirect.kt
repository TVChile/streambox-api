package dev.tvchile.app

import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Escucha pedazos de una lista HLS sin un segundo reproductor (29-12, el usuario con Happy Feet: «tiene desincronizados los
 * subtítulos»; en su celular el reproductor escondido quedaba parado con el video bajado y no entregó ningún pedazo). Se baja el
 * trozo, se le saca el sonido (AAC dentro del .ts, o .aac suelto), se decodifica con el decodificador del equipo y listo: es lo
 * mismo que hacen la LG y la web (subsync.js). Lo que no se pueda así (cifrado, fMP4, Dolby) lo sigue haciendo VoiceScout.
 */
@OptIn(UnstableApi::class)
class VoiceDirect(private val list: Uri, private val sources: DataSource.Factory, private val at: List<Double>, private val threads: Int) {
    private class Seg(val spec: DataSpec, val t: Double, val d: Double)
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(threads + 1, Bg.factory("subs-directo", VoiceScout.PRIO))
    private val open = java.util.Collections.synchronizedSet(HashSet<DataSource>())
    @Volatile private var ended = false
    private val done = java.util.concurrent.atomic.AtomicInteger(); private val bad = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var last = ""; @Volatile private var why = ""
    fun state() = "directo ${done.get()} de ${at.size}, fallas $bad${if (why.isEmpty()) "" else " ($why)"}, último $last"

    /** [onWin] y [onEnd] llegan en hilos propios. [onEnd]: cuáles pedazos no se pudieron escuchar. */
    fun start(onWin: (SubSync.Win) -> Unit, onEnd: (List<Int>) -> Unit) = pool.execute {
        // 1.9.547 (29-12, el usuario: «la app crasheó y se cerró sola»): al confirmar el calce se corta (stop) y la espera de
        // abajo lanzaba InterruptedException sin que nadie la atrapara: cerraba la app. Nada de aquí puede salir del hilo
        try { listen(onWin, onEnd) } catch (e: Throwable) { if (!ended) { why = short(e); finish(onEnd, at.indices.toList()) } }
    }
    private fun listen(onWin: (SubSync.Win) -> Unit, onEnd: (List<Int>) -> Unit) {
        val miss = java.util.Collections.synchronizedList(ArrayList<Int>())
        val segs = try { read() } catch (e: Throwable) { why = short(e); bad.incrementAndGet(); emptyList() }
        if (segs.isEmpty()) return finish(onEnd, at.indices.toList())
        val next = java.util.concurrent.atomic.AtomicInteger(); val left = java.util.concurrent.CountDownLatch(threads)
        repeat(threads) { pool.execute { try { while (!ended) {
            val i = next.getAndIncrement(); if (i >= at.size) break
            // Dos fallas sin ningún acierto: esta lista no se puede leer así
            if (bad.get() >= 2 && done.get() == 0) { miss += i; continue }
            try { val w = hear(segs, at[i] * total(segs)); if (ended) break; done.incrementAndGet(); onWin(w) } catch (e: Throwable) { if (!ended) { why = short(e); bad.incrementAndGet(); miss += i } }
        } } finally { left.countDown() } } }
        left.await(); finish(onEnd, miss.sorted())
    }
    private fun finish(onEnd: (List<Int>) -> Unit, miss: List<Int>) { if (!ended) { ended = true; onEnd(miss); pool.shutdown() } }
    fun stop() { ended = true; pool.shutdownNow(); synchronized(open) { open.toList() }.let { l -> if (l.isNotEmpty()) Bg.thread("subs-corta") { l.forEach { runCatching { it.close() } } } } }
    private fun short(e: Throwable) = "${e.javaClass.simpleName} ${e.message}".take(80)
    private fun total(s: List<Seg>) = s.last().let { it.t + it.d }

    private fun <T> stream(spec: DataSpec, f: (java.io.InputStream) -> T): T {
        val d = sources.createDataSource(); open += d
        try { return DataSourceInputStream(d, spec).use(f) } finally { open -= d }
    }

    private fun read(): List<Seg> {
        val p = stream(DataSpec.Builder().setUri(list).setFlags(DataSpec.FLAG_ALLOW_GZIP).build()) { HlsPlaylistParser().parse(list, it) } as? HlsMediaPlaylist ?: throw IOException("no es una lista de trozos")
        if (p.segments.size < 8) throw IOException("lista corta")
        return p.segments.map { s ->
            if (s.fullSegmentEncryptionKeyUri != null || s.initializationSegment != null || s.drmInitData != null) throw IOException("cifrado o fMP4")
            Seg(DataSpec.Builder().setUri(UriUtil.resolveToUri(p.baseUri, s.url)).setPosition(s.byteRangeOffset).setLength(s.byteRangeLength.takeIf { it >= 0 } ?: C.LENGTH_UNSET.toLong()).build(), s.relativeStartTimeUs / 1e6, s.durationUs / 1e6)
        }
    }

    private fun hear(segs: List<Seg>, from: Double): SubSync.Win {
        val t0 = System.nanoTime(); var j = segs.indexOfFirst { it.t + it.d > from }.coerceAtLeast(0)
        val first = segs[j]; val s = Sound(); val buf = ByteArray(32 * 1024)
        while (j < segs.size && s.sec < MIN_S && !ended) stream(segs[j++].spec) { i -> s.begin(); while (s.sec < MAX_S && !ended) { val n = i.read(buf); if (n < 0) break; s.feed(buf, n) } }
        if (s.sec < 8) throw IOException("${s.kind}: ${"%.1f".format(java.util.Locale.ROOT, s.sec)} s de sonido")
        val t1 = System.nanoTime(); val v = ArrayList<Float>(); var voice: SubSync.Voice? = null; var talk: VoiceNet.Talk? = null
        synchronized(DECODE) { decoder(s) { b, hz, ch ->
            if (voice == null) { voice = SubSync.Voice(hz, ch) { x -> v += x }; talk = if (VoiceNet.ready) VoiceNet.Talk(hz, ch) else null }
            val p = b.position(); voice!!.add(b); b.position(p); talk?.add(b)
        } }
        if (v.size * SubSync.HOP_MS < 8_000) throw IOException("sin sonido decodificado")
        last = "${(t1 - t0) / 1_000_000}+${(System.nanoTime() - t1) / 1_000_000} ms"
        return SubSync.Win(first.t + s.lead, v.toFloatArray(), talk?.hops(v.size))
    }

    /** El sonido AAC (con cabeceras ADTS) sacado de un .ts que llega de a poco, o de un .aac suelto. */
    internal class Sound {
        private val out = java.io.ByteArrayOutputStream(400_000); private val pkt = ByteArray(188); private var have = 0
        private var pid = -1; private var began = false; private var ts = false; private var skip = 0
        private var aPts = -1L; private var vPts = -1L; private var first = -1L; private val head = java.io.ByteArrayOutputStream()
        var frames = 0; private set
        private var scan = 0; private var buf = ByteArray(0)
        var hz = 0; private set; var chans = 0; private set; var aot = 0; private set; private var sfi = 0
        val csd get() = byteArrayOf(((aot shl 3) or (sfi shr 1)).toByte(), (((sfi and 1) shl 7) or (chans shl 3)).toByte())
        val sec get() = if (hz == 0) 0.0 else frames * 1024.0 / hz
        val kind get() = if (ts) "ts" else "aac"
        /** Cuánto más tarde que la imagen empieza el sonido del primer trozo (casi siempre 0). */
        val lead get() = if (aPts < 0 || vPts < 0) 0.0 else ((aPts - vPts) / 90_000.0).let { if (it in 0.0..3.0) it else 0.0 }
        /** Lo mismo respecto de lo primero que trae el trozo, que es lo que el reproductor pone en la hora de la lista (LatinMix). */
        val shift get() = if (aPts < 0 || first < 0) 0.0 else (aPts - first) / 90_000.0
        private val sizes = ArrayList<IntArray>() // desde, largo (sin cabecera)

        fun begin() { have = 0; pid = -1; began = false; skip = 0; head.reset() }
        fun feed(b: ByteArray, n: Int) {
            if (!began) {
                head.write(b, 0, n); if (head.size() < 10) return
                val h = head.toByteArray(); began = true; ts = h[0] == 0x47.toByte()
                if (!ts) {
                    if (h[0] == 'I'.code.toByte() && h[1] == 'D'.code.toByte()) skip = 10 + (0..3).fold(0) { x, k -> (x shl 7) or (h[6 + k].toInt() and 0x7F) }
                    else if (h[0] != 0xFF.toByte()) throw IOException("formato ${h[0].toInt() and 0xFF}")
                }
                return data(h, 0, h.size)
            }
            data(b, 0, n)
        }
        private fun data(b: ByteArray, from: Int, to: Int) {
            var i = from
            if (!ts) { val k = minOf(skip, to - i); skip -= k; i += k; out.write(b, i, to - i); return parse() }
            while (i < to) {
                if (have == 0 && b[i] != 0x47.toByte()) { i++; continue }
                val k = minOf(188 - have, to - i); System.arraycopy(b, i, pkt, have, k); have += k; i += k
                if (have == 188) { have = 0; packet() }
            }
            parse()
        }
        private fun packet() {
            val p = pkt; val start = p[1].toInt() and 0x40 != 0; val id = ((p[1].toInt() and 0x1F) shl 8) or (p[2].toInt() and 0xFF); val c = (p[3].toInt() shr 4) and 3
            if (c and 1 == 0) return
            var o = 4; if (c == 3) o += 1 + (p[4].toInt() and 0xFF)
            if (start && o + 14 <= 188 && p[o] == 0.toByte() && p[o + 1] == 0.toByte() && p[o + 2] == 1.toByte()) {
                val sid = p[o + 3].toInt() and 0xFF; val audio = sid in 0xC0..0xDF
                val pts = if (p[o + 7].toInt() and 0x80 != 0) pts(p, o + 9) else -1L
                if (first < 0 && pts >= 0 && (audio || sid in 0xE0..0xEF)) first = pts
                if (audio && pid < 0) { pid = id; if (aPts < 0) aPts = pts } else if (sid in 0xE0..0xEF && vPts < 0) vPts = pts
                if (id == pid) o += 9 + (p[o + 8].toInt() and 0xFF)
            }
            if (id == pid && o < 188) out.write(p, o, 188 - o)
        }
        private fun pts(p: ByteArray, o: Int): Long {
            fun u(k: Int): Long = p[o + k].toLong() and 0xFFL
            return ((u(0) and 0x0EL) shl 29) or (u(1) shl 22) or ((u(2) and 0xFEL) shl 14) or (u(3) shl 7) or (u(4) shr 1)
        }
        private fun parse() {
            buf = out.toByteArray(); var i = scan
            while (i + 9 <= buf.size) {
                fun u(k: Int) = buf[i + k].toInt() and 0xFF
                if (u(0) != 0xFF || u(1) and 0xF6 != 0xF0) { i++; continue }
                val len = ((u(3) and 3) shl 11) or (u(4) shl 3) or (u(5) shr 5); val h = if (u(1) and 1 == 1) 7 else 9
                if (len <= h) { i++; continue }
                if (i + len > buf.size) break
                if (hz == 0) { sfi = (u(2) shr 2) and 15; aot = (u(2) shr 6) + 1; chans = ((u(2) and 1) shl 2) or (u(3) shr 6); hz = RATES.getOrNull(sfi) ?: throw IOException("sonido raro"); if (chans == 0) throw IOException("sin canales") }
                sizes += intArrayOf(i + h, len - h); frames += (u(6) and 3) + 1; i += len
            }
            scan = i
        }
        val count get() = sizes.size
        fun frame(k: Int, to: ByteBuffer): Int { val s = sizes[k]; to.put(buf, s[0], s[1]); return s[1] }
        private companion object { val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350) }
    }

    companion object {
        private const val MIN_S = 14.0
        private const val MAX_S = 16.0
        private val DECODE = Any() // un decodificador a la vez
        /** Se cambia solo en las pruebas (ahí no hay decodificador de verdad). */
        internal var decoder: (Sound, (java.nio.ShortBuffer, Int, Int) -> Unit) -> Unit = ::decode

        private fun decode(s: Sound, pcm: (java.nio.ShortBuffer, Int, Int) -> Unit) = aac(s.csd, s.hz, s.chans, s.count, s::frame, pcm)
        /** Lo mismo con cuadros AAC sacados por otro lado (LatinMix, fMP4). Se cambia solo en las pruebas. */
        internal var decodeAac: (ByteArray, Int, Int, Int, (Int, ByteBuffer) -> Int, (java.nio.ShortBuffer, Int, Int) -> Unit) -> Unit = ::aac
        private fun aac(csd: ByteArray, rate: Int, chans: Int, count: Int, frame: (Int, ByteBuffer) -> Int, pcm: (java.nio.ShortBuffer, Int, Int) -> Unit) {
            val c = MediaCodec.createDecoderByType("audio/mp4a-latm")
            try {
                c.configure(MediaFormat.createAudioFormat("audio/mp4a-latm", rate, chans).apply { setByteBuffer("csd-0", ByteBuffer.wrap(csd)) }, null, null, 0)
                c.start()
                val info = MediaCodec.BufferInfo(); var k = 0; var fed = false; var hz = rate; var ch = chans; var idle = System.nanoTime()
                while (true) {
                    if (!fed) { val i = c.dequeueInputBuffer(5_000); if (i >= 0) {
                        if (k >= count) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { val b = c.getInputBuffer(i)!!; b.clear(); val n = frame(k, b); c.queueInputBuffer(i, 0, n, k * 1_024_000_000L / rate, 0); k++ }
                    } }
                    val o = c.dequeueOutputBuffer(info, if (fed) 10_000 else 0)
                    if (o >= 0) {
                        idle = System.nanoTime()
                        if (info.size > 0) c.getOutputBuffer(o)!!.let { b -> b.position(info.offset); b.limit(info.offset + info.size); pcm(b.order(ByteOrder.nativeOrder()).asShortBuffer(), hz, ch) }
                        c.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) c.outputFormat.let { f -> hz = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                    if (System.nanoTime() - idle > 5_000_000_000L) throw IOException("el decodificador no responde ($k de $count)")
                }
                c.stop()
            } finally { c.release() }
        }
    }
}
