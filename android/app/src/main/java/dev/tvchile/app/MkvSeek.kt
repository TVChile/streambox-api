package dev.tvchile.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser

/**
 * Adelantar y atrasar en un MKV SIN índice (25-12, el usuario: «algunos mkv no permiten adelantar porque se reinician»).
 *
 * Un MKV dice en su índice (`Cues`) en qué byte está cada minuto. Si no lo trae (armado por una tubería, o CORTADO, como
 * «Los padrinos mágicos» 1x1 de Mi fuente), Media3 lo da por «no se puede saltar» y cualquier salto —también «Continuar
 * viendo»— vuelve al comienzo. Pero el archivo igual se puede recorrer: va en bloques (`Cluster`) y cada uno dice su hora.
 *
 * Aquí, solo si el archivo no trae índice y se sabe su tamaño: el salto se calcula por proporción (minuto / duración ×
 * tamaño), se busca el bloque que empieza después de ese byte, se mira su hora y, si no es la buena, se corrige (cada
 * intento acorta el tramo; casi siempre 2–3, como mucho [MAX_PROBES]). Parte desde el bloque anterior al minuto pedido
 * que empiece con imagen completa. Con índice no se toca nada. 0 peticiones a la API; al servidor, un pedido por intento.
 */
@OptIn(UnstableApi::class)
class MkvSeek(private val d: Extractor) : ForwardingExtractor(d) {
    companion object {
        private const val MAX_PROBES = 12
        private const val WALK_BYTES = 1_500_000L
        private const val WALK_PROBES = 6
        private const val STEP = 64 * 1024
        private const val MAX_SCAN = 24L * 1024 * 1024 // un bloque de ffmpeg pesa hasta 5 MB; más allá, algo anda mal
        private const val NEAR_US = 6_000_000L // un bloque a menos de esto antes del minuto pedido sirve
        private const val START_US = 1_500_000L // saltar casi al comienzo = el comienzo
        private const val GUESS_BYTES_PER_US = 0.3 // sin duración ni medida: ~2,4 Mb/s para el primer intento

        /** Los lectores de siempre, con el de MKV envuelto. */
        fun factory(): ExtractorsFactory = Factory(DefaultExtractorsFactory())

        /** Bloque que empieza en `b[at]`: [hora sin escalar, 1 si puede partir ahí (0 = su 1.ª imagen no es completa)], o null si no
         *  es un bloque de verdad. `need` = le faltan datos para saberlo. */
        internal fun clusterAt(b: ByteArray, at: Int, n: Int): LongArray? {
            fun u(i: Int) = b[i].toInt() and 0xFF
            if (at + 4 > n || u(at) != 0x1F || u(at + 1) != 0x43 || u(at + 2) != 0xB6 || u(at + 3) != 0x75) return null
            var p = at + 4
            fun size(): Long? { // tamaño EBML (−1 = desconocido)
                if (p >= n) return null
                val f = u(p); if (f == 0) return null
                val len = Integer.numberOfLeadingZeros(f) - 24 + 1
                if (p + len > n) return null
                var v = (f and ((1 shl (8 - len)) - 1)).toLong()
                for (i in 1 until len) v = (v shl 8) or u(p + i).toLong()
                p += len
                return if (v == (1L shl (7 * len)) - 1) -1L else v
            }
            size() ?: return null
            var time = -1L
            // Lo primero de un bloque: su hora (E7); antes puede ir un CRC-32 (BF) o relleno (EC); después sus imágenes
            for (guard in 0 until 8) {
                if (p >= n) return null
                val id = u(p)
                when (id) {
                    0xE7 -> { p++; val s = size() ?: return null; if (s !in 1..8 || p + s > n) return null
                        time = 0; for (i in 0 until s.toInt()) time = (time shl 8) or u(p + i).toLong(); p += s.toInt() }
                    0xBF, 0xEC, 0xA7, 0xAB -> { p++; val s = size() ?: return null; if (s < 0 || p + s > n) return null; p += s.toInt() }
                    0xA3 -> { // SimpleBlock: pista, hora relativa (2 bytes) y marcas (0x80 = imagen completa)
                        if (time < 0) return null
                        p++; size() ?: return null; size() ?: return null
                        if (p + 3 > n) return null
                        return longArrayOf(time, if (u(p + 2) and 0x80 != 0) 1 else 0)
                    }
                    0xA0 -> return if (time < 0) null else longArrayOf(time, 1)
                    else -> return null
                }
                if (time < 0 && id == 0xE7) return null
            }
            return null
        }

        /** Escala de las horas del archivo (ns por unidad; lo normal 1.000.000), leída del encabezado. */
        internal fun timecodeScale(b: ByteArray, n: Int): Long {
            for (i in 0 until n - 8) if (b[i] == 0x2A.toByte() && b[i + 1] == 0xD7.toByte() && b[i + 2] == 0xB1.toByte()) {
                val len = (b[i + 3].toInt() and 0xFF) - 0x80
                if (len !in 1..4 || i + 4 + len > n) continue
                var v = 0L
                for (k in 0 until len) v = (v shl 8) or (b[i + 4 + k].toLong() and 0xFF)
                if (v in 1_000..1_000_000_000) return v
            }
            return 1_000_000L
        }
    }

    private class Factory(private val f: DefaultExtractorsFactory) : ExtractorsFactory {
        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun experimentalSetTextTrackTranscodingEnabled(enabled: Boolean): ExtractorsFactory = apply { f.experimentalSetTextTrackTranscodingEnabled(enabled) }
        override fun setSubtitleParserFactory(p: SubtitleParser.Factory): ExtractorsFactory = apply { f.setSubtitleParserFactory(p) }
        override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int): ExtractorsFactory = apply { f.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs) }
        private fun wrap(a: Array<Extractor>): Array<Extractor> = Array(a.size) { i -> if (a[i].underlyingImplementation is MatroskaExtractor) MkvSeek(a[i]) else a[i] }
        override fun createExtractors(): Array<Extractor> = wrap(f.createExtractors())
        override fun createExtractors(uri: android.net.Uri, headers: MutableMap<String, MutableList<String>>): Array<Extractor> = wrap(f.createExtractors(uri, headers))
    }

    // El mapa de saltos calculado (null = el archivo trae índice, o no se sabe su tamaño: todo como siempre)
    private var map: Estimated? = null
    private var length = C.LENGTH_UNSET.toLong()
    private var scaleNs = 1_000_000L
    private var headerSeen = false
    private var now = 0L // por dónde va la lectura (al avisar el mapa: donde empiezan los bloques)

    private inner class Estimated(val durUs: Long, val base: Long) : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = durUs
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints =
            SeekMap.SeekPoints(if (timeUs <= START_US) SeekPoint(0, 0) else SeekPoint(timeUs, guess(timeUs)))
        fun guess(t: Long): Long {
            val per = if (durUs > 0) (length - base).toDouble() / durUs else GUESS_BYTES_PER_US
            return (base + ((t - 2_000_000L).coerceAtLeast(0) * per).toLong()).coerceIn(base, (length - STEP).coerceAtLeast(base))
        }
    }

    override fun init(output: ExtractorOutput) = super.init(object : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)
        override fun endTracks() = output.endTracks()
        override fun seekMap(seekMap: SeekMap) {
            val m = if (!seekMap.isSeekable && length > 0) Estimated(seekMap.durationUs, now) else null
            map = m
            output.seekMap(m ?: seekMap)
        }
    })

    // ---- Búsqueda del bloque de un minuto ----
    private var target = -1L // minuto pedido (µs); −1 = no se busca
    private var aim = 0L // hasta qué hora se busca: el minuto pedido o, si los bloques de ahí no parten con imagen completa, antes
    private var probes = 0
    private var scanFrom = 0L // desde qué byte se está buscando
    private var loPos = -1L; private var loTime = 0L // el bloque más tardío conocido que empieza antes del minuto
    private var hiPos = 0L; private var hiTime = -1L // desde aquí ya es después del minuto (hora −1 = no se sabe: el final)
    private var walk = false // el tramo ya es chico: se recorre de corrido, bloque por bloque, sin más pedidos
    private var landing = -1L // byte exacto del bloque elegido

    override fun seek(position: Long, timeUs: Long) {
        val m = map
        target = -1; landing = -1
        if (m == null || position <= 0) { super.seek(position, timeUs); return }
        target = timeUs; aim = timeUs; probes = 0; walk = false; scanFrom = position
        loPos = -1; loTime = 0; hiPos = length; hiTime = -1
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        length = input.length
        now = input.position
        if (!headerSeen && now == 0L) {
            headerSeen = true
            val b = ByteArray(4096)
            var n = 0
            while (n < b.size) { val r = input.peek(b, n, b.size - n); if (r <= 0) break; n += r }
            input.resetPeekPosition()
            scaleNs = timecodeScale(b, n)
        }
        if (target >= 0) return search(input, seekPosition)
        return super.read(input, seekPosition)
    }

    private val buf = ByteArray(STEP)

    private fun search(input: ExtractorInput, out: PositionHolder): Int {
        val m = map ?: run { target = -1; return Extractor.RESULT_CONTINUE }
        if (landing >= 0) return if (input.position == landing) land(input.position) else go(landing, input, out)
        // Un pedazo de 64 KB: ¿empieza un bloque aquí?
        var n = 0
        while (n < buf.size) { val r = input.peek(buf, n, buf.size - n); if (r <= 0) break; n += r }
        input.resetPeekPosition()
        val at = input.position
        var i = 0
        while (i + 4 <= n) {
            if (buf[i] == 0x1F.toByte() && buf[i + 1] == 0x43.toByte() && buf[i + 2] == 0xB6.toByte() && buf[i + 3] == 0x75.toByte()) {
                if (i > 0 && n - i < 256 && n == buf.size) { input.skipFully(i); return Extractor.RESULT_CONTINUE } // le falta el resto: se lee desde aquí
                clusterAt(buf, i, n)?.let { c -> return found(m, at + i, c[0] * scaleNs / 1000, c[1] == 1L, input, out) }
            }
            i++
        }
        if (n < buf.size || (!walk && at + n >= hiPos) || at + n - scanFrom > MAX_SCAN) return narrow(m, scanFrom, -1, input, out) // no hay más bloques de aquí al tope
        input.skipFully(n - 3)
        return Extractor.RESULT_CONTINUE
    }

    private fun found(m: Estimated, pos: Long, time: Long, startable: Boolean, input: ExtractorInput, out: PositionHolder): Int {
        if (walk) {
            if (time > target) return finish(input, out)
            if (startable) { loPos = pos; loTime = time }
            input.skipFully((pos + 4 - input.position).toInt()) // el bloque que sigue
            return Extractor.RESULT_CONTINUE
        }
        // Empieza a mitad de una escena (sin imagen completa no se puede partir ahí): se busca más atrás que este
        if (!startable && time <= aim) aim = time - 1
        if (time > aim) return narrow(m, scanFrom, time, input, out)
        if (pos > loPos) { loPos = pos; loTime = time }
        if (target - time <= NEAR_US) return choose(pos, input, out)
        if (aim - time <= NEAR_US) { // cerca de aquí hay bloques que no parten bien: se recorre hacia adelante y queda el último bueno
            walk = true; scanFrom = pos + 4
            input.skipFully((pos + 4 - input.position).toInt())
            return Extractor.RESULT_CONTINUE
        }
        if (++probes >= MAX_PROBES) return finish(input, out)
        return probe(between(m, pos, time).coerceAtLeast(pos + 4), input, out) // avanza siempre: como mínimo, el bloque que sigue
    }

    /** Desde `from` lo primero que hay ya es después del minuto pedido (o no hay nada): el tope baja a `from`. */
    private fun narrow(m: Estimated, from: Long, time: Long, input: ExtractorInput, out: PositionHolder): Int {
        if (walk) return finish(input, out)
        hiPos = minOf(hiPos, from); hiTime = time
        if (++probes >= MAX_PROBES || (loPos >= 0 && hiPos <= loPos + 4)) return finish(input, out)
        val lo = if (loPos >= 0) loPos + 4 else m.base
        if (hiPos <= lo) return finish(input, out)
        // Con la hora de lo encontrado se calcula de nuevo; siempre al menos un cuarto más atrás (si no, no avanza)
        val back = if (time > 0) hiPos - ((time - aim + 3_000_000L) * ((hiPos - m.base).toDouble() / time)).toLong() else (lo + hiPos) / 2
        val go = back.coerceIn(lo, hiPos - maxOf(1L, (hiPos - lo) / 4))
        return probe(if (go - lo < STEP / 2) lo else go, input, out)
    }

    private fun between(m: Estimated, pos: Long, time: Long): Long {
        val left = (aim - time - 2_500_000L).coerceAtLeast(0)
        val per = if (hiTime > time && hiPos > pos) (hiPos - pos).toDouble() / (hiTime - time)
            else if (time > 0) (pos - m.base).toDouble() / time else GUESS_BYTES_PER_US
        return (pos + (left * per).toLong()).coerceAtMost(maxOf(pos + 4, hiPos - (hiPos - pos) / 8))
    }

    private fun probe(pos: Long, input: ExtractorInput, out: PositionHolder): Int {
        walk = loPos >= 0 && (hiPos - loPos <= WALK_BYTES || probes >= WALK_PROBES)
        val p = if (walk) loPos + 4 else pos
        scanFrom = p
        return go(p, input, out)
    }

    // El mejor bloque conocido; si no hay ninguno antes del minuto, el comienzo
    private fun finish(input: ExtractorInput, out: PositionHolder): Int = choose(if (loPos >= 0) loPos else 0L, input, out)

    private fun choose(pos: Long, input: ExtractorInput, out: PositionHolder): Int { landing = pos; return go(pos, input, out) }

    private fun land(pos: Long): Int {
        val t = target
        target = -1; landing = -1
        super.seek(pos, t) // desde aquí el lector de MKV sigue como si viniera del índice
        return Extractor.RESULT_CONTINUE
    }

    private fun go(pos: Long, input: ExtractorInput, out: PositionHolder): Int {
        val ahead = pos - input.position
        if (ahead in 0..STEP.toLong()) { // está al lado: se sigue leyendo, sin otro pedido
            if (ahead > 0) input.skipFully(ahead.toInt())
            return Extractor.RESULT_CONTINUE
        }
        out.position = pos
        return Extractor.RESULT_SEEK
    }
}
