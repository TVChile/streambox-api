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
import java.util.concurrent.ConcurrentHashMap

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
    private val CARD = Regex("""<a class="gnrd-card(?:\s[^"]*)?" href="([^"]+)" title="([^"]+)">([\s\S]*?)</a>""")
    private val CARD_YEAR = Regex("""<div class="gnrd-card-metaline">[\s\S]*?<span>((?:19|20)\d\d)</span>""")
    private val CARD_IMG = Regex("""<img[^>]+src="([^"]+)"""")

    private class Cached(val at: Long, val items: List<Api.Item>)
    private val cache = object : LinkedHashMap<String, Cached>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 30
    }
    private val lock = Mutex()
    /** 21-11: un título cambió en /mifuente: se olvidan las búsquedas recordadas (traían su nombre o póster viejo). */
    suspend fun forget() = lock.withLock { cache.clear() }

    // Lo que la API corrigió de cada búsqueda («harry poter» → «harry potter»), para avisarlo arriba de los resultados
    private val corrections = ConcurrentHashMap<String, String>()
    /** La corrección de la API para [q] si la hubo y es distinta de lo escrito. */
    fun corrected(q: String): String? = corrections[norm(q)]?.takeIf { norm(it) != norm(q) }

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
        dev.tvchile.app.BgThread {
            runCatching { get("${gnulaBase(app)}/wp-json/gnrd/v1/search?q=", 4000) }
            if (!offline) runCatching { NetMirror.init(app); NetMirror.searchLatino("", 0) }
            runCatching { get(Api.base().trimEnd('/') + "/v1/search?q=&key=" + enc(Api.key()), 4000) }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    // Tope para mostrar los resultados TODOS JUNTOS (1.9.193, pedido del usuario: «primero encuentra un par de títulos
    // y luego carga un montón más; me gustaría que todos se carguen a la vez»). Casi siempre todo llega antes (~1–1,5 s);
    // lo que llegue después del tope queda guardado para la próxima búsqueda igual, sin mover la lista que se ve
    private const val TOTAL_MS = 2500L
    // 02-12 (el usuario con foto: buscó «di maria» y no salió la serie de NetMirror; el registro: «a los 2501 ms faltaba
    // gnula, netmirror»): en el celular NetMirror necesita 2 viajes (buscar + ficha con los idiomas) y a veces pasa del
    // tope. Si la API trajo poco (menos de [WEAK_MIN]) o nada que se parezca de verdad a lo buscado, se espera a las
    // fuentes hasta [EXTRA_MS] más, todo junto igual (sigue saliendo UNA sola vez). Con buenos resultados, como antes
    private const val EXTRA_MS = 5000L
    private const val WEAK_MIN = 6
    private const val SOURCES_GRACE_MS = 350L

    /** 1.9.333: ¿esta búsqueda ya está guardada (sale al instante)? Si no, la pantalla limpia la lista anterior. */
    suspend fun hasFresh(q: String): Boolean = lock.withLock { cache[norm(q)] }?.let { System.currentTimeMillis() - it.at < CACHE_MS } == true
    private val bg = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())

    /** Busca y llama a [update] (en el hilo principal) UNA vez, con todos los resultados juntos. */
    suspend fun search(ctx: Context, q: String, update: (List<Api.Item>, Boolean) -> Unit) {
        val key = norm(q) // 1.9.241: «Élite» y «Elite» son la misma búsqueda (y lo guardado vale para las dos)
        val tS = android.os.SystemClock.elapsedRealtime() // 1.9.253: reporte de tiempos (TimingReport)
        lock.withLock { cache[key] }?.takeIf { System.currentTimeMillis() - it.at < CACHE_MS }?.let {
            update(it.items, true)
            dev.tvchile.app.TimingReport.add(ctx, "busqueda", org.json.JSONObject().put("q", q.take(60)).put("ms", 0).put("primero", 0).put("n", it.items.size).put("origen", "guardada"))
            return
        }
        val app = ctx.applicationContext
        val m = Mutex()
        var apiItems: List<Api.Item> = emptyList()
        val sourceItems = ArrayList<Api.Item>()
        fun merged(): List<Api.Item> {
            val seen = HashSet<String>()
            val names = HashSet<String>() // el mismo título por la API y por una fuente: una sola vez
            // Lo más parecido primero (a igual parecido, el orden de la API y luego el de las fuentes)
            // 1.9.239 (pedido del usuario con foto: «hay 2 películas iguales»): uno de una fuente aún sin identificar no sale
            // si la API ya trajo uno del mismo año (±1) cuyo nombre contiene al otro («Dr. Seuss' The Grinch» = «The Grinch»)
            val api = apiItems
            fun dupOfApi(i: Api.Item) = i.id.startsWith("?") && api.any { a -> looseSame(a, i) }
            // 29-11 (pedido del usuario con foto de «Home Alone»: «sería genial que estuvieran ordenadas»): lo de la API va
            // en SU orden (ya pone la saga junta y por año, con todos sus nombres: «Mi pobre angelito 4» es de «Home
            // Alone»); antes se reordenaba por el nombre que se muestra y la saga quedaba revuelta. Lo que solo trajeron
            // las fuentes va detrás, lo más parecido primero, y al final la saga queda en orden de estreno (`sagaOrder`)
            val fromApi = apiItems.filter { seen.add(it.id) && names.add(norm(it.title) + "|" + (it.year ?: 0)) }
            val extra = sourceItems.filter { seen.add(it.id) && names.add(norm(it.title) + "|" + (it.year ?: 0)) && !dupOfApi(it) }.withIndex()
                .sortedWith(compareBy({ score(it.value.title, q) }, { it.index })).map { it.value }
            // 1.9.449 (como Netflix): los «títulos relacionados» que suma la API (rel) van después de todo lo que calza,
            // también de lo que encontraron las fuentes
            return dedupe(sagaOrder(fromApi.filterNot { it.rel } + extra + fromApi.filter { it.rel }, q))
        }
        // La API por partes (la 1.ª línea en 0,2–0,5 s; la completa reemplaza a la anterior)
        val api = bg.launch { runCatching { streamApi(app, q) { list -> kotlinx.coroutines.runBlocking { m.withLock { apiItems = list } } } } }
        // Las fuentes, directo desde el equipo; solo lo que se parece a lo buscado (GnulaHD busca también en las sinopsis)
        // 1.9.241 (pedido del usuario: «también con Élite o Elite»): a las fuentes se les pregunta SIN tildes (NetMirror
        // distingue «Élite» de «Elite»; sus nombres son los de Netflix y Prime, casi siempre sin tilde)
        val plain = stripAccents(q.trim())
        val gnula = bg.async { runCatching { gnula(app, gnulaBase(app), plain) }.getOrElse { e -> diag(app, "gnula", "«$q»: ${e.javaClass.simpleName} ${e.message}"); emptyList() } }
        val nm = bg.async { runCatching { if (offline) emptyList() else { NetMirror.init(app); NetMirror.searchLatino(plain).map { Found(it.name, it.year, it.type, it.img, en = true) } } }.getOrDefault(emptyList()) }
        // Cada fuente por su cuenta (1.9.194: antes GnulaHD esperaba a NetMirror, que en la TV tarda más, y quedaba fuera)
        val apiSoFar = suspend { m.withLock { apiItems.map { norm(it.title) + it.year }.toSet() } }
        // 1.9.195: lo de las fuentes se muestra APENAS llega, con su nombre y su portada, sin esperar a identificarlo
        // (en la TV eso tardaba y quedaba fuera: no salía VisionQuest). Se identifica de fondo y, si no alcanza, al abrirlo
        val t0 = android.os.SystemClock.elapsedRealtime()
        val parts = listOf("gnula" to gnula, "netmirror" to nm).map { (src, part) ->
            bg.launch {
                val raw = part.await()
                val found = raw.filter { relevant(it.name, q) }.distinctBy { norm(it.name) + it.year }
                val known = apiSoFar()
                val todo = found.filter { norm(it.name) + it.year !in known } // lo que la API ya trajo no se identifica otra vez
                if (todo.isEmpty()) return@launch
                val provisional = todo.map { f -> pendingItem(f) }
                m.withLock { sourceItems.addAll(provisional) }
                // (título, ¿la API respondió?): si la API respondió y no lo identificó, no se puede abrir nunca
                val ids = todo.chunked(12).flatMap { ch -> runCatching { resolveAligned(ch).map { it to true } }.getOrDefault(ch.map { null to false }) }
                m.withLock {
                    provisional.forEachIndexed { i, p ->
                        val (real, answered) = ids.getOrNull(i) ?: (null to false)
                        val at = sourceItems.indexOf(p)
                        if (real != null) {
                            resolvedIds[p.id] = real
                            if (at >= 0) sourceItems[at] = real
                        } else if (answered) {
                            // 16-12 (el usuario con foto: «esos títulos sin carátula no se abren»): antes quedaba en la
                            // lista y al tocarlo decía «No se pudo abrir este título». Ahora no se muestra (REGLA 2)
                            unresolvable.add(p.id)
                            if (at >= 0) sourceItems.removeAt(at)
                        }
                    }
                }
            }
        }
        val all = bg.launch { api.join(); parts.forEach { it.join() } }
        // 21-11 (el usuario: «no me gusta que salgan unos y después otros»): se muestra UNA sola vez, con todo junto (se
        // quitó lo que salía a los 0,9 s, de la 1.9.243). Tope TOTAL_MS; lo que llegue después solo queda guardado.
        // 1.9.333 (el usuario: «la búsqueda es muy lenta»; mediana 1,6 s y muchas en el tope de 2,5 s esperando a
        // NetMirror): si la API ya respondió con buenos resultados (WEAK_MIN o más y alguno que se parece de verdad), a
        // las fuentes se les espera como mucho SOURCES_GRACE_MS más; lo que traigan después queda guardado igual
        withTimeoutOrNull(TOTAL_MS) { api.join() }
        val good = !api.isActive && m.withLock { merged() }.let { l -> l.size >= WEAK_MIN && (key in enough || l.any { score(it.title, q) <= 1 }) }
        if (good) withTimeoutOrNull(SOURCES_GRACE_MS) { all.join() }
        else {
            withTimeoutOrNull((TOTAL_MS - (android.os.SystemClock.elapsedRealtime() - t0)).coerceAtLeast(0)) { all.join() }
            if (all.isActive && !api.isActive) {
                val sofar = m.withLock { merged() }
                if (sofar.size < WEAK_MIN || sofar.none { score(it.title, q) <= 1 }) withTimeoutOrNull(EXTRA_MS) { all.join() }
            }
        }
        // Diagnóstico (solo si algo falló o tardó): se ve en /v1/diag?list=1
        if (all.isActive) diag(app, "busqueda", "«$q»: a los ${android.os.SystemClock.elapsedRealtime() - t0} ms faltaba " +
            listOf("api" to api, "gnula" to parts[0], "netmirror" to parts[1]).filter { it.second.isActive }.joinToString { it.first })
        val list = m.withLock { merged() }
        SearchKit.learn(app, list) // 1.9.243: queda en el equipo para salir al instante la próxima vez
        withContext(Dispatchers.Main) { update(list, true) }
        // 1.9.253: cuánto tardó (lo primero a la vista y todo) y qué parte faltaba al tope
        val doneMs = android.os.SystemClock.elapsedRealtime() - tS
        dev.tvchile.app.TimingReport.add(app, "busqueda", org.json.JSONObject().put("q", q.take(60)).put("ms", doneMs)
            .put("primero", doneMs).put("n", list.size).put("origen", "internet")
            .put("faltaba", listOf("api" to api, "gnula" to parts[0], "netmirror" to parts[1]).filter { it.second.isActive }.joinToString(",") { it.first }))
        lock.withLock { cache[key] = Cached(System.currentTimeMillis(), list) }
        // Lo que llega después del tope ya no se suma a la lista que se ve (21-11: «unos y después otros»): queda guardado
        // y sale junto con todo la próxima vez que se busque lo mismo
        if (all.isActive) {
            all.join()
            val late = m.withLock { merged() }
            SearchKit.learn(app, late)
            lock.withLock { cache[key] = Cached(System.currentTimeMillis(), late) }
        }
    }

    // Provisional («?…») → su título de verdad, apenas se identifica (aunque sea después de mostrar la lista)
    private val resolvedIds = java.util.concurrent.ConcurrentHashMap<String, Api.Item>()
    // Provisionales que la API ya dijo que no puede identificar (no se pueden abrir): fuera de las listas
    internal val unresolvable: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 12-12 (el usuario con foto: «Spider-Man: Un nuevo universo» dos veces, «ya me tiene harto»): cada título UNA vez,
     *  venga de la API, de una fuente aún sin identificar («?…») o de lo guardado en el equipo (búsquedas anteriores,
     *  «Continuar viendo»…). Antes un provisional solo se quitaba si la API ya había respondido y los dos traían año, y la
     *  pantalla juntaba lo guardado comparando solo el id («?spider-man-un-nuevo-universo-2018» ≠ «tt4633694»: salían los
     *  dos, con el mismo póster de GnulaHD). Ahora: un provisional ya identificado pasa a su título de verdad; si no, se
     *  quita cuando ya está un título con el mismo nombre (o otro provisional igual). Lo de verdad no se toca. 0 peticiones */
    fun dedupe(items: List<Api.Item>): List<Api.Item> {
        val swapped = items.map { if (it.id.startsWith("?")) resolvedIds[it.id] ?: it else it }
        val real = swapped.filter { !it.id.startsWith("?") }
        val ids = HashSet<String>()
        val out = ArrayList<Api.Item>(swapped.size)
        for (it in swapped) {
            if (it.id in unresolvable) continue
            if (it.id.startsWith("?") && (real.any { r -> looseSame(r, it) } || out.any { o -> o.id.startsWith("?") && looseSame(o, it) })) continue
            if (ids.add(it.id)) out.add(it)
        }
        return out
    }

    /** ¿El mismo título, para quitar repetidos? Nombre igual (o uno contiene al otro en palabras enteras, si los dos traen
     *  año) y año compatible: ±1, o a alguno le falta. Una secuela no es el mismo: «Scream» ≠ «Scream 2» ni «Rocky II» */
    internal fun looseSame(a: Api.Item, b: Api.Item): Boolean {
        val ya = a.year; val yb = b.year
        if (ya != null && yb != null && kotlin.math.abs(ya - yb) > 1) return false
        val x = norm(a.title); val y = norm(b.title)
        if (x.length < 4 || y.length < 4) return false
        if (x == y) return true
        if (ya == null || yb == null) return false
        val (short, long) = if (x.length <= y.length) x to y else y to x
        if (!" $long ".contains(" $short ")) return false
        val rest = " $long ".replaceFirst(" $short ", " ").trim()
        return !RX_SEQUEL.matches(rest)
    }
    private val RX_SEQUEL = Regex("(\\d+|[ivx]+|parte \\d+|part \\d+)")

    /** ¿El mismo título? Mismo año (±1) y un nombre contiene al otro en palabras enteras (4+ letras) */
    internal fun sameTitle(a: Api.Item, b: Api.Item): Boolean {
        val ya = a.year ?: return false; val yb = b.year ?: return false
        if (kotlin.math.abs(ya - yb) > 1) return false
        val x = norm(a.title); val y = norm(b.title)
        if (x.length < 4 || y.length < 4) return false
        return " $x ".contains(" $y ") || " $y ".contains(" $x ")
    }

    // 1.9.287 (optimización extrema): expresiones armadas UNA vez (antes se armaban de nuevo en cada llamada)
    private val RX_MARKS = Regex("\\p{M}+")
    private val RX_NON_ALNUM = Regex("[^a-z0-9]+")
    internal fun stripAccents(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(RX_MARKS, "")

    internal fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(RX_MARKS, "").replace(RX_NON_ALNUM, " ").trim()

    /** ¿El nombre tiene todas las palabras buscadas? («vision» está en «VisionQuest»; «Hooper» no) */
    internal fun relevant(name: String, q: String): Boolean {
        val n = norm(name); val nc = n.replace(" ", "")
        val words = norm(q).split(" ").filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.all { n.contains(it) || nc.contains(it) }
    }

    /** Las películas cuyo nombre empieza con lo buscado (la saga: «Toy Story», «Toy Story 2»…) quedan en orden de estreno,
     *  en los mismos lugares que ocupaban; lo demás no se mueve. Sin año, al final de la saga. (29-11) */
    internal fun sagaOrder(items: List<Api.Item>, q: String): List<Api.Item> {
        val qn = norm(q)
        if (qn.length < 3) return items
        val slots = items.indices.filter { i -> items[i].type == "movie" && norm(items[i].title).let { it == qn || it.startsWith("$qn ") } }
        if (slots.size < 2) return items
        val sorted = slots.map { items[it] }.sortedBy { it.year ?: 9999 }
        val out = items.toMutableList()
        slots.forEachIndexed { k, i -> out[i] = sorted[k] }
        return out
    }

    /** 0 igual, 1 empieza igual, 2 una palabra empieza igual, 3 lo tiene adentro, 4 nada */
    internal fun score(name: String, q: String): Int {
        val n = norm(name); val qn = norm(q)
        if (qn.isEmpty()) return 4
        return when {
            n == qn -> 0
            n.startsWith(qn) || n.replace(" ", "").startsWith(qn.replace(" ", "")) -> 1
            n.split(" ").any { it.startsWith(qn.split(" ").first()) } -> 2
            relevant(name, q) -> 3
            else -> 4
        }
    }

    // Resultado de una fuente aún sin identificar: se muestra igual (nombre, año, portada de la fuente) y se identifica al
    // abrirlo (`open`). El id empieza con «?» para reconocerlo
    private val pending = ConcurrentHashMap<String, Found>()
    private fun pendingItem(f: Found): Api.Item {
        val id = "?" + norm(f.name).replace(' ', '-') + "-" + (f.year ?: 0)
        pending[id] = f
        return Api.Item(id, f.type ?: "movie", f.name, f.year, f.img)
    }

    /** El título de verdad (IMDb) de un resultado; si aún no estaba identificado, lo identifica ahora (1 pedido a la API). */
    suspend fun open(item: Api.Item): Api.Item? = withContext(Dispatchers.IO) {
        if (!item.id.startsWith("?")) return@withContext item
        val f = pending[item.id] ?: return@withContext null
        runCatching { resolveAligned(listOf(f)).firstOrNull() }.getOrNull()
    }

    fun diagPublic(ctx: Context, src: String, msg: String) = diag(ctx, src, msg)

    private fun diag(ctx: Context, src: String, msg: String) {
        if (offline) return
        bg.launch {
            runCatching {
                get(Api.base().trimEnd('/') + "/v1/diag?key=" + enc(Api.key()) + "&src=" + enc(src) + "&msg=" + enc(msg.take(1500)) + "&v=" + enc(dev.tvchile.app.BuildConfig.VERSION_NAME), 6000)
            }
        }
    }

    // en: el nombre viene en inglés (NetMirror usa los de Netflix y Prime): la API lo busca así (16-12)
    internal data class Found(val name: String, val year: Int?, val type: String?, val img: String?, val en: Boolean = false)

    // GnulaHD: el buscador JSON (tipo) y la página de resultados (marca LAT), a la vez
    // 1.9.241 (pedido del usuario: «busco Robot y no sale la película, busco Robots y ahí aparece»): el buscador de GnulaHD
    // busca por palabra entera y trae una sola página, así que «robot» no trae «Robots» ni «Más que robots». Se pregunta
    // también por la otra forma de la última palabra (singular ↔ plural) y se juntan
    internal fun variant(q: String): String? {
        val t = q.trim(); val last = t.substringAfterLast(' ')
        if (last.length < 4 || !last.all { it.isLetter() }) return null
        val v = if (last.endsWith("s", true)) last.dropLast(1) else last + "s"
        return t.dropLast(last.length) + v
    }

    private suspend fun gnula(app: Context, base: String, q: String): List<Found> = coroutineScope {
        val qs = listOfNotNull(q, variant(q))
        val jsons = qs.map { qq -> async(Dispatchers.IO) { runCatching { JSONObject(get("$base/wp-json/gnrd/v1/search?q=${enc(qq)}", 5000)).optJSONArray("results") }.getOrNull() } }
        val htmls = qs.map { qq -> async(Dispatchers.IO) { runCatching { get("$base/?s=${enc(qq)}", 6000) }.getOrDefault("") } }
        val types = HashMap<String, String>()
        jsons.forEach { j -> j.await()?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { o -> types[o.optString("url")] = if (o.optString("type").startsWith("Serie", true)) "series" else "movie" } } }
        val pages = htmls.map { it.await() }
        val page = pages.first()
        val all = pages.flatMap { cards(it, types) }.distinctBy { norm(it.name) + "|" + (it.year ?: 0) }
        // Diagnóstico: el buscador JSON trajo resultados pero de la página no salió ninguna tarjeta (¿otra página en la TV?)
        // 26-12: tarjetas sin marca de idioma = títulos sin servidores en su sitio (comprobado): no es una falla, no se avisa
        if (all.isEmpty() && types.isNotEmpty() && pages.none { it.contains("gnrd-card") }) diag(app, "gnula", "«$q»: ${types.size} en JSON, 0 tarjetas en la página (${page.length} letras: ${page.take(120).replace(Regex("\\s+"), " ")})")
        all.filter { relevant(it.name, q) }.take(12)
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
    /** Como [resolve], pero en el mismo orden que [found] (null si ese no se pudo identificar). */
    internal fun resolveAligned(found: List<Found>): List<Api.Item?> {
        val items = JSONArray()
        found.forEach { f -> items.put(JSONObject().put("name", f.name).put("year", f.year ?: 0).put("type", f.type ?: "").put("img", f.img ?: "").apply { if (f.en) put("lang", "en") }) }
        val res = JSONObject(post(Api.base().trimEnd('/') + "/v1/resolve?key=" + enc(Api.key()), JSONObject().put("items", items).toString())).optJSONArray("results")
        return found.indices.map { i -> res?.optJSONObject(i)?.let { Api.items(JSONArray().put(it)).firstOrNull() } }
    }

    internal fun resolve(found: List<Found>): List<Api.Item> {
        val items = JSONArray()
        found.forEach { f -> items.put(JSONObject().put("name", f.name).put("year", f.year ?: 0).put("type", f.type ?: "").put("img", f.img ?: "").apply { if (f.en) put("lang", "en") }) }
        val body = post(Api.base().trimEnd('/') + "/v1/resolve?key=" + enc(Api.key()), JSONObject().put("items", items).toString())
        val res = JSONObject(body).optJSONArray("results") ?: return emptyList()
        return Api.items(JSONArray().apply { for (i in 0 until res.length()) res.optJSONObject(i)?.let { put(it) } })
    }

    private val enough: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // /v1/search?stream=1: una línea JSON por parte (la 1.ª, lo del índice, al instante)
    // 1.9.449: con el perfil (o el equipo) que busca, como el inicio: una búsqueda de un tema («terror») sale en el orden
    // de sus gustos (API, searchplus.js)
    private fun streamApi(ctx: Context, q: String, onPart: (List<Api.Item>) -> Unit) {
        val pid = Family.activeId(ctx)
        val prof = pid?.let { "&p=$it&t=${enc(Family.ticket(ctx, it))}" } ?: "&p=${Family.DEV}"
        val c = URL(Api.base().trimEnd('/') + "/v1/search?q=${enc(q)}&limit=40&stream=1&wait=900$prof&key=" + enc(Api.key())).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 12000
        c.setRequestProperty("Accept", "application/x-ndjson")
        runCatching { c.setRequestProperty("X-Dev", Family.devHeader(ctx)) }
        if (c.responseCode !in 200..299) { c.inputStream.close(); return }
        c.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                // 1.9.242: «Mostrando resultados para «harry potter»» (la API corrigió lo escrito)
                o.optString("corrected").takeIf { it.isNotBlank() && it != "null" }?.let { corrections[norm(q)] = it }
                // 1.9.584: la API entendió lo pedido («series como Dark», «terror de los 90», «la del barco que se hunde»): no hace
                // falta esperar a las fuentes, que solo buscan por nombre
                if (o.optBoolean("enough")) enough.add(norm(q))
                o.optJSONArray("results")?.let { onPart(Api.items(it)) }
            }
        }
    }

    // Sin disconnect(): leído entero, la conexión vuelve a la reserva y la siguiente búsqueda la reusa
    private fun get(u: String, timeout: Int): String {
        val read = { c: HttpURLConnection ->
            c.connectTimeout = timeout; c.readTimeout = timeout
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept-Language", "es-419,es;q=0.9")
            val code = c.responseCode
            code to ((if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
        }
        val (code, s) = if (!offline && dev.tvchile.app.GnulaNet.applies(u)) dev.tvchile.app.GnulaNet.run(u, read) else read(URL(u).openConnection() as HttpURLConnection)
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
