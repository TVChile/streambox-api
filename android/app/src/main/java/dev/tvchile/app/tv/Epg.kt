package dev.tvchile.app.tv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

// Guía de TV (EPG). Lee los archivos ESTÁTICOS que publica el sub-proyecto epg/ en la web
// (WEB_URL/epg/index.json + <id>.json). NO pasa por la API ni gasta nada de Cloudflare ni de las
// cuentas (REGLA 1): son archivos de Pages. La parrilla es SEMANAL (por día de la semana, hora de
// Chile); aquí se calcula el programa de AHORA y el SIGUIENTE con el reloj, en la zona del canal.
object Epg {
    data class Prog(val start: String, val stop: String, val title: String, val image: String?, val desc: String?)
    data class Slot(val now: Prog?, val next: Prog?, val progress: Float)

    private class Chan(
        val id: String, val tz: String,
        val tvgIds: List<String>, val urlHas: List<String>,
        val grid: Map<Int, List<Prog>>,
    )

    @Volatile private var chans: List<Chan> = emptyList()
    @Volatile private var loadedAt = 0L

    val ready get() = chans.isNotEmpty()

    // Carga el índice y cada canal (una sola vez por arranque; se refresca si pasaron >6 h). Falla en
    // silencio: sin guía, la pantalla "En vivo" sigue mostrando "En directo" como antes.
    suspend fun ensure() = withContext(Dispatchers.IO) {
        if (chans.isNotEmpty() && System.currentTimeMillis() - loadedAt < 6 * 60 * 60 * 1000L) return@withContext
        runCatching {
            val base = Api.webUrl().trimEnd('/') + "/epg"
            val arr = JSONObject(Api.getRaw("$base/index.json")).optJSONArray("channels") ?: return@runCatching
            val list = ArrayList<Chan>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val cid = o.optString("id"); if (cid.isEmpty()) continue
                val tvgIds = strList(o.optJSONArray("tvgId")).map { it.lowercase() }
                val urlHas = strList(o.optJSONArray("urlHas"))
                val tz = o.optString("tz").ifEmpty { "America/Santiago" }
                val file = o.optString("url").ifEmpty { "$cid.json" }
                val grid = runCatching { parseGrid(JSONObject(Api.getRaw("$base/$file"))) }.getOrDefault(emptyMap())
                if (grid.isNotEmpty()) list.add(Chan(cid, tz, tvgIds, urlHas, grid))
            }
            if (list.isNotEmpty()) { chans = list; loadedAt = System.currentTimeMillis() }
        }
        Unit
    }

    // Compat: algunas pantallas pasan el contexto; no hace falta, pero se acepta.
    suspend fun ensure(ctx: Context) = ensure()

    private fun strList(a: org.json.JSONArray?): List<String> {
        if (a == null) return emptyList()
        val out = ArrayList<String>(a.length())
        for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotEmpty() && it != "null" }?.let { out.add(it) }
        return out
    }

    private fun parseGrid(o: JSONObject): Map<Int, List<Prog>> {
        val g = o.optJSONObject("grid") ?: return emptyMap()
        val out = HashMap<Int, List<Prog>>()
        for (d in 1..7) {
            val a = g.optJSONArray(d.toString()) ?: continue
            val progs = ArrayList<Prog>(a.length())
            for (i in 0 until a.length()) {
                val p = a.optJSONObject(i) ?: continue
                val s = p.optString("start"); if (s.isEmpty()) continue
                progs.add(Prog(s, p.optString("stop"), p.optString("title"),
                    p.optString("image").takeIf { it.isNotBlank() && it != "null" },
                    p.optString("desc").takeIf { it.isNotBlank() && it != "null" }))
            }
            if (progs.isNotEmpty()) out[d] = progs
        }
        return out
    }

    // Empareja un canal en vivo con uno de la guía: por tvg-id (lo que se puso en /tv) o por un trozo
    // de su dirección (p. ej. el id de Mediastream de un canal mega:). Ver epg/channels.json.
    private fun matchFor(ch: Api.Channel): Chan? {
        val tvg = ch.tvgId?.lowercase()?.takeIf { it.isNotEmpty() }
        return chans.firstOrNull { c ->
            (tvg != null && c.tvgIds.contains(tvg)) || c.urlHas.any { ch.url.contains(it) }
        }
    }

    fun has(ch: Api.Channel) = matchFor(ch) != null

    private fun mins(hhmm: String): Int {
        val i = hhmm.indexOf(':'); if (i < 0) return 0
        return (hhmm.substring(0, i).toIntOrNull() ?: 0) * 60 + (hhmm.substring(i + 1).toIntOrNull() ?: 0)
    }

    // AHORA / SIGUIENTE para un canal (o null si no hay guía). Aplana la semana en una línea de tiempo
    // (minuto de la semana, 0..10079) para resolver bien los saltos de medianoche y de fin de semana.
    fun slotFor(ch: Api.Channel): Slot? {
        val c = matchFor(ch) ?: return null
        val flat = ArrayList<Pair<Int, Prog>>()
        for (d in 1..7) for (p in c.grid[d] ?: emptyList()) flat.add(((d - 1) * 1440 + mins(p.start)) to p)
        if (flat.isEmpty()) return null
        flat.sortBy { it.first }
        val cal = Calendar.getInstance(TimeZone.getTimeZone(c.tz))
        // Calendar: Domingo=1..Sábado=7 -> ISO Lunes=1..Domingo=7
        val iso = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        val cur = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val nowMow = (iso - 1) * 1440 + cur
        val n = flat.size
        var idx = -1
        for (i in 0 until n) { if (flat[i].first <= nowMow) idx = i else break }
        if (idx == -1) idx = n - 1 // antes del primero del lunes: viene del domingo (envuelve la semana)
        val startNow = flat[idx].first
        val startNext = flat[(idx + 1) % n].first
        val dur = (((startNext - startNow) % 10080) + 10080) % 10080
        val el = (((nowMow - startNow) % 10080) + 10080) % 10080
        val prog = if (dur > 0) (el.toFloat() / dur).coerceIn(0f, 1f) else 0f
        return Slot(flat[idx].second, flat[(idx + 1) % n].second, prog)
    }
}
