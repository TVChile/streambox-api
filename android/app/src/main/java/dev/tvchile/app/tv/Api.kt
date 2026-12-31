package dev.tvchile.app.tv

import kotlinx.coroutines.launch
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.util.concurrent.TimeUnit
import dev.tvchile.app.Net

// Cliente de la API para la app nativa de TV. Pide lo mismo que la web (/v1/home, /v1/catalogs, /v1/search, fichas),
// así que no gasta nada nuevo: la API ya cachea todo (REGLA 1). La clave de la API es pública (viaja en el config.js
// de la web): se lee una vez de ahí y se guarda en el equipo, para no tenerla escrita en la app.
object Api {
    private const val WEB_URL = dev.tvchile.app.BuildConfig.WEB_URL
    @Volatile private var base = ""
    @Volatile private var key = ""

    // posterEdited (1.9.229): el póster lo cambiaron a mano en /mifuente (la búsqueda usa ese y no el de Cinemeta)
    // rel (1.9.449): de la búsqueda, un título relacionado con lo buscado (no lo buscado): va después de lo que calza
    data class Item(val id: String, val type: String, val title: String, val year: Int?, val poster: String?, val posterEdited: Boolean = false, val rel: Boolean = false)
    data class Channel(val id: Int, val name: String, val category: String, val url: String, val logo: String?, val image: String? = null, val description: String? = null, val resolved: String? = null, val resolvedAt: Long = 0, val drm: JSONObject? = null, val tvgId: String? = null, val logoFlat: Boolean = false, val whiteLogo: String? = null, val whiteLogoScale: Int = 100,
        // Cabeceras del video (Referer, Origin, User-Agent…) puestas en /tv: se mandan en cada pedido de este canal (09-11)
        val headers: JSONObject? = null,
        // Volumen del canal en % (25 a 300; 100 = normal), elegido en /tv para nivelar canales que suenan distinto (09-11)
        val volume: Int = 100,
        // Enlaces de respaldo, en orden ([{url, drm?, headers?}], puestos en /tv): si el principal falla, se sigue con estos (09-11)
        val backups: org.json.JSONArray? = null,
        // El mismo logo blanco en vector (SVG, 07-12): se dibuja al tamaño exacto, nítido en la pantalla de carga
        val whiteLogoSvg: String? = null,
        // Fondo de la carga si el programa no trae imagen (27-12, /tv): null = gris, "img" = la del canal, "#a,#b" = degradado
        val loadBg: String? = null) {
        // El principal y sus respaldos, en orden: cada respaldo es el mismo canal con otro enlace, DRM y cabeceras
        fun variants(): List<Channel> {
            val raw = mutableListOf(this)
            backups?.let { b ->
                for (i in 0 until b.length()) {
                    val o = b.optJSONObject(i) ?: continue
                    val u = o.optString("url").trim()
                    if (u.isEmpty()) continue
                    // tvgId del respaldo (otra señal con otra programación, 09-11); sin él, la guía del canal
                    val tvg = o.optString("tvgId").trim().takeIf { it.isNotEmpty() } ?: tvgId
                    raw += copy(url = u, drm = o.optJSONObject("drm"), headers = o.optJSONObject("headers"), resolved = null, resolvedAt = 0, tvgId = tvg)
                }
            }
            // Proxies de respaldo para canales geo-bloqueados (DGO/dish, 05-12): cada URL se expande en una variante por
            // proxy, así el sistema de respaldos prueba el 1.º y, si falla, sigue con el siguiente (LiveProxy). Un canal
            // normal queda igual (la expansión devuelve su misma URL).
            val out = mutableListOf<Channel>()
            for (v in raw) {
                val ex = LiveProxy.expand(v.url)
                if (ex.size == 1 && ex[0] == v.url) out += v
                else for (u in ex) out += v.copy(url = u, resolved = null, resolvedAt = 0)
            }
            return out
        }
        // User-Agent propio del canal (o null) y el resto de las cabeceras
        fun userAgent(): String? = headers?.optString("User-Agent")?.takeIf { it.isNotBlank() }
        fun extraHeaders(): Map<String, String> = headers?.let { h -> h.keys().asSequence().filter { !it.equals("User-Agent", true) }.associateWith { h.optString(it) } } ?: emptyMap()
    }
    // Último canal en vivo guardado en el equipo (1.9.113): al abrir la app empieza a sonar YA, sin esperar la lista
    fun channelJson(c: Channel): String = JSONObject().apply {
        put("id", c.id); put("name", c.name); put("category", c.category); put("url", c.url)
        c.logo?.let { put("logo", it) }; c.image?.let { put("image", it) }; c.description?.let { put("description", it) }
        c.resolved?.let { put("resolved", it) }; put("resolvedAt", c.resolvedAt); c.drm?.let { put("drm", it) }
        c.tvgId?.let { put("tvgId", it) }; put("logoFlat", c.logoFlat); c.whiteLogo?.let { put("whiteLogo", it) }
        put("whiteLogoScale", c.whiteLogoScale); c.headers?.let { put("headers", it) }; put("volume", c.volume); c.backups?.let { put("backups", it) }
        c.whiteLogoSvg?.let { put("whiteLogoSvg", it) }; c.loadBg?.let { put("loadBg", it) }
    }.toString()
    fun channelFrom(s: String?): Channel? = runCatching {
        val o = JSONObject(s ?: return null)
        fun str(k: String) = o.optString(k).takeIf { o.has(k) && it.isNotEmpty() }
        Channel(o.getInt("id"), o.getString("name"), o.optString("category", "General"), o.getString("url").ifEmpty { return null },
            str("logo"), str("image"), str("description"), str("resolved"), o.optLong("resolvedAt"), o.optJSONObject("drm"),
            str("tvgId"), o.optBoolean("logoFlat"), str("whiteLogo"), o.optInt("whiteLogoScale", 100), o.optJSONObject("headers"), o.optInt("volume", 100).coerceIn(25, 300), o.optJSONArray("backups"), str("whiteLogoSvg"), str("loadBg"))
    }.getOrNull()
    // ¿Es el mismo canal para el reproductor? (misma dirección y DRM: no hace falta volver a empezarlo)
    fun samePlayback(a: Channel, b: Channel) = a.id == b.id && a.url == b.url && a.drm?.toString() == b.drm?.toString() &&
        a.headers?.toString() == b.headers?.toString()

    // type: "movie" | "series" (para filtrar el inicio por Películas / Series sin pedir nada); id: el catálogo de la fila
    data class Row(val title: String, val items: List<Item>, val type: String = "", val id: String = "")
    data class Episode(val season: Int, val episode: Int, val title: String, val overview: String?, val thumbnail: String?,
                       val rating: Double? = null) // nota de IMDb del capítulo (1.9.293)
    data class Season(val number: Int, val episodes: List<Episode>)
    data class Details(
        val id: String, val type: String, val title: String, val year: Int?,
        val poster: String?, val backdrop: String?, val logo: String?, val overview: String?,
        val genres: List<String>, val rating: Double?, val runtime: Int?,
        val cast: List<String>, val trailer: String?, val seasons: List<Season>,
        val directors: List<String> = emptyList(),
        // 1.9.213 (pedido del usuario: «más info, como apto para qué público, datos de la película»): de la API (TMDB)
        val age: String? = null, val studio: List<String> = emptyList(), val countries: List<String> = emptyList(),
        val language: String? = null, val originalTitle: String? = null, val released: String? = null,
        val creators: List<String> = emptyList(), val status: String? = null, val episodeCount: Int? = null,
        val backdrops: List<String> = emptyList(), // 1.9.222: rutas de TMDB para elegir el mejor fondo (BackPick)
        val backPick: String? = null, // fondo ya elegido por algún equipo (para siempre)
        val edited: Boolean = false, // 1.9.228: datos cambiados a mano en /mifuente (nombre, fondo, logo…)
        val logoDark: Boolean = false, // 1.9.247: todos los logos del título son oscuros: la app lo aclara (LogoTone)
        // 1.9.269: sugerencias de verdad de la API (saga, recomendadas y parecidas de TMDB que se pueden ver)
        val related: List<Item> = emptyList(),
        val hasRelated: Boolean = false, // la ficha ya trae `related` (las guardadas antes de la 1.9.270, no)
        // 12-12: la API todavía la está traduciendo al latino (algo salió en inglés): no se guarda en el equipo y la
        // ficha abierta la vuelve a pedir una vez a los pocos segundos (refreshPending). No se guarda en BinCache
        val pend: Boolean = false,
        // 15-12: carátula vertical SIN texto (key art de TMDB) para la portada y la ficha del celular
        val keyArt: String? = null,
        // 29-12: el próximo capítulo por estrenar («PRÓXIMAMENTE», como Apple TV); nunca va entre los episodios
        val soon: Soon? = null,
    ) {
        /** El próximo capítulo si todavía no se estrena (una ficha guardada puede ser de antes del estreno). */
        fun soonNow(): Soon? = soon?.takeIf { it.at > System.currentTimeMillis() }
    }
    data class Soon(val title: String, val day: String, val line: String, val at: Long)

    // La clave y la base, una sola vez por arranque (de lo guardado o del config.js de la web)
    suspend fun ensureConfig(ctx: Context) = withContext(Dispatchers.IO) {
        useDir(ctx)
        if (base.isNotEmpty() && key.isNotEmpty()) return@withContext
        val prefs = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)
        base = prefs.getString("apiBase", "") ?: ""
        key = prefs.getString("apiKey", "") ?: ""
        // Con la configuración guardada se sigue YA (1.9.113: abrir la app sin esperar a bajar config.js); se
        // refresca por detrás por si cambió (la próxima petición ya usa la nueva)
        if (base.isNotEmpty() && key.isNotEmpty()) {
            dev.tvchile.app.BgThread { runCatching { refreshConfig(prefs) } }.start()
            return@withContext
        }
        refreshConfig(prefs)
    }

    private fun refreshConfig(prefs: android.content.SharedPreferences) {
        try {
            val cfg = get(WEB_URL.trimEnd('/') + "/config.js")
            val b = Regex("API_BASE\\s*=\\s*\"([^\"]*)\"").find(cfg)?.groupValues?.get(1)
            val k = Regex("API_KEY\\s*=\\s*\"([^\"]*)\"").find(cfg)?.groupValues?.get(1)
            if (!b.isNullOrEmpty()) base = b
            if (!k.isNullOrEmpty()) key = k
            prefs.edit().putString("apiBase", base).putString("apiKey", key).apply()
        } catch (e: Exception) {
            // Sin red: se usa lo guardado (si lo hay)
        }
    }

    fun base() = base
    fun key() = key
    // Trivia (08-12): la sección Juegos pide sus preguntas a la API con huella (TriviaData)
    internal fun apiUrl(path: String) = url(path)
    internal fun apiGetCond(u: String, etag: String?): CondResult = getCond(u, etag, quick = true)
    @Volatile internal var webOverride: String? = null // solo pruebas (servidor local)
    fun webUrl() = webOverride ?: WEB_URL

    // Descarga de texto suelta (para la guía EPG, que vive en archivos estáticos de la web, no en la API)
    suspend fun getRaw(u: String): String = withContext(Dispatchers.IO) { get(u) }
    // Un pedido suelto a la API (con la clave), p. ej. el play de un capítulo de un canal simulado (SimChannel)
    suspend fun apiText(ctx: Context, path: String): String { ensureConfig(ctx); return withContext(Dispatchers.IO) { get(url(path)) } }

    private fun url(path: String, extra: String = ""): String {
        val sep = if (path.contains('?')) '&' else '?'
        return "${base.trimEnd('/')}$path${if (key.isNotEmpty()) "${sep}key=${enc(key)}" else ""}${if (extra.isNotEmpty()) "&$extra" else ""}"
    }

    // ---------- Inicio (filas del catálogo) ----------
    // Se guarda en memoria y en el equipo: al abrir el Catálogo se muestra al instante el guardado y el nuevo lo
    // reemplaza en silencio (igual que la guía EPG). Si el de memoria tiene menos de 5 min (lo mismo que la API lo
    // guarda en su caché), no se vuelve a pedir: ir y volver entre En vivo y Catálogo ya no gasta una petición cada vez.
    @Volatile private var homeMem: List<Row>? = null
    @Volatile private var homeAt = 0L
    private const val HOME_FRESH_MS = 5 * 60_000L
    // 1.9.271 (el usuario: «odio eso de guardar 7 días; debe funcionar siempre todo instantáneo»): el inicio guardado en el
    // equipo se muestra SIEMPRE al instante (antes solo si era de hoy: si no, se esperaba a internet) y se renueva de fondo

    // 1.9.287 (optimización extrema): expresiones armadas UNA vez (antes se armaban de nuevo en cada llamada)
    private val RX_ROW_SRC = Regex("\\s*\\((videoapi\\.la|[a-z0-9.-]+\\.[a-z]{2,})\\)\\s*$", RegexOption.IGNORE_CASE)
    private val RX_FILE_BAD = Regex("[^A-Za-z0-9_.-]")
    private val RX_DIGITS = Regex("\\d+")
    private fun cleanRowTitle(t: String) = t.replace(RX_ROW_SRC, "").trim()

    private fun parseHome(text: String): List<Row> = arrange(parseHomeRaw(text))
    // Las filas tal como llegan (sin ordenar por tema): es lo que se guarda en el equipo (BinCache)
    private fun parseHomeRaw(text: String): List<Row> {
        val rows = JSONObject(text).optJSONArray("rows") ?: JSONArray()
        return (0 until rows.length()).mapNotNull { i ->
            val r = rows.optJSONObject(i) ?: return@mapNotNull null
            Row(cleanRowTitle(r.optString("title")), items(r.optJSONArray("items")), r.optString("type"), r.optString("id"))
        }.filter { it.items.isNotEmpty() }
    }

    // El inicio como en las plataformas de pago (1.9.142, pedido del usuario: «catalogado por fuentes se ve poco
    // profesional, así no lo hace Netflix»). Hasta la 1.9.448 la app le ponía nombre a las filas de la API (ROW_NAMES) y
    // juntaba las de plataformas; desde la 1.9.449 (14-12, el usuario: «que no tenga nombres como "Películas nuevas" o
    // "Destacados", se ve muy amateur, Netflix no lo hace así») pide el inicio con v=3 y la API lo manda ya armado, con
    // los nombres finales (daily.js, BASE_NAMES): un nombre nuevo ya no necesita APK. No pide nada (REGLA 1).
    private val PERSONAL_ROW = Regex("^(parati|porque|porquelista|saga|masde|volver)~")

    // Títulos que tienen algo en Mi fuente ("movie:tt…", "series:tt…"), sacados de sus filas del inicio (0 peticiones).
    // REGLA (pedido del usuario 18-11): Mi fuente va primera siempre que tenga el título; para eso la app no usa sus
    // atajos (último enlace bueno, plan guardado) en estos títulos salvo que ya sean de Mi fuente
    @Volatile var mineIds: Set<String>? = null

    /** ¿Este título (path "/movie/tt…" o "/series/tt…") tiene algo en Mi fuente? Lee el inicio guardado si hace falta. */
    fun isMine(ctx: Context?, path: String): Boolean {
        if (mineIds == null && ctx != null) runCatching { readHomeLocal(ctx) }
        return mineIds?.contains(path.trim('/').substringBefore(':').replace('/', ':')) == true
    }

    internal fun arrange(rows: List<Row>): List<Row> {
        mineIds = rows.filter { it.id.startsWith("mifuente~") }.flatMap { r -> r.items.map { "${it.type.ifEmpty { r.type }}:${it.id}" } }.toSet()
        // Las filas de Mi fuente solo sirven para saber qué títulos son suyos (van en la portada del día): no se muestran.
        // La portada (destacados~) queda en la lista para el banner de la TV y el carrusel del celular, pero no se dibuja
        // como fila (isBillboard)
        return rows.filter { !it.id.startsWith("mifuente~") && (it.title.isNotBlank() || isBillboard(it)) }
    }
    /** La fila de la portada (banner de la TV / carrusel del celular): no se dibuja como fila con nombre. */
    fun isBillboard(r: Row) = r.id.startsWith("destacados~")

    private fun homeFile(ctx: Context) = java.io.File(ctx.filesDir, "home_cache.json") // formato viejo (hasta la 1.9.274)
    // 1.9.449: v=3 (nombres de la API) guardado aparte: lo de antes (v=2, con los nombres viejos) no se vuelve a mostrar
    private fun homeBin(ctx: Context) = java.io.File(ctx.filesDir, Family.activeId(ctx)?.let { "home3_cache_$it.bin" } ?: "home3_cache.bin")

    // 14-12 (familias): con un perfil activo el inicio es el suyo (la API lo arma para esa persona) y se guarda aparte.
    // homePersonal: el inicio trae ya «Porque viste…» del perfil (la app no arma el suyo, Because)
    @Volatile var homePersonal = false
    /** Cambió el perfil: el inicio en memoria era de otro. */
    fun profileChanged(ctx: Context) { homeMem = null; homeAt = 0L; homeEtag = null; homePersonal = false }
    @Volatile private var homeEtag: String? = null // huella del inicio guardado (la API responde 304 si no cambió)

    // El inicio guardado en el equipo (binario ya armado, 22-11). El JSON de versiones anteriores se convierte una vez
    private fun readHomeLocal(ctx: Context): List<Row>? {
        BinCache.readHome(homeBin(ctx))?.let { (etag, raw) -> homeEtag = etag; homePersonal = raw.any { PERSONAL_ROW.containsMatchIn(it.id) }; return arrange(raw) }
        if (Family.activeId(ctx) != null) return null
        val json = homeFile(ctx)
        if (!json.exists()) return null
        val raw = parseHomeRaw(json.readText())
        runCatching { BinCache.writeHome(homeBin(ctx), raw, null); json.delete() }
        return arrange(raw)
    }

    /** El inicio ya bajado (memoria o equipo) para mostrarlo al instante; null si no hay. No pide nada. */
    fun homeInMemory(): List<Row>? = homeMem // sin leer el disco (respaldo de las sugerencias, 1.9.270)

    suspend fun homeCached(ctx: Context): List<Row>? = withContext(Dispatchers.IO) {
        homeMem ?: runCatching { readHomeLocal(ctx) }.getOrNull()?.takeIf { it.isNotEmpty() }?.also { homeMem = it }
    }

    /** ¿El inicio en memoria es reciente? (entonces no hace falta pedirlo otra vez) */
    /** Por qué no abrió una ficha (31-12: decía «Revisa tu internet» cuando la falla era de la API). */
    fun openError(ctx: Context) = if (NetWatch.online(ctx)) "No se pudo abrir este título. Prueba de nuevo en un momento." else "No se pudo abrir. Revisa tu internet."
    fun homeFresh() = homeMem != null && System.currentTimeMillis() - homeAt < HOME_FRESH_MS
    fun homeMemory(): List<Row>? = homeMem

    // 22-11 (optimización extrema): se pide con la huella del que ya se tiene. Si no cambió, la API responde 304 sin
    // cuerpo y se devuelve EL MISMO inicio (mismo objeto: las pantallas no repintan nada). Si la API no responde y no hay
    // nada guardado (primera vez), la copia del inicio en Pages (scripts/home-snapshot.mjs) para no quedar en blanco;
    // la API sigue mandando (REGLA 2): la copia no se guarda y la próxima vez se vuelve a preguntar a la API
    // 16-12: para el reporte del Catálogo (la TV box tardaba 3,6–7,4 s en traer el inicio y la API lo entrega en 0,2–1,3 s):
    // cuánto fue la red, cuánto armarlo y cuánto pesó (texto, sin comprimir). 0 peticiones
    @Volatile var homeNetMs = -1L
    @Volatile var homeParseMs = -1L
    @Volatile var homeKb = -1
    suspend fun home(limit: Int = 20, ctx: Context? = null): List<Row> = withContext(Dispatchers.IO) {
        val known = homeMem
        // 14-12: con perfil, el inicio de esa persona (con el pase del PIN si tiene); sin perfil, el de este equipo
        // (p=dev: también se adapta a lo que se ve aquí y cambia cada día). La API reconoce al equipo por X-Dev
        val pid = ctx?.let { Family.activeId(it) }
        val prof = if (ctx == null) "" else pid?.let { "&p=$it&t=${enc(Family.ticket(ctx, it))}" } ?: "&p=${Family.DEV}"
        val tNet = android.os.SystemClock.elapsedRealtime()
        val r = try { getCond(url("/v1/home", "limit=$limit&v=3$prof"), if (known != null) homeEtag else null, quick = false, dev = ctx?.let { Family.devHeader(it) }) } catch (e: Exception) {
            if (known != null) throw e
            val pages = runCatching { parseHome(get(webUrl().trimEnd('/') + "/home/home3.json")) }.getOrNull()
            if (pages.isNullOrEmpty()) throw e
            homeMem = pages; homeEtag = null; homeAt = 0L
            return@withContext pages
        }
        val tGot = android.os.SystemClock.elapsedRealtime()
        homeNetMs = tGot - tNet; homeKb = r.text.length / 1024; homeParseMs = 0
        if (r.code == 304 && known != null) { homeAt = System.currentTimeMillis(); return@withContext known }
        val raw = parseHomeRaw(r.text)
        val rows = arrange(raw)
        homeParseMs = android.os.SystemClock.elapsedRealtime() - tGot
        if (ctx != null && Family.activeId(ctx) != pid) return@withContext rows // cambió el perfil mientras se pedía
        if (rows.isNotEmpty()) {
            homePersonal = raw.any { PERSONAL_ROW.containsMatchIn(it.id) }
            homeMem = rows; homeAt = System.currentTimeMillis(); homeEtag = r.etag
            ctx?.let { runCatching { BinCache.writeHome(homeBin(it), raw, r.etag); homeFile(it).delete() } }
            PosterMirror.refresh(ctx)
        }
        rows
    }

    /** Una página de «30 filas más» (27-12, HomeMore): sus filas y si quedan más. Con el mismo perfil o equipo que el inicio. */
    suspend fun homeMore(ctx: Context, page: Int): Pair<List<Row>, Boolean> = withContext(Dispatchers.IO) {
        val prof = Family.activeId(ctx)?.let { "&p=$it&t=${enc(Family.ticket(ctx, it))}" } ?: "&p=${Family.DEV}"
        val text = getCond(url("/v1/home/more", "page=$page$prof"), null, quick = false, dev = Family.devHeader(ctx)).text
        parseHomeRaw(text) to JSONObject(text).optBoolean("more")
    }

    suspend fun search(q: String, type: String? = null): List<Item> = withContext(Dispatchers.IO) {
        if (q.trim().length < 2) return@withContext emptyList()
        val extra = "q=${enc(q)}&limit=40" + (type?.let { "&type=$it" } ?: "")
        items(JSONObject(get(url("/v1/search", extra))).optJSONArray("results"))
    }

    // Canales "En vivo" (livetv.js).
    // Lista guardada en el equipo (1.9.176, pedido del usuario 17-11: «si falla la API, que sigan los canales»):
    // cada lista que llega bien se guarda (filesDir/live_cache.bin desde la 1.9.277, con su huella ETag adentro). Al
    // pedirla se manda la huella (If-None-Match): si no cambió nada, la API responde 304 sin cuerpo y se usa la
    // guardada (0 KB en vez de ~14 KB comprimidos). Si la API no responde (sin red, caída, error), se usa la guardada:
    // se puede seguir cambiando entre todos los canales. Consumo: las mismas peticiones al Worker y lecturas de D1 que
    // antes (el 304 sale de la lista en memoria del Worker), menos datos.
    private const val LIVE_FILE = "live_cache.json" // formato viejo (hasta la 1.9.276): se convierte una vez
    private const val LIVE_BIN = "live_cache.bin"
    // 1.9.277: la lista ya leída queda en memoria (volver a En vivo no la vuelve a leer) y en el equipo en binario
    @Volatile private var liveMem: Pair<String?, List<Channel>>? = null
    @Volatile private var liveMemDir: String? = null // de qué carpeta es lo que está en memoria

    private fun liveLocal(app: Context): Pair<String?, List<Channel>>? {
        val bin = java.io.File(app.filesDir, LIVE_BIN)
        if (liveMemDir == bin.path) liveMem?.let { return it }
        BinCache.readLive(bin)?.let { liveMem = it; liveMemDir = bin.path; return it }
        val json = java.io.File(app.filesDir, LIVE_FILE)
        val text = runCatching { json.takeIf { it.exists() }?.readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val list = runCatching { parseLive(text) }.getOrNull() ?: return null
        val etag = app.getSharedPreferences("tv", Context.MODE_PRIVATE).getString("liveEtag", null)
        val tagged = etag?.let { "${key.hashCode()}|$it" }
        runCatching { BinCache.writeLive(bin, list, tagged); json.delete() }
        return (tagged to list).also { liveMem = it; liveMemDir = bin.path }
    }

    /** La lista de canales guardada en el equipo, sin ir a internet (null la primera vez). 1.9.302: En vivo la usa al
     *  instante al abrir, así OK (recientes) y los números funcionan antes de que responda la API. */
    suspend fun liveSaved(ctx: Context): List<Channel>? = withContext(Dispatchers.IO) { runCatching { liveLocal(ctx.applicationContext)?.second }.getOrNull()?.takeIf { it.isNotEmpty() } }

    suspend fun live(ctx: Context? = null): List<Channel> = withContext(Dispatchers.IO) {
        if (ctx == null) return@withContext parseLive(get(url("/v1/live")))
        val app = ctx.applicationContext
        val saved = liveLocal(app)
        // Con lista guardada se espera menos a una API caída (5 s para conectar, 8 para leer; sin guardada, lo de siempre)
        // La huella va junto a la clave con que se armaron las direcciones de las imágenes (si la clave cambia, se pide entera)
        val mark = "${key.hashCode()}|"
        val etag = saved?.first?.takeIf { it.startsWith(mark) }?.removePrefix(mark)
        val r = try { getCond(url("/v1/live"), etag, quick = saved != null) } catch (e: Exception) {
            if (saved != null) return@withContext saved.second
            throw e
        }
        if (r.code == 304 && saved != null) return@withContext saved.second
        val list = parseLive(r.text) // si no es una lista válida, falla aquí y no se guarda
        val tagged = r.etag?.let { mark + it }
        val bin = java.io.File(app.filesDir, LIVE_BIN)
        liveMem = tagged to list; liveMemDir = bin.path
        runCatching { BinCache.writeLive(bin, list, tagged) }
        list
    }

    internal class CondResult(val code: Int, val text: String, val etag: String?)

    /** GET con huella (If-None-Match) para archivos de la web: 304 = no cambió (sin cuerpo). Lo usa la guía (1.9.234). */
    internal fun getRawCond(u: String, etag: String?): CondResult = getCond(u, etag, quick = false)

    // GET con huella: 304 = sin cambios (sin cuerpo). OkHttp pide y descomprime gzip solo.
    // 22-11 (optimización): por la conexión de siempre va DIRECTO a OkHttp (antes HttpURLConnection → OkUrlFactory →
    // OkHttp, una capa intermedia que traducía cada pedido) y el texto se lee de una vez desde los bytes (antes letra por
    // letra con un lector de caracteres). Mismo cliente (Net.client), mismos tiempos de espera. 0 peticiones nuevas
    private fun getCond(u: String, etag: String?, quick: Boolean, dev: String? = null): CondResult {
        if (dev != null) return okCond(u, etag, quick, dev) // con el equipo identificado (perfiles): siempre por OkHttp
        val host = if (base.isNotEmpty() && u.startsWith(base)) runCatching { URL(base).host }.getOrNull() else null
        val h3 = if (host != null) ApiNet.open(u, host, if (quick) 13_000 else 40_000) else null
        if (h3 != null) {
            try { return condOver(h3, u, etag, quick) } catch (e: java.io.IOException) {
                if (e.message?.startsWith("HTTP ") == true) throw e
                ApiNet.failed() // HTTP/3 falló por la red: se repite una vez por la de siempre
            }
        }
        return okCond(u, etag, quick)
    }

    // 16-12: por el cliente de la API (Net.apiClient: su conexión vigilada con ping; una que murió en silencio ya no deja
    // esperando hasta 25 s cada pedido)
    private val okQuick by lazy { Net.apiClient.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build() }
    private val okNormal by lazy { Net.apiClient.newBuilder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build() }

    private fun okCond(u: String, etag: String?, quick: Boolean, dev: String? = null): CondResult {
        val rb = okhttp3.Request.Builder().url(u).header("Accept", "application/json")
        if (dev != null) rb.header("X-Dev", dev)
        if (etag != null) rb.header("If-None-Match", etag)
        (if (quick) okQuick else okNormal).newCall(rb.build()).execute().use { r ->
            val code = r.code()
            noteColo(u, r.header("cf-ray"))
            if (code == 304) return CondResult(304, "", etag)
            val text = r.body()?.string() ?: ""
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            return CondResult(code, text, r.header("ETag"))
        }
    }

    private fun condOver(c: HttpURLConnection, u: String, etag: String?, quick: Boolean): CondResult {
        c.connectTimeout = if (quick) 5000 else 15000
        c.readTimeout = if (quick) 8000 else 25000
        c.setRequestProperty("Accept", "application/json")
        if (etag != null) c.setRequestProperty("If-None-Match", etag)
        return try {
            val code = c.responseCode
            noteColo(u, c.getHeaderField("cf-ray"))
            if (code == 304) return CondResult(304, "", etag)
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            CondResult(code, text, c.getHeaderField("ETag"))
        } finally {
            c.disconnect()
        }
    }

    private fun parseLive(text: String): List<Channel> {
        val arr = JSONObject(text).optJSONArray("channels") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            if (o.optString("url").isEmpty()) return@mapNotNull null
            // image: imagen de fondo subida desde /tv (dirección de la API con versión; se baja una vez y queda en caché)
            Channel(o.optInt("id"), o.optString("name"), o.optString("category").ifEmpty { "General" }, o.optString("url"), o.optString("logo").ifEmpty { null },
                o.optString("image").takeIf { it.isNotEmpty() && it != "null" }?.let { url(it) },
                // descripción por defecto del canal (escrita en /tv): se muestra cuando no hay EPG
                o.optString("description").takeIf { it.isNotBlank() && it != "null" },
                // page:<url>: el m3u8 que dejó guardado otra app, para usarlo al instante (y su fecha, para refrescar)
                o.optString("resolved").takeIf { it.isNotBlank() && it != "null" }, o.optLong("resolvedAt"),
                // DRM del canal (ClearKey con claves, o Widevine/PlayReady con servidor de licencias), ya normalizado
                o.optJSONObject("drm"),
                // tvg-id del canal (para emparejarlo con la guía EPG; ver Epg.kt)
                o.optString("tvgId").takeIf { it.isNotBlank() && it != "null" },
                // logo sin las esquinas redondeadas (se elige por canal en /tv)
                o.optBoolean("logoFlat"),
                // logo blanco (PNG subido en /tv): arriba de la guía, al lado de "ESTÁS VIENDO" (dirección de la API con versión)
                o.optString("whiteLogo").takeIf { it.isNotEmpty() && it != "null" }?.let { url(it) },
                // tamaño del logo blanco en % del normal (se elige por canal en /tv; 50 a 200)
                o.optInt("whiteLogoScale", 100).coerceIn(25, 200),
                // cabeceras del video del canal (Referer, Origin, User-Agent…), si las tiene
                o.optJSONObject("headers"),
                // volumen del canal en % (25 a 300; se elige por canal en /tv)
                o.optInt("volume", 100).coerceIn(25, 300),
                // enlaces de respaldo (si el principal falla, la app sigue con estos, en orden)
                o.optJSONArray("backups")?.takeIf { it.length() > 0 },
                // el logo blanco en vector (SVG, 07-12; dirección de la API con la versión del PNG del que salió)
                o.optString("whiteLogoSvg").takeIf { it.isNotEmpty() && it != "null" }?.let { url(it) },
                o.optString("loadBg").takeIf { it.isNotEmpty() && it != "null" })
        }
    }

    // ---------- Fichas ----------
    // En memoria 30 min (la API las guarda 6 h): volver a enfocar un título en el inicio o abrir su ficha después de
    // verlo en la portada no gasta otra petición.
    private const val DETAILS_KEEP_MS = 30 * 60_000L
    private val detailsMem = object : LinkedHashMap<String, Pair<Long, Details>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Details>>?) = size > 80
    }

    /** La ficha si ya está en memoria (no pide nada). */
    fun detailsCached(type: String, id: String): Details? = synchronized(detailsMem) {
        detailsMem["$type:$id"]?.takeIf { System.currentTimeMillis() - it.first < (if (it.second.pend) PEND_KEEP_MS else DETAILS_KEEP_MS) && it.second.hasRelated }?.second
    }
    // 12-12: una ficha a medio traducir vale poco en memoria (en ~1 min la API ya la tiene en latino)
    private const val PEND_KEEP_MS = 60_000L

    /** 12-12: la ficha abierta salió a medio traducir: se pide otra vez (sin lo guardado). La nueva, o null si falla. */
    suspend fun refreshPending(type: String, id: String): Details? = withContext(Dispatchers.IO) {
        synchronized(detailsMem) { detailsMem.remove("$type:$id") }
        detailsEtag.remove("$type:$id")
        runCatching { fetchShared(type, id) }.getOrNull()
    }

    // 1.9.246 (pedido del usuario: «que abra rápido las fichas, optimiza al máximo»): cada ficha bajada queda también en
    // el equipo (filesDir/fichas, hasta 400). Abrir una ya vista sale al instante, aunque se haya cerrado la app: con
    // menos de 30 min se usa tal cual; más vieja (hasta 7 días) se muestra igual al instante y se renueva de fondo para la
    // próxima vez. Sin internet sirve la guardada aunque sea más vieja. Consumo: igual o menos (menos fichas pedidas).
    private const val DISK_FRESH_MS = 30 * 60_000L
    // 1.9.271: las fichas guardadas no vencen (antes 7 días: después se esperaba a internet); se renuevan de fondo si
    // tienen más de 30 min. Se guardan hasta 2.000 (las más viejas se borran primero; ~10–40 KB cada una)
    private const val DISK_KEEP_MS = Long.MAX_VALUE / 4
    private const val DISK_MAX = 2000
    @Volatile private var dir: java.io.File? = null
    private val bg = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    private val refreshing = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Dónde guardar las fichas (lo llama ensureConfig; también las pruebas). */
    fun useDir(ctx: Context) {
        val want = java.io.File(ctx.filesDir, "fichas")
        if (dir?.path != want.path) dir = want.apply { mkdirs() }
    }
    private fun detailsName(type: String, id: String) = "${if (type == "series") "s" else "m"}_${id.replace(RX_FILE_BAD, "_")}"
    // 22-11: binario ya armado con la huella de la API (BinCache); el .json de versiones anteriores se convierte una vez
    private fun detailsFile(type: String, id: String) = dir?.let { java.io.File(it, detailsName(type, id) + ".bin") }
    private fun detailsJson(type: String, id: String) = dir?.let { java.io.File(it, detailsName(type, id) + ".json") }
    private val detailsEtag = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** La ficha guardada en el disco y su huella (convierte la del formato viejo). */
    private fun diskDetails(type: String, id: String): Pair<String?, Details>? {
        val f = detailsFile(type, id) ?: return null
        BinCache.readDetails(f)?.let { return it }
        val j = detailsJson(type, id)?.takeIf { it.exists() } ?: return null
        val d = runCatching { parseDetails(JSONObject(j.readText()), type) }.getOrNull() ?: return null
        runCatching { val at = j.lastModified(); BinCache.writeDetails(f, d, null); f.setLastModified(at); j.delete() }
        return null to d
    }

    /** La ficha guardada en el equipo (memoria o disco, sin pedir nada); null si no hay. */
    suspend fun detailsLocal(type: String, id: String): Details? = withContext(Dispatchers.IO) {
        detailsCached(type, id) ?: readDisk(type, id)?.second
    }

    private fun readDisk(type: String, id: String): Pair<Long, Details>? = runCatching {
        val (etag, d) = diskDetails(type, id) ?: return null
        val f = detailsFile(type, id) ?: return null
        val age = System.currentTimeMillis() - f.lastModified()
        if (age > DISK_KEEP_MS) return null
        if (!d.hasRelated) return null // guardada antes de que la ficha trajera las sugerencias: se pide de nuevo
        if (etag != null) detailsEtag["$type:$id"] = etag
        synchronized(detailsMem) { detailsMem["$type:$id"] = f.lastModified() to d }
        age to d
    }.getOrNull()

    private fun writeDisk(type: String, id: String, d: Details, etag: String?) = runCatching {
        val f = detailsFile(type, id) ?: return@runCatching
        BinCache.writeDetails(f, d, etag)
        // Tope: se borran las más viejas (cada ~50 escrituras: listar 2.000 archivos en cada ficha costaba)
        if (++writes % 50 != 1) return@runCatching
        val all = f.parentFile?.listFiles()?.filter { it.name.endsWith(".bin") || it.name.endsWith(".json") } ?: return@runCatching
        if (all.size > DISK_MAX) all.sortedBy { it.lastModified() }.take(all.size - DISK_MAX).forEach { it.delete() }
    }
    @Volatile private var writes = 0

    // Sugerencias de un título (1.9.269–1.9.270, pedidos del usuario: «nada que ver con el título», «un título SIEMPRE
    // tiene que tener sugerencias» y «esto lo debe tener ya listo la API, el esfuerzo de la app debe ser nulo: es para TV
    // lentas»): vienen YA ARMADAS en la ficha (`related`: saga, recomendadas, parecidas y lo popular de sus géneros). La
    // app no pide ni calcula nada; una ficha guardada de antes, sin `related`, se vuelve a pedir una vez (`hasRelated`)
    fun related(d: Details): List<Item> = d.related.filter { it.id != d.id }

    // Último recurso (sin internet o la API no respondió): del mismo tipo, del inicio ya bajado. Nunca vacío
    fun relatedFallback(home: List<Row>, id: String, type: String, max: Int): List<Item> {
        val (own, rest) = home.partition { r -> r.items.any { it.id == id } }
        return (own + rest).flatMap { it.items }.filter { it.id != id && it.type == type && it.poster != null }.distinctBy { it.id }.take(max)
    }

    suspend fun details(type: String, id: String): Details = withContext(Dispatchers.IO) {
        detailsCached(type, id)?.let { return@withContext it }
        readDisk(type, id)?.let { (age, d) ->
            if (age > DISK_FRESH_MS && refreshing.add("$type:$id")) bg.launch { try { runCatching { fetchDetails(type, id) } } finally { refreshing.remove("$type:$id") } }
            return@withContext d
        }
        try { fetchShared(type, id) }
        catch (e: Exception) {
            // Sin internet: la guardada, aunque sea vieja
            runCatching { diskDetails(type, id)?.second }.getOrNull() ?: throw e
        }
    }

    // 22-11 (el usuario: «en fichas no visitadas sigue siendo lentito»; eligió «pedirlas antes»): las fichas de las
    // tarjetas que se ven en una fila se piden JUNTAS (GET /v1/details?ids=…, hasta 12) y quedan en memoria y en el equipo:
    // al hacer clic abren al instante. Se salta lo que ya está (memoria o equipo) y lo ya pedido en esta sesión. La API
    // entrega solo las ya armadas; las que falten se piden como siempre al abrirlas. Consumo: 1 petición por fila visitada
    private val prefetched = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val prefetchScope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    fun prefetchDetails(list: List<Pair<String, String>>) {
        if (base.isEmpty()) return
        val want = list.asSequence().filter { (t, id) -> id.isNotEmpty() && !id.startsWith("?") && (t == "movie" || t == "series") }
            .map { (t, id) -> "$t:$id" }.distinct()
            .filter { k -> k !in prefetched && synchronized(detailsMem) { detailsMem[k] } == null }
            .toList()
        if (want.isEmpty()) return
        // 09-12 (el usuario: «busca los cuellos de botella al abrir fichas»): si se abre una de estas fichas mientras el
        // pedido va en camino, la ficha ESPERA esta respuesta (fetchShared) en vez de hacer otro pedido desde cero; si
        // la ficha no vino (aún no armada en la API), la pide ella como siempre. Se anotan YA (antes de salir del hilo)
        val waiting = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Details>>()
        for (k in want) { val c = kotlinx.coroutines.CompletableDeferred<Details>(); if (detailsInflight.putIfAbsent(k, c) == null) waiting[k] = c }
        fun release(k: String) { waiting.remove(k)?.let { c -> detailsInflight.remove(k, c); c.completeExceptionally(NotInBatch()) } }
        prefetchScope.launch { try {
            val all = want.filter { k -> val (t, id) = k.split(':', limit = 2); detailsFile(t, id)?.exists() != true }
            want.filter { it !in all }.forEach(::release) // ya están en el equipo: no se espera nada
            if (all.isEmpty()) return@launch
            prefetched.addAll(all)
            for (todo in all.chunked(12)) {
                val mine = waiting
                runCatching {
                    val r = getCond(url("/v1/details", "ids=" + todo.joinToString(",") { enc(it) }), null, quick = false)
                    val items = JSONObject(r.text).optJSONObject("items") ?: return@runCatching
                    for (k in items.keys()) {
                        val (t, id) = k.split(':', limit = 2).takeIf { it.size == 2 } ?: continue
                        val d = runCatching { parseDetails(items.getJSONObject(k), t) }.getOrNull() ?: continue
                        if (!d.hasRelated) continue
                        synchronized(detailsMem) { if (detailsMem[k] == null) detailsMem[k] = System.currentTimeMillis() to d }
                        mine.remove(k)?.let { c -> detailsInflight.remove(k, c); c.complete(d) }
                        if (!d.pend) writeDisk(t, id, d, null) // 12-12: a medio traducir, no se guarda en el equipo
                    }
                }.onFailure { prefetched.removeAll(todo.toSet()) } // sin red: se vuelve a intentar la próxima vez
                todo.forEach(::release)
            }
        } finally { waiting.keys.toList().forEach(::release) } } // nunca deja a una ficha esperando
    }

    /** La ficha no vino en el pedido por adelantado: quien la esperaba la pide sola. */
    private class NotInBatch : Exception()

    // 22-11 (el usuario: «la ficha tarda mucho en abrir y queda mucho tiempo en negro»): si la ficha ya se está pidiendo
    // (foco quieto en la tarjeta, la portada del Catálogo, el clic), quien la pide de nuevo ESPERA esa misma respuesta en
    // vez de hacer otro pedido desde cero (antes, abrir la ficha mientras se preparaba volvía a esperar toda la red)
    private val detailsInflight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Details>>()
    private suspend fun fetchShared(type: String, id: String): Details {
        val key = "$type:$id"
        val mine = kotlinx.coroutines.CompletableDeferred<Details>()
        while (true) {
            val running = detailsInflight.putIfAbsent(key, mine) ?: break
            try { return running.await() } catch (_: NotInBatch) {} // 09-12: no vino en el lote: se pide sola
        }
        try {
            val d = fetchDetails(type, id)
            mine.complete(d)
            return d
        } catch (e: Exception) {
            mine.completeExceptionally(e); throw e
        } finally {
            detailsInflight.remove(key, mine)
        }
    }

    // ---------- Cambios de /mifuente al instante (21-11, pedido del usuario: «he cambiado los metadatos de algunas y no se
    // ve reflejado en la app; quiero que se vea de inmediato, incluso sin cerrar la app») ----------
    // Las fichas quedan 30 min en memoria y hasta 7 días en el equipo, y el inicio 5 min: un cambio no se veía. Al abrir
    // una ficha, el catálogo o la búsqueda se pregunta a la API qué títulos tienen cambios y cuándo (GET /v1/edits, una
    // lista chica; como mucho 1 vez cada 20 s); los que cambiaron desde la última vez se borran de lo guardado (memoria y
    // equipo), el inicio se vuelve a pedir y la búsqueda olvida lo recordado. Consumo: ≤ 1 petición cada 20 s mientras
    // se navega (la API la responde de memoria: casi siempre 0 lecturas)
    private const val EDITS_EVERY_MS = 20_000L
    @Volatile private var editsAt = 0L
    private val editsMutex = kotlinx.coroutines.sync.Mutex()

    /** Ids que cambiaron en /mifuente desde la última revisión (vacío si nada o si no se pudo preguntar). */
    suspend fun editsCheck(ctx: Context, force: Boolean = false): Set<String> = editsMutex.withLock {
        if (!force && System.currentTimeMillis() - editsAt < EDITS_EVERY_MS) return@withLock emptySet()
        if (base.isEmpty()) return@withLock emptySet()
        val res = runCatching { withContext(Dispatchers.IO) { JSONObject(get(url("/v1/edits"))) } }.getOrNull()
        val now = res?.optJSONObject("items") ?: return@withLock emptySet()
        // 14-12: títulos que la API sacó por un rato (Continuar viendo no los muestra, pero los recuerda)
        val hid = res.optJSONArray("hidden")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toSet() } ?: emptySet()
        val hidChanged = HiddenTitles.update(ctx, hid)
        editsAt = System.currentTimeMillis()
        val prefs = ctx.getSharedPreferences("edits", Context.MODE_PRIVATE)
        val before = runCatching { JSONObject(prefs.getString("items", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val changed = HashSet<String>()
        now.keys().forEach { id -> if (before.optLong(id, -1) != now.optLong(id)) changed.add(id) }
        before.keys().forEach { id -> if (!now.has(id)) changed.add(id) } // «volver a lo original»
        // 12-12 (Futurama: «Robots y abejas» mostraba la película de Bender): también van aquí las series a las que la API
        // les corrigió la numeración de capítulos. Lo guardado para reproducirlas (lo preparado, el último enlace bueno, el
        // plan y la fuente recordada) podía ser de OTRO capítulo: se olvida. La 1.ª vez con esta versión, de todos los de
        // la lista (las versiones anteriores ya habían anotado sus fechas sin borrar nada de esto)
        val firstForget = !prefs.getBoolean("prepForgot1", false)
        val forget = if (firstForget) HashSet<String>().also { s -> now.keys().forEach { s.add(it) } } else changed
        prefs.edit().putString("items", now.toString()).putBoolean("prepForgot1", true).apply()
        if (forget.isNotEmpty()) withContext(Dispatchers.IO) { dev.tvchile.app.Prep.forgetTitles(ctx, forget) }
        // La primera vez no se sabe qué tenía guardado: se borra lo de todos los títulos con cambios
        if (changed.isNotEmpty()) withContext(Dispatchers.IO) {
            for (id in changed) for (t in listOf("movie", "series")) {
                synchronized(detailsMem) { detailsMem.remove("$t:$id") }
                runCatching { detailsFile(t, id)?.delete(); detailsJson(t, id)?.delete() }; detailsEtag.remove("$t:$id")
            }
            homeAt = 0L // el inicio se vuelve a pedir (nombres y pósters)
            dev.tvchile.app.tv.LiveSearch.forget()
            dev.tvchile.app.tv.BackPick.forget(ctx, changed)
        }
        changed + hidChanged // la primera vez: todos los que tienen cambios (lo guardado antes pudo quedar viejo); y lo que se ocultó o volvió
    }

    // 22-11: con la huella de la guardada (si hay): si no cambió, 304 sin cuerpo y se sigue con la guardada (no se lee nada)
    private fun fetchDetails(type: String, id: String): Details {
        val kind = if (type == "series") "series" else "movies"
        val key = "$type:$id"
        val etag = detailsEtag[key]
        val r = getCond(url("/v1/$kind/${enc(id)}"), etag, quick = false)
        if (r.code == 304) {
            val saved = synchronized(detailsMem) { detailsMem[key]?.second } ?: diskDetails(type, id)?.second
            if (saved != null) {
                synchronized(detailsMem) { detailsMem[key] = System.currentTimeMillis() to saved }
                runCatching { detailsFile(type, id)?.setLastModified(System.currentTimeMillis()) }
                return saved
            }
            detailsEtag.remove(key)
            return fetchDetails(type, id)
        }
        val d = parseDetails(JSONObject(r.text), type)
        synchronized(detailsMem) { detailsMem[key] = System.currentTimeMillis() to d }
        // 12-12: a medio traducir (pend): ni al equipo ni con huella (la próxima vez se pide entera, ya en latino), y se
        // borra la copia vieja del equipo (si no, al volver a abrirla saldría esa)
        if (d.pend) { detailsEtag.remove(key); runCatching { detailsFile(type, id)?.delete() }; return d }
        if (r.etag != null) detailsEtag[key] = r.etag else detailsEtag.remove(key)
        writeDisk(type, id, d, r.etag)
        return d
    }

    private fun parseDetails(o: JSONObject, type: String): Details {
        val seasons = o.optJSONArray("seasons")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val s = arr.optJSONObject(i) ?: return@mapNotNull null
                val eps = s.optJSONArray("episodes") ?: JSONArray()
                Season(s.optInt("number"), (0 until eps.length()).map { j ->
                    val e = eps.getJSONObject(j)
                    Episode(e.optInt("season"), e.optInt("episode"), e.optString("title"),
                        text(e, "overview"), text(e, "thumbnail"), e.optDouble("rating").takeIf { it > 0 })
                })
            }
        } ?: emptyList()
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() && it != "null" } } ?: emptyList()
        return Details(
            o.optString("id"), o.optString("type").ifEmpty { type }, o.optString("title"),
            o.optInt("year").takeIf { it > 0 }, text(o, "poster"),
            text(o, "backdrop"), text(o, "logo")?.let(::pngLogo),
            text(o, "overview"),
            list("genres"),
            o.optDouble("rating").takeIf { !it.isNaN() && it > 0 },
            // La duración llega como "145 min" (Cinemeta) o como número: se toma el primer número
            RX_DIGITS.find(o.optString("runtime"))?.value?.toIntOrNull()?.takeIf { it > 0 },
            list("cast"),
            text(o, "trailer"), seasons, list("directors"),
            text(o, "age"), list("studio"), list("countries"), text(o, "language"), text(o, "originalTitle"),
            text(o, "released"), list("creators"), text(o, "status"), o.optInt("episodes").takeIf { it > 0 },
            list("backdrops"), text(o, "backPick"), o.optBoolean("edited"), o.optBoolean("logoDark"),
            items(o.optJSONArray("related")), o.has("related"), o.optBoolean("pend"),
            text(o, "keyArt"),
            o.optJSONObject("soon")?.let { Soon(it.optString("title"), it.optString("day"), it.optString("line"), it.optLong("at")) },
        )
    }

    // Texto de un campo; vacío o "null" (JSON null leído como texto) = no hay
    private fun text(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() && it != "null" }
    // 07-12: TMDB guarda algunos logos solo como SVG (Glide no los dibuja); pedido con .png lo entrega convertido
    private val SVG_TMDB = Regex("""^(https://image\.tmdb\.org/.*)\.svg$""", RegexOption.IGNORE_CASE)
    fun pngLogo(u: String): String = SVG_TMDB.matchEntire(u)?.let { it.groupValues[1] + ".png" } ?: u

    // 1.9.193 (pedido del usuario: «hay títulos que tienen portadas raras»): algunos pósters llegaban chicos (TMDB w185,
    // Cinemeta «small») y se veían borrosos en la TV: siempre el tamaño de las tarjetas (w342 / medium)
    internal fun posterOf(u: String?): String? = u?.replace("/t/p/w185/", "/t/p/w342/")?.replace("/t/p/w92/", "/t/p/w342/")?.replace("/t/p/w154/", "/t/p/w342/")
        ?.replace("metahub.space/poster/small/", "metahub.space/poster/medium/")

    internal fun items(arr: JSONArray?): List<Item> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            if (o.optString("id").isEmpty()) return@mapNotNull null
            Item(o.optString("id"), o.optString("type").ifEmpty { "movie" }, o.optString("title"),
                o.optInt("year").takeIf { it > 0 }, posterOf(text(o, "poster")), o.optBoolean("posterEdited"), o.optInt("rel") == 1)
        }
    }

    // Guarda en el servidor el m3u8 actual de un canal page:<url>, ya comprobado que reproduce, para todos (REGLA 1:
    // 1 escritura, solo cuando cambia). Falla en silencio: si no se pudo guardar, el canal igual se ve en este equipo.
    suspend fun saveResolved(id: Int, m3u8: String): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("action", "resolved").put("id", id).put("url", m3u8).toString()
            post(url("/v1/tv"), body)
        }
        Unit
    }

    private fun post(u: String, body: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json")
        return try {
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            text
        } finally { c.disconnect() }
    }

    // Ciudad de Cloudflare que atendió la última vez (22-11): va en los reportes de tiempos (TimingReport) para saber si a
    // Chile la atiende Santiago (SCL) u otra (en el plan gratis a veces São Paulo o Miami). Sale de la cabecera cf-ray
    // («…-SCL») que ya trae toda respuesta: 0 peticiones
    @Volatile var apiColo: String? = null
    @Volatile var webColo: String? = null
    private fun noteColo(u: String, ray: String?) = runCatching {
        val colo = ray?.substringAfterLast('-', "")?.takeIf { it.length in 3..4 } ?: return@runCatching
        if (base.isNotEmpty() && u.startsWith(base)) apiColo = colo else webColo = colo
    }

    private fun get(u: String): String = getCond(u, null, quick = false).text

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
