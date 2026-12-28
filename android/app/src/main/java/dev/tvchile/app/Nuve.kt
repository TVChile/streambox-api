package dev.tvchile.app

import android.content.SharedPreferences
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Nuve+ desde la casa (pedido del usuario, 02-11): a Nuve+ solo se le pide algo al tocar Reproducir, y desde este
// equipo (la IP de la casa), nunca desde los servidores de la API. Una petición por play, una cuenta a la vez.
// Cuidado de las cuentas (REGLA 4 de AGENTS.md, pedido del usuario 04-11: le deshabilitaron las anteriores):
// - Una cuenta que avisa límite descansa aquí (2 h, doblando hasta 24 h; si rechaza la cuenta, 24 h) y no se le pide
//   nada mientras tanto. Se avisa a la API (POST /v1/nuve report) para que tampoco la mande a otros equipos.
// - El video ya sacado se reutiliza 2 h para el mismo título (volver a abrirlo no es otra reproducción).
// - Mismo agente (User-Agent) para la lista, la redirección y el video, y el video por UNA conexión (sin trozos en
//   paralelo ni por adelantado): como un reproductor normal.
// 1. La lista de enlaces del título: {base}/stream/{type}/{id}.json (como Stremio).
// 2. Se elige el mejor que el equipo pueda reproducir (calidad, códec), como hacía la API (streams.js: describe/rank).
// 3. Se sigue la redirección de Nuve+ UNA vez (eso cuenta como la reproducción; si avisa límite, se nota aquí) y a
//    ExoPlayer se le pasa la dirección final del video: adelantar o retroceder no vuelve a pasar por Nuve+.
object Nuve {
    class NotFound(message: String) : Exception(message)
    class Limited(message: String) : Exception(message)

    data class Device(val maxq: Int, val hevc: Boolean, val av1: Boolean, val dv: Boolean, val uhdHevc: Boolean)
    data class Video(val url: String, val headers: Map<String, String>, val hls: Boolean)

    const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val LIMIT_HEADER = Regex("^x-(?!ratelimit)[\\w-]*(limit|quota|blocked)", RegexOption.IGNORE_CASE)
    private val DECOY_PATH = Regex("/(notice|notices|limit|limited|quota|blocked|banned|denied|error|errors|captcha|warning|aviso)(/|\\.|$)", RegexOption.IGNORE_CASE)

    // 1.9.287 (optimización extrema): expresiones armadas UNA vez (antes se armaban de nuevo en cada llamada)
    private val Q2160 = Regex("2160p|\\b4k\\b|uhd", RegexOption.IGNORE_CASE)
    private val Q1440 = Regex("1440p|\\b2k\\b", RegexOption.IGNORE_CASE)
    private val Q1080 = Regex("1080p|full ?hd|fhd", RegexOption.IGNORE_CASE)
    private val Q720 = Regex("720p|\\bhd\\b", RegexOption.IGNORE_CASE)
    private val Q480 = Regex("480p|\\bsd\\b", RegexOption.IGNORE_CASE)
    // 02-12 (foto del usuario: «Acceso gratuito en pausa… hazte Supporter»): Nuve+ apagó el acceso gratuito y entrega
    // un aviso en vez del video. Esos enlaces nunca se reproducen: la cuenta descansa y se pasa a otra fuente
    private val PAUSED_TEXT = Regex("acceso gratuito|gratuito en pausa|free access|access (is )?paused", RegexOption.IGNORE_CASE)
    // En la dirección (no en el nombre: un enlace «Supporter» de una cuenta pagada es bueno)
    private val PAUSED_URL = Regex("supporter|free-?access|paused", RegexOption.IGNORE_CASE)
    private fun quality(t: String) = when {
        Q2160.containsMatchIn(t) -> 2160
        Q1440.containsMatchIn(t) -> 1440
        Q1080.containsMatchIn(t) -> 1080
        Q720.containsMatchIn(t) -> 720
        Q480.containsMatchIn(t) -> 480
        else -> 0
    }

    private class Cand(val url: String, val headers: Map<String, String>, val q: Int, val score: Int, val subs: List<SideSubs.Sub> = emptyList())

    class Rejected(message: String) : Exception(message)

    // ---------- Descanso de las cuentas (en el equipo) ----------
    private const val REUSE_MS = 2 * 3600_000L
    private const val LIMIT_PAUSE_MS = 2 * 3600_000L
    private const val MAX_PAUSE_MS = 24 * 3600_000L
    private class Cached(val video: Video, val at: Long)
    private val cache = HashMap<String, Cached>()

    // ---------- Enlaces que este equipo no puede mostrar (21-11) ----------
    // El usuario: «Hermanos de Sangre no la reproduce en Nuve+, yo la quiero ver ahí pero salta a otro servidor». Su
    // enlace venía en AV1 (sin decirlo en el nombre) y el decodificador de la casa (SDMC DECO ENTEL) no lee AV1: sonaba
    // sin imagen. Ahora la lista de Nuve+ del título queda en memoria y, si el enlace elegido no se puede mostrar, se usa
    // OTRO de la misma lista (1 redirección más a Nuve+, como una persona que elige otra calidad; la lista no se vuelve a
    // pedir). El enlace malo queda anotado en el equipo 30 días (prefs `nuvebad`) y no se vuelve a elegir
    private class Pick(val cands: List<Cand>, var chosen: String)
    private val picks = HashMap<String, Pick>()
    private const val BAD_MS = 30L * 24 * 3600_000L
    @Volatile private var badPrefs: SharedPreferences? = null
    fun init(prefs: SharedPreferences) { badPrefs = prefs }
    private fun bad(url: String) = badPrefs?.getLong("bad:" + url.hashCode(), 0L)?.let { System.currentTimeMillis() - it < BAD_MS } == true

    /** El enlace de Nuve+ que se eligió para este título no se puede ver en este equipo: no se vuelve a elegir. */
    @Synchronized fun markUnplayable(info: JSONObject) {
        val ck = ck(info)
        picks[ck]?.chosen?.let { u -> badPrefs?.edit()?.putLong("bad:" + u.hashCode(), System.currentTimeMillis())?.apply() }
        cache.remove(ck)
    }

    /** Otro enlace de la MISMA lista de Nuve+ (sin pedirla otra vez), o null si no queda ninguno que probar. */
    fun alternative(info: JSONObject): Video? {
        val ck = ck(info)
        val (next, p) = synchronized(this) {
            val p = picks[ck] ?: return null
            (p.cands.firstOrNull { it.url != p.chosen && !bad(it.url) } ?: return null) to p
        }
        val v = Video(resolve(next.url, next.headers).also { SideSubs.put(it, next.subs) }, next.headers, next.url.contains(".m3u8"))
        synchronized(this) { p.chosen = next.url; cache[ck] = Cached(v, System.currentTimeMillis()) }
        return v
    }

    private fun key(base: String) = "nuve:" + base.hashCode().toString(16)

    // ¿La cuenta está descansando? (no se le pide nada)
    fun paused(prefs: SharedPreferences, base: String) = prefs.getLong(key(base.trimEnd('/')) + ":until", 0) > System.currentTimeMillis()

    // Límite: 2 h, 4 h, 8 h… hasta 24 h si se repite. Rechazo de la cuenta: 24 h de una vez
    fun pause(prefs: SharedPreferences, base: String, rejected: Boolean) {
        val k = key(base.trimEnd('/'))
        val last = prefs.getLong("$k:ms", 0)
        val ms = if (rejected) MAX_PAUSE_MS else if (last <= 0) LIMIT_PAUSE_MS else (last * 2).coerceAtMost(MAX_PAUSE_MS)
        prefs.edit().putLong("$k:until", System.currentTimeMillis() + ms).putLong("$k:ms", ms).apply()
    }

    // Reprodujo bien: el próximo límite vuelve a empezar en 2 h
    fun recovered(prefs: SharedPreferences, base: String) {
        val k = key(base.trimEnd('/'))
        if (prefs.contains("$k:ms")) prefs.edit().remove("$k:ms").apply()
    }

    // El video guardado falló (venció o se cortó): la próxima vez se pide de nuevo
    @Synchronized fun forget() = cache.clear()

    // ¿El video de este título está guardado (no hará falta pedírselo a Nuve+)?
    @Synchronized fun cached(info: JSONObject): Boolean {
        val c = cache[ck(info)] ?: return false
        return System.currentTimeMillis() - c.at < REUSE_MS
    }

    private fun ck(info: JSONObject) = info.getString("base").trimEnd('/') + "|" + info.getString("type") + "|" + info.getString("id")
    private fun ck(base: String, type: String, encId: String) = base + "|" + type + "|" + java.net.URLDecoder.decode(encId, "UTF-8")

    // info = el `nuve` del play: { base, type, slot, next, id }
    fun video(info: JSONObject, d: Device): Video {
        val base = info.getString("base").trimEnd('/')
        val type = info.getString("type")
        val id = URLEncoder.encode(info.getString("id"), "UTF-8").replace("%3A", ":")
        val ck = ck(info)
        synchronized(this) {
            cache[ck]?.takeIf { System.currentTimeMillis() - it.at < REUSE_MS }?.let { return it.video }
        }
        val v = fetch(base, type, id, d)
        synchronized(this) { cache[ck] = Cached(v, System.currentTimeMillis()) }
        return v
    }

    private fun fetch(base: String, type: String, id: String, d: Device): Video {
        val (code, body) = get("$base/stream/$type/$id.json")
        if (code == 401 || code == 403) throw Rejected("Nuve+ rechazó la cuenta (HTTP $code)")
        if (code == 429) throw Limited("Nuve+: demasiadas peticiones")
        if (code != 200) throw IOException("Nuve+ HTTP $code")
        val streams = JSONObject(body).optJSONArray("streams") ?: throw NotFound("Nuve+ no lo tiene")
        val cands = mutableListOf<Cand>()
        var paused = 0
        for (i in 0 until streams.length()) {
            val s = streams.optJSONObject(i) ?: continue
            val url = s.optString("url")
            if (!url.startsWith("http")) continue
            val t = "${s.optString("name")} ${s.optString("title")} ${s.optString("description")}"
            if (PAUSED_TEXT.containsMatchIn(t) || PAUSED_URL.containsMatchIn(url)) { paused++; continue }
            val q = quality(t)
            val hevc = Regex("\\b(h\\.?265|hevc|x265)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)
            val av1 = Regex("\\bav1\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)
            val dv = Regex("dolby ?vision|\\bdv\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)
            // Lo que el equipo no decodifica, al final (no se descarta: mejor algo que nada)
            val plays = !(hevc && !d.hevc) && !(av1 && !d.av1) && !(dv && !d.dv)
            val limit = if (q > 1080 && (!hevc || d.uhdHevc)) d.maxq.coerceAtLeast(1080) else 1080
            val fits = q <= limit
            val score = (if (bad(url)) -1_000_000 else 0) + (if (plays) 100_000 else 0) + (if (fits) 10_000 else 0) + q
            val headers = mutableMapOf<String, String>()
            s.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders")?.optJSONObject("request")?.let { h ->
                h.keys().forEach { k -> headers[k] = h.getString(k) }
            }
            // 28-12: sus subtítulos aparte vienen en la misma lista (0 pedidos más a la cuenta)
            cands += Cand(url, headers, q, score, s.optJSONArray("subtitles")?.let { SideSubs.fromJson(it, base) }.orEmpty())
        }
        if (cands.isEmpty() && paused > 0) throw Rejected("Nuve+: acceso gratuito en pausa")
        if (cands.isEmpty()) throw NotFound("Nuve+ no lo tiene")
        val sorted = cands.sortedByDescending { it.score }
        val best = sorted.first()
        synchronized(this) { picks[ck(base, type, id)] = Pick(sorted, best.url) }
        return Video(resolve(best.url, best.headers).also { SideSubs.put(it, best.subs) }, best.headers, best.url.contains(".m3u8"))
    }

    // Sigue las redirecciones a mano hasta salir del servidor de Nuve+ (como la API: health.js, modo "quick"). Pide 1
    // byte: no baja video. Si Nuve+ avisa límite (cabecera x-…-limit o página de aviso), Limited.
    private fun resolve(start: String, headers: Map<String, String>): String {
        val host = URL(start).host
        var url = start
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Range", "bytes=0-0")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            try {
                val code = c.responseCode
                if (c.headerFields.keys.any { it != null && LIMIT_HEADER.containsMatchIn(it) }) throw Limited("Nuve+ avisa límite de reproducciones")
                if (code == 429) throw Limited("Nuve+: demasiadas peticiones")
                val loc = c.getHeaderField("Location")
                if (code in 300..399 && loc != null) {
                    val next = URL(URL(url), loc)
                    if (PAUSED_URL.containsMatchIn(next.toString()) || (!next.host.equals(host, true) && next.host.endsWith("nuvehub.app", true))) throw Rejected("Nuve+: acceso gratuito en pausa")
                    if (DECOY_PATH.containsMatchIn(next.path)) throw Limited("Nuve+ redirige a un aviso")
                    if (!next.host.equals(host, true)) return next.toString() // salió de Nuve+: ese es el video
                    url = next.toString()
                    return@repeat
                }
                if (code == 401 || code == 403) throw Rejected("Nuve+ rechazó la cuenta (HTTP $code)")
                if (code != 200 && code != 206) throw NotFound("Nuve+: el enlace no responde (HTTP $code)")
                // 02-12 (WALL·E en el celular mostró «Acceso gratuito en pausa»): el aviso lo entrega el propio servidor de
                // Nuve+ (plus.nuvehub.app, 131 KB) sin redirigir a su CDN de videos. Un video de Nuve+ siempre sale de
                // su CDN; y una película nunca pesa menos de 20 MB
                if (URL(url).host.endsWith("nuvehub.app", true)) throw Rejected("Nuve+: acceso gratuito en pausa (aviso en vez del video)")
                val total = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                val ct = c.contentType ?: ""
                if (total != null && total in 1 until 20_000_000L && !ct.contains("mpegurl", true) && !url.contains(".m3u8"))
                    throw Rejected("Nuve+: el enlace es un aviso, no una película (${total / 1024} KB)")
                return url // sin redirección: el video está ahí mismo
            } finally {
                c.disconnect()
            }
        }
        return url
    }

    private fun get(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "application/json")
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            code to body
        } finally {
            c.disconnect()
        }
    }
}
