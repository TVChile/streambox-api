package dev.tvchile.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Subtítulos que vienen APARTE del video (28-12, el usuario: «haz que todas las fuentes entreguen todos sus subtítulos»).
 * Vimeos (videoapi.la, AllCalidad, LaMovie, CineCalidad.am) y los servidores de la misma familia (StreamWish, Savefiles,
 * Uqload, Dropload…) no los ponen en la lista del video sino en su página: `tracks:[{file:"…_spa.vtt",label:"Spanish",
 * kind:"captions"}]`; otros los mandan en el JSON de donde se saca el video y los addons (Nuve+ incluida) en `subtitles`.
 * Ninguno se leía. Quien saca un video anota aquí los suyos (`put`) con la dirección del video, y el reproductor los suma
 * al panel (`configs`). 0 pedidos nuevos al sacarlo: salen de la MISMA respuesta. El archivo de un subtítulo se baja
 * recién al elegirlo, y si falla queda vacío (nunca corta el video).
 */
object SideSubs {
    class Sub(val url: String, val lang: String?, val label: String?)

    private const val KEEP = 60
    private const val TTL_MS = 24 * 3600_000L
    private const val MAX_PER_VIDEO = 60
    private const val MAX_BYTES = 6 * 1024 * 1024
    private class E(val at: Long, val subs: List<Sub>)
    private val map = ConcurrentHashMap<String, E>()
    @Volatile private var prefs: SharedPreferences? = null

    /** Lee los guardados (un enlace bueno se reusa 3 h aunque se cierre la app). */
    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("sidesubs", Context.MODE_PRIVATE)
        prefs = p
        val now = System.currentTimeMillis()
        for ((url, v) in p.all) runCatching {
            val o = JSONObject(v as String)
            if (now - o.getLong("t") < TTL_MS) map.putIfAbsent(url, E(o.getLong("t"), fromList(o.getJSONArray("s"))))
        }
    }

    private fun fromList(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONObject(i).let { Sub(it.getString("u"), it.optString("l").ifEmpty { null }, it.optString("n").ifEmpty { null }) } }

    fun put(video: String?, subs: List<Sub>) {
        if (video.isNullOrEmpty() || subs.isEmpty()) return
        val now = System.currentTimeMillis()
        val list = subs.distinctBy { it.url }.take(MAX_PER_VIDEO)
        map[video] = E(now, list)
        val over = map.entries.sortedByDescending { it.value.at }.filterIndexed { i, e -> i >= KEEP || now - e.value.at > TTL_MS }.map { it.key }
        over.forEach { map.remove(it) }
        val p = prefs ?: return
        runCatching {
            val a = JSONArray()
            list.forEach { a.put(JSONObject().put("u", it.url).put("l", it.lang.orEmpty()).put("n", it.label.orEmpty())) }
            val e = p.edit().putString(video, JSONObject().put("t", now).put("s", a).toString())
            p.all.keys.filter { it != video && !map.containsKey(it) }.forEach { e.remove(it) }
            e.apply()
        }
    }

    fun of(video: String): List<Sub> = map[video]?.subs.orEmpty()

    /** Los de los enlaces directos del play de la API (`sideSubs` de la elegida y de cada opción de la carrera). */
    fun notePlay(r: JSONObject) {
        fun one(o: JSONObject?) { o?.optJSONArray("sideSubs")?.let { put(o.optString("url"), fromJson(it, null)) } }
        one(r)
        r.optJSONArray("race")?.let { a -> for (i in 0 until a.length()) one(a.optJSONObject(i)) }
    }

    // ---------- leerlos de una página o un JSON ----------
    private val OBJ = Regex("""\{[^{}]{4,1500}\}""")
    private val FILE = Regex("""["']?\b(?:file|src|url|link)["']?\s*:\s*["']([^"']+)["']""")
    private val LABEL = Regex("""["']?\b(?:label|name|title)["']?\s*:\s*["']([^"']*)["']""")
    private val LANG = Regex("""["']?\b(?:srclang|language|lang|code)["']?\s*:\s*["']([^"']*)["']""")
    private val KIND = Regex("""["']?\bkind["']?\s*:\s*["']([^"']*)["']""")
    private val TRACK_TAG = Regex("""<track\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val EXT = Regex("""\.(vtt|srt|ass|ssa|ttml|dfxp)(?:$|[?#])""", RegexOption.IGNORE_CASE)
    // Lo que se parece pero no lo es: el «Upload captions» vacío y las miniaturas de la barra
    private val NOT_SUB = Regex("""/empty\.(?:srt|vtt)|_sli\.vtt|_search\.vtt|get_slides|thumb|sprite|storyboard|preview|chapter""", RegexOption.IGNORE_CASE)
    private val KEY = Regex("""subt|caption|\btracks?\b|texttrack""", RegexOption.IGNORE_CASE)
    private val TAIL = Regex("""_([a-z]{2,3})(?:_?\d+)?\.(?:vtt|srt|ass|ssa)(?:$|[?#])""")

    fun isSubUrl(u: String) = EXT.containsMatchIn(u) && !NOT_SUB.containsMatchIn(u)

    private fun abs(base: String?, u: String): String? = runCatching {
        val s = u.trim()
        if (s.startsWith("http")) s else if (base == null) null else URL(URL(base), s).toString()
    }.getOrNull()

    private fun make(base: String?, url: String, lang: String?, label: String?): Sub? {
        val u = abs(base, url)?.takeIf { it.startsWith("http") && !NOT_SUB.containsMatchIn(it) } ?: return null
        val l = langCode(lang) ?: langCode(label) ?: TAIL.find(u)?.groupValues?.get(1)?.let { langCode(it) }
        return Sub(u, l, label?.trim()?.ifEmpty { null } ?: lang?.trim()?.ifEmpty { null })
    }

    /** Los subtítulos de una página ya bajada (y de su script empaquetado, decodificado como texto). */
    fun inPage(html: String, base: String?): List<Sub> {
        val text = (html + "\n" + runCatching { Dropload.unpack(html) }.getOrDefault("")).replace("\\/", "/").replace("\\'", "'").replace("\\\"", "\"")
        if (!text.contains("track", true) && !EXT.containsMatchIn(text) && !text.contains("captions")) return emptyList()
        val out = ArrayList<Sub>()
        for (m in OBJ.findAll(text)) {
            val o = m.value
            val kind = KIND.find(o)?.groupValues?.get(1)?.lowercase()
            if (kind != null && kind !in setOf("captions", "subtitles", "")) continue
            val f = FILE.find(o)?.groupValues?.get(1) ?: continue
            if (kind.isNullOrEmpty() && !EXT.containsMatchIn(f)) continue
            make(base, f, LANG.find(o)?.groupValues?.get(1), LABEL.find(o)?.groupValues?.get(1))?.let { out += it }
        }
        for (m in TRACK_TAG.findAll(text)) {
            fun at(k: String) = Regex("""\b$k\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(m.value)?.groupValues?.get(1)
            val kind = at("kind")?.lowercase()
            if (kind != null && kind != "captions" && kind != "subtitles") continue
            at("src")?.let { s -> make(base, s, at("srclang"), at("label")) }?.let { out += it }
        }
        // Mixdrop: uno solo, suelto
        Regex("""MDCore\.remotesub\s*=\s*"([^"]+)"""").find(text)?.let { r -> make(base, r.groupValues[1].let { if (it.startsWith("//")) "https:$it" else it }, null, null)?.let { out += it } }
        return out.distinctBy { it.url }
    }

    /** Los subtítulos dentro de un JSON (listas u objetos bajo «subtitles», «captions», «tracks»… o direcciones .vtt/.srt). */
    fun fromJson(node: Any?, base: String?): List<Sub> {
        val out = ArrayList<Sub>()
        fun str(o: JSONObject, vararg k: String) = k.firstNotNullOfOrNull { (o.opt(it) as? String)?.ifEmpty { null } }
        fun walk(n: Any?, key: String, hinted: Boolean, depth: Int) {
            if (depth > 12) return
            when (n) {
                is JSONArray -> for (i in 0 until n.length()) walk(n.opt(i), key, hinted, depth + 1)
                is JSONObject -> {
                    val u = str(n, "file", "url", "src", "link")
                    val kind = str(n, "kind")?.lowercase()
                    if (u != null && (kind == null || kind == "captions" || kind == "subtitles") && (hinted || EXT.containsMatchIn(u))) {
                        make(base, u, str(n, "lang", "language", "srclang", "code"), str(n, "label", "name", "title", "display", "languageName"))?.let { out += it }
                        return
                    }
                    for (k in n.keys()) walk(n.opt(k), k, hinted || KEY.containsMatchIn(k), depth + 1)
                }
                is String -> if (EXT.containsMatchIn(n) && !n.contains('\n')) make(base, n, key.takeIf { hinted }, null)?.let { out += it }
            }
        }
        walk(node, "", node is JSONArray, 0)
        return out.distinctBy { it.url }
    }

    fun fromJsonText(text: String, base: String?): List<Sub> =
        runCatching { fromJson(org.json.JSONTokener(text).nextValue(), base) }.getOrDefault(emptyList())

    // Nombre o código de idioma → código corto («Spanish», «spa», «es-419»…)
    private val NAMES = listOf(
        "es-419" to "latin|latam|es-419|es-mx|es-la", "es-ES" to "castell|castilian|european spanish|españa|es-es|spain",
        "es" to "spa|es|esp|spanish|español|espanol|spanish.*", "en" to "eng|en|english|ingl[eé]s|english.*", "pt-BR" to "pob|pt-br|brazil.*|portugu.*brazil.*|portugu.*bra.*", "pt" to "por|pt|portugu.*",
        "fr" to "fre|fra|fr|french|franc[eé]s|français", "it" to "ita|it|italian|italiano", "de" to "ger|deu|de|german|alem[aá]n|deutsch", "ja" to "jpn|ja|jp|japanese|japon[eé]s",
        "ko" to "kor|ko|korean|coreano", "zh" to "chi|zho|zh|chinese|chino", "ru" to "rus|ru|russian|ruso", "ar" to "ara|ar|arabic|[aá]rabe", "tr" to "tur|tr|turkish|turco",
        "nl" to "dut|nld|nl|dutch|neerland[eé]s", "pl" to "pol|pl|polish|polaco", "sv" to "swe|sv|swedish|sueco", "da" to "dan|da|danish|dan[eé]s", "fi" to "fin|fi|finnish|fin[eé]s",
        "no" to "nor|nob|no|nb|norwegian|noruego", "cs" to "cze|ces|cs|czech|checo", "el" to "gre|ell|el|greek|griego", "he" to "heb|he|iw|hebrew|hebreo", "hi" to "hin|hi|hindi",
        "hu" to "hun|hu|hungarian|h[uú]ngaro", "id" to "ind|id|indonesian|indonesio", "ms" to "may|msa|ms|malay|malayo", "ro" to "rum|ron|ro|romanian|rumano", "th" to "tha|th|thai|tailand[eé]s",
        "uk" to "ukr|uk|ukrainian|ucraniano", "vi" to "vie|vi|vietnamese|vietnamita", "bg" to "bul|bg|bulgarian|b[uú]lgaro", "hr" to "hrv|hr|croatian|croata", "sr" to "srp|sr|serbian|serbio",
        "sk" to "slo|slk|sk|slovak|eslovaco", "sl" to "slv|sl|slovenian|esloveno", "ca" to "cat|ca|catalan|catal[aá]n", "gl" to "glg|gl|galician|gallego", "eu" to "baq|eus|eu|basque|vasco|euskera", "tl" to "fil|tl|filipino|tagalog",
    ).map { (c, rx) -> c to Regex(if (c == "es-419" || c == "es-ES") "(?:$rx)" else "^(?:$rx)$", RegexOption.IGNORE_CASE) }

    internal fun langCode(s: String?): String? {
        val t = s?.trim()?.replace(Regex("""\s*[\[(].*?[\])]|\s*\d+$"""), "")?.ifEmpty { null } ?: return null
        // «English (Latin…)» no existe: lo latino solo cuenta si no dice otro idioma
        return NAMES.firstOrNull { (c, rx) -> rx.containsMatchIn(if (c.startsWith("es-")) s else t) }?.first
            ?: t.takeIf { Regex("^[a-z]{2,3}(-[A-Za-z0-9]{2,8})?$").matches(it) }
    }

    // ---------- el reproductor ----------
    @OptIn(UnstableApi::class)
    fun configs(video: String): List<MediaItem.SubtitleConfiguration> = of(video).mapIndexed { i, s ->
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
            .setMimeType(if (Regex("""\.(ass|ssa)(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(s.url)) MimeTypes.TEXT_SSA
                else if (Regex("""\.(ttml|dfxp)(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(s.url)) MimeTypes.APPLICATION_TTML else MimeTypes.TEXT_VTT)
            .setLanguage(s.lang).setLabel(s.label).setId("side$i").build()
    }

    /** VTT o SRT, en cualquier codificación → VTT en UTF-8. */
    internal fun toVtt(raw: ByteArray): ByteArray {
        val dec = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        val utf16 = raw.size > 1 && ((raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte()) || (raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()))
        val text = (if (utf16) String(raw, Charsets.UTF_16) else runCatching { dec.decode(java.nio.ByteBuffer.wrap(raw)).toString() }
            .getOrElse { String(raw, charset("windows-1252")) }).removePrefix("\uFEFF")
        if (text.trimStart().startsWith("WEBVTT")) return text.trimStart().toByteArray()
        if (!text.contains("-->")) return EMPTY // una página de error u otra cosa
        return ("WEBVTT\n\n" + text.replace("\r\n", "\n").replace('\r', '\n').replace(SRT_TIME, "$1.$2")).toByteArray()
    }
    private val SRT_TIME = Regex("""(\d{1,2}:\d{2}),(\d{3})""")
    private val EMPTY = "WEBVTT\n\n".toByteArray()

    /** Los subtítulos aparte de [video] se bajan por [http] (enteros, se pasan a VTT y si fallan quedan vacíos); el resto, por [up]. */
    @OptIn(UnstableApi::class)
    fun wrap(up: DataSource.Factory, http: DataSource.Factory, video: String): DataSource.Factory {
        val mine = of(video).map { it.url }.toSet()
        return if (mine.isEmpty()) up else DataSource.Factory { Src(up.createDataSource(), http, mine) }
    }

    @OptIn(UnstableApi::class)
    private class Src(val up: DataSource, val http: DataSource.Factory, val mine: Set<String>) : DataSource {
        private var mem: ByteArray? = null
        private var pos = 0
        private var end = 0
        private var uri: Uri? = null
        override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
        override fun open(spec: DataSpec): Long {
            mem = null
            val u = spec.uri.toString()
            if (u !in mine) return up.open(spec)
            uri = spec.uri
            val raw = runCatching {
                val d = http.createDataSource()
                try {
                    d.open(DataSpec.Builder().setUri(spec.uri).setFlags(DataSpec.FLAG_ALLOW_GZIP).build())
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (out.size() < MAX_BYTES) { val n = d.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
                    out.toByteArray()
                } finally { d.close() }
            }.getOrNull()
            val styled = Regex("""\.(ass|ssa|ttml|dfxp)(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(u)
            val b = if (raw == null) (if (styled) ByteArray(0) else EMPTY) else if (styled) raw else toVtt(raw)
            mem = b
            pos = spec.position.coerceIn(0L, b.size.toLong()).toInt()
            end = if (spec.length == C.LENGTH_UNSET.toLong()) b.size else minOf(b.size.toLong(), pos + spec.length).toInt()
            return (end - pos).toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val m = mem ?: return up.read(buffer, offset, length)
            if (length == 0) return 0
            if (pos >= end) return C.RESULT_END_OF_INPUT
            val n = minOf(length, end - pos)
            System.arraycopy(m, pos, buffer, offset, n)
            pos += n
            return n
        }
        override fun getUri(): Uri? = if (mem != null) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (mem != null) emptyMap() else up.responseHeaders
        override fun close() { if (mem != null) mem = null else up.close() }
    }
}
