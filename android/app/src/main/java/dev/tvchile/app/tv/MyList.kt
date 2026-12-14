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

    fun load(ctx: Context): List<Api.Item> = loadRaw(ctx, Family.suffix(ctx))

    // 14-12 (familias): cada perfil tiene su lista en el equipo («items@<perfil>»); sin perfil, la de siempre
    internal fun loadRaw(ctx: Context, suffix: String): List<Api.Item> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("items$suffix", "[]") ?: "[]"
        memo?.let { if (it.first == raw) return it.second }
        val a = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val list = (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { itemOf(it) } }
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
        next.take(MAX).forEach { i -> out.put(itemJson(i)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("items${Family.suffix(ctx)}", out.toString()).apply()
        // 14-12 (familias): va al perfil (y cuenta para el algoritmo)
        Family.keyOf(item.type, item.id)?.let { Family.event(ctx, JSONObject().put("t", "list").put("k", it).put("on", !inList).put("item", itemJson(item))) }
        return !inList
    }

    internal fun itemJson(i: Api.Item): JSONObject = JSONObject().put("id", i.id).put("type", i.type).put("title", i.title).put("year", i.year ?: 0).put("poster", i.poster ?: "")
    internal fun itemOf(o: JSONObject): Api.Item? =
        Api.Item(o.optString("id"), o.optString("type", "movie"), o.optString("title"), o.optInt("year").takeIf { it > 0 }, o.optString("poster").ifEmpty { null }).takeIf { it.id.isNotEmpty() }

    /** Lo que dice la API pasa a ser la lista del perfil en el equipo. true si cambió algo. */
    internal fun replace(ctx: Context, suffix: String, list: List<Api.Item>): Boolean {
        val out = JSONArray()
        list.take(MAX).forEach { out.put(itemJson(it)) }
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("items$suffix", "[]") == out.toString()) return false
        p.edit().putString("items$suffix", out.toString()).apply()
        return true
    }

    /** Huella para saber si cambió (el inicio se redibuja solo si algo cambió). */
    fun key(ctx: Context): String = load(ctx).joinToString(",") { it.id }
}
