package dev.tvchile.app

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

// CineCalidad (www.cinecalidad.my), pedido del usuario 02-12: solo películas y solo su servidor Filemoon, que trae el
// video en 1080p con audio latino + inglés en el mismo archivo. La API manda en el play
// `cinecalidad` = { base, name, original, year } (no le pide nada al sitio). Desde aquí, la casa:
//   1. Buscador del sitio (/?s=nombre; si no, el original) → la película con el mismo año (±1) y el mismo nombre
//   2. Su página → el código de Filemoon (service=OnlineFilemoon data=<código>)
//   3. (06-12) Primero directo: /api/videos/<código> + descifrar AES-GCM aquí (~0,5 s, `direct`). Si no sirve:
//      Filemoon entrega la dirección del video CIFRADA y solo tras comprobar el navegador, así que se abre su
//      reproductor en una ventana web ESCONDIDA (detrás de la pantalla de carga), se toca al centro como una persona y
//      se atrapa el pedido del master.m3u8 con sus cabeceras (Referer del reproductor). Probado el 02-12: ~6 s.
//   4. Se lee el master una vez (comprueba que responde) y se elige el audio «Español» (el inglés viene marcado por
//      defecto)
// La dirección dura 3 h: se recuerda 2 h por película en memoria (volver a abrirla no repite la ventana).
// Sin latino o sin Filemoon: NotFound (la siguiente fuente). Nada se le pide a nadie fuera de tocar Reproducir.
object CineCalidad {
    const val UA = "Mozilla/5.0 (Linux; Android 12; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val TIMEOUT_MS = 25_000L
    // 29-12 (reportes «ventana» de la TV box de Entel: el video salía a los 26–27 s, justo después de rendirse a los 25):
    // en un equipo lento la página avanza de a poco; mientras siga avanzando (pidió algo hace < 7 s) se la espera hasta 45 s
    private const val TIMEOUT_MAX_MS = 45_000L
    private const val STEP_MS = 7_000L
    @Volatile private var stepAt = 0L
    /** La ventana escondida está abierta y sigue avanzando hacia el video. */
    fun windowAlive(): Boolean = stepAt > 0 && SystemClock.elapsedRealtime() - stepAt < STEP_MS
    private const val REUSE_MS = 2 * 60 * 60_000L
    internal var filemoonBase = "https://bysedikamoum.com" // se cambia en las pruebas

    class NotFound(message: String) : Exception(message)
    class Video(val url: String, val headers: Map<String, String>, val latino: String?, val code: String? = null)

    private val CARD = Regex("""href=["']?(https?://[^\s"'>]+/pelicula/[^\s"'>]+)["']?\s*>\s*<img[^>]*?alt="([^"]*?)\s*\(((?:19|20)\d\d)\)"""")
    private val FILEMOON = Regex("""service=["']?OnlineFilemoon["']?\s+data=["']?([A-Za-z0-9]+)""")
    private val AUDIO = Regex("""#EXT-X-MEDIA:TYPE=AUDIO[^\n]*""")
    private val ATTR_NAME = Regex("""NAME="([^"]*)"""")
    private val ATTR_LANG = Regex("""LANGUAGE="([^"]*)"""")
    private val RX_MARKS = Regex("\\p{M}+")
    private val RX_NON_ALNUM = Regex("[^a-z0-9]+")

    private class Kept(val at: Long, val v: Video)
    private val kept = ConcurrentHashMap<String, Kept>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val windowLock = Any()

    fun resolve(a: Activity, info: JSONObject, onFound: (() -> Unit)? = null, stop: () -> Boolean = { false }): Video {
        val base = info.optString("base").trimEnd('/').ifEmpty { throw NotFound("sin datos") }
        warmEngine(a)
        val code = codeFor(base, info)
        onFound?.invoke() // la tiene: en la carrera, las de abajo le esperan
        return resolveCode(a, code, "$base/", stop)
    }

    /** REGLA 6 (02-12): el video de Filemoon con SOLO su código (guardado en la API), sin pasar por el sitio. */
    // [stop]: quien lo pidió ya no lo necesita (se dejó la ficha, otra fuente ganó): la ventana se cierra al tiro
    fun resolveCode(a: Activity, code: String, referer: String = "https://www.cinecalidad.my/", stop: () -> Boolean = { false }): Video {
        // Una sola ventana por video: si la carrera y el camino normal la piden a la vez, el 2.º espera al 1.º
        synchronized(locks.getOrPut(code) { Any() }) {
            kept[code]?.takeIf { SystemClock.elapsedRealtime() - it.at < REUSE_MS }?.let { return it.v }
            // 06-12: primero el camino rápido (~0,5 s, sin ventana). 20-12 (1.9.496): si en 2,5 s no salió, la ventana
            // escondida parte A LA VEZ y el camino rápido sigue intentando: gana el primero (el otro se corta)
            val won = java.util.concurrent.atomic.AtomicBoolean(false)
            val fastJob = java.util.concurrent.FutureTask { direct(code) { won.get() || stop() } }
            Thread(fastJob, "filemoon-rapido").apply { isDaemon = true }.start()
            fun fastNow(waitMs: Long): Video? = try { fastJob.get(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
                catch (_: java.util.concurrent.TimeoutException) { null }
                catch (e: java.util.concurrent.ExecutionException) { (e.cause as? NotFound)?.let { throw it }; null }
            fastNow(FAST_ALONE_MS)?.let { v -> won.set(true); return v.also { kept[code] = Kept(SystemClock.elapsedRealtime(), it) } }
            if (stop()) { won.set(true); throw IOException("Filemoon: ya no hace falta") }
            val t0 = SystemClock.elapsedRealtime()
            val caught = synchronized(windowLock) { if (stop()) null else runBlocking { capture(a, "$filemoonBase/e/$code", referer, isVideo = { it.contains("master.m3u8") },
                stop = { stop() || (fastJob.isDone && runCatching { fastJob.get() }.getOrNull() != null) }) } }
            won.set(true)
            if (caught == null) {
                // La ventana no lo dio (o el camino rápido ganó): lo del camino rápido, si salió
                fastNow(1_000)?.let { v -> return v.also { kept[code] = Kept(SystemClock.elapsedRealtime(), it) } }
                if (stop()) throw IOException("Filemoon: ya no hace falta")
                if (SystemClock.elapsedRealtime() - t0 > TIMEOUT_MS - 2_000) windowResult(false) // no salió en todo el plazo
                forgetCode(code)
                throw IOException("Filemoon no entregó el video (navegador del equipo ${webViewVersion(a)})")
            }
            windowResult(true)
            val (url, headers) = caught
            val latino = latinoName(url, headers)
            return Video(url, headers, latino, code).also { kept[code] = Kept(SystemClock.elapsedRealtime(), it) }
        }
    }

    // 16-12 (pedido del usuario: «que obtengan lo más rápido posible el video»): el código de Filemoon de cada película
    // queda 2 h en memoria: la preparación al abrir la ficha y el reproductor no vuelven a buscar en el sitio
    private val codes = ConcurrentHashMap<String, Pair<Long, String>>()

    // 31-12 (el usuario: «CineCalidad… que cargue ultrarrápido»): el código de cada película queda 30 días en el equipo (prefs
    // `cccodes`): la próxima vez no se busca en el sitio (2 pedidos y 1–4 s menos). Si ese código no dio el video, se olvida
    private fun savedCode(k: String): String? = fastPrefs?.getString("c|$k", null)?.split(' ')?.takeIf { it.size == 2 && System.currentTimeMillis() - (it[0].toLongOrNull() ?: 0L) < 30L * 86_400_000 }?.get(1)
    private fun saveCode(k: String, code: String) { fastPrefs?.let { p -> p.edit().apply { if (p.all.size > 500) p.all.keys.filter { it.startsWith("c|") }.forEach { remove(it) } }.putString("c|$k", "${System.currentTimeMillis()} $code").apply() } }
    private fun forgetCode(code: String) {
        codes.entries.removeIf { it.value.second == code }
        fastPrefs?.let { p -> p.all.filter { (k, v) -> k.startsWith("c|") && (v as? String)?.endsWith(" $code") == true }.keys.forEach { p.edit().remove(it).apply() } }
    }

    internal fun codeFor(base: String, info: JSONObject): String {
        val k = base + "|" + info.optString("name") + "|" + info.optString("original") + "|" + info.optInt("year", 0)
        codes[k]?.takeIf { SystemClock.elapsedRealtime() - it.first < REUSE_MS }?.let { return it.second }
        // Dos a la vez (la búsqueda adelantada y la carrera): la segunda espera a la primera, no se busca dos veces
        return synchronized(locks.getOrPut(k) { Any() }) {
            codes[k]?.takeIf { SystemClock.elapsedRealtime() - it.first < REUSE_MS }?.second
                ?: (savedCode(k) ?: filemoonCode(base, info).also { saveCode(k, it) }).also { codes[k] = SystemClock.elapsedRealtime() to it }
        }
    }

    /**
     * 16-12: solo el camino rápido, SIN ventana (para preparar al abrir la ficha: nunca se abren ventanas sin tocar
     * Reproducir). Busca la película en el sitio y saca su video directo (~1–2 s). null = la tiene pero hace falta la
     * ventana (se hará al tocar Reproducir). NotFound = no la tiene en latino.
     */
    fun fast(info: JSONObject): Video? {
        val base = info.optString("base").trimEnd('/').ifEmpty { throw NotFound("sin datos") }
        return fastCode(codeFor(base, info))
    }

    /** Solo el camino rápido de un código de Filemoon (sin ventana); null si hace falta la ventana. */
    fun fastCode(code: String): Video? = synchronized(locks.getOrPut(code) { Any() }) {
        kept[code]?.takeIf { SystemClock.elapsedRealtime() - it.at < REUSE_MS }?.let { return it.v }
        val v = try { direct(code) } catch (e: NotFound) { throw e } catch (_: Exception) { null }
        v?.also { kept[code] = Kept(SystemClock.elapsedRealtime(), it) }
    }

    // ---------- 1 y 2: la película en el sitio y su código de Filemoon ----------
    internal fun filemoonCode(base: String, info: JSONObject): String {
        val year = info.optInt("year", 0)
        val names = listOf(info.optString("name"), info.optString("original")).filter { it.isNotBlank() }.distinct()
        if (names.isEmpty()) throw NotFound("sin nombre")
        for (q in names) {
            val (code, html) = http("$base/?s=" + URLEncoder.encode(q, "UTF-8"), mapOf("Referer" to "$base/"))
            if (code != 200) throw IOException("CineCalidad búsqueda HTTP $code")
            val page = pick(parseCards(html), names, year) ?: continue
            val (c2, body) = http(page, mapOf("Referer" to "$base/"))
            if (c2 != 200) throw IOException("CineCalidad ficha HTTP $c2")
            return codeIn(body) ?: throw NotFound("no tiene Filemoon")
        }
        throw NotFound("no lo tiene")
    }

    internal fun codeIn(html: String) = FILEMOON.find(html)?.groupValues?.get(1)

    internal data class Card(val url: String, val title: String, val year: Int)

    internal fun parseCards(html: String) = CARD.findAll(html).map { m ->
        Card(m.groupValues[1], m.groupValues[2].replace("&amp;", "&").replace("&#039;", "'").replace("&quot;", "\""), m.groupValues[3].toInt())
    }.distinctBy { it.url }.toList()

    // Mismo año (±1, sin año no se acepta ninguno distinto) y el nombre igual a alguno de los dados (sin tildes ni signos)
    internal fun pick(cards: List<Card>, names: List<String>, year: Int): String? {
        val wanted = names.map(::norm).toSet()
        return cards.firstOrNull { c -> (year <= 0 || kotlin.math.abs(c.year - year) <= 1) && norm(c.title) in wanted }?.url
    }

    internal fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(RX_MARKS, "").replace(RX_NON_ALNUM, " ").trim()

    // ---------- 3 rápido (06-12, pedido del usuario: «que Filemoon abra más rápido»): sin ventana ----------
    // El reproductor de Filemoon («Byse») pide /api/videos/<código>: la dirección del video viene cifrada con AES-GCM y
    // la clave viene en el mismo JSON (`key_parts`). Se pide desde la casa (la dirección va atada a la red que la pide)
    // y se descifra aquí: ~0,5 s contra ~6 s de la ventana escondida. El mismo código sirve en todos sus dominios.
    // Si Filemoon cambia algo, devuelve null y se usa la ventana de siempre.
    internal var fastHosts: List<String>? = null // se cambia en las pruebas
    private fun hosts() = fastHosts ?: listOf(filemoonBase, "https://filemoon.sx", "https://bysewihe.com", "https://bysekoze.com").distinct()
    internal var masterRetryMs = 1000L

    // 20-12 (1.9.494): Filemoon ahora, antes de dar el video, pide una prueba de navegador (desafío + firma del equipo +
    // cálculo, `/api/videos/access/*`) que NO se imita (es su protección anti-robots): la hace su propio reproductor en
    // la ventana escondida. Sin esa prueba, su CDN a veces responde «404 – SprintCDN» al master.
    // 20-12, 2.ª vez (1.9.496, el usuario: «sigue habiendo error en One Piece»): ese 404 NO siempre es definitivo. En el
    // Samsung el camino rápido dio ese 404 tres veces y 6 s después, con una dirección nueva, el video salió en 0,6 s; y
    // en el HONOR, con el camino rápido apagado 12 h (lo que hacía la 1.9.494), solo quedaba la ventana escondida, que
    // ahí no entrega el video: error siempre. Ahora nunca se apaga: por vuelta se pide una dirección nueva y el master 2
    // veces (hasta `fastRounds` vueltas, ~10 s); y en `resolveCode` la ventana corre a la vez: gana el primero.
    // Consumo: a Filemoon, como mucho ~12 pedidos chicos por capítulo y solo si su CDN da 404 (lo normal: 2)
    internal var fastRounds = 4
    fun init(ctx: android.content.Context) {
        // (1.9.494 guardaba aquí la marca de 12 h; se borra la que haya quedado)
        if (fastPrefs != null) return
        runCatching {
            val p = ctx.applicationContext.getSharedPreferences("filemoon", android.content.Context.MODE_PRIVATE)
            if (p.contains("decoyAt")) p.edit().clear().apply()
            fastOffAt = p.getLong("fastOffAt", 0L)
            fastPrefs = p
        }
    }

    // 25-12: hay equipos donde la ventana escondida nunca entrega el video (reportes de la TV box de Entel): tras 2 fallas
    // seguidas (los 25 s enteros), por 24 h la carrera no la espera más que a las demás (se sigue intentando igual, y si
    // un día sale, vuelve a tener su ventaja). Antes cada película de CineCalidad hacía esperar 8 s para nada
    private fun windowResult(ok: Boolean) {
        val p = fastPrefs ?: return
        if (ok) { if (p.contains("winFails")) p.edit().remove("winFails").remove("winFailAt").apply() }
        else p.edit().putInt("winFails", p.getInt("winFails", 0) + 1).putLong("winFailAt", System.currentTimeMillis()).apply()
    }
    /** ¿En este equipo la ventana de Filemoon viene fallando? (entonces no se la espera de más) */
    fun windowUnlikely(): Boolean = fastPrefs?.let { it.getInt("winFails", 0) >= 2 && System.currentTimeMillis() - it.getLong("winFailAt", 0L) in 0 until 86_400_000L } == true

    internal fun direct(code: String, stop: () -> Boolean = { false }): Video? {
        if (fastOff()) return null
        for (round in 0 until fastRounds) {
            var answered = false
            var refused = 0
            for (host in hosts()) {
                if (stop()) return null
                val (st, body) = runCatching { http("$host/api/videos/$code", mapOf("Accept" to "application/json",
                    "Referer" to "$host/e/$code", "Origin" to host)) }.getOrNull() ?: continue
                if (st == 404) refused++
                if (st != 200) continue
                val url = runCatching { decrypt(JSONObject(body).getJSONObject("playback")) }.getOrNull() ?: continue
                SideSubs.put(url, SideSubs.of(url) + SideSubs.fromJsonText(body, host))
                answered = true
                fastWorks()
                val title = runCatching { JSONObject(body).optString("title") }.getOrDefault("")
                val headers = mapOf("Referer" to "$host/", "Origin" to host)
                // Su CDN a veces responde 404 al primer pedido del master y al rato lo entrega
                for (i in 0 until 2) {
                    if (stop()) return null
                    val (mc, master) = runCatching { http(url, headers) }.getOrDefault(0 to "")
                    if (mc == 200 && master.startsWith("#EXTM3U")) return Video(url, headers, latinoAudio(master, title), code)
                    if (i == 0) Thread.sleep(masterRetryMs)
                }
                break // esta dirección no sirvió: la próxima vuelta pide otra
            }
            if (!answered) { if (round == 0 && refused == hosts().size) fastRefused(code); return null } // Filemoon no contestó (o el código no existe): queda la ventana
            if (round < fastRounds - 1) { if (stop()) return null; Thread.sleep(masterRetryMs) }
        }
        return null
    }

    private fun b64u(s: String): ByteArray = android.util.Base64.decode(s.trim(),
        android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    /** Descifra `playback` → la dirección del master (sources[0].url), o null. */
    internal fun decrypt(pb: JSONObject): String? {
        val iv = b64u(pb.getString("iv"))
        val blob = b64u(pb.getString("payload"))
        val arr = pb.getJSONArray("key_parts")
        val parts = (0 until arr.length()).map { arr.getString(it) }
        val v = pb.optString("version").toIntOrNull()
        val cands = mutableListOf<List<String>>()
        if (v != null && v in 1..20 && parts.size > v - 1 && parts.size > 30 - v) cands += listOf(parts[v - 1], parts[30 - v])
        cands += parts
        for (sel in cands) {
            val key = runCatching { sel.map(::b64u).fold(ByteArray(0)) { a, b -> a + b } }.getOrNull() ?: continue
            if (key.size != 16 && key.size != 24 && key.size != 32) continue
            val url = runCatching {
                val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
                val txt = String(c.doFinal(blob), Charsets.UTF_8).removePrefix("\uFEFF")
                val o = JSONObject(txt)
                o.getJSONArray("sources").getJSONObject(0).getString("url").also { SideSubs.put(it, SideSubs.fromJson(o, filemoonBase)) }
            }.getOrNull()
            if (!url.isNullOrEmpty()) return url
        }
        return null
    }

    // 25-12 (el usuario: «que reproduzcan lo más rápido posible»; reportes: todo lo de Filemoon perdía 1,3–4 s): desde el
    // 23-12 su /api/videos/<código> responde 404 «resource not found» a TODO código, también a los que existen, en sus
    // cuatro sitios. Si pasa con 2 videos distintos seguidos, el camino rápido se salta 6 h (la ventana escondida parte
    // de inmediato) y después se vuelve a probar; al primer código que sí responde, vuelve a usarse. No es lo de la
    // 1.9.494 (que lo apagaba por el 404 de la LISTA, que sí se pasa solo)
    private const val FAST_OFF_MS = 6 * 3600_000L
    private var fastPrefs: android.content.SharedPreferences? = null
    @Volatile private var fastOffAt = 0L
    @Volatile private var refusedCode: String? = null
    private fun fastOff(): Boolean = fastOffAt > 0 && System.currentTimeMillis() - fastOffAt in 0 until FAST_OFF_MS
    private fun fastRefused(code: String) {
        val before = refusedCode
        refusedCode = code
        if (before == null || before == code) return
        fastOffAt = System.currentTimeMillis()
        fastPrefs?.edit()?.putLong("fastOffAt", fastOffAt)?.apply()
    }
    private fun fastWorks() {
        refusedCode = null
        if (fastOffAt == 0L) return
        fastOffAt = 0L
        fastPrefs?.edit()?.remove("fastOffAt")?.apply()
    }
    internal fun resetFast() { fastOffAt = 0L; refusedCode = null; fastPrefs?.edit()?.remove("fastOffAt")?.commit() }

    // ---------- 4: el master responde y trae español ----------
    private fun latinoName(url: String, headers: Map<String, String>): String? {
        val (code, body) = http(url, headers)
        if (code != 200 || !body.startsWith("#EXTM3U")) throw IOException("Filemoon: el video no respondió (HTTP $code)")
        return latinoAudio(body)
    }

    // 07-12 (el usuario: «El lobo de Wall Street de CineCalidad está en inglés»): el archivo subido a Filemoon era
    // «The wolf of wall street 2013 1080p-dual-lat» (inglés + latino), pero la versión para ver en línea de Filemoon
    // deja SOLO el primer audio del archivo (el inglés). Un archivo «dual» con una sola pista no es latino
    private val RX_DUAL = Regex("""(^|[^a-z])dual([^a-z]|$)""", RegexOption.IGNORE_CASE)

    internal fun latinoAudio(master: String, title: String = ""): String? {
        val tracks = AUDIO.findAll(master).map { it.value }.toList()
        if (tracks.isEmpty()) { // una sola pista (sin lista de audios): la del video
            if (RX_DUAL.containsMatchIn(title)) throw NotFound("archivo dual con un solo audio (el original, no latino)")
            return null
        }
        val es = tracks.firstOrNull { t -> ATTR_LANG.find(t)?.groupValues?.get(1)?.startsWith("es", true) == true ||
            ATTR_NAME.find(t)?.groupValues?.get(1)?.let { n -> n.contains("espa", true) || n.contains("latino", true) } == true }
            ?: throw NotFound("sin audio latino")
        return ATTR_NAME.find(es)?.groupValues?.get(1)
    }

    // 05-12 (Xiaomi TV con Android 9: CineCalidad no entregó el video en 14 s): encender el motor del navegador del equipo
    // (Chromium) la primera vez tarda 1–3 s en un TV lento. Se enciende apenas se sabe que hay que probar CineCalidad, a
    // la vez que se busca la película en el sitio (antes, recién al abrir la ventana, una cosa detrás de la otra)
    @Volatile private var engineWarm = false
    private fun warmEngine(a: Activity) {
        if (engineWarm) return
        engineWarm = true
        Handler(Looper.getMainLooper()).post { runCatching { android.webkit.WebSettings.getDefaultUserAgent(a.applicationContext) } }
    }

    /** Versión del navegador del equipo (para el registro: si es muy vieja, Filemoon puede no funcionar). */
    private fun webViewVersion(a: Activity): String = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()?.versionName ?: "?" else "?"
    }.getOrDefault("?")

    // 05-12: la ventana escondida mide 640x360 (antes toda la pantalla: 1920x1080 en un TV). Filemoon entrega igual el
    // video (probado: 5,7 s a 640x360 y 5,5 s a 1920x1080) y en un TV lento hay mucho menos que dibujar
    private const val WIN_W = 640
    private const val FAST_ALONE_MS = 2_500L // lo que se espera al camino rápido antes de abrir también la ventana
    private const val WIN_H = 360

    // ---------- 3: el reproductor de Filemoon en una ventana escondida ----------
    @SuppressLint("SetJavaScriptEnabled")
    /** 15-12 (embed69): Vidhide y Voe también se abren aquí: la página `page` en la ventana escondida y el primer pedido
     *  que cumpla `isVideo` (su lista de video) se atrapa con su Referer/Origin. Se usa siempre con el User-Agent [UA]. */
    internal fun captureVideo(a: Activity, page: String, referer: String, stop: () -> Boolean = { false }, isVideo: (String) -> Boolean): Pair<String, Map<String, String>>? {
        warmEngine(a)
        // Una sola ventana escondida a la vez (en una TV lenta, dos navegadores juntos la traban)
        return synchronized(windowLock) { runBlocking { if (stop()) null else capture(a, page, referer, isVideo, follow = true, stop = stop) } }
    }

    private suspend fun capture(a: Activity, page: String, referer: String, isVideo: (String) -> Boolean, follow: Boolean = false, stop: () -> Boolean = { false }): Pair<String, Map<String, String>>? = withContext(Dispatchers.Main) {
        if (a.isFinishing || a.isDestroyed) return@withContext null
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return@withContext null
        val got = CompletableDeferred<Pair<String, Map<String, String>>>()
        val done = AtomicBoolean(false)
        val ui = Handler(Looper.getMainLooper())
        // Detrás de todo y tapada por un negro: no se ve ni toma el foco del control
        val box = FrameLayout(a).apply { isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        val web = WebView(a).apply { isFocusable = false; isFocusableInTouchMode = false }
        QuietWeb.mute(web) // nunca suena
        box.addView(web, FrameLayout.LayoutParams(WIN_W, WIN_H))
        box.addView(View(a).apply { setBackgroundColor(Color.BLACK) }, FrameLayout.LayoutParams(WIN_W, WIN_H))
        root.addView(box, 0, FrameLayout.LayoutParams(WIN_W, WIN_H))
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = UA
            loadsImagesAutomatically = false
            blockNetworkImage = true
            setSupportMultipleWindows(true) // las ventanas nuevas (publicidad) se rechazan en onCreateWindow
            javaScriptCanOpenWindowsAutomatically = false
        }
        // 20-12 (One Piece seguía sin abrir en el HONOR, y desde la sesión la misma página da el video en 5–7 s): lo que
        // pasa adentro se anota y, si no sale el video, se manda al registro (`windowReport`) para ver la causa
        val t0 = SystemClock.elapsedRealtime()
        val log = java.util.Collections.synchronizedList(ArrayList<String>())
        fun note(s: String) { if (log.size < 50) log += "+${SystemClock.elapsedRealtime() - t0} ${s.take(110)}" }
        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?) = false
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                if (m != null && (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR || m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.WARNING)) note("consola: ${m.message()}")
                return true
            }
        }
        val home = URL(page).host
        // Como Chrome: el reproductor corre en un marco de otro dominio (bxpway.org…) que guarda cookies propias
        // (byse_viewer_id, byse_device_id) y el navegador interno de Android las bloquea de fábrica
        runCatching { android.webkit.CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) } }
        // 20-12 (1.9.496): cada vez como un navegador recién abierto (como las pruebas desde la sesión, donde sí sale el
        // video): sin lo que guardó Filemoon las veces anteriores (cookies, datos de la página) en sus dominios
        freshSession(page)
        // 20-12 (1.9.497, «One Piece la última temporada no carga»): si el proveedor de internet bloquea el sitio (en su
        // DNS), el navegador del equipo sale por el túnel de la app, que usa el DNS cifrado (WebTunnel)
        var tunnel = false
        val viaTunnel = java.util.Collections.synchronizedSet(HashSet<String>())
        WebTunnel.onHost = { h, enc -> if (viaTunnel.add(h) && viaTunnel.size <= 8) note("túnel $h${if (enc) " (DNS cifrado)" else ""}") }
        var sslHost: String? = null // lo pone onReceivedSslError y lo lee la espera de abajo: los dos en la pantalla
        var reloads = 0
        var refused = false // el servidor dijo que no lo entrega
        // Toques al centro (como una persona que aprieta «play»), cada 1,2 s hasta que aparezca el video
        val tap = object : Runnable {
            override fun run() {
                if (done.get()) return
                val w = web.width.toFloat(); val h = web.height.toFloat()
                if (w > 0 && h > 0) {
                    val t = SystemClock.uptimeMillis()
                    MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, w / 2, h / 2, 0).also { web.dispatchTouchEvent(it); it.recycle() }
                    MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, w / 2, h / 2, 0).also { web.dispatchTouchEvent(it); it.recycle() }
                }
                ui.postDelayed(this, 1200)
            }
        }
        val sideSubs = ArrayList<String>()
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                if (SideSubs.isSubUrl(u)) synchronized(sideSubs) { sideSubs += u } // los que pide su reproductor (28-12)
                if (!isJunk(u) && isVideo(u)) {
                    SideSubs.put(u, SideSubs.fromJson(synchronized(sideSubs) { org.json.JSONArray(sideSubs) }, null))
                    val h = HashMap<String, String>()
                    request.requestHeaders?.forEach { (k, v) -> if (k.equals("Referer", true) || k.equals("Origin", true)) h[k] = v }
                    if (h.keys.none { it.equals("Origin", true) }) h["Referer"]?.let { r -> h["Origin"] = r.trimEnd('/') }
                    if (done.compareAndSet(false, true)) got.complete(u to h)
                    return empty()
                }
                if (done.get() || isJunk(u)) return empty()
                stepAt = SystemClock.elapsedRealtime()
                // 20-12 (1.9.496): todo lo que pide (también scripts y marcos), para ver en qué paso se queda
                val kind = if (request.isForMainFrame) "" else if (u.contains("/api/") || u.contains(".m3u8")) "" else "· "
                note("$kind${request.method} ${u.substringAfter("://").substringBefore('?').take(90)}")
                return null
            }
            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, r: WebResourceResponse?) {
                val u = request?.url?.toString() ?: return
                if (!isJunk(u)) note("HTTP ${r?.statusCode} ${u.substringAfter("://").substringBefore('?')}")
                // 25-12 (reportes): Filemoon responde 403 «Incrustación bloqueada: el dueño solo permite su reproductor en
                // sus sitios». Nunca va a salir: se deja al tiro (antes se esperaban 25 s) y se pasa a la siguiente fuente
                if (r?.statusCode == 403 && u.contains("/embed/details")) refused = true
            }
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, e: android.webkit.WebResourceError?) {
                val u = request?.url?.toString() ?: return
                if (!isJunk(u)) note("ERR ${if (android.os.Build.VERSION.SDK_INT >= 23) e?.description else ""} ${u.substringAfter("://").substringBefore('?')}")
            }
            override fun onPageFinished(view: WebView?, url: String?) { note("página lista ${url?.substringAfter("://")?.substringBefore('?')}") }
            // 20-12 (1.9.497): un certificado que no es del sitio (el servidor de bloqueo del proveedor) cancelaba la
            // página EN SILENCIO (no pasa por onReceivedError: la ventana quedaba en «about:blank»). Se anota, el sitio
            // queda como bloqueado y la página se vuelve a abrir por el túnel. Nunca se acepta un certificado malo
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.cancel()
                val u = error?.url ?: return
                val h = runCatching { URL(u).host }.getOrNull() ?: return
                val cert = error.certificate
                note("certificado ${error.primaryError} $h: de ${cert?.issuedTo?.cName} (emisor ${cert?.issuedBy?.cName})")
                if (error.primaryError == SslError.SSL_IDMISMATCH && !isJunk(u)) sslHost = h
            }
            // Que la publicidad no se lleve la página a otra parte
            // (15-12) Con `follow` (Vidhide y Voe se mandan a otro dominio con window.location), un salto de la
            // propia página sin toque sí se deja; uno que sale de un toque (publicidad) no. Filemoon, como siempre
            // 20-12: en Filemoon tampoco se deja que un toque se lleve el MARCO del reproductor a otra parte (publicidad):
            // el marco legítimo lo carga la página sola, sin toque
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                if (request == null) return false
                // 20-12 (1.9.496): el marco del reproductor puede cargarse justo después de un toque (cuenta como «con
                // toque»): un marco solo se frena si va a publicidad conocida
                val block = if (request.isForMainFrame) request.url?.host != home && (!follow || request.hasGesture())
                    else isJunk(request.url?.toString() ?: "")
                if (block) note("saltó y no se dejó (${if (request.isForMainFrame) "página" else "marco"}) ${request.url?.host}")
                return block
            }
        }
        try {
            if (withContext(Dispatchers.IO) { Net.blockedNow(home) }) {
                tunnel = WebTunnel.enable()
                note(if (tunnel) "$home bloqueado por el proveedor: por el túnel" else "$home bloqueado por el proveedor y este navegador no deja usar el túnel")
            }
            web.loadUrl(page, mapOf("Referer" to referer))
            ui.postDelayed(tap, 1500)
            stepAt = SystemClock.elapsedRealtime()
            val end = stepAt + TIMEOUT_MS
            val endMax = stepAt + TIMEOUT_MAX_MS
            while (!got.isCompleted && SystemClock.elapsedRealtime().let { it < end || (it < endMax && windowAlive()) } && !a.isDestroyed && !stop() && !refused) {
                val bad = sslHost
                if (bad != null && reloads < 2) {
                    sslHost = null
                    reloads++
                    withContext(Dispatchers.IO) { Net.noteBlocked(bad) }
                    if (!tunnel) tunnel = WebTunnel.enable()
                    if (tunnel) { note("se vuelve a abrir por el túnel ($bad)"); web.loadUrl(page, mapOf("Referer" to referer)) }
                    else note("$bad bloqueado y este navegador no deja usar el túnel")
                }
                delay(100)
            }
            if (got.isCompleted) got.await() else {
                if (!stop() && !refused && SystemClock.elapsedRealtime() - t0 > 8000) {
                    // Cómo quedó la página por dentro (qué muestra, si armó el reproductor): 1 consulta a la propia ventana
                    val probe = CompletableDeferred<String?>()
                    runCatching { web.evaluateJavascript(PROBE_JS) { probe.complete(it) } }.onFailure { probe.complete(null) }
                    val state = withTimeoutOrNull(1_500) { probe.await() }
                    windowReport(a, page, ArrayList(log), state, if (a.isDestroyed) "salió antes" else "no salió en ${(SystemClock.elapsedRealtime() - t0) / 1000} s")
                }
                null
            }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                done.set(true)
                stepAt = 0L
                ui.removeCallbacks(tap)
                web.stopLoading()
                web.webViewClient = WebViewClient()
                root.removeView(box)
                web.destroy()
                WebTunnel.onHost = null
                if (tunnel) runCatching { WebTunnel.disable() }
            }
        }
    }

    // 20-12 (1.9.496): en vez de la foto (en el equipo salía negra: la ventana dibuja con la tarjeta gráfica), lo que la
    // página tiene por dentro: dirección, título, texto a la vista, si armó la app (#root) y sus marcos, si está visible
    private const val PROBE_JS = "(function(){try{var r=document.getElementById('root');return JSON.stringify({u:location.href.slice(0,90)," +
        "t:document.title,v:document.visibilityState,txt:((document.body&&document.body.innerText)||'').replace(/\\s+/g,' ').slice(0,220)," +
        "root:r?r.innerHTML.length:-1,ifr:Array.prototype.slice.call(document.querySelectorAll('iframe'),0,4).map(function(f){return (f.src||'').slice(0,90)})," +
        "w:innerWidth,h:innerHeight,ua:navigator.userAgent.slice(0,70),jq:typeof window.$,sw:!!(navigator.serviceWorker&&navigator.serviceWorker.controller)})}catch(e){return 'error '+e}})()"

    // Sin cookies ni datos de la página que hayan quedado de veces anteriores en el dominio del reproductor (la ventana
    // parte como un navegador recién abierto). Solo esos dominios: lo de Mega y otras páginas no se toca
    private fun freshSession(page: String) = runCatching {
        val host = URL(page).host
        val cm = android.webkit.CookieManager.getInstance()
        for (h in (FILEMOON_SEEN + host).distinct()) {
            val origin = "https://$h"
            cm.getCookie(origin)?.split(';')?.map { it.substringBefore('=').trim() }?.filter { it.isNotEmpty() }?.forEach { name ->
                cm.setCookie(origin, "$name=; Max-Age=0; Path=/")
                cm.setCookie(origin, "$name=; Max-Age=0; Path=/; Domain=.$h")
            }
            android.webkit.WebStorage.getInstance().deleteOrigin(origin)
        }
        cm.flush()
    }
    private val FILEMOON_SEEN = listOf("bysedikamoum.com", "filemoon.sx", "bysewihe.com", "bysekoze.com", "bxpway.org")

    @Volatile private var lastReport = 0L
    /** Cuando la ventana no entrega el video: lo que pasó adentro va al registro (`/v1/diag?list=1` → `stalls`, «ventana»),
     *  como mucho 1 vez cada 10 min por equipo. 1 petición, solo si falla. */
    private fun windowReport(a: Activity, page: String, log: List<String>, state: String?, why: String) {
        val now = SystemClock.elapsedRealtime()
        if (lastReport != 0L && now - lastReport < 600_000) return
        lastReport = now
        val app = a.applicationContext
        val webv = webViewVersion(a)
        Thread({
            runCatching {
                val j = JSONObject().put("k", "ventana").put("t", System.currentTimeMillis()).put("pagina", page.substringAfter("://"))
                    .put("por", why).put("navegador", webv).put("pasos", org.json.JSONArray(log))
                state?.let { j.put("estado", it.take(1500)) }
                runBlocking { dev.tvchile.app.tv.Api.ensureConfig(app) }
                val base = dev.tvchile.app.tv.Api.base().trimEnd('/')
                if (base.isEmpty()) return@runCatching
                val u = "$base/v1/diag?src=pegada&key=" + android.net.Uri.encode(dev.tvchile.app.tv.Api.key()) +
                    "&v=" + android.net.Uri.encode(BuildConfig.VERSION_NAME) + "&msg=" + android.net.Uri.encode("ventana: $why · ${page.substringAfter("://")}")
                val c = URL(u).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("Content-Type", "application/json")
                val body = JSONObject().put("events", org.json.JSONArray().put(j))
                    .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                try { c.responseCode } finally { c.disconnect() }
            }
        }, "ventana-reporte").apply { isDaemon = true }.start()
    }

    private val JUNK_EXT = Regex("\\.(png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf)(\\?|$)")
    private val JUNK_HOSTS = listOf("doubleclick", "googletagmanager", "google-analytics", "googlesyndication", "adservice",
        "cloudflareinsights", "rtmark", "llvpn", "luugy", "fonts.googleapis", "facebook")
    private fun isJunk(url: String): Boolean {
        val u = url.lowercase()
        return JUNK_HOSTS.any { u.contains(it) } || JUNK_EXT.containsMatchIn(u)
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun http(url: String, headers: Map<String, String>): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return try {
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            code to body
        } finally { c.disconnect() }
    }
}
