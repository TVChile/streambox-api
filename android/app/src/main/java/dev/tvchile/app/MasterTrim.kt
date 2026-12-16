package dev.tvchile.app

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.net.URL

/**
 * Lista principal de películas y series arreglada antes de que la lea el reproductor (05-12, pedido del usuario: «sigue
 * buscando cómo hacer que reproduzca más rápido»).
 *
 * Los reportes de NetMirror lo mostraban: el enlace listo al instante, el comienzo ya en el disco, y aun así el
 * decodificador recién partía a los 4–5 s. Causa (código de Media3 1.8, `HlsMediaPeriod`): si la lista principal no dice
 * los CODECS, el reproductor «prepara» CADA pista de audio bajando su lista y su primer trozo antes de empezar, y NetMirror
 * trae ~10 audios y ~30 subtítulos: 10 listas y 10 trozos de audio que nadie va a oír, peleando el internet con el video.
 * Además prepara el video con la PRIMERA calidad de la lista (`InitializationTrackSelection`) y, si después elige otra
 * (parte en calidad media, 1.9.206), bota ese trozo y pide otro (`HlsSampleStreamWrapper.selectTracks`).
 *
 * (07-12: NetMirror ya no pierde audios: ver `nm` en `plan`.) Aquí la lista queda con: el audio latino y el idioma original (los demás fuera; el latino marcado por defecto), los
 * subtítulos en español e inglés, y primero la calidad con que va a partir el reproductor (la misma que deja en el disco
 * `VideoStart`). Lo que se ve y se oye no cambia: solo desaparecen idiomas que la app nunca elige. Si algo no calza
 * (no se encuentra el latino, a un grupo no le quedaría nada), esa parte se deja tal cual. 0 peticiones: todo en memoria.
 */
object MasterTrim {
    // El reproductor parte suponiendo 4 Mb/s × 0,7 (PlayerActivity.START_BPS): la calidad ≤ 2,8 Mb/s (como VideoStart).
    // 16-12: si el servidor ya se midió (HostSpeed), lo que de verdad entregó × 0,7: la misma que elige el reproductor
    private fun pickBps(base: String) = (HostSpeed.startBps(base, PlayerActivity.START_BPS) * 0.7).toLong()
    private val LATINO = Regex("""latin|latino|es[-_](419|mx|la|us)|\bmx\b|m[eé]xic""", RegexOption.IGNORE_CASE)
    private val SPAIN = Regex("""castell|españa|espana|spain|castilian|european|es[-_]es\b|ib[eé]ric""", RegexOption.IGNORE_CASE)
    private val ENGLISH = Regex("""^(en|eng)([-_].*)?$""", RegexOption.IGNORE_CASE)
    private val AUDIO_CODEC = Regex("""^(mp4a|ac-3|ec-3|ac-4|opus|flac|mp3|\.mp3|mhm1|mha1|dts|alac|vorbis)""", RegexOption.IGNORE_CASE)
    private val NAME = Regex("""[:,]NAME="([^"]*)"""")
    private val LANGUAGE = Regex("""[:,]LANGUAGE="([^"]*)"""")
    private val URI_ = Regex("""[:,]URI="([^"]*)"""")
    private val GROUP = Regex("""[:,]GROUP-ID="([^"]*)"""")
    private val TYPE = Regex("""[:,]TYPE=([A-Z-]+)""")
    private val DEFAULT_YES = Regex("""([:,])DEFAULT=YES""")
    private val DEFAULT_NO = Regex("""([:,])DEFAULT=NO""")
    private val AUTOSELECT_NO = Regex("""([:,])AUTOSELECT=NO""")
    private val BANDWIDTH = Regex("""[:,]BANDWIDTH=(\d+)""")
    private val HEIGHT = Regex("""[:,]RESOLUTION=\d+x(\d+)""")
    private val AUDIO_GROUP = Regex("""[:,]AUDIO="([^"]*)"""")
    private val CODECS = Regex("""[:,]CODECS="([^"]*)"""")
    // NetMirror: audios en <cdn>/files/<id>/a/<n>/<n>.m3u8; video H.264 Main y audio HE-AAC (revisado el 07-12)
    private val NM_AUDIO = Regex("""(^|/)files/[^/]+/a/\d+/""")
    private const val NM_CODECS = "avc1.4d401f,mp4a.40.5"

    /** La lista ya arreglada, la calidad con que parte el reproductor y las listas de audio que bajará al prepararse
     *  (la latina primero). `variant` y `audios` son direcciones completas (para que VideoStart las deje en el disco). */
    class Plan(val text: String, val variant: String?, val audios: List<String>)

    private class V(val tag: Int, val uri: Int, val bw: Long, val h: Int, val audio: String?, val codecs: String?)

    private fun abs(base: String, u: String): String = runCatching { URL(URL(base), u.trim()).toString() }.getOrDefault(u.trim())

    fun plan(master: String, base: String, latino: String?, maxq: Int): Plan {
        if (!master.contains("#EXT-X-STREAM-INF")) return Plan(master, null, emptyList())
        val lines = master.replace("\r", "").split('\n')
        // Las calidades (cada #EXT-X-STREAM-INF con su dirección en la línea que sigue)
        val vs = ArrayList<V>()
        for (i in lines.indices) {
            val l = lines[i]
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            var j = i + 1
            while (j < lines.size && lines[j].isBlank()) j++
            if (j >= lines.size || lines[j].startsWith("#")) continue
            vs += V(i, j, BANDWIDTH.find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0,
                HEIGHT.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                AUDIO_GROUP.find(l)?.groupValues?.get(1), CODECS.find(l)?.groupValues?.get(1))
        }
        if (vs.isEmpty()) return Plan(master, null, emptyList())
        // La que elige el reproductor al partir: la más alta ≤ 2,8 Mb/s y ≤ la pantalla (igual que VideoStart)
        val fit = vs.filter { it.h <= maxq || it.h == 0 }
        val pick = pickBps(base)
        val v = fit.filter { it.bw <= pick }.maxByOrNull { it.bw } ?: fit.minByOrNull { it.bw } ?: vs.minBy { it.bw }

        fun attr(i: Int, rx: Regex) = rx.find(lines[i])?.groupValues?.get(1)
        fun name(i: Int) = attr(i, NAME).orEmpty()
        fun lang(i: Int) = attr(i, LANGUAGE).orEmpty().lowercase()
        fun spanish(i: Int) = lang(i).let { it.startsWith("es") || it.startsWith("spa") }
        val media = lines.indices.filter { lines[it].startsWith("#EXT-X-MEDIA:") }
        val aud = media.filter { attr(it, TYPE) == "AUDIO" && attr(it, URI_) != null }
        val subs = media.filter { attr(it, TYPE) == "SUBTITLES" }
        val drop = HashSet<Int>()
        val edit = HashMap<Int, String>()

        // Audio: el latino (el que dijo la fuente, o el que se llama latino) y el idioma original
        val lat = aud.firstOrNull { latino != null && name(it) == latino }
            ?: aud.firstOrNull { "${name(it)} ${lang(it)}".let { s -> LATINO.containsMatchIn(s) && !SPAIN.containsMatchIn(s) } }
        val latName = lat?.let { name(it) }
        // 07-12 (el usuario: «NetMirror debe mostrar todas sus pistas, da igual si son de otros idiomas, lo importante es
        // que tengan latino»): en NetMirror quedan TODOS los audios (y subtítulos), con el latino por defecto. Para que no
        // vuelva la demora de antes (sin CODECS el reproductor prepara cada audio), se le dice el formato que NetMirror
        // usa siempre (video H.264 en .ts y audio AAC, revisado el 07-12): así prepara solo el audio elegido
        val nm = vs.none { it.codecs != null } && aud.size > 1 && aud.all { attr(it, URI_)?.let { u -> NM_AUDIO.containsMatchIn(u) } == true }
        if (nm) {
            for (x in vs) edit[x.tag] = lines[x.tag] + ",CODECS=\"$NM_CODECS\""
            if (latName != null) for (i in aud) {
                var l = lines[i]
                if (name(i) == latName) {
                    l = if (DEFAULT_NO.containsMatchIn(l)) l.replace(DEFAULT_NO, "$1DEFAULT=YES") else if (!DEFAULT_YES.containsMatchIn(l)) "$l,DEFAULT=YES" else l
                    l = if (AUTOSELECT_NO.containsMatchIn(l)) l.replace(AUTOSELECT_NO, "$1AUTOSELECT=YES") else l
                } else l = l.replace(DEFAULT_YES, "$1DEFAULT=NO")
                if (l != lines[i]) edit[i] = l
            }
        } else if (latName != null && aud.size > 2) {
            val orig = aud.firstOrNull { name(it) != latName && !spanish(it) && DEFAULT_YES.containsMatchIn(lines[it]) }
                ?: aud.firstOrNull { name(it) != latName && ENGLISH.matches(lang(it)) }
            val origName = orig?.let { name(it) }
            val groups = aud.groupBy { attr(it, GROUP) }
            val keep = HashSet<Int>()
            for ((_, g) in groups) {
                g.firstOrNull { name(it) == latName }?.let { keep += it }
                if (origName != null) g.firstOrNull { name(it) == origName }?.let { keep += it }
            }
            // Solo si a ningún grupo le falta su latino (si no, el audio queda como venía)
            if (groups.values.all { g -> g.any { it in keep && name(it) == latName } }) {
                drop += aud.filter { it !in keep }
                for (i in keep) {
                    var l = lines[i]
                    if (name(i) == latName) {
                        l = if (DEFAULT_NO.containsMatchIn(l)) l.replace(DEFAULT_NO, "$1DEFAULT=YES") else if (!DEFAULT_YES.containsMatchIn(l)) "$l,DEFAULT=YES" else l
                        l = if (AUTOSELECT_NO.containsMatchIn(l)) l.replace(AUTOSELECT_NO, "$1AUTOSELECT=YES") else l
                    } else l = l.replace(DEFAULT_YES, "$1DEFAULT=NO")
                    if (l != lines[i]) edit[i] = l
                }
            }
        }
        // Subtítulos: español, inglés y los sin idioma (empiezan apagados; si se encienden, son los que se eligen)
        if (!nm && subs.size > 4) {
            fun useful(i: Int) = lang(i).let { it.isEmpty() || it.startsWith("es") || it.startsWith("spa") || ENGLISH.matches(it) }
            for ((_, g) in subs.groupBy { attr(it, GROUP) }) if (g.any(::useful)) drop += g.filterNot(::useful)
        }

        // Las listas de audio que el reproductor baja al prepararse: con CODECS (un audio) solo la elegida; sin CODECS,
        // una por cada nombre que quedó (si son pocas: con más, solo la latina, como antes)
        val gAud = aud.filter { it !in drop && attr(it, GROUP) == v.audio }
        val first = gAud.firstOrNull { latName != null && name(it) == latName }
            ?: gAud.firstOrNull { spanish(it) } ?: gAud.firstOrNull { DEFAULT_YES.containsMatchIn(lines[it]) }
        val chunkless = nm || v.codecs?.split(',')?.count { AUDIO_CODEC.containsMatchIn(it.trim()) } == 1
        val names = gAud.map { name(it) }.distinct()
        val prep = if (first == null) emptyList()
            else if (chunkless || names.size > 2) listOf(first)
            else listOf(first) + names.filter { it != name(first) }.mapNotNull { n -> gAud.firstOrNull { name(it) == n } }
        val audios = prep.mapNotNull { attr(it, URI_)?.let { u -> abs(base, u) } }
        val variant = abs(base, lines[v.uri])

        val first0 = vs.first()
        if (drop.isEmpty() && edit.isEmpty() && v === first0) return Plan(master, variant, audios)
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            // La calidad con que parte, primero (con su dirección)
            if (i == first0.tag && v !== first0) for (k in v.tag..v.uri) out += edit[k] ?: lines[k]
            if (v !== first0 && i == v.tag) { i = v.uri + 1; continue }
            if (i !in drop) out += edit[i] ?: lines[i]
            i++
        }
        return Plan(out.joinToString("\n"), variant, audios)
    }

    /** El reproductor lee la lista principal [master] ya arreglada; lo demás pasa tal cual. */
    @OptIn(UnstableApi::class)
    fun wrap(up: DataSource.Factory, master: String, latino: String?, maxq: Int): DataSource.Factory =
        DataSource.Factory { Src(up.createDataSource(), master, latino, maxq) }

    @OptIn(UnstableApi::class)
    private class Src(val up: DataSource, val master: String, val latino: String?, val maxq: Int) : DataSource {
        private var mem: ByteArray? = null
        private var pos = 0
        private var uri: Uri? = null
        private var headers: Map<String, List<String>> = emptyMap()
        override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
        override fun open(spec: DataSpec): Long {
            mem = null
            if (spec.position != 0L || spec.length != C.LENGTH_UNSET.toLong() || spec.uri.toString() != master) return up.open(spec)
            val bytes = try {
                up.open(spec)
                // La dirección final (tras redirecciones): el reproductor arma con ella las direcciones relativas
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) { val n = up.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
                uri = up.uri ?: spec.uri
                headers = up.responseHeaders
                out.toByteArray()
            } finally { up.close() }
            val text = bytes.toString(Charsets.UTF_8)
            val fixed = runCatching { plan(text, (uri ?: spec.uri).toString(), latino, maxq).text }.getOrDefault(text)
            mem = if (fixed === text) bytes else fixed.toByteArray()
            pos = 0
            return mem!!.size.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val m = mem ?: return up.read(buffer, offset, length)
            if (length == 0) return 0
            if (pos >= m.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, m.size - pos)
            System.arraycopy(m, pos, buffer, offset, n)
            pos += n
            return n
        }
        override fun getUri(): Uri? = if (mem != null) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem != null) headers else up.responseHeaders
        override fun close() { if (mem != null) mem = null else up.close() }
    }
}
