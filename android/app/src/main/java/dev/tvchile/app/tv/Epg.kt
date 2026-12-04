package dev.tvchile.app.tv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
    ) {
        // Línea de tiempo de la semana ya ordenada, armada UNA vez por guía (1.9.169, rendimiento de la guía en la TV:
        // antes se armaba y ordenaba de nuevo en cada fila que aparecía al navegar)
        val starts: IntArray
        val progs: Array<Prog>
        init {
            val flat = ArrayList<Pair<Int, Prog>>()
            for (d in 1..7) for (p in grid[d] ?: emptyList()) flat.add(((d - 1) * 1440 + mins(p.start)) to p)
            flat.sortBy { it.first }
            starts = IntArray(flat.size) { flat[it].first }
            progs = Array(flat.size) { flat[it].second }
        }
    }

    @Volatile private var chans: List<Chan> = emptyList()
    @Volatile private var loadedAt = 0L

    val ready get() = chans.isNotEmpty()

    // Guía guardada en el equipo (1.9.98, pedido del usuario): al abrir la app se muestra AL INSTANTE la última guía
    // bajada (antes la guía vivía solo en memoria y al abrir quedaba unos segundos sin programas) y la nueva se baja
    // en silencio por detrás; al llegar, reemplaza a la anterior sin dejar la pantalla vacía. Los archivos de cada
    // canal se bajan en paralelo. Si la red falla, queda la guardada. Falla en silencio: sin guía, "En vivo" sigue
    // mostrando "En directo" como antes.
    private const val CACHE_FILE = "epg_cache.json"
    @Volatile private var refreshing = false

    /**
     * Deja lista la guía y llama a [onReady] (en el hilo principal) cada vez que cambia: primero con la guardada en el
     * equipo (si hay) y después con la recién bajada. Se baja de nuevo al abrir la app y luego cada 1 h (las pantallas lo llaman cada minuto; si no pasó la hora, no hace nada).
     */
    // 1.9.152: al abrir la app ya no se baja de nuevo si la guardada tiene menos de 1 h (la misma regla que con la app
    // abierta; antes eran ~86 pedidos en cada apertura). Excepción: si un canal de la lista tiene un tvg-id que la
    // guardada no trae (recién conectado en /tv), se baja igual (una vez por apertura)
    @Volatile private var forced = false
    // 1.9.301 (pedido del usuario: «debería hacerlo cada vez que se abre la app», tras ver la guía de Mega mal una hora
    // después de corregirla): al abrir la app (o volver a ella tras más de 1 min) la guía se revisa SIEMPRE, aunque la
    // guardada tenga menos de 1 h. Sale igual al instante con la guardada; los archivos se piden con su huella, así que
    // lo que no cambió responde 304 sin cuerpo (≈25 pedidos chicos a Pages por apertura, 0 Worker/D1)
    @Volatile private var openCheck = true
    fun appOpened() { openCheck = true }
    // 04-12 (el usuario: «al abrirla anda lentísima, luego anda mejor»): `net = false` solo lee la guía guardada en el equipo;
    // la revisión por internet (~86 pedidos y armar la guía si cambió) la pide En vivo de la TV cuando el canal ya se ve
    // (antes partía junto con el canal y le quitaba red y procesador en un TV box). Sin guía guardada se baja igual al tiro
    suspend fun ensure(ctx: Context, channels: List<Api.Channel> = emptyList(), net: Boolean = true, onReady: () -> Unit = {}) {
        val app = ctx.applicationContext
        if (chans.isEmpty()) {
            val disk = withContext(Dispatchers.IO) { runCatching { readCache(app) }.getOrNull() }
            if (!disk.isNullOrEmpty() && chans.isEmpty()) {
                chans = disk
                if (loadedAt == 0L) loadedAt = java.io.File(app.filesDir, BIN_FILE).lastModified().coerceAtMost(System.currentTimeMillis())
                withContext(Dispatchers.Main) { onReady() }
            }
        }
        if (!net && chans.isNotEmpty()) return
        val missing = !forced && channels.any { c -> c.tvgId?.lowercase()?.takeIf { it.isNotEmpty() }?.let { t -> chans.none { t in it.tvgIds } } == true }
        if (missing) forced = true
        if (!missing && !openCheck && loadedAt != 0L && System.currentTimeMillis() - loadedAt < 60 * 60 * 1000L) return // 1.9.109: cada 1 h (antes 6): los cambios del día (p. ej. la Teletón) llegan antes
        if (refreshing) return
        refreshing = true
        openCheck = false
        try {
            val before = chans
            val fresh = withContext(Dispatchers.IO) { runCatching { download(app) }.getOrNull() }
            if (!fresh.isNullOrEmpty()) {
                loadedAt = System.currentTimeMillis()
                if (fresh !== before) { chans = fresh; withContext(Dispatchers.Main) { onReady() } } // 1.9.234: sin cambios, no se repinta nada
            }
        } finally { refreshing = false }
    }

    // Baja el índice y cada canal (en paralelo) y los guarda en el equipo ya armados.
    // 1.9.234 (pedido del usuario: «se pega»): cada hora se volvían a bajar y armar los ~86 archivos enteros (~2 MB de JSON
    // y ~7.300 programas) aunque no hubiera cambiado nada, mientras se ve un canal. Ahora cada archivo se pide con su
    // huella (ETag, If-None-Match): si no cambió, Cloudflare Pages responde 304 sin cuerpo y se reusa lo que ya está en
    // memoria. Si no cambió ninguno, ni se arma ni se reescribe la guía guardada. Consumo: los mismos pedidos a Pages
    // (archivos estáticos, gratis), casi sin datos ni procesador
    private const val ETAGS = "epg_etags"
    private class Got(val json: JSONObject?, val etag: String?, val same: Boolean)
    private suspend fun download(ctx: Context): List<Chan>? = kotlinx.coroutines.coroutineScope {
        val base = Api.webUrl().trimEnd('/') + "/epg"
        val index = JSONObject(Api.getRaw("$base/index.json"))
        val arr = index.optJSONArray("channels") ?: return@coroutineScope null
        val old = chans.associateBy { it.id }
        val prefs = ctx.getSharedPreferences(ETAGS, Context.MODE_PRIVATE)
        // 04-12: de a 6 a la vez (antes los ~86 juntos: en un TV box eran decenas de hilos armando JSON a la vez)
        val gate = kotlinx.coroutines.sync.Semaphore(6)
        val files = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val cid = o.optString("id").ifEmpty { return@mapNotNull null }
            val file = o.optString("url").ifEmpty { "$cid.json" }
            // La huella solo sirve si se tiene en memoria la guía de ese canal (para reusarla)
            val tag = if (old.containsKey(cid)) prefs.getString(cid, null) else null
            cid to async(Dispatchers.IO) {
                gate.acquire()
                try {
                    runCatching {
                        val r = Api.getRawCond("$base/$file", tag)
                        if (r.code == 304) Got(null, tag, true) else Got(JSONObject(r.text), r.etag, false)
                    }.getOrNull()
                } finally { gate.release() }
            }
        }.associate { (cid, job) -> cid to job.await() }
        val list = ArrayList<Chan>()
        var changed = old.size != files.size
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cid = o.optString("id"); if (cid.isEmpty()) continue
            val tvgIds = strList(o.optJSONArray("tvgId")).map { it.lowercase() }
            val urlHas = strList(o.optJSONArray("urlHas"))
            val tz = o.optString("tz").ifEmpty { "America/Santiago" }
            val got = files[cid]
            val prev = old[cid]
            if (prev == null || prev.tz != tz || prev.tvgIds != tvgIds || prev.urlHas != urlHas) changed = true
            if (got == null) { prev?.let { list.add(Chan(cid, tz, tvgIds, urlHas, it.grid)) }; continue } // falló: queda la de antes
            if (got.same && prev != null) {
                list.add(if (prev.tz == tz && prev.tvgIds == tvgIds && prev.urlHas == urlHas) prev else Chan(cid, tz, tvgIds, urlHas, prev.grid))
                continue
            }
            changed = true
            val grid = got.json?.let { runCatching { parseGrid(it) }.getOrNull() } ?: continue
            if (grid.isNotEmpty()) list.add(Chan(cid, tz, tvgIds, urlHas, grid))
        }
        prefs.edit().apply { clear(); files.forEach { (k, v) -> v?.etag?.let { putString(k, it) } } }.apply()
        if (list.isEmpty()) return@coroutineScope list
        if (changed || !java.io.File(ctx.filesDir, BIN_FILE).exists()) runCatching { writeBin(ctx, list) }
        else java.io.File(ctx.filesDir, BIN_FILE).setLastModified(System.currentTimeMillis()) // sin cambios: solo «revisada ahora»
        if (!changed) chans // sin cambios: la misma lista (las pantallas no se repintan)
        else list
    }

    // Guía guardada en formato binario (1.9.177, «la app en TV anda muy lenta al abrirla»): antes se guardaba el JSON tal
    // como llegó (~2 MB, ~7.300 programas) y al abrir se volvía a leer y armar entero con org.json: en una TV lenta, segundos
    // de procesador y mucha basura para el recolector justo mientras arranca el canal. Ahora se guarda ya armada (solo lo
    // que usa la app) y se lee de corrido. El JSON viejo (epg_cache.json) se lee una vez si no hay binario y se borra.
    private const val BIN_FILE = "epg_cache.bin"
    private const val BIN_MAGIC = 0x45504731 // "EPG1"

    private fun writeBin(ctx: Context, list: List<Chan>) {
        val tmp = java.io.File(ctx.filesDir, "$BIN_FILE.tmp")
        java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(tmp), 64 * 1024)).use { o ->
            fun str(v: String?) { if (v == null) o.writeInt(-1) else { val b = v.toByteArray(Charsets.UTF_8); o.writeInt(b.size); o.write(b) } }
            o.writeInt(BIN_MAGIC); o.writeInt(list.size)
            for (c in list) {
                str(c.id); str(c.tz)
                o.writeInt(c.tvgIds.size); c.tvgIds.forEach { str(it) }
                o.writeInt(c.urlHas.size); c.urlHas.forEach { str(it) }
                o.writeInt(c.grid.size)
                for ((d, progs) in c.grid) {
                    o.writeInt(d); o.writeInt(progs.size)
                    for (p in progs) { str(p.start); str(p.stop); str(p.title); str(p.image); str(p.desc) }
                }
            }
        }
        tmp.renameTo(java.io.File(ctx.filesDir, BIN_FILE))
    }

    private fun readBin(f: java.io.File): List<Chan> {
        java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(f), 64 * 1024)).use { i ->
            val buf = ByteArray(4096)
            fun str(): String? {
                val n = i.readInt(); if (n < 0) return null
                val b = if (n <= buf.size) buf else ByteArray(n)
                i.readFully(b, 0, n); return String(b, 0, n, Charsets.UTF_8)
            }
            if (i.readInt() != BIN_MAGIC) return emptyList()
            val count = i.readInt()
            val list = ArrayList<Chan>(count)
            repeat(count) {
                val id = str() ?: ""; val tz = str() ?: "America/Santiago"
                val tvg = List(i.readInt()) { str() ?: "" }
                val urlHas = List(i.readInt()) { str() ?: "" }
                val grid = HashMap<Int, List<Prog>>()
                repeat(i.readInt()) {
                    val d = i.readInt(); val n = i.readInt()
                    grid[d] = List(n) { Prog(str() ?: "", str() ?: "", str() ?: "", str(), str()) }
                }
                list.add(Chan(id, tz, tvg, urlHas, grid))
            }
            return list
        }
    }

    private fun readCache(ctx: Context): List<Chan> {
        val bin = java.io.File(ctx.filesDir, BIN_FILE)
        if (bin.exists()) runCatching { readBin(bin) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        val f = java.io.File(ctx.filesDir, CACHE_FILE)
        if (!f.exists()) return emptyList()
        val list = parse(JSONObject(f.readText()))
        // Pasa al formato nuevo una vez (con la misma fecha, para no adelantar la próxima bajada)
        if (list.isNotEmpty()) runCatching { writeBin(ctx, list); bin.setLastModified(f.lastModified()); f.delete() }
        return list
    }

    // { index: <index.json>, files: { id: <id>.json } } → canales con su parrilla
    private fun parse(saved: JSONObject): List<Chan> {
        val arr = saved.optJSONObject("index")?.optJSONArray("channels") ?: return emptyList()
        val files = saved.optJSONObject("files") ?: return emptyList()
        val list = ArrayList<Chan>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cid = o.optString("id"); if (cid.isEmpty()) continue
            val tvgIds = strList(o.optJSONArray("tvgId")).map { it.lowercase() }
            val urlHas = strList(o.optJSONArray("urlHas"))
            val tz = o.optString("tz").ifEmpty { "America/Santiago" }
            val grid = files.optJSONObject(cid)?.let { runCatching { parseGrid(it) }.getOrNull() } ?: continue
            if (grid.isNotEmpty()) list.add(Chan(cid, tz, tvgIds, urlHas, grid))
        }
        return list
    }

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
    private fun matchFor(chIn: Api.Channel): Chan? {
        // Si suena un respaldo de este canal, la guía es la del respaldo (su tvg-id o su dirección), si la tiene
        LiveFallback.active[chIn.id]?.takeIf { it !== chIn }?.let { v -> matchFor(v.copy(id = -1))?.let { return it } }
        val ch = chIn
        val tvg = ch.tvgId?.lowercase()?.takeIf { it.isNotEmpty() }
        // Emparejado recordado mientras no cambie la guía (1.9.169): antes recorría todos los canales de la guía en cada fila
        val list = chans
        if (matchOf !== list) { matchCache.clear(); slotCache.clear(); matchOf = list }
        val key = (tvg ?: "") + "\u0000" + ch.url
        matchCache[key]?.let { return it.getOrNull(0) }
        val found = list.firstOrNull { c ->
            (tvg != null && c.tvgIds.contains(tvg)) || c.urlHas.any { ch.url.contains(it) }
        }
        matchCache[key] = if (found != null) arrayOf(found) else emptyArray()
        return found
    }
    @Volatile private var matchOf: List<Chan>? = null
    private val matchCache = java.util.concurrent.ConcurrentHashMap<String, Array<Chan>>()
    // AHORA / SIGUIENTE ya calculado para cada canal de la guía en el minuto actual (cambia solo al pasar el minuto)
    private class SlotAt(val minute: Long, val slot: Slot)
    private val slotCache = java.util.concurrent.ConcurrentHashMap<Chan, SlotAt>()
    // Minuto de la semana por zona horaria, calculado una vez por minuto (Calendar es caro de crear)
    private class MowAt(val minute: Long, val mow: Int)
    private val mowCache = java.util.concurrent.ConcurrentHashMap<String, MowAt>()
    private fun nowMow(tz: String, minute: Long): Int {
        mowCache[tz]?.takeIf { it.minute == minute }?.let { return it.mow }
        val cal = Calendar.getInstance(TimeZone.getTimeZone(tz))
        // Calendar: Domingo=1..Sábado=7 -> ISO Lunes=1..Domingo=7
        val iso = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        val cur = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val mow = (iso - 1) * 1440 + cur
        mowCache[tz] = MowAt(minute, mow)
        return mow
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
        val n = c.starts.size
        if (n == 0) return null
        val minute = System.currentTimeMillis() / 60_000L
        slotCache[c]?.takeIf { it.minute == minute }?.let { return it.slot }
        val nowMow = nowMow(c.tz, minute)
        // Último programa que empezó a esta hora o antes (búsqueda binaria sobre la semana ya ordenada)
        var lo = 0; var hi = n - 1; var idx = -1
        while (lo <= hi) { val m = (lo + hi) ushr 1; if (c.starts[m] <= nowMow) { idx = m; lo = m + 1 } else hi = m - 1 }
        if (idx == -1) idx = n - 1 // antes del primero del lunes: viene del domingo (envuelve la semana)
        val startNow = c.starts[idx]
        val startNext = c.starts[(idx + 1) % n]
        val dur = (((startNext - startNow) % 10080) + 10080) % 10080
        val el = (((nowMow - startNow) % 10080) + 10080) % 10080
        val prog = if (dur > 0) (el.toFloat() / dur).coerceIn(0f, 1f) else 0f
        val slot = Slot(c.progs[idx], c.progs[(idx + 1) % n], prog)
        slotCache[c] = SlotAt(minute, slot)
        return slot
    }
}
