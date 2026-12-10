package dev.tvchile.subir

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Dirección y clave de la API (las mismas que la app de TV: se leen del config.js público de la web y se guardan en el
 * equipo). Pedidos a la API: búsqueda de títulos, Telegram (datos de la app y aprobar la entrada) y asignar en Mi fuente.
 */
object Cfg {
    @Volatile var base = ""
    @Volatile var key = ""

    /** Bloquea: llamar fuera del hilo principal. */
    fun ensure(ctx: Context) {
        val p = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (base.isEmpty()) { base = p.getString("base", "") ?: ""; key = p.getString("key", "") ?: "" }
        if (base.isNotEmpty() && key.isNotEmpty()) return
        val js = get(BuildConfig.WEB_URL.trimEnd('/') + "/config.js")
        Regex("API_BASE\\s*=\\s*\"([^\"]*)\"").find(js)?.groupValues?.get(1)?.let { base = it.trimEnd('/') }
        Regex("API_KEY\\s*=\\s*\"([^\"]*)\"").find(js)?.groupValues?.get(1)?.let { key = it }
        if (base.isEmpty()) throw Exception("No se pudo leer la configuración de la web")
        p.edit().putString("base", base).putString("key", key).apply()
    }

    private fun withKey(path: String, extra: String = "") =
        "$base$path?key=${Uri.encode(key)}" + (if (extra.isNotEmpty()) "&$extra" else "")

    fun get(u: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw Exception("la web respondió $code")
            return txt
        } finally { c.disconnect() }
    }

    /** POST a la API con cuerpo JSON (como texto). Lanza el error que diga la API. */
    fun post(path: String, body: JSONObject): JSONObject {
        val c = URL(withKey(path)).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val txt = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            val j = runCatching { JSONObject(txt) }.getOrElse { JSONObject() }
            if (!j.optBoolean("ok", c.responseCode in 200..299)) throw Exception(j.optString("error").ifEmpty { "la API respondió ${c.responseCode}" })
            return j
        } finally { c.disconnect() }
    }

    class Title(val type: String, val id: String, val title: String, val year: Int?, val poster: String?)

    private val IMDB = Regex("(?i)\\btt\\d{5,10}\\b")

    /**
     * Si lo escrito es un id de IMDb (o un enlace de imdb.com), se busca directo en Cinemeta (público, 0 peticiones a
     * la API): primero como serie (con capítulos) y si no como película (Cinemeta responde
     * a cualquier id como película, así que al revés confundiría las series). El buscador de la API busca por nombre y no encuentra ids.
     */
    private fun byImdb(id: String): List<Title> {
        for (type in listOf("series", "movie")) {
            val m = runCatching { JSONObject(get("https://v3-cinemeta.strem.io/meta/$type/$id.json")).optJSONObject("meta") }.getOrNull() ?: continue
            val name = m.optString("name")
            if (name.isEmpty() || (type == "series" && (m.optJSONArray("videos")?.length() ?: 0) == 0)) continue
            val year = Regex("\\d{4}").find(m.optString("releaseInfo").ifEmpty { m.optString("year") })?.value?.toIntOrNull()
            return listOf(Title(type, id, name, year, m.optString("poster").ifEmpty { null }))
        }
        return emptyList()
    }

    private val VA = Regex("(?i)\\bva-(movie|tv|anime|novel|wwe)-\\d+\\b")

    /** Código de videoapi.la (va-movie-1824935): su ficha en la API (1 petición) */
    private fun byVa(id: String): List<Title> {
        val type = if (id.startsWith("va-movie-") || id.startsWith("va-wwe-")) "movie" else "series"
        val o = runCatching { JSONObject(get(withKey(if (type == "movie") "/v1/movies/$id" else "/v1/series/$id"))) }.getOrNull() ?: return emptyList()
        val name = o.optString("title").ifEmpty { return emptyList() }
        return listOf(Title(type, id, name, o.optInt("year").takeIf { it > 0 }, o.optString("poster").ifEmpty { null }))
    }

    fun search(q: String): List<Title> {
        IMDB.find(q)?.let { return byImdb(it.value.lowercase()) }
        VA.find(q)?.let { return byVa(it.value.lowercase()) }
        val j = JSONObject(get(withKey("/v1/search", "q=${Uri.encode(q)}&limit=20")))
        val a = j.optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            // También los de videoapi.la sin IMDb (va-movie-…): Mi fuente los acepta desde el 10-12
            if (!id.startsWith("tt") && !id.startsWith("va-")) return@mapNotNull null
            Title(o.optString("type").ifEmpty { "movie" }, id, o.optString("title"), o.optInt("year").takeIf { it > 0 }, o.optString("poster").ifEmpty { null })
        }
    }
}
