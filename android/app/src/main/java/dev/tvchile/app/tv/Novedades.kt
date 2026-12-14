package dev.tvchile.app.tv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// Novedades del día en el inicio (1.9.192, pedido del usuario 17-11: «no se muestra todo el catálogo que sí hay
// fuentes que tienen»). La portada de GnulaHD trae «Novedades · Películas» y «Novedades · Series», cada una con la
// marca LAT de lo que tiene audio latino. La app la lee desde el equipo (a Cloudflare no le muestra el sitio) como
// mucho 1 vez por hora (~70 KB comprimidos), identifica cada título con la API (`/v1/resolve`, una vez para todos los
// equipos) y suma dos filas al inicio: «Películas recién llegadas» y «Series recién llegadas» (el inicio no nombra fuentes). Se guarda
// en el equipo (filesDir/novedades.json): al abrir sale al instante; desde la 1.9.271 no vence (se renueva cada hora).
object Novedades {
    private const val FILE = "novedades.json" // formato viejo (hasta la 1.9.276)
    private const val BIN = "novedades.bin"
    private const val FRESH_MS = 3600_000L
    private const val KEEP_MS = Long.MAX_VALUE / 4 // 1.9.271: sin vencer (sale al instante; se renueva cada hora)
    private const val PER_ROW = 20
    // 1.9.449 (el usuario: «que no tenga nombres como "Películas nuevas"… se ve muy amateur»): «Películas recién llegadas»
    // y «Series recién llegadas» (también las ya guardadas con el nombre viejo: se nombran al juntarlas, nameOf)
    private val SECTIONS = listOf("Novedades · Películas" to (NEW_MOVIES to "movie"), "Novedades · Series" to (NEW_SERIES to "series"))
    private const val NEW_MOVIES = "Películas recién llegadas"
    private const val NEW_SERIES = "Series recién llegadas"
    private fun nameOf(type: String) = if (type == "series") NEW_SERIES else NEW_MOVIES
    @Volatile private var mem: Pair<Long, List<Api.Row>>? = null

    /** Lo guardado (memoria o equipo), sin pedir nada. */
    fun cached(ctx: Context): List<Api.Row> {
        mem?.let { if (System.currentTimeMillis() - it.first < KEEP_MS) return it.second }
        return local(ctx)?.also { mem = it }?.second.orEmpty()
    }

    // 1.9.277: en binario (BinCache: mismas filas que el inicio; la hora va en el lugar de la huella). Se lee en el hilo de
    // la pantalla al abrir el Catálogo: antes, ~70 títulos en JSON. El .json de versiones anteriores se convierte una vez
    private fun local(ctx: Context): Pair<Long, List<Api.Row>>? = runCatching {
        val bin = java.io.File(ctx.filesDir, BIN)
        BinCache.readHome(bin)?.let { (t, rows) -> return@runCatching (t?.toLongOrNull() ?: 0L) to rows }
        val json = java.io.File(ctx.filesDir, FILE).takeIf { it.exists() } ?: return@runCatching null
        val j = JSONObject(json.readText())
        val out = j.optLong("t") to parse(j.optJSONArray("rows"))
        BinCache.writeHome(bin, out.second, out.first.toString()); json.delete()
        out
    }.getOrNull()

    /** Si lo guardado tiene más de 1 h, se renueva (null si no hacía falta o falló). */
    suspend fun refresh(ctx: Context): List<Api.Row>? = withContext(Dispatchers.IO) {
        val at = mem?.first ?: local(ctx)?.first ?: 0L
        if (System.currentTimeMillis() - at < FRESH_MS) return@withContext null
        val html = runCatching { LiveSearch.fetch(LiveSearch.gnulaBase(ctx) + "/", 10000) }.getOrNull() ?: return@withContext null
        val rows = ArrayList<Api.Row>()
        for ((head, row) in SECTIONS) {
            val start = html.indexOf(">$head<").takeIf { it >= 0 } ?: continue
            val end = html.indexOf("<h2", start + head.length).let { if (it < 0) html.length else it }
            val found = LiveSearch.cards(html.substring(start, end), type = row.second).distinctBy { it.name + it.year }.take(PER_ROW)
            val items = found.chunked(12).flatMap { runCatching { LiveSearch.resolve(it) }.getOrDefault(emptyList()) }.distinctBy { it.id }
            if (items.size >= 3) rows.add(Api.Row(row.first, items, row.second, "novedades~${row.second}"))
        }
        if (rows.isEmpty()) return@withContext null
        val now = System.currentTimeMillis()
        mem = now to rows
        runCatching { BinCache.writeHome(java.io.File(ctx.filesDir, BIN), rows, now.toString()) }
        rows
    }

    /** Las filas del inicio con las novedades después del Top 10 y los estrenos (o al principio), sin repetir filas. */
    fun merge(home: List<Api.Row>, nov: List<Api.Row>): List<Api.Row> {
        if (nov.isEmpty()) return home
        val base = home.filter { !it.id.startsWith("novedades~") }
        // 07-12 (el usuario con foto: «Películas nuevas» con solo 4): la portada de GnulaHD trae pocas que se puedan
        // identificar. Se completan con lo más nuevo del mismo tipo que ya vino en el inicio (primero «Nuevos
        // lanzamientos» y las demás filas, primero los del año en curso —lo lee del reloj: en 2027, los de 2027— y después los del anterior); si igual quedan menos de 12, la fila
        // no se muestra (como las filas cortas de la API). 0 peticiones.
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val fresh = base.sortedBy { if (it.id.startsWith("nuevos~")) 0 else 1 }.flatMap { r -> r.items }
            .filter { (it.year ?: 0) >= year - 1 }.sortedByDescending { it.year ?: 0 } // primero el año en curso (2026, en 2027 los de 2027…)
        val full = nov.mapNotNull { r ->
            val seen = r.items.mapTo(HashSet()) { it.id }
            val extra = fresh.filter { it.type == r.type && seen.add(it.id) }
            val items = (r.items + extra).take(PER_ROW + 10)
            if (items.size >= MIN_ROW) r.copy(title = nameOf(r.type), items = items) else null
        }
        if (full.isEmpty()) return base
        // 1.9.449: como Netflix, después del Top 10 y de los estrenos (antes justo bajo la portada, delante del Top 10)
        val last = base.indexOfLast { Api.isBillboard(it) || it.id.startsWith("top10~") || it.id.startsWith("nuevos~") }
        val at = last + 1
        return base.take(at) + full + base.drop(at)
    }
    private const val MIN_ROW = 12

    private fun parse(a: JSONArray?): List<Api.Row> = (0 until (a?.length() ?: 0)).mapNotNull { i ->
        val o = a!!.optJSONObject(i) ?: return@mapNotNull null
        Api.Row(o.optString("title"), Api.items(o.optJSONArray("items")), o.optString("type"), o.optString("id"))
    }
}
