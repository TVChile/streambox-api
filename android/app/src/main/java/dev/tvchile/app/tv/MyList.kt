package dev.tvchile.app.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * «Mi lista» (1.9.231, pedido del usuario): títulos guardados para ver después, en el equipo (como «Continuar viendo»,
 * sin API). Botón en la ficha (TV y celular) y fila «Mi lista» en el inicio, después de «Continuar viendo». Lo último
 * agregado va primero. 0 peticiones.
 */
object MyList {
    private const val PREFS = "mylist"
    private const val MAX = 200

    // 1.9.277: leída UNA vez y recordada mientras no cambie (antes se convertía el texto en cada repintado del Catálogo)
    @Volatile private var memo: Pair<String, List<Api.Item>>? = null

    fun load(ctx: Context): List<Api.Item> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("items", "[]") ?: "[]"
        memo?.let { if (it.first == raw) return it.second }
        val a = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val list = (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o -> Api.Item(o.optString("id"), o.optString("type", "movie"), o.optString("title"), o.optInt("year").takeIf { it > 0 }, o.optString("poster").ifEmpty { null }) }
        }.filter { it.id.isNotEmpty() }
        memo = raw to list
        return list
    }

    fun has(ctx: Context, id: String): Boolean = load(ctx).any { it.id == id }

    /** Agrega o quita; devuelve true si quedó en la lista. */
    fun toggle(ctx: Context, item: Api.Item): Boolean {
        val now = load(ctx)
        val inList = now.any { it.id == item.id }
        val next = if (inList) now.filter { it.id != item.id } else listOf(item) + now
        val out = JSONArray()
        next.take(MAX).forEach { i -> out.put(JSONObject().put("id", i.id).put("type", i.type).put("title", i.title).put("year", i.year ?: 0).put("poster", i.poster ?: "")) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("items", out.toString()).apply()
        return !inList
    }

    /** Huella para saber si cambió (el inicio se redibuja solo si algo cambió). */
    fun key(ctx: Context): String = load(ctx).joinToString(",") { it.id }
}
