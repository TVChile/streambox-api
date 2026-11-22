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
        val list = load(ctx).filter { it.optString("id") != id }.toMutableList()
        // Terminado (>93 %) o casi al empezar (<30 s): no queda en "Continuar viendo"
        val done = dur > 0 && pos / dur > 0.93
        val tooEarly = pos < 30
        if (!done && !tooEarly) {
            list.add(0, JSONObject().apply {
                put("id", id)
                put("type", type)
                put("title", req.optString("name").ifEmpty { req.optString("title") })
                put("poster", req.optString("poster"))
                put("backdrop", req.optString("backdrop"))
                put("pos", pos)
                put("dur", dur)
                put("at", System.currentTimeMillis())
                if (type == "series") {
                    put("season", req.optInt("season"))
                    put("episode", req.optInt("episode"))
                    put("epTitle", req.optString("title"))
                }
            })
        }
        save(ctx, list.take(MAX))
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

    fun remove(ctx: Context, id: String) = save(ctx, load(ctx).filter { it.optString("id") != id })

    private fun save(ctx: Context, list: List<JSONObject>) {
        prefs(ctx).edit().putString("continue", JSONArray(list).toString()).apply()
    }
}
