package dev.tvchile.app.tv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Canales simulados 24/7 (29-11, pedido del usuario: «un canal 24/7 de Heidi donde todos los equipos vean lo mismo, como
 * un canal en vivo, con todos los episodios en orden»). En /tv el canal lleva la dirección `sim:<nombre>` (p. ej.
 * `sim:heidi`) y su grilla vive en Pages (`/sim/<nombre>.json`): los capítulos en orden con su duración y su video. Cada
 * equipo calcula con SU reloj qué capítulo va y en qué segundo (`epoch` = comienzo del capítulo 1; la vuelta se repite),
 * así todos ven lo mismo sin que ningún servidor emita nada. El reproductor recibe el capítulo actual (desde ese segundo)
 * y los 2 siguientes en lista: pasa de uno a otro solo; al terminar la lista se vuelve a calcular.
 *
 * Consumo (REGLA 1): la grilla, 1 pedido a Pages cada 1 h por equipo, solo mientras se ve el canal (se guarda en el equipo); los capítulos con video
 * directo (gumlet), 0 a la API; los de un bucket de Mi fuente (`play`), 1 pedido a la API por capítulo (enlace firmado,
 * guardado 12 h en memoria). 0 lecturas de D1 extra salvo ese play.
 *
 * Capítulos de NetMirror (`nm` = id del capítulo; `ott` = su espejo: «nf» Netflix, de fábrica, o «pv» Prime Video; «Mundo Natural», 29-11): el enlace va atado
 * a la IP de quien lo pide y vence, así que lo saca CADA equipo al llegar el capítulo (NetMirror.byId: 1–2 pedidos a su
 * API + la lista) y se recuerda 20 min. Como vence, un capítulo de NetMirror va solo en la lista (el siguiente se saca al
 * terminar). La lista principal queda con solo el audio latino (SimMaster).
 */
object SimChannel {
    fun isSim(url: String?) = url != null && url.startsWith("sim:", ignoreCase = true)
    fun nameOf(url: String) = url.substringAfter(':').trim().lowercase().filter { it.isLetterOrDigit() || it == '-' }

    class Item(val s: Int, val e: Int, val title: String, val dur: Long, val url: String?, val play: String?, val nm: String? = null, val ott: String = "nf")
    class Sched(val epoch: Long, val items: List<Item>, val at: Long) { val total = items.sumOf { it.dur } }
    /** Qué poner: los videos desde el capítulo actual y desde qué milisegundo del primero. [items] son los capítulos de
     *  esos videos (mismo orden) y [contentStart] la hora «del canal» que corresponde al segundo 0 del primero: con eso se
     *  sabe cuánto va atrasado lo que se ve respecto del vivo (pausar y retroceder, 1.9.300). */
    class Plan(val urls: List<String>, val startMs: Long, val index: Int, val items: List<Item> = emptyList(), val contentStart: Long = 0L,
               val ua: String? = null, val headers: Map<String, String> = emptyMap())
    /** Un capítulo que ya pasó (o el que va): cuándo empezó en la hora del canal. */
    class Past(val item: Item, val startedAt: Long)

    // 1.9.299 (pedido del usuario): cada 1 h (antes 6 h), así un capítulo cambiado en la grilla llega pronto
    private const val REFRESH_MS = 3600_000L
    private const val LINK_MS = 12 * 3600_000L
    private val mem = ConcurrentHashMap<String, Sched>()
    private val links = ConcurrentHashMap<String, Pair<String, Long>>() // play → (enlace firmado, cuándo)
    private const val NM_MS = 20 * 60_000L
    private val nmLinks = ConcurrentHashMap<String, Pair<dev.tvchile.app.NetMirror.Video, Long>>() // id → (video, cuándo)
    @Volatile internal var nowOverride: (() -> Long)? = null // solo pruebas
    /** La hora del canal (la del equipo; en las pruebas, la fijada). */
    fun now() = nowOverride?.invoke() ?: System.currentTimeMillis()

    fun parse(text: String, at: Long = System.currentTimeMillis()): Sched? = runCatching {
        val o = JSONObject(text)
        val arr = o.getJSONArray("items")
        val items = (0 until arr.length()).map { i ->
            val x = arr.getJSONObject(i)
            Item(x.optInt("s", 1), x.optInt("e", i + 1), x.optString("t"), x.getLong("dur"),
                x.optString("url").takeIf { it.isNotBlank() }, x.optString("play").takeIf { it.isNotBlank() },
                x.optString("nm").takeIf { it.isNotBlank() }, x.optString("ott").ifBlank { "nf" })
        }.filter { it.dur > 0 && (it.url != null || it.play != null || it.nm != null) }
        if (items.isEmpty()) null else Sched(o.getLong("epoch"), items, at)
    }.getOrNull()

    /** Capítulo que va en [now] y cuánto lleva (ms). */
    fun locate(s: Sched, now: Long): Pair<Int, Long> {
        var pos = ((now - s.epoch) % s.total + s.total) % s.total
        var i = 0
        while (i < s.items.size - 1 && pos >= s.items[i].dur) { pos -= s.items[i].dur; i++ }
        return i to pos
    }

    private fun file(ctx: Context, name: String) = File(ctx.filesDir, "sim_$name.json")

    private suspend fun sched(ctx: Context, name: String): Sched? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        mem[name]?.takeIf { now - it.at < REFRESH_MS }?.let { return@withContext it }
        // Del equipo (sale al instante); si tiene más de 1 h se vuelve a pedir y, si falla, sirve la guardada
        val f = file(ctx, name)
        val saved = if (f.exists()) runCatching { parse(f.readText(), f.lastModified()) }.getOrNull() else null
        if (saved != null && now - saved.at < REFRESH_MS) { mem[name] = saved; return@withContext saved }
        val fresh = runCatching {
            val t = Api.getRaw("${Api.webUrl().trimEnd('/')}/sim/$name.json")
            parse(t, now)?.also { runCatching { f.writeText(t) } }
        }.getOrNull()
        (fresh ?: saved)?.also { mem[name] = it }
    }

    private suspend fun nmOf(ctx: Context, id: String, ott: String): dev.tvchile.app.NetMirror.Video? {
        nmLinks[id]?.takeIf { System.currentTimeMillis() - it.second < NM_MS }?.let { return it.first }
        val v = withContext(Dispatchers.IO) {
            runCatching { dev.tvchile.app.NetMirror.init(ctx); dev.tvchile.app.NetMirror.byId(id, ott) }.getOrNull()
        } ?: return null
        v.master?.let { SimMaster.put(v.url, SimMaster.onlyLatino(it, v.latinoName)) }
        nmLinks[id] = v to System.currentTimeMillis()
        return v
    }

    private suspend fun urlOf(ctx: Context, it: Item): String? {
        it.url?.let { u -> return u }
        it.nm?.let { id -> return nmOf(ctx, id, it.ott)?.url }
        val p = it.play ?: return null
        links[p]?.takeIf { System.currentTimeMillis() - it.second < LINK_MS }?.let { return it.first }
        val u = runCatching { JSONObject(Api.apiText(ctx, p)).optString("url").takeIf { it.startsWith("http") } }.getOrNull() ?: return null
        links[p] = u to System.currentTimeMillis()
        return u
    }

    /** Lo que hay que reproducir AHORA en el canal `sim:<nombre>` (null si no se pudo). */
    /** [shift]: cuánto atrasado respecto del vivo (0 = en vivo; pausar y retroceder lo suben, 1.9.300). */
    suspend fun plan(ctx: Context, url: String, shift: Long = 0L): Plan? {
        val s = sched(ctx, nameOf(url)) ?: return null
        val now = now() - shift.coerceAtLeast(0L)
        var (i, pos) = locate(s, now)
        // A menos de 3 s del final: se parte con el siguiente (no vale la pena abrir un video para 3 s)
        if (s.items[i].dur - pos < 3000) { i = (i + 1) % s.items.size; pos = 0 }
        val urls = ArrayList<String>(3)
        // Un capítulo de NetMirror va solo (su enlace vence y lleva sus cabeceras); los demás, hasta 3 seguidos
        s.items[i].nm?.let { id ->
            val v = nmOf(ctx, id, s.items[i].ott) ?: return null
            return Plan(listOf(v.url), pos, i, listOf(s.items[i]), now - pos, dev.tvchile.app.NetMirror.UA, v.headers)
        }
        for (k in 0 until minOf(3, s.items.size)) {
            if (k > 0 && s.items[(i + k) % s.items.size].nm != null) break
            val u = urlOf(ctx, s.items[(i + k) % s.items.size])
            if (u == null) { if (k == 0) return null else break }
            SimMaster.file(u)
            urls += u
        }
        val its = urls.indices.map { s.items[(i + it) % s.items.size] }
        return Plan(urls, pos, i, its, now - pos)
    }

    /** Los [n] capítulos anteriores al que va en la hora del canal [at] y ese mismo (el último), con cuándo empezó cada
     *  uno. Sale de la grilla ya guardada (0 pedidos); null si todavía no se leyó. */
    fun history(url: String, at: Long, n: Int = 10): List<Past>? {
        val s = mem[nameOf(url)] ?: return null
        val (i, pos) = locate(s, at)
        val out = ArrayList<Past>(n + 1)
        var start = at - pos
        var k = i
        out += Past(s.items[k], start)
        repeat(minOf(n, s.items.size - 1)) {
            k = (k - 1 + s.items.size) % s.items.size
            start -= s.items[k].dur
            out += Past(s.items[k], start)
        }
        return out.reversed()
    }
}
