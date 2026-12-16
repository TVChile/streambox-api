package dev.tvchile.app.tv

import android.content.Context
import org.json.JSONObject

// Pósters livianos del inicio desde Cloudflare Pages (22-11, optimización extrema). La publicación de la web
// (scripts/home-snapshot.mjs) deja el póster oficial de Cinemeta de cada título del inicio achicado al tamaño de las
// tarjetas (300x450, WebP ~15–25 KB; el original es un JPEG de 500x750 de ~60 KB) en tvchile.pages.dev/home/p/<id>.webp
// y la lista de cuáles hay en home/p/list.json. Las tarjetas usan la copia solo para esos títulos y, si falla, el
// original (Card.alt). La lista se guarda en el equipo y se renueva con su huella (304 si no cambió) como mucho cada 6 h,
// al renovarse el inicio. Consumo: 0 Worker/D1; 1 pedido chico a Pages cada 6 h; menos datos y menos trabajo por póster.
object PosterMirror {
    private const val EVERY_MS = 6 * 3600_000L
    @Volatile private var ids: Set<String>? = null
    @Volatile private var loading = false
    private var app: Context? = null

    private fun file(ctx: Context) = java.io.File(ctx.filesDir, "poster_mirror.json")

    /** Lee la lista guardada (una vez, de fondo, al abrir la app). */
    fun init(ctx: Context) {
        app = ctx.applicationContext
        if (ids != null || loading) return
        loading = true
        // 16-12: desde el arranque de fondo (Boot) se lee aquí mismo; desde la pantalla, en un hilo de fondo (Bg)
        val job = { runCatching { load(ctx.applicationContext) }; loading = false }
        if (dev.tvchile.app.Bg.onMain()) dev.tvchile.app.Bg.thread("poster-mirror", android.os.Process.THREAD_PRIORITY_LOWEST) { job() } else job()
    }

    private fun load(ctx: Context) {
        val f = file(ctx)
        ids = if (f.exists()) parse(f.readText()) else emptySet()
    }

    private fun parse(text: String): Set<String> = runCatching {
        val a = JSONObject(text).optJSONArray("ids") ?: return@runCatching emptySet()
        HashSet<String>(a.length() * 2).apply { for (i in 0 until a.length()) add(a.optString(i)) }
    }.getOrDefault(emptySet())

    /** La copia liviana del póster, o null si no hay. */
    fun url(id: String): String? = if (!off && ids?.contains(id) == true) "${Api.webUrl().trimEnd('/')}/home/p/$id.webp" else null

    // 16-12 (el usuario: «los pósters demoran demasiado»): la lista decía que había copias que en Pages ya no estaban (la
    // publicación rápida salía sin ellas) y la app pedía cada una, recibía la página HTML de Pages y recién después el
    // original: dos viajes por póster. Una copia que no está apaga las copias en esta apertura y la lista se vuelve a
    // revisar en 30 min (con la comprobación de abajo)
    @Volatile private var off = false
    fun broken() {
        if (off) return
        off = true
        app?.getSharedPreferences("tv", Context.MODE_PRIVATE)?.edit()?.putLong("pmAt2", System.currentTimeMillis() - EVERY_MS + 30 * 60_000L)?.apply()
    }

    // ¿Una copia de la lista está de verdad en Pages? (1 pedido chico: solo la cabecera)
    private fun check(set: Set<String>?): Boolean {
        val id = set?.firstOrNull() ?: return false
        return runCatching {
            val req = okhttp3.Request.Builder().url("${Api.webUrl().trimEnd('/')}/home/p/$id.webp").head().build()
            dev.tvchile.app.Net.imageClient.newCall(req).execute().use { it.isSuccessful && it.header("Content-Type").orEmpty().startsWith("image/") }
        }.getOrDefault(false)
    }

    /** Renueva la lista si tiene más de 6 h (de fondo; con huella). */
    fun refresh(ctx: Context?) {
        val c = (ctx ?: app)?.applicationContext ?: return
        if (android.os.Build.FINGERPRINT == "robolectric") return
        val prefs = c.getSharedPreferences("tv", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("pmAt2", 0) < EVERY_MS) return
        prefs.edit().putLong("pmAt2", System.currentTimeMillis()).apply()
        dev.tvchile.app.BgThread({
            runCatching {
                val etag = if (file(c).exists() && !off) prefs.getString("pmEtag", null) else null
                // 16-12: con una marca de la hora (de a 6 h) en la dirección: Cloudflare llegó a entregar una lista de hace 3 días
                val r = Api.getRawCond("${Api.webUrl().trimEnd('/')}/home/p/list.json?t=${System.currentTimeMillis() / EVERY_MS}", etag)
                if (r.code == 304) { if (off && check(ids)) off = false; return@runCatching }
                val set = parse(r.text)
                if (set.isEmpty()) return@runCatching // Pages responde su página de inicio a lo que no existe
                // 16-12: antes de usarla, se comprueba que una copia de la lista exista de verdad (una imagen, no la página)
                if (!check(set)) { ids = emptySet(); off = true; return@runCatching }
                file(c).writeText(r.text)
                ids = set; off = false
                prefs.edit().putString("pmEtag", r.etag).apply()
            }
        }, "poster-mirror").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }
}
