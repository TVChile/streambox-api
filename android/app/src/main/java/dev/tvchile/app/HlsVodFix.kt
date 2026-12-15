package dev.tvchile.app

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Trozos HLS «independientes» (15-12, REGLA 8 de AGENTS.md, pedido del usuario: «que adelantar o atrasar sea al
 * instante, incluso a puntos muy lejanos, para todas las fuentes y las futuras»).
 *
 * Leído en el código de Media3 1.8 (`HlsChunkSource`, `HlsSampleStreamWrapper`): si la lista NO trae
 * `#EXT-X-INDEPENDENT-SEGMENTS`, el reproductor (1) al cambiar de calidad vuelve a bajar el trozo anterior ENTERO en la
 * calidad nueva (`previous.startTimeUs`): un trozo de más en cada cambio, y la película parte en calidad media y sube
 * a los 5 s; (2) calcula lo que tiene guardado restándole un trozo entero (elige calidades más bajas de lo que puede);
 * (3) al saltar solo puede ir al comienzo del trozo de ATRÁS, nunca al de adelante (`getAdjustedSeekPositionUs`).
 * Casi ninguna fuente trae la marca, aunque sus trozos sí empiezan con una imagen completa (los arma ffmpeg, que corta
 * en imágenes completas; hls.js y Safari ya lo suponen).
 *
 * Aquí: a cada lista de trozos de una película o serie (que termina: `#EXT-X-ENDLIST` o `PLAYLIST-TYPE:VOD`; nunca En
 * vivo ni listas de baja latencia) se le agrega la marca. Para no suponer a ciegas, el PRIMER trozo de cada servidor se
 * revisa al pasar (sin pedir nada: los bytes que el reproductor ya está leyendo): si es MPEG-TS y su primera imagen NO
 * es completa (H.264 IDR o I; HEVC IRAP), ese servidor queda anotado en el equipo y sus listas ya no llevan la marca.
 * Trozos cifrados o fMP4 no se revisan (fMP4/CMAF exige comenzar con imagen completa). 0 peticiones.
 */
@OptIn(UnstableApi::class)
object HlsVodFix {
    private const val TAG = "#EXT-X-INDEPENDENT-SEGMENTS"
    private const val PROBE_BYTES = 96 * 1024
    private const val MAX_LIST = 4 * 1024 * 1024

    // Servidor → true (sus trozos empiezan con imagen completa) / false (no). Lo revisado queda en el equipo
    private val known = ConcurrentHashMap<String, Boolean>()
    private val probing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val unknown = ConcurrentHashMap<String, Int>() // trozos que no se pudieron revisar (cifrados): tras 3, no se insiste
    @Volatile private var prefs: android.content.SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("hlsindep", Context.MODE_PRIVATE)
        runCatching { p.all.forEach { (k, v) -> if (v is Boolean) known[k] = v } }
        prefs = p
    }

    /** ¿Las listas de este servidor de trozos pueden llevar la marca? (sin revisar todavía: sí) */
    fun allowed(segHost: String?): Boolean = segHost == null || known[segHost] != false

    @androidx.annotation.VisibleForTesting internal fun forget() { known.clear(); probing.clear(); unknown.clear() }

    private fun learn(host: String, independent: Boolean) {
        if (known[host] == independent) return
        known[host] = independent
        if (!independent) android.util.Log.w("HlsVodFix", "$host: sus trozos no empiezan con imagen completa; sin la marca")
        prefs?.edit()?.putBoolean(host, independent)?.apply()
    }

    /** La lista con la marca (o la misma si no corresponde). `base`: la dirección final de la lista. */
    fun fix(text: String, base: String): String {
        if (!text.startsWith("#EXTM3U") || text.contains(TAG)) return text
        if (!text.contains("#EXTINF")) return text // lista principal (calidades): la marca va en cada lista de trozos
        val vod = text.contains("#EXT-X-ENDLIST") || text.contains("#EXT-X-PLAYLIST-TYPE:VOD")
        if (!vod || text.contains("#EXT-X-PART") || text.contains("#EXT-X-SKIP")) return text
        val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return text
        val host = runCatching { URL(URL(base), first).host }.getOrNull()
        if (!allowed(host)) return text
        val nl = text.indexOf('\n')
        return if (nl < 0) "$text\n$TAG\n" else text.substring(0, nl + 1) + TAG + "\n" + text.substring(nl + 1)
    }

    fun wrap(up: DataSource.Factory): DataSource.Factory = DataSource.Factory { Src(up.createDataSource()) }

    // ---------- Revisión del primer trozo de cada servidor (MPEG-TS) ----------

    /** true = empieza con imagen completa, false = no, null = no se puede saber (cifrado, fMP4, sin datos). */
    @androidx.annotation.VisibleForTesting
    internal fun tsStartsWithKeyframe(b: ByteArray, len: Int): Boolean? {
        var sync = -1
        for (i in 0 until minOf(188, len - 377)) if (b[i] == 0x47.toByte() && b[i + 188] == 0x47.toByte() && b[i + 376] == 0x47.toByte()) { sync = i; break }
        if (sync < 0) return null
        var pmtPid = -1
        var videoPid = -1
        var hevc = false
        val es = java.io.ByteArrayOutputStream()
        var started = false
        var p = sync
        while (p + 188 <= len) {
            if (b[p] != 0x47.toByte()) return null
            val pusi = (b[p + 1].toInt() and 0x40) != 0
            val pid = ((b[p + 1].toInt() and 0x1F) shl 8) or (b[p + 2].toInt() and 0xFF)
            val afc = (b[p + 3].toInt() shr 4) and 0x3
            var off = p + 4
            if (afc == 2 || afc == 0) { p += 188; continue } // sin datos
            if (afc == 3) off += 1 + (b[p + 4].toInt() and 0xFF)
            if (off >= p + 188) { p += 188; continue }
            when {
                pid == 0 && pusi && pmtPid < 0 -> { // PAT
                    val t = off + 1 + (b[off].toInt() and 0xFF)
                    val secLen = ((b[t + 1].toInt() and 0x0F) shl 8) or (b[t + 2].toInt() and 0xFF)
                    var q = t + 8
                    val end = minOf(t + 3 + secLen - 4, p + 188)
                    while (q + 4 <= end) {
                        val prog = ((b[q].toInt() and 0xFF) shl 8) or (b[q + 1].toInt() and 0xFF)
                        val pp = ((b[q + 2].toInt() and 0x1F) shl 8) or (b[q + 3].toInt() and 0xFF)
                        if (prog != 0) { pmtPid = pp; break }
                        q += 4
                    }
                }
                pid == pmtPid && pusi && videoPid < 0 -> { // PMT
                    val t = off + 1 + (b[off].toInt() and 0xFF)
                    val secLen = ((b[t + 1].toInt() and 0x0F) shl 8) or (b[t + 2].toInt() and 0xFF)
                    val infoLen = ((b[t + 10].toInt() and 0x0F) shl 8) or (b[t + 11].toInt() and 0xFF)
                    var q = t + 12 + infoLen
                    val end = minOf(t + 3 + secLen - 4, p + 188)
                    while (q + 5 <= end) {
                        val st = b[q].toInt() and 0xFF
                        val epid = ((b[q + 1].toInt() and 0x1F) shl 8) or (b[q + 2].toInt() and 0xFF)
                        val esLen = ((b[q + 3].toInt() and 0x0F) shl 8) or (b[q + 4].toInt() and 0xFF)
                        if (st == 0x1B || st == 0x24) { videoPid = epid; hevc = st == 0x24; break }
                        q += 5 + esLen
                    }
                    if (videoPid < 0) return null // sin video H.264/HEVC: no se sabe
                }
                pid == videoPid && videoPid >= 0 -> {
                    var o = off
                    if (pusi) {
                        if (started) break // ya pasó el primer cuadro entero sin encontrarla
                        if (o + 9 > p + 188 || b[o] != 0.toByte() || b[o + 1] != 0.toByte() || b[o + 2] != 1.toByte()) return null
                        o += 9 + (b[o + 8].toInt() and 0xFF)
                        started = true
                    }
                    if (started && o < p + 188) es.write(b, o, p + 188 - o)
                    vcl(es.toByteArray(), hevc)?.let { return it }
                }
            }
            p += 188
        }
        return if (started) vcl(es.toByteArray(), hevc) else null
    }

    // La primera parte de imagen (VCL) del primer cuadro: ¿completa?
    private fun vcl(d: ByteArray, hevc: Boolean): Boolean? {
        var i = 0
        while (i + 3 < d.size) {
            if (d[i] == 0.toByte() && d[i + 1] == 0.toByte() && d[i + 2] == 1.toByte()) {
                val h = d[i + 3].toInt() and 0xFF
                if (hevc) {
                    val t = (h shr 1) and 0x3F
                    if (t in 16..21) return true
                    if (t in 0..9) return false
                } else {
                    val t = h and 0x1F
                    if (t == 5) return true
                    if (t == 1) {
                        if (i + 5 >= d.size) return null
                        val st = sliceType(d, i + 4) ?: return null
                        return st % 5 == 2 || st % 5 == 4 // I o SI: Media3 la toma como imagen completa en HLS
                    }
                }
                i += 3
            } else i++
        }
        return null
    }

    // first_mb_in_slice y slice_type (Exp-Golomb), sin quitar los bytes de relleno (alcanza para los primeros bits)
    private fun sliceType(d: ByteArray, from: Int): Int? {
        var bit = 0L
        fun read(): Int? {
            val byte = from + (bit / 8).toInt()
            if (byte >= d.size) return null
            val v = (d[byte].toInt() shr (7 - (bit % 8).toInt())) and 1
            bit++
            return v
        }
        fun ue(): Int? {
            var zeros = 0
            while (true) { val x = read() ?: return null; if (x == 1) break; zeros++; if (zeros > 20) return null }
            var v = 0
            repeat(zeros) { v = (v shl 1) or (read() ?: return null) }
            return (1 shl zeros) - 1 + v
        }
        ue() ?: return null
        return ue()
    }

    private class Src(val up: DataSource) : DataSource {
        private var mem: ByteArray? = null
        private var pos = 0
        private var uri: Uri? = null
        private var headers: Map<String, List<String>> = emptyMap()
        // Revisión del trozo
        private var probe: ByteArray? = null
        private var probeLen = 0
        private var probeHost: String? = null

        override fun addTransferListener(transferListener: TransferListener) = up.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            mem = null; probe = null; probeLen = 0; probeHost = null
            // Media3 pide las listas (y las claves) con FLAG_ALLOW_GZIP; los trozos, sin ella
            val listLike = (dataSpec.flags and DataSpec.FLAG_ALLOW_GZIP) != 0 && dataSpec.position == 0L
            if (!listLike) {
                val host = dataSpec.uri.host
                if (dataSpec.position == 0L && host != null && known[host] == null && probing.add(host)) { probe = ByteArray(PROBE_BYTES); probeHost = host }
                return up.open(dataSpec)
            }
            val bytes = try {
                up.open(dataSpec)
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = up.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    out.write(buf, 0, n) // entera (cortarla dejaría la lista rota); solo se reescribe si es chica
                }
                uri = up.uri ?: dataSpec.uri
                headers = up.responseHeaders
                out.toByteArray()
            } finally { up.close() }
            val text = if (bytes.size in 8..MAX_LIST && bytes[0] == '#'.code.toByte()) bytes.toString(Charsets.UTF_8) else null
            val fixed = text?.let { runCatching { fix(it, (uri ?: dataSpec.uri).toString()) }.getOrDefault(it) }
            mem = if (fixed == null || fixed === text) bytes else fixed.toByteArray()
            pos = 0
            return mem!!.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val m = mem
            if (m == null) {
                val n = up.read(buffer, offset, length)
                val pb = probe
                if (pb != null && n > 0) {
                    val k = minOf(n, pb.size - probeLen)
                    System.arraycopy(buffer, offset, pb, probeLen, k)
                    probeLen += k
                    if (probeLen >= pb.size) finishProbe()
                }
                return n
            }
            if (length == 0) return 0
            if (pos >= m.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, m.size - pos)
            System.arraycopy(m, pos, buffer, offset, n)
            pos += n
            return n
        }

        private fun finishProbe() {
            val pb = probe ?: return
            val host = probeHost
            probe = null
            if (host == null) return
            val r = runCatching { tsStartsWithKeyframe(pb, probeLen) }.getOrNull()
            // No se supo (cifrado, fMP4): se revisa con otro trozo, como mucho 3 veces por servidor
            if (r != null) learn(host, r) else if (unknown.merge(host, 1, Int::plus)!! < 3) probing.remove(host)
        }

        override fun getUri(): Uri? = if (mem != null) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem != null) headers else up.responseHeaders
        override fun close() {
            if (probe != null) finishProbe()
            if (mem != null) mem = null else up.close()
        }
    }
}
