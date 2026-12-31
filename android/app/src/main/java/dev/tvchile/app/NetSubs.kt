package dev.tvchile.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Subtítulos en español e inglés para los videos que no los traen (28-12, pedido del usuario). Los da el servicio público de
 * OpenSubtitles para Stremio (sin cuenta ni clave), por IMDb y capítulo; van directo del equipo (0 a la API). Una consulta por
 * título al abrir el panel; los textos, solo al elegir un idioma, y se calzan solos (SubSync). Trae varias copias por idioma:
 * se bajan hasta [MAX] y se usa la que calce.
 */
object NetSubs {
    const val MAX = 10
    private const val BASE = "https://opensubtitles-v3.strem.io/subtitles"
    internal var baseForTests: String? = null
    class Cand(val url: String, val name: String)
    private val lists = ConcurrentHashMap<String, Map<String, List<Cand>>>()
    private val texts = ConcurrentHashMap<String, List<SubSync.Cue>>()

    fun key(path: String, season: Int, episode: Int): String? {
        val id = Regex("tt\\d+").find(path)?.value ?: return null
        return if (path.contains("/series/")) (if (season >= 0 && episode > 0) "series/$id:$season:$episode" else null) else "movie/$id"
    }

    /** Idioma («es», «en») → copias. Bloquea. Null = no respondió (se puede volver a preguntar). */
    fun list(key: String): Map<String, List<Cand>>? {
        lists[key]?.let { return it }
        val t = get("${baseForTests ?: BASE}/$key.json")?.toString(Charsets.UTF_8) ?: return null
        val a = runCatching { JSONObject(t).optJSONArray("subtitles") }.getOrNull() ?: return null
        val out = HashMap<String, ArrayList<Cand>>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val l = when (o.optString("lang")) { "spa", "spl", "ea", "es" -> "es"; "eng", "en" -> "en"; else -> continue }
            val u = o.optString("url"); if (!u.startsWith("http")) continue
            val name = o.optString("subtitleFileName") + " " + o.optString("movieReleaseName")
            if (PART.containsMatchIn(name)) continue // una mitad de la película no sirve
            out.getOrPut(l) { ArrayList() }.let { if (it.size < MAX && it.none { c -> c.url == u }) it += Cand(u, name) }
        }
        if (lists.size > 60) lists.clear()
        lists[key] = out
        return out
    }
    fun known(key: String) = lists[key]
    /** Suma los que la fuente del título trae aparte del video: al pasar a otra copia (el inglés) se siguen ofreciendo, calzados con ella. */
    fun add(key: String, subs: List<SideSubs.Sub>, headers: Map<String, String>) {
        val had = lists[key] ?: return; val out = HashMap(had)
        for (l in listOf("es", "en")) {
            val more = subs.filter { it.lang?.startsWith(l) == true && !FORCED.containsMatchIn(it.label.orEmpty() + it.url) && !STYLED.containsMatchIn(it.url) && had[l].orEmpty().none { c -> c.url == it.url } }.take(3)
            for (s in more) heads[s.url] = headers
            if (more.isNotEmpty()) out[l] = more.map { Cand(it.url, it.label.orEmpty()) } + had[l].orEmpty()
        }
        lists[key] = out
    }
    /** De la fuente del video (su dirección puede vencer: no se comparte con otros equipos). */
    fun lent(url: String) = heads.containsKey(url)
    private val heads = ConcurrentHashMap<String, Map<String, String>>()
    private val FORCED = Regex("forced|forzad", RegexOption.IGNORE_CASE)
    private val STYLED = Regex("""\.(ass|ssa|ttml|dfxp)(?:$|[?#])""", RegexOption.IGNORE_CASE)
    private val PART = Regex("""\b(cd|part|parte|disc)[ ._-]?[1-4]\b""", RegexOption.IGNORE_CASE)

    fun cues(url: String): List<SubSync.Cue>? {
        texts[url]?.let { return it }
        val b = get(url) ?: return null
        if (texts.size > 60) texts.clear()
        return SubSync.parse(String(SideSubs.toVtt(b), Charsets.UTF_8)).also { texts[url] = it }
    }

    /**
     * Los textos en español e inglés de un título, todos a la vez: así se sabe cuál lleva la hora de la película. Al abrir el
     * panel ya se van bajando ([warm]); al elegir, salen al tiro. Los que tardan más de 2,5 s no se esperan. Bloquea.
     */
    fun all(key: String): List<SubSync.Text> {
        val l = list(key) ?: return emptyList()
        val jobs = listOf("es", "en").flatMap { g -> l[g].orEmpty().map { c -> g to c.url } }
        val out = java.util.Collections.synchronizedList(ArrayList<SubSync.Text>()); val left = java.util.concurrent.CountDownLatch(jobs.size)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(10, Bg.factory("subs-textos"))
        for ((g, u) in jobs) pool.execute { try { cues(u)?.takeIf { it.isNotEmpty() }?.let { out += SubSync.Text(g, u, it) } } finally { left.countDown() } }
        pool.shutdown()
        if (!left.await(2500, java.util.concurrent.TimeUnit.MILLISECONDS) && out.isEmpty()) left.await(12, java.util.concurrent.TimeUnit.SECONDS)
        return synchronized(out) { out.toList() }
    }
    private val warming = ConcurrentHashMap<String, java.util.concurrent.FutureTask<List<SubSync.Text>>>()
    /** Lo mismo, una sola vez aunque se pida al abrir el panel y al elegir. */
    fun warm(key: String): List<SubSync.Text> {
        val mine = java.util.concurrent.FutureTask { all(key) }
        val job = warming.putIfAbsent(key, mine) ?: mine.also { it.run(); warming.remove(key) }
        return runCatching { job.get() }.getOrDefault(emptyList())
    }

    private fun get(u: String): ByteArray? = runCatching {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 12000; heads[u]?.forEach { (k, v) -> c.setRequestProperty(k, v) }
        try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() }.takeIf { it.size < 4_000_000 } else null } finally { c.disconnect() }
    }.getOrNull()
}
