package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Bitmap
import com.bumptech.glide.Glide
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Elegir el mejor fondo (1.9.222, pedido del usuario: «que priorice fondos donde lo mejor aparezca a la derecha»,
// «que lo haga extremadamente rápido»). La izquierda de la pantalla la tapa el degradado negro del texto, así que un
// fondo con la cara o lo importante a la izquierda se pierde. La API manda hasta 6 fondos de TMDB (misma consulta, 0
// peticiones nuevas); aquí se bajan EN MINIATURA y a la vez (w300, ~10–15 KB c/u, quedan en el disco de Glide), se
// mide el detalle de la mitad derecha y se elige. Cinemeta (el de siempre) gana los empates (20 %), así no se cambia
// por nada. La elección es PARA SIEMPRE y se COMPARTE entre equipos (pedido del usuario): el primero que elige la avisa
// a la API (`/backpick`, una vez) y la ficha la trae a todos (`backPick`); además queda en el equipo, así el Catálogo
// la usa al instante sin esperar la ficha.
object BackPick {
    private const val PREFS = "backpick"
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "fondo-elegir").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }
    // 14-12 (el usuario: «a veces el fondo demora mucho y tengo que salir y volver a entrar»): el aviso a la API va en
    // su propio hilo; antes ocupaba un hilo de elegir hasta 16 s y la ficha que se abría quedaba esperando en la fila
    private val share = Executors.newSingleThreadExecutor { r -> Thread(r, "fondo-avisar").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }
    private val waiting = HashMap<String, MutableList<(String) -> Unit>>() // títulos eligiéndose y quién espera

    /** 21-11: títulos cambiados en /mifuente: se olvida el fondo elegido en el equipo (vale el de la ficha nueva). */
    fun forget(ctx: Context, ids: Collection<String>) {
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        ids.forEach { e.remove(it) }
        e.apply()
    }

    /** El fondo ya elegido para este título (o null si aún no se eligió). */
    fun chosen(ctx: Context, id: String): String? {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(id, null) ?: return null
        return raw.substringAfter('|').takeIf { it.startsWith("http") }
    }

    /**
     * 1.9.246 (pedido del usuario: «no quiero que cambien de fondo, muestra 1 y luego otro»): el fondo que SEGURO se va a
     * usar para esta ficha, sin elegir nada (el compartido por la API manda sobre el guardado en el equipo); null si
     * todavía hay que elegirlo. Sin ficha no se sabe (otro equipo pudo elegir otro), así que nunca se adelanta uno.
     */
    fun known(ctx: Context, d: Api.Details): String? {
        d.backPick?.let { return it }
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(d.id, null)
        if (!d.edited && raw?.startsWith("e") == true) return null
        chosen(ctx, d.id)?.let { return it }
        val base = CatalogUi.backdropOf(d.id) ?: d.backdrop
        val cands = (listOfNotNull(base) + d.backdrops.map { "https://image.tmdb.org/t/p/w1280$it" }).distinct()
        return if (cands.size < 2) cands.firstOrNull() else null
    }

    /** Elige de fondo (si hace falta) y avisa en el hilo principal con el fondo elegido. */
    fun pick(ctx: Context, d: Api.Details, low: Boolean = false, done: (String) -> Unit = {}) {
        val app = ctx.applicationContext
        // El de la ficha (compartido, o elegido a mano) manda sobre lo guardado en el equipo: 0 miniaturas
        d.backPick?.let { if (chosen(app, d.id) != it) save(app, d.id, it, d.edited); done(it); return }
        // 1.9.228: un fondo puesto a mano en /mifuente que ya se quitó no se sigue usando
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!d.edited && prefs.getString(d.id, null)?.startsWith("e") == true) prefs.edit().remove(d.id).apply()
        chosen(app, d.id)?.let { done(it); return }
        val base = CatalogUi.backdropOf(d.id) ?: d.backdrop
        val cands = (listOfNotNull(base) + d.backdrops.map { "https://image.tmdb.org/t/p/w1280$it" }).distinct()
        if (cands.size < 2) { cands.firstOrNull()?.let(done); return }
        // 1.9.224: si ya se está eligiendo (p. ej. desde el Catálogo), se espera ese resultado
        synchronized(waiting) { waiting[d.id]?.let { it.add(done); return }; waiting[d.id] = mutableListOf(done) }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        fun finish(u: String?) { val l = synchronized(waiting) { waiting.remove(d.id) } ?: return; if (u != null) main.post { l.forEach { it(u) } } }
        pool.execute {
            try {
                // Todas las miniaturas a la vez (Glide las baja en paralelo); tope 1,5 s en total (1.9.246: antes 2,5 s,
                // con la ficha en negro mientras tanto)
                // 12-12: elegido de fondo (un título que aún no se abre): las miniaturas después de lo que está a la vista
                val prio = if (low) com.bumptech.glide.Priority.LOW else com.bumptech.glide.Priority.NORMAL
                val futures = cands.map { u -> u to Glide.with(app).asBitmap().load(thumb(u)).override(64, 36).priority(prio).submit() }
                val deadline = System.currentTimeMillis() + 1500
                var best: String? = null; var bestScore = -1.0
                for ((u, f) in futures) {
                    val b = runCatching { f.get(maxOf(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS) }.getOrNull() ?: continue
                    val s = score(b) * (if (u == base) 1.2 else 1.0)
                    if (s > bestScore) { bestScore = s; best = u }
                }
                futures.forEach { (_, f) -> runCatching { Glide.with(app).clear(f) } }
                val win = best ?: base ?: cands.first()
                save(app, d.id, win)
                finish(win) // 1.9.246: se avisa YA (antes después de avisar a la API, que podía tardar)
                // Se comparte con todos los equipos (1 pedido, una vez por título)
                share.execute { runCatching {
                    val path = if (d.type == "series") "series" else "movies"
                    val c = java.net.URL("${Api.base().trimEnd('/')}/v1/$path/${d.id}/backpick?u=" + java.net.URLEncoder.encode(win, "UTF-8") +
                        "&key=" + java.net.URLEncoder.encode(Api.key(), "UTF-8")).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
                } }
                // El grande queda bajado al disco ya achicado: al abrir la ficha sale al instante
                runCatching { CatalogUi.preloadBackUrl(app, win, low) } // 1.9.235: la misma receta que al mostrarlo
            } finally { finish(base ?: cands.firstOrNull()) }
        }
    }

    // «e» delante: fondo puesto a mano en /mifuente (si después se quita, se olvida)
    private fun save(ctx: Context, id: String, u: String, edited: Boolean = false) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(id, "${if (edited) "e" else ""}${System.currentTimeMillis()}|$u").apply()

    internal fun thumb(u: String) = u.replace("/t/p/w1280/", "/t/p/w300/").replace("/t/p/original/", "/t/p/w300/")
        .replace("metahub.space/background/medium/", "metahub.space/background/small/")

    /**
     * Cuánto «se ve algo» en la mitad derecha (de 55 % a 100 % del ancho): contraste local (bordes) y variedad de tonos,
     * con castigo si está casi negra o quemada (blanca). La mitad izquierda no importa (la tapa el degradado).
     */
    internal fun score(b: Bitmap): Double {
        val w = b.width; val h = b.height
        val x0 = (w * 0.55).toInt()
        var sum = 0.0; var sum2 = 0.0; var edges = 0.0; var n = 0
        fun lum(p: Int) = 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
        for (y in 0 until h) for (x in x0 until w) {
            val l = lum(b.getPixel(x, y)); sum += l; sum2 += l * l; n++
            if (x + 1 < w) edges += Math.abs(l - lum(b.getPixel(x + 1, y)))
            if (y + 1 < h) edges += Math.abs(l - lum(b.getPixel(x, y + 1)))
        }
        if (n == 0) return 0.0
        val mean = sum / n; val sd = Math.sqrt(maxOf(0.0, sum2 / n - mean * mean))
        var s = edges / n + sd * 0.5
        if (mean < 25) s *= 0.4 // casi negro
        if (mean > 215) s *= 0.4 // quemado
        return s
    }
}
