package dev.tvchile.app.tv

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Familias y perfiles como Netflix (14-12, pedido del usuario; decisiones y API en PERFILES.md).
 *
 * Sin familia, la app funciona igual que siempre (todo en el equipo). Con familia:
 *  - el equipo se identifica con un id y una llave inventados al instalarse (cabecera X-Dev; la API guarda la huella);
 *  - hay un perfil activo («Casa» o el que se eligió). «Continuar viendo» y «Mi lista» se guardan en el equipo POR
 *    PERFIL (claves «continue@<perfil>», «items@<perfil>») y cada cambio se manda a la API como un evento, juntos y de
 *    fondo (cola en el equipo: si no hay internet, se manda después). Al abrir la app o cambiar de perfil se trae lo del
 *    perfil (con huella: 304 si no cambió), así se ve lo mismo en la TV y en el celular;
 *  - el inicio se pide con el perfil (`/v1/home?p=…`): la API lo arma para esa persona (recomienda.js).
 *
 * 14-12 (el usuario: «incluso un usuario sin familia se le debe adaptar el feed»): sin familia (o sin perfil elegido)
 * el equipo es su propio perfil, «dev»: lo que se ve, Mi lista y lo que se busca también se manda (cola «q:dev») y el
 * inicio se pide con `p=dev`, así la API lo arma para este equipo. Continuar viendo y Mi lista siguen solo en el
 * equipo (no se traen de la API). La primera vez se manda lo que el equipo ya tenía (`seedDevice`).
 *
 * Consumo (REGLA 1): `hello` 1 petición al abrir la app (como mucho 1 cada 10 min); el estado del perfil 1 petición al
 * abrirla o cambiar de perfil (casi siempre 304); los cambios, 1 petición por tanda (al salir del reproductor, al tocar
 * Mi lista, al quitar o mover en Continuar viendo, al buscar), juntados 2 s.
 */
object Family {
    private const val PREFS = "fam"
    private const val HELLO_EVERY_MS = 10 * 60_000L
    private const val MAX_QUEUE = 200
    /** El perfil propio del equipo sin familia (la API lo guarda como «dev:<equipo>»). */
    const val DEV = "dev"

    data class Profile(
        val id: String, val name: String, val avatar: Int?, val pin: Boolean, val house: Boolean,
        val familyId: String, val familyName: String, val guest: Boolean = false, val until: Long = 0,
    )

    class FamError(message: String, val code: Int) : Exception(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val sendLock = Mutex()
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- Identidad del equipo ----------

    private fun hex(n: Int): String { val b = ByteArray(n); SecureRandom().nextBytes(b); return b.joinToString("") { "%02x".format(it) } }

    /** «<id>.<llave>» del equipo (se inventa la primera vez). */
    @Synchronized fun devHeader(ctx: Context): String {
        val p = prefs(ctx)
        var id = p.getString("devId", null); var key = p.getString("devKey", null)
        if (id == null || key == null || id.length != 32 || key.length != 64) {
            id = hex(16); key = hex(32)
            p.edit().putString("devId", id).putString("devKey", key).apply()
        }
        return "$id.$key"
    }

    // ---------- Lo que sabe el equipo de su familia (lo último que respondió la API) ----------

    @Volatile private var snapMemo: Pair<String, JSONObject>? = null
    fun snapshot(ctx: Context): JSONObject? {
        val raw = prefs(ctx).getString("snap", null) ?: return null
        snapMemo?.let { if (it.first == raw) return it.second }
        return runCatching { JSONObject(raw) }.getOrNull()?.also { snapMemo = raw to it }
    }

    private fun saveSnapshot(ctx: Context, o: JSONObject) {
        if (!o.has("device")) return
        val s = JSONObject().put("device", o.optJSONObject("device")).put("family", o.opt("family") ?: JSONObject.NULL)
            .put("guests", o.optJSONArray("guests") ?: JSONArray()).put("visiting", o.optJSONArray("visiting") ?: JSONArray())
            .put("avatars", o.optLong("avatars"))
        prefs(ctx).edit().putString("snap", s.toString()).putLong("snapAt", System.currentTimeMillis()).apply()
        // El perfil activo ya no está (lo borraron, la visita terminó, el equipo salió de la familia): se suelta
        val pid = activeId(ctx)
        if (pid != null && profiles(ctx).none { it.id == pid }) select(ctx, null)
        fireChanged()
    }

    fun inFamily(ctx: Context) = snapshot(ctx)?.optJSONObject("family") != null
    fun familyName(ctx: Context): String? = snapshot(ctx)?.optJSONObject("family")?.optString("name")?.ifEmpty { null }
    fun avatarsVer(ctx: Context) = snapshot(ctx)?.optLong("avatars") ?: 0L

    /** Los perfiles de mi familia y, después, los de las familias de visita en este equipo. */
    fun profiles(ctx: Context): List<Profile> {
        val s = snapshot(ctx) ?: return emptyList()
        val out = ArrayList<Profile>()
        fun add(arr: JSONArray?, fid: String, fname: String, guest: Boolean, until: Long) {
            for (i in 0 until (arr?.length() ?: 0)) {
                val p = arr!!.optJSONObject(i) ?: continue
                out += Profile(p.optString("id"), p.optString("name"), p.optInt("avatar", 0).takeIf { it > 0 }, p.optBoolean("pin"), p.optBoolean("house"), fid, fname, guest, until)
            }
        }
        s.optJSONObject("family")?.let { f -> add(f.optJSONArray("profiles"), f.optString("id"), f.optString("name"), false, 0) }
        val g = s.optJSONArray("guests")
        for (i in 0 until (g?.length() ?: 0)) {
            val v = g!!.optJSONObject(i) ?: continue
            val f = v.optJSONObject("family") ?: continue
            if (v.optLong("until") > System.currentTimeMillis()) add(v.optJSONArray("profiles"), f.optString("id"), f.optString("name"), true, v.optLong("until"))
        }
        return out
    }

    /** Dirección de la imagen de un perfil (las sube el administrador en /familias). */
    fun avatarUrl(ctx: Context, avatar: Int?): String? =
        if (avatar == null || Api.base().isEmpty()) null else "${Api.base().trimEnd('/')}/v1/fam/avatar/$avatar?v=${avatarsVer(ctx)}&key=${java.net.URLEncoder.encode(Api.key(), "UTF-8")}"

    // ---------- Perfil activo ----------

    fun activeId(ctx: Context): String? = prefs(ctx).getString("pid", null)
    fun active(ctx: Context): Profile? = activeId(ctx)?.let { id -> profiles(ctx).firstOrNull { it.id == id } }
    fun ticket(ctx: Context, pid: String): String = prefs(ctx).getString("t:$pid", "") ?: ""

    /** A nombre de quién se manda lo que se ve y se pide el inicio: el perfil activo o, sin perfil, el equipo. */
    fun sendId(ctx: Context): String = activeId(ctx) ?: DEV

    /** Sufijo de lo que se guarda por perfil en el equipo ("" sin perfil: lo de siempre). */
    fun suffix(ctx: Context): String = activeId(ctx)?.let { "@$it" } ?: ""

    // 15-12 (el usuario: «que no me pida cada vez que abro la app el PIN, que recuerde»): como Netflix, el PIN se pide al
    // ENTRAR a un perfil con PIN, no cada vez que se abre la app. El perfil desbloqueado se recuerda en el equipo
    // (prefs `fam`/`unlocked`) hasta que se cambia de perfil. Antes (14-12) se pedía en cada apertura.
    // null = aún no se leyó lo guardado; "" = ninguno (las pruebas lo ponen así para ver la pantalla del PIN)
    @Volatile private var unlocked: String? = null
    fun needsPin(ctx: Context): Boolean = active(ctx)?.let { p ->
        if (unlocked == null) unlocked = prefs(ctx).getString("unlocked", "") ?: ""
        p.pin && unlocked != p.id
    } == true
    fun markUnlocked(pid: String, ctx: Context? = null) {
        unlocked = pid
        ctx?.let { prefs(it).edit().putString("unlocked", pid).apply() }
    }

    /** Cambia el perfil activo (null = ninguno). Trae lo del perfil de fondo. */
    fun select(ctx: Context, pid: String?, ticket: String? = null) {
        val p = prefs(ctx)
        val before = p.getString("pid", null)
        val ed = p.edit()
        if (pid == null) ed.remove("pid") else ed.putString("pid", pid)
        if (pid != null && ticket != null) ed.putString("t:$pid", ticket)
        if (pid != null) { unlocked = pid; ed.putString("unlocked", pid) }
        ed.apply()
        if (before != pid) {
            Api.profileChanged(ctx)
            if (pid != null) adoptLocal(ctx, pid)
            fireChanged()
        }
        if (pid != null) scope.launch { runCatching { sync(ctx) } }
    }

    // Al entrar a la familia, lo que el equipo tenía (Continuar viendo y Mi lista, sin perfil) pasa al primer perfil que
    // se elige, una sola vez (decidido con el usuario)
    private fun adoptLocal(ctx: Context, pid: String) {
        val p = prefs(ctx)
        if (p.getBoolean("adopted", false)) return
        p.edit().putBoolean("adopted", true).apply()
        val cw = ContinueWatching.loadRaw(ctx, "")
        val list = MyList.loadRaw(ctx, "")
        if (cw.isEmpty() && list.isEmpty()) return
        val now = System.currentTimeMillis()
        val ev = ArrayList<JSONObject>()
        // Del más viejo al más nuevo: así en la API queda el mismo orden
        for (o in cw.reversed()) {
            val k = keyOf(o.optString("type"), o.optString("id")) ?: continue
            ev += JSONObject().put("t", "prog").put("k", k).put("at", o.optLong("at", now)).put("pos", o.optDouble("pos")).put("dur", o.optDouble("dur"))
                .put("title", o.optString("title")).put("poster", o.optString("poster")).put("cw", o)
                .apply { if (o.optString("type") == "series") put("ep", "${o.optInt("season")}:${o.optInt("episode")}") }
        }
        list.reversed().forEachIndexed { i, it ->
            val k = keyOf(it.type, it.id) ?: return@forEachIndexed
            ev += JSONObject().put("t", "list").put("k", k).put("on", true).put("at", now - list.size + i).put("item", MyList.itemJson(it))
        }
        ContinueWatching.replace(ctx, "@$pid", cw)
        MyList.replace(ctx, "@$pid", list)
        enqueue(ctx, pid, ev)
    }

    // ---------- Eventos (lo que cambia en el equipo se manda a la API) ----------

    private val KEY_RE = Regex("^(movie|series):(tt\\d+|[\\w.~-]{1,80})$")
    fun keyOf(type: String, id: String): String? = "${if (type == "series") "series" else "movie"}:$id".takeIf { KEY_RE.matches(it) }

    /** Agrega un cambio a la cola del perfil activo (o del equipo, sin perfil) y lo manda en un rato. */
    fun event(ctx: Context, e: JSONObject) {
        val pid = sendId(ctx)
        if (!e.has("at")) e.put("at", System.currentTimeMillis())
        enqueue(ctx, pid, listOf(e))
    }

    // Sin familia: lo que el equipo ya tenía (Continuar viendo, Mi lista y búsquedas) se manda una vez, así el inicio
    // se adapta desde el primer día con esta versión (1 petición, una sola vez)
    private fun seedDevice(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("devSeeded", false) || activeId(ctx) != null) return
        p.edit().putBoolean("devSeeded", true).apply()
        val now = System.currentTimeMillis()
        val ev = ArrayList<JSONObject>()
        for (o in ContinueWatching.loadRaw(ctx, "").reversed()) {
            val k = keyOf(o.optString("type"), o.optString("id")) ?: continue
            ev += JSONObject().put("t", "prog").put("k", k).put("at", o.optLong("at", now)).put("pos", o.optDouble("pos")).put("dur", o.optDouble("dur"))
                .put("title", o.optString("title")).put("poster", o.optString("poster")).put("cw", o)
                .apply { if (o.optString("type") == "series") put("ep", "${o.optInt("season")}:${o.optInt("episode")}") }
        }
        val list = MyList.loadRaw(ctx, "")
        list.reversed().forEachIndexed { i, it ->
            val k = keyOf(it.type, it.id) ?: return@forEachIndexed
            ev += JSONObject().put("t", "list").put("k", k).put("on", true).put("at", now - list.size + i).put("item", MyList.itemJson(it))
        }
        SearchKit.recent(ctx).reversed().forEachIndexed { i, q -> ev += JSONObject().put("t", "q").put("q", q).put("at", now - 1000L * (i + 1)) }
        enqueue(ctx, DEV, ev)
    }

    @Synchronized private fun enqueue(ctx: Context, pid: String, ev: List<JSONObject>) {
        if (ev.isEmpty()) return
        val p = prefs(ctx)
        val q = runCatching { JSONArray(p.getString("q:$pid", "[]")) }.getOrDefault(JSONArray())
        ev.forEach { q.put(it) }
        val keep = JSONArray()
        for (i in maxOf(0, q.length() - MAX_QUEUE) until q.length()) keep.put(q.get(i))
        p.edit().putString("q:$pid", keep.toString()).apply()
        scheduleFlush(ctx, 2_000)
    }

    @Volatile private var flushAt = 0L
    @Volatile private var backoff = 0L
    private fun scheduleFlush(ctx: Context, ms: Long) {
        val at = System.currentTimeMillis() + ms
        if (flushAt in 1..at) return // ya hay uno antes
        flushAt = at
        scope.launch {
            delay(ms)
            flushAt = 0
            runCatching { sync(ctx) }.onFailure {
                backoff = (if (backoff == 0L) 30_000 else backoff * 2).coerceAtMost(15 * 60_000)
                if (pending(ctx)) scheduleFlush(ctx, backoff)
            }.onSuccess { backoff = 0 }
        }
    }

    private fun queued(ctx: Context, pid: String) = (prefs(ctx).getString("q:$pid", "[]") ?: "[]").length > 2
    private fun pending(ctx: Context): Boolean = queued(ctx, DEV) || activeId(ctx)?.let { queued(ctx, it) } == true

    // ---------- Traer y mandar lo del perfil ----------

    /** Manda lo pendiente y deja en el equipo lo del perfil (TV y celular quedan iguales). */
    suspend fun sync(ctx: Context) = withContext(Dispatchers.IO) {
        sendLock.withLock {
            Api.ensureConfig(ctx)
            val p = prefs(ctx)
            // Lo pendiente del equipo (sin perfil) se manda siempre; no hace falta traer nada (queda en el equipo)
            if (queued(ctx, DEV)) send(ctx, DEV)
            val pid = activeId(ctx) ?: return@withLock
            val t = ticket(ctx, pid)
            val state: JSONObject? = if (queued(ctx, pid)) {
                send(ctx, pid) ?: return@withLock
            } else {
                val (code, o) = request(ctx, "/v1/fam/state?p=$pid&t=$t", null, p.getString("etag:$pid", null))
                if (code == 304) null else o
            }
            if (state != null && activeId(ctx) == pid && !queued(ctx, pid)) apply(ctx, pid, state)
        }
    }

    // Manda la cola de un perfil (o del equipo) y la vacía con lo mandado (lo que llegó mientras tanto queda)
    private fun send(ctx: Context, pid: String): JSONObject? {
        val p = prefs(ctx)
        val q = runCatching { JSONArray(p.getString("q:$pid", "[]")) }.getOrDefault(JSONArray())
        if (q.length() == 0) return null
        val body = JSONObject().put("p", pid).put("t", if (pid == DEV) "" else ticket(ctx, pid)).put("events", q)
        val o = request(ctx, "/v1/fam/state", body, null).second ?: return null
        synchronized(this@Family) {
            val now = runCatching { JSONArray(p.getString("q:$pid", "[]")) }.getOrDefault(JSONArray())
            val rest = JSONArray()
            for (i in q.length() until now.length()) rest.put(now.get(i))
            p.edit().putString("q:$pid", rest.toString()).apply()
        }
        return o
    }

    // Lo que dice la API pasa a ser lo del equipo (Continuar viendo en su orden y Mi lista)
    private fun apply(ctx: Context, pid: String, s: JSONObject) {
        val cw = s.optJSONArray("cw") ?: JSONArray()
        val list = s.optJSONArray("list") ?: JSONArray()
        val cwOut = (0 until cw.length()).mapNotNull { cw.optJSONObject(it)?.optJSONObject("e") }.filter { it.optString("id").isNotEmpty() }
        val listOut = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optJSONObject("e") }.mapNotNull { MyList.itemOf(it) }
        val changed = ContinueWatching.replace(ctx, "@$pid", cwOut) or MyList.replace(ctx, "@$pid", listOut)
        prefs(ctx).edit().putString("etag:$pid", "\"fs-$pid-${s.optLong("ver")}\"").apply()
        if (changed) fireChanged()
    }

    // ---------- Llamadas a la API ----------

    private val http by lazy { dev.tvchile.app.Net.client.newBuilder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build() }
    private val JSON = okhttp3.MediaType.parse("application/json; charset=utf-8")

    // (código HTTP, cuerpo). 304 → null. Un error de la API → FamError con su mensaje en español
    private fun request(ctx: Context, path: String, body: JSONObject?, etag: String?): Pair<Int, JSONObject?> {
        val sep = if (path.contains('?')) '&' else '?'
        val u = "${Api.base().trimEnd('/')}$path${sep}key=${java.net.URLEncoder.encode(Api.key(), "UTF-8")}"
        val rb = okhttp3.Request.Builder().url(u).header("X-Dev", devHeader(ctx)).header("Accept", "application/json")
        if (etag != null) rb.header("If-None-Match", etag)
        if (body != null) rb.post(okhttp3.RequestBody.create(JSON, body.toString()))
        http.newCall(rb.build()).execute().use { r ->
            val code = r.code()
            if (code == 304) return 304 to null
            val text = r.body()?.string() ?: ""
            val o = runCatching { JSONObject(text) }.getOrNull()
            if (code !in 200..299) {
                val msg = o?.optJSONObject("error")?.optString("message")?.ifEmpty { null } ?: "No se pudo (error $code). Revisa tu internet."
                if (code == 403 && msg.contains("PIN")) prefs(ctx).edit().remove("t:${activeId(ctx)}").apply()
                throw FamError(msg, code)
            }
            return code to o
        }
    }

    /** Una acción de POST /v1/fam (crear, unirse, aprobar, perfiles…). Si responde con la familia, se guarda. */
    suspend fun call(ctx: Context, action: String, body: JSONObject = JSONObject()): JSONObject = withContext(Dispatchers.IO) {
        Api.ensureConfig(ctx)
        if (action != "hello" && prefs(ctx).getLong("helloAt", 0) == 0L) hello(ctx, force = true)
        body.put("action", action)
        val o = try {
            try { request(ctx, "/v1/fam", body, null).second ?: JSONObject() }
            catch (e: FamError) { if (e.code == 401 && action != "hello") { hello(ctx, force = true); request(ctx, "/v1/fam", body, null).second ?: JSONObject() } else throw e }
        } catch (e: FamError) { throw e } catch (e: Exception) { throw FamError("No se pudo conectar. Revisa tu internet.", 0) }
        saveSnapshot(ctx, o)
        o
    }

    /** Al abrir la app (y en Configuración): el equipo se anota y recibe su familia y perfiles. */
    suspend fun hello(ctx: Context, force: Boolean = false): JSONObject? = withContext(Dispatchers.IO) {
        val p = prefs(ctx)
        if (!force && System.currentTimeMillis() - p.getLong("helloAt", 0) < HELLO_EVERY_MS) return@withContext snapshot(ctx)
        Api.ensureConfig(ctx)
        val tv = p.getBoolean("tv", false)
        val body = JSONObject().put("action", "hello").put("name", deviceName()).put("kind", if (tv) "tv" else "phone")
            .put("app", dev.tvchile.app.BuildConfig.VERSION_NAME)
        val o = runCatching { request(ctx, "/v1/fam", body, null).second }.getOrNull() ?: return@withContext snapshot(ctx)
        p.edit().putLong("helloAt", System.currentTimeMillis()).apply()
        saveSnapshot(ctx, o)
        if (activeId(ctx) == null && inFamily(ctx)) {
            // Recién unido a una familia en otro lado (p. ej. lo agregó el administrador): queda en «Casa» hasta elegir
            profiles(ctx).firstOrNull { !it.guest && it.house }?.let { select(ctx, it.id) }
        }
        o
    }

    /** Al abrir la app: saluda y trae lo del perfil (de fondo; no hace esperar). */
    fun onAppOpen(ctx: Context, tv: Boolean) {
        val app = ctx.applicationContext
        if (prefs(app).getBoolean("tv", !tv) != tv) prefs(app).edit().putBoolean("tv", tv).putLong("helloAt", 0).apply()
        scope.launch {
            runCatching { hello(app) }
            if (activeId(app) == null && !inFamily(app)) seedDevice(app)
            if (activeId(app) != null || pending(app)) runCatching { sync(app) }
        }
    }

    fun deviceName(): String {
        val m = Build.MODEL ?: ""; val b = Build.MANUFACTURER ?: ""
        return (if (m.startsWith(b, ignoreCase = true)) m else "$b $m").trim().replaceFirstChar { it.uppercase() }.take(40)
    }

    /** Salir de la familia en este equipo: vuelve a ser como antes (lo del equipo, sin perfiles). */
    suspend fun leave(ctx: Context) {
        call(ctx, "leave")
        select(ctx, null)
        prefs(ctx).edit().putBoolean("adopted", false).apply()
    }

    /** ¿Mostrar los números en pantalla para el PIN y los códigos? (TV sin teclas numéricas; se recuerda) */
    fun keypad(ctx: Context) = prefs(ctx).getBoolean("keypad", false)
    fun setKeypad(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("keypad", on).apply()

    // ---------- Avisos a las pantallas ----------

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun fireChanged() { main.post { listeners.forEach { runCatching { it() } } } }

    /** Solo pruebas: olvida lo guardado en memoria. */
    /** Como si la app se cerrara y se volviera a abrir (lo desbloqueado se vuelve a leer del equipo). */
    internal fun reopenForTests() { snapMemo = null; unlocked = null }
    internal fun resetForTests() { snapMemo = null; unlocked = ""; flushAt = 0; backoff = 0 }
}
