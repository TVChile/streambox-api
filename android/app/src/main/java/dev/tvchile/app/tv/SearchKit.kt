package dev.tvchile.app.tv

import android.content.Context
import org.json.JSONArray

// Piezas del buscador nuevo (1.9.242, pedido del usuario 21-11: «mejora a full el buscador, mejor que Netflix,
// Disney…»), compartidas por la TV y el celular. Todo sale del equipo: 0 peticiones.
//  • Búsquedas recientes: lo que se buscó y terminó abriendo un título (hasta 8, en el equipo).
//  • Resultados al instante: mientras llega la respuesta de la API, lo que ya está en el equipo (inicio guardado,
//    «Continuar viendo», «Mi lista») y se parece a lo escrito aparece en la primera letra.
//  • Categorías para explorar sin escribir (la API entiende el género: «acción» trae las películas de acción).
//  • Sugerencias de texto: los nombres de los primeros resultados, para completar con un toque.
object SearchKit {
    private const val MAX_RECENT = 8

    data class Category(val label: String, val query: String)

    /** Categorías para explorar (la API las busca como género, país o tema). */
    val CATEGORIES = listOf(
        Category("Acción", "acción"), Category("Comedia", "comedia"), Category("Terror", "terror"),
        Category("Animación", "animación"), Category("Anime", "anime"), Category("Romance", "romance"),
        Category("Suspenso", "suspenso"), Category("Ciencia ficción", "ciencia ficción"), Category("Aventura", "aventura"),
        Category("Drama", "drama"), Category("Infantiles", "infantil"), Category("Documentales", "documental"),
        Category("Navidad", "navidad"), Category("Doramas", "doramas"), Category("Series turcas", "series turcas"),
        Category("Telenovelas", "telenovelas"), Category("Marvel", "marvel"), Category("Disney", "disney"),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("search", Context.MODE_PRIVATE)

    fun recent(ctx: Context): List<String> = runCatching {
        val a = JSONArray(prefs(ctx).getString("recent${Family.suffix(ctx)}", "[]"))
        (0 until a.length()).map { a.getString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    /** Se guarda al abrir un resultado (lo que de verdad se buscó), lo último primero y sin repetir. */
    fun remember(ctx: Context, q: String) {
        val t = q.trim().replace(Regex("\\s+"), " ")
        if (t.length < 2) return
        val key = LiveSearch.norm(t)
        val list = listOf(t) + recent(ctx).filter { LiveSearch.norm(it) != key }
        prefs(ctx).edit().putString("recent${Family.suffix(ctx)}", JSONArray(list.take(MAX_RECENT)).toString()).apply()
        Family.event(ctx, org.json.JSONObject().put("t", "q").put("q", t)) // 14-12: lo buscado cuenta para el algoritmo del perfil
    }

    fun forget(ctx: Context, q: String) {
        val key = LiveSearch.norm(q)
        prefs(ctx).edit().putString("recent${Family.suffix(ctx)}", JSONArray(recent(ctx).filter { LiveSearch.norm(it) != key }).toString()).apply()
    }

    fun clearRecent(ctx: Context) = prefs(ctx).edit().remove("recent${Family.suffix(ctx)}").apply()

    /** ¿El nombre se parece a lo escrito? Cada palabra escrita es el comienzo de una palabra del nombre (la última puede ir a medias). */
    internal fun matches(name: String, q: String): Boolean {
        val words = LiveSearch.norm(q).split(" ").filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val n = LiveSearch.norm(name).split(" ")
        val joined = n.joinToString("")
        return words.all { w -> n.any { it.startsWith(w) } } || (words.size == 1 && words[0].length >= 4 && joined.contains(words[0]))
    }

    /** Lo que ya está en el equipo y se parece a lo escrito, lo más parecido primero (máx. [max]). */
    suspend fun local(ctx: Context, q: String, max: Int = 24): List<Api.Item> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { localNow(ctx, q, max) }

    private suspend fun localNow(ctx: Context, q: String, max: Int): List<Api.Item> {
        if (LiveSearch.norm(q).length < 2) return emptyList()
        val pool = LinkedHashMap<String, Api.Item>()
        runCatching {
            ContinueWatching.load(ctx).forEach { o ->
                val id = o.optString("id"); if (id.isNotEmpty() && id !in pool)
                    pool[id] = Api.Item(id, o.optString("type", "movie"), o.optString("title"), null, o.optString("poster").ifEmpty { null })
            }
        }
        runCatching { MyList.load(ctx).forEach { if (it.id !in pool) pool[it.id] = it } }
        Api.homeCached(ctx).orEmpty().forEach { r -> r.items.forEach { if (it.id !in pool) pool[it.id] = it } }
        seen(ctx).forEach { if (it.id !in pool) pool[it.id] = it }
        return pool.values.filter { it.title.isNotBlank() && matches(it.title, q) }
            .withIndex().sortedWith(compareBy({ LiveSearch.score(it.value.title, q) }, { it.index })).map { it.value }.take(max)
    }

    // 1.9.243 (pedido del usuario: «arregla full la rapidez»): lo que trajeron búsquedas anteriores queda en el equipo
    // (hasta 400 títulos, filesDir/search_seen.json) y sale al instante la próxima vez que se escribe algo parecido,
    // aunque se haya cerrado la app. 0 peticiones.
    private const val SEEN_MAX = 400
    private var seenMem: LinkedHashMap<String, Api.Item>? = null
    private fun seenFile(ctx: Context) = java.io.File(ctx.filesDir, "search_seen.json") // formato viejo (hasta la 1.9.276)
    private fun seenBin(ctx: Context) = java.io.File(ctx.filesDir, "search_seen.bin")

    @Synchronized private fun seen(ctx: Context): List<Api.Item> {
        val m = seenMem ?: LinkedHashMap<String, Api.Item>().also { map ->
            // 1.9.277: en binario (BinCache); el .json de versiones anteriores se lee y se convierte una vez
            val bin = seenBin(ctx)
            val fromBin = BinCache.readItems(bin)?.second
            if (fromBin != null) fromBin.forEach { map[it.id] = it }
            else runCatching {
                val a = JSONArray(seenFile(ctx).takeIf { it.exists() }?.readText() ?: "[]")
                for (i in 0 until a.length()) a.optJSONObject(i)?.let { o ->
                    val id = o.optString("id"); if (id.isNotEmpty()) map[id] = Api.Item(id, o.optString("type", "movie"), o.optString("title"),
                        o.optInt("year").takeIf { it > 0 }, o.optString("poster").ifEmpty { null }, o.optBoolean("pe"))
                }
                if (map.isNotEmpty()) { BinCache.writeItems(bin, 0L, map.values.toList()); seenFile(ctx).delete() }
            }
            seenMem = map
        }
        return m.values.toList()
    }

    /** Guarda los resultados de una búsqueda (solo los ya identificados), lo más nuevo al final. */
    fun learn(ctx: Context, items: List<Api.Item>) {
        val fresh = items.filter { !it.id.startsWith("?") && it.title.isNotBlank() }
        if (fresh.isEmpty()) return
        val app = ctx.applicationContext
        dev.tvchile.app.BgThread({
            runCatching {
                synchronized(this) {
                    seen(app)
                    val m = seenMem!!
                    var changed = false
                    fresh.forEach { if (m[it.id] != it) { m.remove(it.id); m[it.id] = it; changed = true } }
                    while (m.size > SEEN_MAX) { m.remove(m.keys.first()); changed = true }
                    if (!changed) return@runCatching
                    BinCache.writeItems(seenBin(app), System.currentTimeMillis(), m.values.toList())
                }
            }
        }, "busquedas").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** Nombres para completar lo escrito: los de los primeros resultados que empiezan como lo escrito, sin repetir. */
    fun completions(items: List<Api.Item>, q: String, max: Int = 6): List<String> {
        val qn = LiveSearch.norm(q)
        if (qn.isEmpty()) return emptyList()
        val seen = HashSet<String>(); val out = ArrayList<String>()
        // Primero los que empiezan igual, después los que tienen las palabras
        val ordered = items.sortedWith(compareBy({ LiveSearch.score(it.title, q) }, { LiveSearch.norm(it.title).length }))
        for (it in ordered) {
            val n = LiveSearch.norm(it.title)
            if (n == qn || n.isEmpty() || !matches(it.title, q)) continue
            if (seen.add(n)) out.add(it.title)
            if (out.size == max) break
        }
        return out
    }
}
