package dev.tvchile.app.tv

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.posterFit

/**
 * Carátulas listas antes de llegar a ellas, como Netflix (1.9.514, pedido del usuario 27-12: «que las carátulas ya estén
 * cargadas, que no tarden en cargar»). La usan el Catálogo de la TV y el inicio del celular (que antes no adelantaba nada):
 *  - CERCA (las 3 filas que siguen y lo que viene a la derecha): quedan EN MEMORIA, así salen dibujadas en el mismo cuadro.
 *    Es una fila propia que se rearma con cada movimiento: siempre se baja primero lo más próximo a donde se está.
 *  - LEJOS (el comienzo de TODAS las demás filas, de arriba a abajo): bajadas y ya achicadas en el disco del equipo;
 *    salen en milisegundos. Solo con wifi o cable (con datos móviles, solo lo cercano).
 * MISMA receta que la tarjeta (tamaño, recorte, formato): si no, Glide las toma por otra imagen. De a pocas a la vez y con
 * prioridad baja: lo que está en pantalla siempre va primero; con la pantalla tapada se detiene (no le quita internet al
 * video). Cada carátula una vez por apertura. Consumo: 0 peticiones a la API; ~30–40 KB por carátula, una sola vez (después
 * salen del disco).
 */
class PosterAhead(ctx: Context, private val w: Int, private val h: Int, private val corner: Int = 0, private val tv: Boolean = false) {
    private class Job(val url: String, val alt: String?, val mem: Boolean)

    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var near = ArrayDeque<Job>()
    // 01-01-2027: lo lejano se saca de a una, recién cuando le toca (antes, en CADA cambio de fila se armaba de nuevo la lista de
    // todas las carátulas del Catálogo —más de mil— en el hilo de la pantalla: era lo que lo trababa)
    private var far: Iterator<Card> = emptyList<Card>().iterator()
    private var farOf = 0 to 0
    private val onDisk = HashSet<String>()
    // Lo último puesto en memoria (con tope: lo más viejo ya lo pudo soltar Glide y se vuelve a poner al acercarse)
    private val inMem = LinkedHashSet<String>()
    private val memMax = if (BackSize.tight) 40 else 80
    private var running = 0
    private var paused = false
    private val calm = tv && Calm.device(app)
    private val max = if (calm) 2 else if (BackSize.tight) 3 else 4
    // 01-01-2027 (el usuario: «ultrapegada»): lo LEJANO (abrir, achicar y guardar cientos de carátulas) competía con lo que se
    // estaba moviendo. En la TV solo avanza con el control quieto y de a pocas; lo cercano sigue siempre
    private val born = android.os.SystemClock.uptimeMillis()
    private val farRest = if (calm) 4_000L else 1_200L
    private val farMax = if (calm) 1 else if (tv) 2 else max
    private val again = Runnable { pump() }
    private val metered by lazy { runCatching { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered }.getOrDefault(true) }

    /** [rows]: las filas de tarjetas; [at]: la última a la vista; [right]: hasta qué tarjeta se ve en esa fila; [seen]: cuántas caben. */
    fun update(rows: List<List<Card>>, at: Int, right: Int, seen: Int) {
        if (rows.isEmpty()) return
        val a = at.coerceIn(0, rows.lastIndex)
        near = ArrayDeque(plan(rows, a, right, seen).mapNotNull { job(it, true) })
        val of = rows.size to System.identityHashCode(rows.last())
        if (of != farOf && !metered) { farOf = of; far = farPlan(rows, a, seen).iterator() }
        pump()
    }

    fun pause() { paused = true; main.removeCallbacks(again) }
    fun resume() { paused = false; inMem.clear(); pump() } // al volver, la memoria pudo soltarse: lo cercano se vuelve a poner (del disco)

    private fun job(c: Card, mem: Boolean): Job? {
        if (c.wide || c.id.isEmpty()) return null
        val main = posterFit(c.image, h)?.takeIf { it.isNotBlank() }; val alt = posterFit(c.alt, h)?.takeIf { it.isNotBlank() }
        val url = main ?: alt ?: return null
        if (url in inMem || (!mem && url in onDisk)) return null
        return Job(url, alt?.takeIf { it != url }, mem)
    }

    private fun pump() {
        while (!paused && running < max) {
            val j = near.removeFirstOrNull() ?: run {
                if (!far.hasNext() || running >= farMax) return
                val left = if (tv) farRest - minOf(Calm.restMs(), android.os.SystemClock.uptimeMillis() - born) else 0L
                if (left > 0) { main.removeCallbacks(again); main.postDelayed(again, left + 50); return }
                var f: Job? = null; var n = 0
                while (f == null && far.hasNext() && n++ < 200) f = job(far.next(), false)
                f ?: return
            }
            if (j.url in inMem || (!j.mem && j.url in onDisk)) continue
            onDisk.add(j.url); if (j.mem) { inMem.add(j.url); while (inMem.size > memMax) inMem.remove(inMem.first()) }
            running++
            var done = false
            // 29-12: la espera de seguridad se quita al terminar (antes quedaba 20 s pendiente por CADA carátula)
            var safety: Runnable? = null
            val free: () -> Unit = { if (!done) { done = true; safety?.let { main.removeCallbacks(it) }; running--; pump() } }
            safety = Runnable { free() }.also { main.postDelayed(it, 20_000) } // por si una nunca avisa
            runCatching { load(j) { main.post { free() } } }.onFailure { main.post { free() } }
        }
    }

    private fun load(j: Job, end: () -> Unit) {
        val g = Glide.with(app)
        // Lo lejano solo se BAJA (sin abrirla ni achicarla: eso es procesador); se abre al acercarse
        if (!j.mem) {
            fun get(url: String, last: Boolean) { g.downloadOnly().load(url).priority(Priority.LOW).listener(object : RequestListener<java.io.File> {
                override fun onLoadFailed(e: GlideException?, model: Any?, t: Target<java.io.File>, first: Boolean): Boolean {
                    if (!last && j.alt != null) main.post { runCatching { get(j.alt, true) }.onFailure { end() } } else end()
                    return false
                }
                override fun onResourceReady(r: java.io.File, model: Any, t: Target<java.io.File>?, ds: DataSource, first: Boolean): Boolean { end(); return false }
            }).submit() }
            get(j.url, false); return
        }
        fun req(url: String): com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> = BlackCorners.crop(g.load(url).diskCacheStrategy(DiskCacheStrategy.ALL), corner).override(w, h).priority(Priority.LOW)
        fun watch(last: Boolean): RequestListener<android.graphics.drawable.Drawable> = object : RequestListener<android.graphics.drawable.Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, t: Target<android.graphics.drawable.Drawable>, first: Boolean): Boolean {
                if (!last && j.alt != null) main.post { runCatching { req(j.alt).listener(watch(true)).preload(w, h) }.onFailure { end() } } else end()
                return false
            }
            // 31-12 (el usuario: «en la TV box el catálogo igual es superlento»): la carátula se sube YA a la tarjeta gráfica
            // (en otro hilo, Android 7+), no en el cuadro en que entra a la pantalla mientras se desliza
            override fun onResourceReady(r: android.graphics.drawable.Drawable, model: Any, t: Target<android.graphics.drawable.Drawable>?, ds: DataSource, first: Boolean): Boolean { (r as? android.graphics.drawable.BitmapDrawable)?.bitmap?.prepareToDraw(); end(); return false }
        }
        req(j.url).listener(watch(false)).preload(w, h)
    }

    companion object {
        const val NEAR_ROWS = 3

        /** Lo cercano, en el orden en que hace falta: la fila de abajo, lo de la derecha, las otras 2 de abajo y la de arriba. */
        fun plan(rows: List<List<Card>>, at: Int, right: Int, seen: Int): List<Card> {
            val out = ArrayList<Card>()
            rows.getOrNull(at + 1)?.let { out += it.take(seen) }
            rows.getOrNull(at)?.let { out += it.drop(right + 1).take(seen) }
            for (r in at + 2..at + NEAR_ROWS) rows.getOrNull(r)?.let { out += it.take(seen) }
            rows.getOrNull(at - 1)?.let { out += it.take(seen) }
            return out.filter { !it.wide && it.id.isNotEmpty() }
        }

        /** Lo lejano: el comienzo de cada fila, primero las de más abajo de donde se está. */
        fun farPlan(rows: List<List<Card>>, at: Int, seen: Int): List<Card> =
            (rows.drop(at + 1 + NEAR_ROWS) + rows.take(at)).flatMap { it.take(seen) }.filter { !it.wide && it.id.isNotEmpty() }
    }
}
