package dev.tvchile.app

import android.content.Context
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Prueba de MovieBox desde la casa (23-12, pedido del usuario: «busca más y mejores fuentes como NetMirror» → «saca la
 * versión de prueba»). MovieBox (movieboxhd.net, API h5-api.aoneroom.com) ordena su catálogo por plataforma (Netflix,
 * Prime, Disney…) y trae cada doblaje como otra versión del título: «esla dub» es el español latino. Desde la sesión
 * (IP de EE. UU.) respondía «sin video» y «máximo 480p»: hay que saber qué responde desde Chile antes de agregarla.
 *
 * Solo MIRA: busca 3 títulos conocidos, lee sus doblajes, pregunta el video de la versión latina y la original, y baja
 * 256 KB del primer enlace para medir. No reproduce nada. El resultado va a /v1/diag (src «moviebox», se lee en
 * /v1/diag?list=1 → items). Corre sola una vez por versión de la app (20 s después de abrir) y a mano desde
 * Configuración → Modo prueba → «Probar MovieBox». Consumo: ~19 pedidos chicos a MovieBox y 3 avisos a la API, una vez.
 */
object MovieBoxProbe {
    private const val API = "https://h5-api.aoneroom.com/wefeed-h5api-bff"
    private const val WEB = "https://movieboxhd.net"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"

    private data class Target(val q: String, val year: Int, val type: Int, val se: Int = 0, val ep: Int = 0, val label: String)
    private val TARGETS = listOf(
        Target("shrek 2", 2004, 1, label = "Shrek 2"),
        Target("coco", 2017, 1, label = "Coco"),
        Target("wednesday", 2022, 2, 1, 1, "Miércoles 1x1"),
    )

    @Volatile private var running = false

    private val http by lazy { Net.client.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build() }

    /** Una vez por versión de la app, de fondo. */
    fun autoOnce(ctx: Context) {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences("moviebox", Context.MODE_PRIVATE)
        val key = "probed_" + BuildConfig.VERSION_NAME
        if (p.getBoolean(key, false)) return
        Bg.thread("moviebox-prueba") {
            runCatching { Thread.sleep(20_000) }
            if (p.getBoolean(key, false)) return@thread
            run(app) { p.edit().putBoolean(key, true).apply() }
        }
    }

    /** Último resultado (para mostrarlo en Configuración). */
    fun last(ctx: Context): String? = ctx.getSharedPreferences("moviebox", Context.MODE_PRIVATE).getString("last", null)

    /** Corre la prueba en el hilo que la llama (no en el de la pantalla). onDone recibe el resumen. */
    fun run(ctx: Context, onDone: (String) -> Unit = {}) {
        if (running) return
        running = true
        val app = ctx.applicationContext
        val out = StringBuilder()
        try {
            val dev = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · A${android.os.Build.VERSION.SDK_INT}"
            val (country, token) = guest()
            val oldS = runCatching { oldSession() }.getOrElse { "cookie falló ${it.javaClass.simpleName}" }
            val head = "país $country · $dev · $oldS"
            out.append(head)
            if (token == null) {
                out.append(" · sin pase de invitado")
                report(app, out.toString())
            } else for (t in TARGETS) {
                val line = runCatching { probe(t, token) }.getOrElse { "error ${it.javaClass.simpleName}: ${it.message?.take(120)}" }
                out.append("\n").append(t.label).append(": ").append(line)
                report(app, "$head · ${t.label}: $line")
            }
        } catch (e: Throwable) {
            out.append("\nerror ${e.javaClass.simpleName}: ${e.message?.take(150)}")
            report(app, out.toString())
        } finally {
            running = false
        }
        val s = out.toString()
        app.getSharedPreferences("moviebox", Context.MODE_PRIVATE).edit().putString("last", s).apply()
        onDone(s)
    }

    private fun report(app: Context, msg: String) = dev.tvchile.app.tv.LiveSearch.diagPublic(app, "moviebox", msg)

    // ---------- Pedidos ----------
    private fun clientToken(): String {
        val t = (System.currentTimeMillis() / 1000).toString()
        val md5 = MessageDigest.getInstance("MD5").digest(t.reversed().toByteArray()).joinToString("") { "%02x".format(it) }
        return "$t,$md5"
    }

    private fun base(token: String?): Request.Builder = Request.Builder()
        .header("User-Agent", UA).header("Accept", "application/json")
        .header("Origin", WEB).header("Referer", "$WEB/")
        .header("X-Client-Info", "{\"timezone\":\"America/Santiago\"}").header("X-Request-Lang", "es")
        .apply { if (token != null) header("Authorization", "Bearer $token") else header("X-Client-Token", clientToken()) }

    private fun guest(): Pair<String, String?> {
        http.newCall(base(null).url("$API/country-code").build()).execute().use { r ->
            val body = r.body()?.string().orEmpty()
            val country = runCatching { JSONObject(body).optJSONObject("data")?.optString("countryCode") }.getOrNull() ?: "?(${r.code()})"
            val tok = r.header("x-user")?.let { runCatching { JSONObject(it).optString("token") }.getOrNull() }?.takeIf { it.isNotBlank() }
            return country to tok
        }
    }

    private fun getJson(url: String, token: String): JSONObject? =
        http.newCall(base(token).url(url).build()).execute().use { r -> runCatching { JSONObject(r.body()?.string().orEmpty()) }.getOrNull() }

    private fun probe(t: Target, token: String): String {
        val body = JSONObject().put("keyword", t.q).put("page", 1).put("perPage", 12).put("subjectType", 0).toString()
        val req = base(token).url("$API/subject/search")
            .post(RequestBody.create(MediaType.parse("application/json"), body)).build()
        val items = http.newCall(req).execute().use { r -> runCatching { JSONObject(r.body()?.string().orEmpty()) }.getOrNull() }
            ?.optJSONObject("data")?.optJSONArray("items") ?: return "búsqueda sin respuesta"
        var hit: JSONObject? = null
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            if (it.optInt("subjectType") != t.type) continue
            val y = it.optString("releaseDate").take(4).toIntOrNull() ?: continue
            if (t.type == 2 && it.optInt("season") != t.se) continue
            if (Math.abs(y - t.year) <= 1) { hit = it; break }
        }
        hit ?: return "no encontrado (${items.length()} resultados)"
        val path = hit.optString("detailPath")
        val dubs = dubsOf(path)
        val names = dubs.joinToString(",") { it.optString("lanCode") }
        val esla = dubs.firstOrNull { it.optString("lanCode") == "esla" }
        val orig = dubs.firstOrNull { it.optBoolean("original") }
            ?: JSONObject().put("subjectId", hit.optString("subjectId")).put("detailPath", path)
        val sb = StringBuilder("doblajes [$names]")
        var firstUrl: String? = null
        for ((label, d) in listOfNotNull(esla?.let { "latino" to it }, "original" to orig)) {
            val sid = d.optString("subjectId"); val dp = d.optString("detailPath")
            val play = getJson("$API/subject/play?subjectId=$sid&se=${t.se}&ep=${t.ep}&detailPath=$dp", token)?.optJSONObject("data")
            sb.append(" · ").append(label).append(": ").append(describePlay(play))
            if (firstUrl == null) firstUrl = firstStream(play)
            if (label == "latino") {
                val dl = getJson("$API/subject/download?subjectId=$sid&se=${t.se}&ep=${t.ep}&detailPath=$dp", token)?.optJSONObject("data")
                val arr = dl?.optJSONArray("downloads")
                val res = (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it)?.optInt("resolution") }
                sb.append(" · descargas ${arr?.length() ?: -1} ${res.sortedDescending().take(4)}")
                if (firstUrl == null) firstUrl = arr?.optJSONObject(0)?.optString("url")?.takeIf { it.startsWith("http") }
            }
        }
        if (esla == null) sb.append(" · SIN latino")
        firstUrl?.let { sb.append(" · video: ").append(measure(it)) }
        // Camino de la librería moviebox-api (con cookie y Referer), con la versión latina (o la original si no hay)
        val d0 = esla ?: orig
        val (old, oldUrl) = runCatching { oldPath(d0.optString("subjectId"), d0.optString("detailPath"), t.se, t.ep) }
            .getOrElse { "falló ${it.javaClass.simpleName}" to null }
        sb.append(" · CAMINO 2 (").append(if (esla != null) "latino" else "original").append("):").append(old)
        oldUrl?.let { sb.append(" · video2: ").append(measure(it, FILE_REFERER)) }
        return sb.toString()
    }

    private fun describePlay(d: JSONObject?): String {
        d ?: return "sin respuesta"
        val streams = d.optJSONArray("streams")
        val list = (0 until (streams?.length() ?: 0)).mapNotNull { streams!!.optJSONObject(it) }.joinToString("/") {
            "${it.optString("resolutions")}p ${it.optString("format")} ${it.optString("codecName")} ${hostOf(it.optString("url"))}"
        }
        return "recurso=${d.optBoolean("hasResource")} máx=${d.optJSONObject("playConfig")?.optInt("maxResolution")} " +
            "vip=${d.optBoolean("vipLocked")} límite=${d.optBoolean("limited")} libres=${d.optInt("freeNum")} " +
            "hls=${d.optJSONArray("hls")?.length() ?: 0} dash=${d.optJSONArray("dash")?.length() ?: 0} [$list]"
    }

    private fun firstStream(d: JSONObject?): String? {
        d ?: return null
        for (k in listOf("streams", "hls", "dash")) {
            val a = d.optJSONArray(k) ?: continue
            for (i in 0 until a.length()) a.optJSONObject(i)?.optString("url")?.takeIf { it.startsWith("http") }?.let { return it }
        }
        return null
    }

    // 23-12 (2.ª prueba, pedido del usuario: «investiga cómo integran MovieBox en repositorios»): la librería pública
    // moviebox-api usa otro camino: h5.aoneroom.com/wefeed-h5-bff/web/subject/{download,play}, con la cookie que entrega
    // /wefeed-h5-bff/app/get-latest-app-pkgs y el Referer de la página del título. Ese camino SÍ revisa el país (a EE. UU.
    // le responde «invalid region»): desde Chile podría entregar el video. Los archivos se piden con Referer
    // fmoviesunblocked.net (como esa librería).
    private const val OLD = "https://h5.aoneroom.com"
    private const val FILE_REFERER = "https://fmoviesunblocked.net/"
    @Volatile private var oldCookie: String? = null

    private fun oldReq(url: String, referer: String) = Request.Builder().url(url)
        .header("User-Agent", UA).header("Accept", "application/json")
        .header("X-Client-Info", "{\"timezone\":\"America/Santiago\"}").header("Referer", referer)
        .apply { oldCookie?.let { header("Cookie", it) } }.build()

    private fun oldSession(): String {
        val r = http.newCall(oldReq("$OLD/wefeed-h5-bff/app/get-latest-app-pkgs?app_name=moviebox", "$OLD/")).execute()
        r.use {
            val c = it.headers("Set-Cookie").mapNotNull { h -> h.substringBefore(';').takeIf { kv -> kv.contains('=') } }
            oldCookie = c.joinToString("; ").ifBlank { null }
            return "cookie ${it.code()} [${c.joinToString(",") { kv -> kv.substringBefore('=') }}]"
        }
    }

    private fun oldPath(sid: String, dp: String, se: Int, ep: Int): Pair<String, String?> {
        val ref = "$OLD/movies/$dp"
        val sb = StringBuilder()
        var first: String? = null
        for (kind in listOf("download", "play")) {
            val (code, body) = http.newCall(oldReq("$OLD/wefeed-h5-bff/web/subject/$kind?subjectId=$sid&se=$se&ep=$ep", ref)).execute()
                .use { it.code() to (it.body()?.string().orEmpty()) }
            val j = runCatching { JSONObject(body) }.getOrNull()
            val d = j?.optJSONObject("data")
            if (d == null) { sb.append(" $kind: $code ${j?.optString("message") ?: body.take(60)}"); continue }
            if (kind == "download") {
                val arr = d.optJSONArray("downloads")
                val list = (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it) }
                sb.append(" descargas: ${list.joinToString("/") { "${it.optInt("resolution")}p ${it.optLong("size") / 1_000_000}MB ${hostOf(it.optString("url"))}" }}")
                sb.append(" subs ${d.optJSONArray("captions")?.length() ?: 0}")
                first = list.maxByOrNull { it.optInt("resolution") }?.optString("url")?.takeIf { it.startsWith("http") }
            } else {
                sb.append(" play: ").append(describePlay(d))
                if (first == null) first = firstStream(d)
            }
        }
        return sb.toString() to first
    }

    private fun hostOf(u: String) = runCatching { java.net.URI(u).host }.getOrNull() ?: "-"

    /** 256 KB del video: código, tipo, tiempo y velocidad. */
    private fun measure(url: String, referer: String = "$WEB/"): String {
        val t0 = System.nanoTime()
        return runCatching {
            http.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Referer", referer)
                .header("Range", "bytes=0-262143").build()).execute().use { r ->
                val n = r.body()?.bytes()?.size ?: 0
                val ms = (System.nanoTime() - t0) / 1_000_000
                "${r.code()} ${r.header("Content-Type")} ${n / 1024} KB en $ms ms (${if (ms > 0) n * 8 / ms else 0} kb/s) ${hostOf(url)} total=${r.header("Content-Range")?.substringAfter('/')}"
            }
        }.getOrElse { "falló ${it.javaClass.simpleName}: ${it.message?.take(80)} (${hostOf(url)})" }
    }

    // ---------- Doblajes desde la página del título (datos de Nuxt «aplanados») ----------
    private fun dubsOf(path: String): List<JSONObject> {
        val html = http.newCall(Request.Builder().url("$WEB/movies/$path").header("User-Agent", UA).build()).execute()
            .use { it.body()?.string().orEmpty() }
        val m = Regex("""<script[^>]*id="__NUXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html) ?: return emptyList()
        val a = runCatching { JSONArray(m.groupValues[1]) }.getOrNull() ?: return emptyList()
        fun v(x: Any?): Any? = if (x is Int && x >= 0 && x < a.length()) a.opt(x) else x
        val out = ArrayList<JSONObject>()
        val seen = HashSet<String>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (!o.has("lanName") || !o.has("subjectId")) continue
            val r = JSONObject()
            for (k in listOf("subjectId", "lanName", "lanCode", "original", "detailPath")) r.put(k, v(o.opt(k)))
            if (seen.add(r.optString("subjectId"))) out.add(r)
        }
        return out
    }
}
