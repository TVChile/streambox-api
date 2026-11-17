package dev.tvchile.app.tv

import android.content.Context
import dev.tvchile.app.NetMirror
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Búsqueda en vivo (1.9.192, pedido del usuario 17-11: «no se muestra todo el catálogo que sí hay fuentes que
// tienen, ej. VisionQuest» y «optimiza al máximo esas respuestas al buscar»).
// Al escribir, la app pregunta A LA VEZ:
//   • a la API, por partes (stream=1): lo del índice llega en 0,2–0,5 s y lo de la búsqueda completa después;
//   • a GnulaHD, directo desde el equipo (a Cloudflare no le muestra el sitio): su buscador JSON (~250 bytes: título,
//     año, tipo, imagen) y la página de resultados (trae la marca LAT de cada uno); solo se muestra lo que tiene LAT;
//   • a NetMirror (Netflix y Prime): búsqueda + ficha de los primeros (año, tipo, idiomas); solo lo que trae latino.
// Lo que viene de las fuentes se identifica con la API (`/v1/resolve`: nombre, año e imagen → IMDb; cada título UNA
// vez para todos los equipos) y se suma a la lista sin repetir. Cada parte se muestra apenas llega (no se espera a
// la más lenta). Lo ya buscado se recuerda 10 min en el equipo. Al entrar a Búsqueda se abren las conexiones de
// antemano (`preconnect`). A Nuve+ nada (REGLA 4).
object LiveSearch {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    const val GNULA_DEFAULT = "https://ww3.gnulahd.nu"
    private const val CACHE_MS = 10 * 60_000L
    private val CARD = Regex("""<a class="gnrd-card" href="([^"]+)" title="([^"]+)">([\s\S]*?)</a>""")
    private val CARD_YEAR = Regex("""<div class="gnrd-card-metaline">[\s\S]*?<span>((?:19|20)\d\d)</span>""")
    private val CARD_IMG = Regex("""<img[^>]+src="([^"]+)"""")

    private class Cached(val at: Long, val items: List<Api.Item>)
    private val cache = object : LinkedHashMap<String, Cached>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 30
    }
    private val lock = Mutex()

    // Pruebas sin internet (SinRed): las fuentes apuntan a una dirección que no responde
    @Volatile internal var offline = android.os.Build.FINGERPRINT == "robolectric"

    /** La dirección de GnulaHD (la última que mandó la API en un play, si cambió de dominio). */
    fun gnulaBase(ctx: Context) = if (offline) "http://127.0.0.1:9" else ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).getString("gnulaBase", null) ?: GNULA_DEFAULT
    fun rememberGnula(ctx: Context, base: String?) {
        if (base.isNullOrEmpty() || !base.startsWith("https://")) return
        val p = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)
        if (p.getString("gnulaBase", null) != base) p.edit().putString("gnulaBase", base).apply()
    }

    /** Abre de antemano las conexiones con la API y las fuentes (DNS + conexión segura): la 1.ª búsqueda no las espera. */
    fun preconnect(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            runCatching { get("${gnulaBase(app)}/wp-json/gnrd/v1/search?q=", 4000) }
            if (!offline) runCatching { NetMirror.init(app); NetMirror.searchLatino("", 0) }
            runCatching { get(Api.base().trimEnd('/') + "/v1/search?q=&key=" + enc(Api.key()), 4000) }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** Busca y llama a [update] (en el hilo principal) cada vez que llega una parte, con la lista completa hasta ahí. */
    suspend fun search(ctx: Context, q: String, update: (List<Api.Item>, Boolean) -> Unit) {
        val key = q.trim().lowercase()
        lock.withLock { cache[key] }?.takeIf { System.currentTimeMillis() - it.at < CACHE_MS }?.let { update(it.items, true); return }
        val app = ctx.applicationContext
        val apiItems = ArrayList<Api.Item>()
        val sourceItems = ArrayList<Api.Item>()
        val m = Mutex()
        suspend fun emit(done: Boolean) {
            val all = m.withLock {
                val seen = HashSet<String>()
                (apiItems + sourceItems).filter { seen.add(it.id) }
            }
            withContext(Dispatchers.Main) { update(all, done) }
        }
        coroutineScope {
            // La API por partes: cada línea reemplaza lo anterior de la API
            val api = launch(Dispatchers.IO) {
                runCatching {
                    streamApi(q) { list -> launch { m.withLock { apiItems.clear(); apiItems.addAll(list) }; emit(false) } }
                }
            }
            // Las fuentes, directo desde el equipo, y luego identificadas por la API
            val gnula = async(Dispatchers.IO) { withTimeoutOrNull(6000) { runCatching { gnula(gnulaBase(app), q) }.getOrNull() } ?: emptyList() }
            val nm = async(Dispatchers.IO) { withTimeoutOrNull(7000) { runCatching { if (offline) return@runCatching emptyList(); NetMirror.init(app); NetMirror.searchLatino(q).map { Found(it.name, it.year, it.type, null) } }.getOrNull() } ?: emptyList() }
            for (part in listOf(gnula, nm)) launch(Dispatchers.IO) {
                val found = part.await()
                if (found.isEmpty()) return@launch
                val ids = runCatching { resolve(found) }.getOrDefault(emptyList())
                if (ids.isNotEmpty()) { m.withLock { sourceItems.addAll(ids) }; emit(false) }
            }
            api.join()
        }
        emit(true)
        val final = m.withLock { val seen = HashSet<String>(); (apiItems + sourceItems).filter { seen.add(it.id) } }
        lock.withLock { cache[key] = Cached(System.currentTimeMillis(), final) }
    }

    internal data class Found(val name: String, val year: Int?, val type: String?, val img: String?)

    // GnulaHD: el buscador JSON (tipo) y la página de resultados (marca LAT), a la vez
    private suspend fun gnula(base: String, q: String): List<Found> = coroutineScope {
        val json = async(Dispatchers.IO) { runCatching { JSONObject(get("$base/wp-json/gnrd/v1/search?q=${enc(q)}", 5000)).optJSONArray("results") }.getOrNull() }
        val html = async(Dispatchers.IO) { runCatching { get("$base/?s=${enc(q)}", 6000) }.getOrDefault("") }
        val types = HashMap<String, String>()
        json.await()?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { o -> types[o.optString("url")] = if (o.optString("type").startsWith("Serie", true)) "series" else "movie" } }
        cards(html.await(), types).take(8)
    }

    /** Las tarjetas de una página de GnulaHD que tienen audio latino (marca LAT). [types]: dirección → tipo, si se sabe. */
    internal fun cards(html: String, types: Map<String, String> = emptyMap(), type: String? = null): List<Found> =
        CARD.findAll(html).mapNotNull { mm ->
            val (url, title, inner) = mm.destructured
            if (!inner.contains(">LAT<")) return@mapNotNull null // solo lo que tiene audio latino
            val year = CARD_YEAR.find(inner)?.groupValues?.get(1)?.toIntOrNull()
            Found(android.text.Html.fromHtml(title, android.text.Html.FROM_HTML_MODE_LEGACY).toString(), year, type ?: types[url], CARD_IMG.find(inner)?.groupValues?.get(1))
        }.toList()

    internal fun fetch(u: String, timeout: Int = 8000) = get(u, timeout)

    // nombre/año/imagen → título de IMDb (la API lo averigua una vez para todos los equipos)
    internal fun resolve(found: List<Found>): List<Api.Item> {
        val items = JSONArray()
        found.forEach { f -> items.put(JSONObject().put("name", f.name).put("year", f.year ?: 0).put("type", f.type ?: "").put("img", f.img ?: "")) }
        val body = post(Api.base().trimEnd('/') + "/v1/resolve?key=" + enc(Api.key()), JSONObject().put("items", items).toString())
        val res = JSONObject(body).optJSONArray("results") ?: return emptyList()
        return Api.items(JSONArray().apply { for (i in 0 until res.length()) res.optJSONObject(i)?.let { put(it) } })
    }

    // /v1/search?stream=1: una línea JSON por parte (la 1.ª, lo del índice, al instante)
    private fun streamApi(q: String, onPart: (List<Api.Item>) -> Unit) {
        val c = URL(Api.base().trimEnd('/') + "/v1/search?q=${enc(q)}&limit=40&stream=1&key=" + enc(Api.key())).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 12000
        c.setRequestProperty("Accept", "application/x-ndjson")
        if (c.responseCode !in 200..299) { c.inputStream.close(); return }
        c.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                o.optJSONArray("results")?.let { onPart(Api.items(it)) }
            }
        }
    }

    // Sin disconnect(): leído entero, la conexión vuelve a la reserva y la siguiente búsqueda la reusa
    private fun get(u: String, timeout: Int): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "es-419,es;q=0.9")
        val code = c.responseCode
        val s = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw java.io.IOException("HTTP $code")
        return s
    }

    private fun post(u: String, body: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 12000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val s = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw java.io.IOException("HTTP $code")
        return s
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
