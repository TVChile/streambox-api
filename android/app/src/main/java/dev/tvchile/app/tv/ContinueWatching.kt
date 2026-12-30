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

    // 20-12 (el usuario: «en Continuar viendo se queda atrasado, debería guardar de inmediato lo que se está viendo, aunque
    // se vea poco»): el reproductor guarda apenas parte el video y cada 20 s mientras se ve (`push` = false: solo en el
    // equipo), y al salir. Ya no hay mínimo de 30 s: lo que se abrió y se vio un poco queda en la fila (un título que
    // nunca llegó a verse no lo guarda el reproductor). `push`: además se manda al perfil (API), al partir y al salir.
    fun save(ctx: Context, req: JSONObject, posMs: Long, durMs: Long, push: Boolean = true) {
        val path = req.optString("path")
        val id = idOf(path)
        if (id.isEmpty()) return
        val type = if (path.contains("/series/")) "series" else "movie"
        val pos = posMs / 1000.0
        val dur = durMs / 1000.0
        val all = loadAll(ctx)
        val before = all.firstOrNull { it.optString("id") == id }
        val list = all.filter { it.optString("id") != id }.toMutableList()
        // Terminado (>93 %): una película no queda en "Continuar viendo"
        val done = dur > 0 && pos / dur > 0.93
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
            } else {
                list.add(0, entry(s, e, req.optString("title"), pos, dur))
            }
        } else if (!done) {
            list.add(0, entry(0, 0, "", pos, dur))
        }
        val out = trim(ctx, placePinned(list))
        save(ctx, out)
        if (!push) return
        // 14-12 (familias): lo visto va al perfil (Continuar viendo y el historial que usa el algoritmo)
        Family.keyOf(type, id)?.let { k ->
            val now = System.currentTimeMillis()
            val e = org.json.JSONObject().put("t", "prog").put("k", k).put("at", now).put("pos", pos).put("dur", dur).put("done", done)
                .put("title", if (type == "series") req.optString("show").ifEmpty { req.optString("name") } else req.optString("name").ifEmpty { req.optString("title") })
                .put("poster", req.optString("poster")).put("year", req.optInt("year"))
                .put("cw", out.firstOrNull { it.optString("id") == id } ?: JSONObject.NULL)
            if (type == "series") e.put("ep", "${req.optInt("season")}:${req.optInt("episode")}")
            Family.event(ctx, e)
            sendOrder(ctx, out, now)
        }
    }

    // Hasta MAX a la vista; lo oculto por la API (HiddenTitles) no cuenta ni se borra: vuelve donde estaba
    private fun trim(ctx: Context, list: List<JSONObject>): List<JSONObject> {
        val hid = HiddenTitles.get(ctx)
        var shown = 0
        return list.filter { o -> if (o.optString("id") in hid) true else shown++ < MAX }
    }

    // El orden de Continuar viendo tal como quedó (movido o anclado a mano): la API lo guarda por perfil
    private fun sendOrder(ctx: Context, list: List<JSONObject>, at: Long = System.currentTimeMillis()) {
        val keys = JSONArray()
        list.forEach { o -> Family.keyOf(o.optString("type"), o.optString("id"))?.let { keys.put(it) } }
        Family.event(ctx, JSONObject().put("t", "cword").put("keys", keys).put("at", at))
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

    fun isPinned(ctx: Context, id: String) = loadAll(ctx).firstOrNull { it.optString("id") == id }?.optBoolean("pin") == true

    /** Ancla (o suelta) el título en el lugar donde está ahora. */
    fun setPinned(ctx: Context, id: String, on: Boolean) {
        val list = loadAll(ctx).map { JSONObject(it.toString()) }
        val o = list.firstOrNull { it.optString("id") == id } ?: return
        if (on) o.put("pin", true) else { o.remove("pin"); o.remove("pinAt") }
        val out = keepPins(list)
        save(ctx, out)
        val now = System.currentTimeMillis()
        Family.keyOf(o.optString("type"), id)?.let { Family.event(ctx, JSONObject().put("t", "cwset").put("k", it).put("cw", o).put("at", now)) }
        sendOrder(ctx, out, now)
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

    /** Lo que se muestra: sin los títulos que la API sacó por un rato (HiddenTitles). */
    fun load(ctx: Context): List<JSONObject> {
        val all = loadAll(ctx)
        val hid = HiddenTitles.get(ctx)
        return if (hid.isEmpty()) all else all.filter { it.optString("id") !in hid }
    }

    /** Todo lo guardado, también lo oculto (para guardar, mover o quitar sin perder lo oculto). */
    private fun loadAll(ctx: Context): List<JSONObject> = loadRaw(ctx, Family.suffix(ctx))

    // 14-12 (familias): cada perfil tiene su lista en el equipo («continue@<perfil>»); sin perfil, la de siempre
    internal fun loadRaw(ctx: Context, suffix: String): List<JSONObject> {
        val raw = prefs(ctx).getString("continue$suffix", null) ?: return emptyList()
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
        val list = loadAll(ctx).map { JSONObject(it.toString()) }.toMutableList()
        val i = list.indexOfFirst { it.optString("id") == id }
        if (i < 0) return
        val o = list.removeAt(i)
        // [to] es el lugar entre los que se ven: se pone antes del que ocupa ese lugar (lo oculto se queda donde está)
        val hid = HiddenTitles.get(ctx)
        val anchor = list.filter { it.optString("id") !in hid }.getOrNull(to.coerceAtLeast(0))
        list.add(if (anchor == null) list.size else list.indexOf(anchor), o)
        val out = keepPins(list)
        save(ctx, out)
        sendOrder(ctx, out)
    }

    fun remove(ctx: Context, id: String) {
        val gone = loadAll(ctx).firstOrNull { it.optString("id") == id }
        val out = keepPins(loadAll(ctx).filter { it.optString("id") != id }.map { JSONObject(it.toString()) })
        save(ctx, out)
        val now = System.currentTimeMillis()
        if (gone != null) Family.keyOf(gone.optString("type"), id)?.let { Family.event(ctx, JSONObject().put("t", "cwdel").put("k", it).put("at", now)) }
        sendOrder(ctx, out, now)
    }

    private fun save(ctx: Context, list: List<JSONObject>) {
        prefs(ctx).edit().putString("continue${Family.suffix(ctx)}", JSONArray(list).toString()).apply()
    }

    /**
     * 30-12: junta lo que dice la API con lo del equipo. Gana la versión más nueva de cada título (`at`); lo que el equipo
     * tiene y la API no conoce se queda (va primero), salvo que la API diga que se quitó o se terminó después
     * ([deletedAt] = cwDel de la API, por clave «movie:tt…»). El orden es el de la API. true si cambió algo.
     */
    internal fun merge(ctx: Context, suffix: String, server: List<JSONObject>, deletedAt: (String) -> Long): Boolean {
        val local = loadRaw(ctx, suffix)
        val byId = local.associateBy { it.optString("id") }
        val sIds = server.map { it.optString("id") }.toHashSet()
        fun gone(o: JSONObject): Boolean {
            val k = Family.keyOf(o.optString("type"), o.optString("id")) ?: return false
            return deletedAt(k) >= o.optLong("at")
        }
        val fresh = local.filter { it.optString("id") !in sIds && !gone(it) }.sortedByDescending { it.optLong("at") }
        val merged = server.map { o -> byId[o.optString("id")]?.takeIf { it.optLong("at") > o.optLong("at") } ?: o }
        return replace(ctx, suffix, placePinned(fresh + merged))
    }

    /** Lo que dice la API pasa a ser la lista del perfil en el equipo. true si cambió algo. */
    internal fun replace(ctx: Context, suffix: String, list: List<JSONObject>): Boolean {
        val raw = JSONArray(list.take(MAX)).toString()
        if (prefs(ctx).getString("continue$suffix", null) == raw) return false
        prefs(ctx).edit().putString("continue$suffix", raw).apply()
        return true
    }
}
