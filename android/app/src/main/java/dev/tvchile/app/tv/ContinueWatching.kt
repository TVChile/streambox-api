package dev.tvchile.app.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

// "Continuar viendo" en el equipo (sin API, igual que en la web). Lo guarda el reproductor (PlayerActivity.onPause,
// solo cuando viene de la app nativa: req.native=true) y lo lee la pantalla de inicio. Máximo 30 títulos.
object ContinueWatching {
    private const val MAX = 30
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)

    // id del título (ttXXXX) desde el path "/movies/ttX" o "/series/ttX"
    private fun idOf(path: String) = path.substringAfterLast('/')

    fun save(ctx: Context, req: JSONObject, posMs: Long, durMs: Long) {
        val path = req.optString("path")
        val id = idOf(path)
        if (id.isEmpty()) return
        val type = if (path.contains("/series/")) "series" else "movie"
        val pos = posMs / 1000.0
        val dur = durMs / 1000.0
        val all = load(ctx)
        val before = all.firstOrNull { it.optString("id") == id }
        val list = all.filter { it.optString("id") != id }.toMutableList()
        // Terminado (>93 %) o casi al empezar (<30 s): una película no queda en "Continuar viendo"
        val done = dur > 0 && pos / dur > 0.93
        val tooEarly = pos < 30
        fun entry(season: Int, episode: Int, epTitle: String, p: Double, d: Double) = JSONObject().apply {
            put("id", id)
            put("type", type)
            put("title", req.optString("name").ifEmpty { req.optString("title") })
            put("poster", req.optString("poster"))
            put("backdrop", req.optString("backdrop"))
            req.optString("showBackdrop").takeIf { it.isNotEmpty() }?.let { put("showBackdrop", it) }
            put("pos", p)
            put("dur", d)
            put("at", System.currentTimeMillis())
            // 13-12: si estaba anclado, sigue anclado en su lugar
            if (before?.optBoolean("pin") == true) { put("pin", true); put("pinAt", before.optInt("pinAt")) }
            if (type == "series") {
                put("season", season)
                put("episode", episode)
                put("epTitle", epTitle)
            }
        }
        if (type == "series") {
            // 1.9.293 (pedido del usuario: «paso del capítulo 3 al 4, salgo y no se muestra en continuar viendo»):
            // una serie ya empezada no se borra por haber visto poco del capítulo nuevo: queda en ESE capítulo;
            // y un capítulo terminado deja la serie lista en el siguiente (si se sabe cuál es)
            val s = req.optInt("season"); val e = req.optInt("episode")
            if (done) {
                nextEpisode(req, s, e)?.let { (ns, ne, nt) -> list.add(0, entry(ns, ne, nt, 0.0, 0.0)) }
            } else if (!tooEarly || before != null) {
                list.add(0, entry(s, e, req.optString("title"), pos, dur))
            }
        } else if (!done && !tooEarly) {
            list.add(0, entry(0, 0, "", pos, dur))
        }
        save(ctx, placePinned(list).take(MAX))
    }

    // 13-12 (pedido del usuario: «una opción de anclar, que quede siempre en su posición donde se dejó; si termino la
    // película o serie, que ya no aparezca»): lo anclado vuelve a su lugar (pinAt) cuando lo recién visto pasa adelante;
    // lo demás queda en su orden. Terminar un título lo saca igual que antes (una serie sigue en el capítulo siguiente).
    private fun placePinned(list: List<JSONObject>): List<JSONObject> {
        val pinned = list.filter { it.optBoolean("pin") }.sortedBy { it.optInt("pinAt") }
        if (pinned.isEmpty()) return list
        val out = list.filter { !it.optBoolean("pin") }.toMutableList()
        for (o in pinned) out.add(o.optInt("pinAt").coerceIn(0, out.size), o)
        return out
    }

    // Tras un cambio hecho a mano (mover, quitar, anclar), lo anclado queda anclado donde está ahora
    private fun keepPins(list: List<JSONObject>): List<JSONObject> {
        list.forEachIndexed { i, o -> if (o.optBoolean("pin")) o.put("pinAt", i) }
        return list
    }

    fun isPinned(ctx: Context, id: String) = load(ctx).firstOrNull { it.optString("id") == id }?.optBoolean("pin") == true

    /** Ancla (o suelta) el título en el lugar donde está ahora. */
    fun setPinned(ctx: Context, id: String, on: Boolean) {
        val list = load(ctx).map { JSONObject(it.toString()) }
        val o = list.firstOrNull { it.optString("id") == id } ?: return
        if (on) o.put("pin", true) else { o.remove("pin"); o.remove("pinAt") }
        save(ctx, keepPins(list))
    }

    // El capítulo que sigue a (s, e), de la lista que trae el play ([temporada, episodio, nombre, …])
    private fun nextEpisode(req: JSONObject, s: Int, e: Int): Triple<Int, Int, String>? {
        val a = req.optJSONArray("episodes") ?: return null
        val eps = (0 until a.length()).mapNotNull { a.optJSONArray(it) }
        val i = eps.indexOfFirst { it.optInt(0) == s && it.optInt(1) == e }
        if (i < 0) return null
        val n = eps.getOrNull(i + 1) ?: return null
        val show = req.optString("show").ifEmpty { req.optString("title").substringBefore(" · ") }
        val name = n.optString(2)
        return Triple(n.optInt(0), n.optInt(1), "$show · T${n.optInt(0)}:E${n.optInt(1)}" + if (name.isNotBlank()) " $name" else "")
    }

    // 1.9.277: leído UNA vez y recordado mientras no cambie (antes se convertía el texto entero en cada repintado del
    // Catálogo, en cada ficha y en cada «Continuar»). Mismo texto guardado = misma lista ya armada
    @Volatile private var memo: Pair<String, List<JSONObject>>? = null

    fun load(ctx: Context): List<JSONObject> {
        val raw = prefs(ctx).getString("continue", null) ?: return emptyList()
        memo?.let { if (it.first == raw) return it.second }
        val list = try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        } catch (e: Exception) { emptyList() }
        memo = raw to list
        return list
    }

    // Dónde quedó un título (segundos), para "Continuar" en la ficha
    fun resumeOf(ctx: Context, id: String): Double {
        val o = load(ctx).firstOrNull { it.optString("id") == id } ?: return 0.0
        return o.optDouble("pos", 0.0)
    }

    /** 13-12 (pedido del usuario: «manteniendo OK o el dedo en Continuar viendo, poder eliminar o reordenar»): lleva el
     *  título a la posición [to] (0 = el primero; se ajusta a los límites). Ver el título de nuevo lo vuelve a poner primero. */
    fun move(ctx: Context, id: String, to: Int) {
        val list = load(ctx).map { JSONObject(it.toString()) }.toMutableList()
        val i = list.indexOfFirst { it.optString("id") == id }
        if (i < 0) return
        val o = list.removeAt(i)
        list.add(to.coerceIn(0, list.size), o)
        save(ctx, keepPins(list))
    }

    fun remove(ctx: Context, id: String) = save(ctx, keepPins(load(ctx).filter { it.optString("id") != id }.map { JSONObject(it.toString()) }))

    private fun save(ctx: Context, list: List<JSONObject>) {
        prefs(ctx).edit().putString("continue", JSONArray(list).toString()).apply()
    }
}
