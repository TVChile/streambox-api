package dev.tvchile.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

// Resolvedor de los canales de Mega (Mediastream, acceso cerrado + solo Chile). El canal se guarda en /tv con una
// dirección especial "mega:<id de la transmisión>" (Mega 2: mega:631a1d95d3d77c082535e614): el Worker no puede sacar
// el enlace (está fuera de Chile y el token va atado a la IP del que mira), así que lo saca el equipo al tocar
// Reproducir, con la IP de la casa, como Nuve+/NetMirror.
//
// CAMINO RÁPIDO (1.9.63, el usuario lo quiere instantáneo): se copia lo que hace por dentro el reproductor de mega.cl
// (player-5.0.1.min.js, `PlayerMega._getAccessToken`), SIN abrir ninguna ventana de video:
//   1) se baja la página de la señal y se saca su `serverKey` (viene escrito en el HTML, con marca de tiempo; es de
//      un solo uso, por eso se saca fresco cada vez);
//   2) un GET a https://api-sitios.megamedia.cl/api/v1/mdstrm?id&ua&type=live&process=access_token&key=<serverKey> devuelve el
//      `access_token` (este servicio lo da aunque se pida desde fuera de Chile);
//   3) se arma el m3u8 https://mdstrm.com/live-stream-playlist/<id>.m3u8?...&access_token=<token>.
// ExoPlayer lo reproduce con Referer https://mdstrm.com/ y agente de escritorio. El bloqueo de país lo aplica el CDN
// del video al pedir la lista/segmentos, así que esto solo reproduce desde Chile (en casa). Son 2 peticiones chicas:
// casi instantáneo. El enlace se reusa 1 h; si el token vence (en vivo), ExoPlayer falla y se pide otro al instante.
//
// MÁS RÁPIDO (1.9.112, pedido del usuario: «que Mega 2 cargue lo más rápido posible»):
//   - La `serverKey` NO es de un solo uso (comprobado el 08-11: la misma sirvió varias veces y la página viene de un
//     caché de mega.cl): se guarda en el equipo y se va directo a la API del token (se ahorra bajar la página, ~1 s).
//     Si la API la rechaza, se baja la página y se saca una nueva (una vez).
//   - Mientras se pide el token, se abre por adelantado la conexión con mdstrm.com (el reproductor la reusa: sin
//     esperar el saludo TLS al empezar).
//   - Enlace guardado (en memoria o en el equipo) de menos de 2 min: se usa sin más. Más viejo (hasta 6 h): se prueba
//     (1 petición chica a la lista) A LA VEZ que se saca uno nuevo; gana el primero que sirva, y el nuevo queda listo de
//     fondo: si el viejo vence a mitad, el reproductor lo toma al instante (1.9.113).
//   - Al marcar Mega en la guía, si el enlace tiene más de 2 min se saca otro de fondo (al apretar OK está fresco).
// 02-01-2027 (AL INSTANTE, reemplaza lo de «2 min» de arriba): el enlace de TODOS los canales de Mega se tiene siempre al
// día (`prefetchAll`, se renueva a los 40 min) y se usa sin probarlo (ver `usable`); su lista principal queda lista
// junto con él (LiveMaster) y el comienzo del video lo deja en memoria la precarga (LiveHead).
// RESPALDO: si el camino rápido falla (Mega cambió el serverKey, la API o los parámetros del m3u8), se cae a la
// ventana web escondida que carga la página entera de mega.cl y atrapa el m3u8 (lo validado en la 1.9.59).
//
// Consumo (REGLA 1): 0 en el Worker. Por enlace nuevo, 1 petición a la API (2 si hay que bajar la página por una
// serverKey nueva) + 1 chica para abrir la conexión con mdstrm.com; al abrir la app con un enlace de < 6 h, 1 más para
// probarlo. 0 mientras se reusa. No usa cuentas ni reproducciones.
object Mega {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Safari/537.36"
    const val REFERER = "https://mdstrm.com/"
    private const val TIMEOUT_MS = 35_000L
    // 02-01-2027 (el usuario: «que carguen prácticamente instantáneo»). MEDIDO con Meganoticias: el permiso (access_token)
    // vence entre los 8 y los 17 min (después mdstrm.com responde 401), pero la sesión de video que entregó su lista
    // principal sigue sirviendo. Así que un enlace vale solo si tiene menos de 5 min o si su lista principal está guardada
    // (LiveMaster): con ella el reproductor nunca vuelve a mostrar el permiso. Así se usa hasta 1 h sin probar ni esperar nada
    // (`instant`); si igual falla, el reproductor lo dice al tiro (failFast) y se saca otro. Se renueva de fondo a los 40 min
    private const val REUSE_MS = 60 * 60_000L
    private const val TOKEN_MS = 5 * 60_000L
    private const val REFRESH_MS = 40 * 60_000L
    private const val PROBE_MS = 23 * 60 * 60_000L // más viejo: se prueba (su sesión, si está guardada) a la vez que se saca otro
    private fun usable(url: String, age: Long) = age < TOKEN_MS || age < REUSE_MS && dev.tvchile.app.tv.LiveMaster.text(url) != null
    private const val KEY_MS = 20 * 60_000L // serverKey: se usa hasta 20 min de edad (comprobado ≥ 23 min el 08-11; si la API la rechaza, otra)

    private val PAGES = mapOf(
        "631a1d95d3d77c082535e614" to "https://www.mega.cl/senal-en-vivo/senal-mega-2/",
        "53d2c1a32640614e62a0e000" to "https://www.mega.cl/senal-en-vivo/",
        // Meganoticias y Megatiempo (1.9.176, pedido del usuario 16-11: Claro no funciona con Starlink): misma
        // empresa y mismo sistema de llave, cada una con su página
        "561430ae330428c223687e1e" to "https://www.meganoticias.cl/senal-en-vivo/meganoticias",
        "56f97fc0b9bb39786b04a3b0" to "https://www.meganoticias.cl/senal-en-vivo/megatiempo",
    )
    private const val DEFAULT_PAGE = "https://www.mega.cl/senal-en-vivo/"
    private val KEY_RE = Regex("serverKey\\s*:\\s*'([^']*)'")

    private class Hit(val url: String, val at: Long)
    private val cache = HashMap<String, Hit>()
    private val inflight = HashMap<String, Deferred<String?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun isMega(url: String?) = url != null && url.startsWith("mega:", ignoreCase = true)
    fun idOf(url: String) = url.substringAfter(':').trim()
    fun headers() = mapOf("Referer" to REFERER)

    fun warm(ctx: Context) {} // ya no hace falta despertar la ventana web (el camino normal es por HTTP)

    @Synchronized fun forget(id: String) { cache.remove(id) }

    @Synchronized private fun cached(id: String): String? {
        val h = cache[id] ?: return null
        return if (usable(h.url, SystemClock.elapsedRealtime() - h.at)) h.url else { cache.remove(id); null }
    }

    @Synchronized private fun keep(id: String, url: String, age: Long = 0L) {
        // No pisar un enlace más nuevo con uno viejo
        val cur = cache[id]
        val at = SystemClock.elapsedRealtime() - age
        if (cur != null && cur.at > at && cur.url != url) return
        cache[id] = Hit(url, at)
    }

    // Saca el enlace en segundo plano (al abrir En vivo y cuando el canal de Mega queda marcado en la guía). Si ya hay
    // uno de hace menos de 2 min no hace nada; si es más viejo, saca uno nuevo (así al apretar OK está fresco).
    // 05-12 (el usuario: «sigue habiendo mucho cuello de botella al inicio»): de fondo SOLO por el camino rápido (HTTP).
    // Los reportes de trabas mostraban la ventana web escondida (respaldo) abriéndose sola ~1–7 s después de abrir la app:
    // encender el motor de Chrome congela la pantalla 0,3–1,2 s en un celular (más en un TV box) y después la página
    // entera de mega.cl corre de fondo hasta 35 s. La ventana queda solo para cuando de verdad se va a ver Mega
    // (`resolve`), y ahí con la pantalla de carga delante
    fun prefetch(a: Activity, id: String) {
        val h = synchronized(this) { cache[id] }
        val age = h?.let { SystemClock.elapsedRealtime() - it.at } ?: diskOld(a, id)?.second ?: Long.MAX_VALUE
        val u = h?.url ?: diskOld(a, id)?.first
        if (u != null && age < REFRESH_MS && usable(u, age)) {
            // El enlace está al día: que también esté su lista principal (LiveHead)
            if (h == null) keep(id, u, age)
            if (dev.tvchile.app.tv.LiveMaster.text(u) == null) scope.async(Dispatchers.IO) { prime(u) }
            return
        }
        startHttp(a, id, bg = true)
    }

    /** Todos los canales de Mega de la lista, de a uno (al abrir En vivo y cada minuto: solo hace algo si uno falta o está por vencer). */
    fun prefetchAll(a: Activity, ids: List<String>) {
        if (allJob?.isActive == true || ids.isEmpty()) return
        allJob = scope.async {
            for (id in ids.distinct()) {
                if (a.isFinishing || a.isDestroyed) return@async
                // Si no se pudo sacar, no se insiste cada minuto: 10 min de descanso
                if ((failedAt[id] ?: 0L).let { it > 0 && SystemClock.elapsedRealtime() - it < 10 * 60_000L }) continue
                prefetch(a, id)
                synchronized(this@Mega) { inflight[id] }?.let { d -> if (d.await() == null) failedAt[id] = SystemClock.elapsedRealtime() else failedAt.remove(id) }
            }
        }
    }
    private var allJob: Deferred<Unit>? = null
    private val failedAt = HashMap<String, Long>()

    /** El enlace listo para usar YA (de menos de 1 h, en memoria o en el equipo), o null. No pide nada a internet. */
    fun instant(c: Context, id: String): String? {
        dev.tvchile.app.tv.LiveMaster.init(c)
        val m = synchronized(this) { cache[id] }
        val (u, age) = (if (m != null) m.url to SystemClock.elapsedRealtime() - m.at else diskOld(c, id)) ?: return null
        if (!usable(u, age)) return null
        if (m == null) keep(id, u, age)
        return u
    }
    /** El reproductor abrió con [url]: si falla, no se le vuelve a entregar ese (ver `resolve`). */
    fun used(id: String, url: String) { synchronized(this) { given[id] = url } }

    // La lista principal del enlace, lista de antemano: dice qué calidades hay y ya trae la dirección del servidor de video
    private fun prime(u: String) {
        runCatching {
            val g = dev.tvchile.app.tv.LivePreheat.fetch(u, UA, headers())
            dev.tvchile.app.tv.LiveMaster.store(u, String(g.bytes), g.final)
        }
    }

    // Último enlace entregado al reproductor por canal: si falla (fresh), no se vuelve a entregar ese
    private val given = HashMap<String, String>()
    private val bad = java.util.concurrent.ConcurrentHashMap<String, String>()

    // El m3u8 con token de la transmisión, o null si no se pudo (sin internet, Mega cambió todo…).
    suspend fun resolve(a: Activity, id: String, fresh: Boolean = false): String? {
        val u = resolve0(a, id, fresh)
        synchronized(this) { if (u != null) given[id] = u }
        return u
    }

    private suspend fun resolve0(a: Activity, id: String, fresh: Boolean): String? {
        if (fresh) {
            // El que falló fue el último entregado. Si ya hay otro más nuevo (sacado de fondo mientras se usaba el
            // viejo, ver abajo), se usa ESE al instante; si se está sacando, se espera; si no, se saca uno nuevo
            synchronized(this) {
                val h = cache[id]
                if (h != null && h.url != given[id]) return h.url
                given[id]?.let { bad[id] = it } // el que falló no se vuelve a usar sin probar, aunque quede guardado en el equipo
                cache.remove(id)
            }
            return start(a, id).await()
        }
        // Enlace en memoria o en el equipo
        val memHit = synchronized(this) { cache[id] }
        val memAge = memHit?.let { SystemClock.elapsedRealtime() - it.at }
        val (old, age) = when {
            memHit != null && usable(memHit.url, memAge!!) -> memHit.url to memAge
            else -> diskOld(a, id) ?: (null to Long.MAX_VALUE)
        }
        if (old == null) return start(a, id).await()
        // Todavía vale: se usa ya, sin probar nada
        if (usable(old, age)) { keep(id, old, age); return old }
        // Más viejo: se prueba (1 petición chica a la lista) A LA VEZ que se saca uno nuevo; gana el primero que
        // sirva. Si gana el viejo, el nuevo igual termina de fondo y queda listo por si el viejo vence a mitad.
        // 05-12: el nuevo de fondo, solo por HTTP: si el viejo sirve, no se abre la ventana web por las dudas
        val fresh0 = startHttp(a, id)
        val probe = scope.async(Dispatchers.IO) { if (probeOk(old)) old else null }
        while (true) {
            if (probe.isCompleted) probe.await()?.let {
                if (cached(id) == null) keep(id, it, age)
                scope.async(Dispatchers.IO) { fresh0.await()?.let { n -> if (n != old) prime(n) } } // el nuevo, también con su lista
                return it
            }
            if (fresh0.isCompleted) {
                fresh0.await()?.let { return it }
                // el nuevo falló: queda el viejo si sirve; si tampoco, la ventana web
                return probe.await()?.also { keep(id, it, age) } ?: startWeb(a, id).await()
            }
            delay(20)
        }
    }

    // ¿La lista maestra con ese token responde? (1 petición chica a mdstrm.com; además deja abierta la conexión que
    // después reusa el reproductor). Tope 2,5 s: si tarda, gana el enlace nuevo.
    private fun probeOk(url: String): Boolean {
        // 02-01-2027: por las conexiones de En vivo (las que usa el reproductor) y la lista que llega se le deja lista
        return try {
            // Con su lista principal guardada se prueba la sesión (la lista de la calidad de partida): el permiso ya venció
            val m = dev.tvchile.app.tv.LiveMaster
            m.text(url)?.let { t ->
                val v = dev.tvchile.app.tv.LiveHead.startVariant(t, m.bps(), m.light()) ?: return@let
                val l = dev.tvchile.app.tv.LivePreheat.fetch(v.uri, UA, headers())
                return dev.tvchile.app.tv.LiveHead.putList(v.uri, String(l.bytes), l.final) != null
            }
            val g = dev.tvchile.app.tv.LivePreheat.fetch(url, UA, headers())
            String(g.bytes).let { t -> t.startsWith("#EXTM3U").also { if (it) dev.tvchile.app.tv.LiveMaster.store(url, t, g.final) } }
        } catch (_: Exception) { false }
    }

    // Abre la conexión con mdstrm.com por adelantado (el reproductor la reusa del mismo pool del sistema: se ahorra el
    // saludo TLS). Sin token responde un error corto; no se usa la respuesta.
    private fun preconnect(id: String) {
        // 02-01-2027: por Net.liveClient. Desde la 1.9.400 En vivo tiene sus propias conexiones y la que se abría aquí (por las
        // de la app) no le servía al reproductor
        runCatching {
            Net.liveClient.newCall(okhttp3.Request.Builder().url("https://mdstrm.com/live-stream-playlist/$id.m3u8")
                .header("User-Agent", UA).header("Referer", REFERER).build()).execute().use { it.body()?.bytes() } // leída entera: vuelve al pool
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("mega", Context.MODE_PRIVATE)
    private fun persist(c: Context, id: String, url: String) {
        runCatching { prefs(c).edit().putString("u_$id", url).putLong("t_$id", System.currentTimeMillis()).apply() }
    }
    private fun diskOld(c: Context, id: String): Pair<String, Long>? {
        val p = prefs(c)
        val u = p.getString("u_$id", null)?.takeIf { it != bad[id] } ?: return null
        val age = System.currentTimeMillis() - p.getLong("t_$id", 0L)
        return if (age in 0 until PROBE_MS) u to age else null
    }
    @Volatile private var appCtx: Context? = null
    private fun savedKey(id: String): String? {
        val p = appCtx?.let { prefs(it) } ?: return null
        val k = p.getString("k_$id", null) ?: return null
        // La llave termina en la hora en que mega.cl la creó (segundos): su edad real (la página viene de un caché,
        // puede llegar ya con minutos). Si no se puede leer, la hora en que se guardó
        val born = Regex("(\\d{10})$").find(k)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: p.getLong("kt_$id", 0L)
        return if (System.currentTimeMillis() - born < KEY_MS) k else null
    }
    private fun saveKey(id: String, key: String?) {
        val p = appCtx?.let { prefs(it) } ?: return
        runCatching {
            if (key == null) p.edit().remove("k_$id").remove("kt_$id").apply()
            else p.edit().putString("k_$id", key).putLong("kt_$id", System.currentTimeMillis()).apply()
        }
    }

    // Para ver el canal: el camino rápido y, si falla, la ventana web (respaldo)
    private fun start(a: Activity, id: String): Deferred<String?> {
        val http = startHttp(a, id)
        return scope.async { http.await() ?: startWeb(a, id).await() }
    }

    // 1) Camino rápido por HTTP (casi instantáneo, en otro hilo: no toca la pantalla)
    @Synchronized private fun startHttp(a: Activity, id: String, bg: Boolean = false): Deferred<String?> {
        inflight[id]?.takeIf { it.isActive }?.let { return it }
        appCtx = a.applicationContext
        val d = scope.async {
            val u = withContext(Dispatchers.IO) { runCatching { resolveHttp(id) }.getOrNull() }
            if (u != null) {
                // De fondo, el enlace nuevo reemplaza al de antes recién con su lista principal lista: nunca hay un rato con
                // el enlace nuevo «en frío». Para verlo ya, se entrega al tiro (la lista la pide el reproductor)
                if (bg) withContext(Dispatchers.IO) { prime(u) }
                keep(id, u); persist(a, id, u)
            }
            synchronized(this@Mega) { inflight.remove(id) }
            u
        }
        inflight[id] = d
        return d
    }

    // 2) Ventana web escondida (una a la vez por canal)
    private val webInflight = HashMap<String, Deferred<String?>>()
    @Synchronized private fun startWeb(a: Activity, id: String): Deferred<String?> {
        webInflight[id]?.takeIf { it.isActive }?.let { return it }
        val d = scope.async {
            val u = runCatching { capture(a, id) }.getOrNull()
            if (u != null) { keep(id, u); persist(a, id, u) }
            synchronized(this@Mega) { webInflight.remove(id) }
            u
        }
        webInflight[id] = d
        return d
    }

    // --------- Camino rápido: como el reproductor de mega.cl, pero sin abrir video ---------
    private fun resolveHttp(id: String): String? {
        // Conexión con mdstrm.com abriéndose mientras se pide el token (hilo aparte, no se espera)
        BgThread { preconnect(id) }.start()
        // 1.º con la serverKey guardada (sin bajar la página); si no hay o la API la rechaza, una fresca de la página
        var token = savedKey(id)?.let { tokenFor(id, it) }
        if (token == null) {
            val key = fetchServerKey(PAGES[id] ?: DEFAULT_PAGE)?.takeIf { it.isNotBlank() } ?: run { saveKey(id, null); httpFailed("llave"); return null }
            token = tokenFor(id, key)
            saveKey(id, if (token != null) key else null)
            if (token == null) { httpFailed("token"); return null }
        }
        // m3u8 maestro con el token (los mismos parámetros fijos que manda el reproductor de Mega). El CDN comprueba
        // el país aquí: desde Chile responde la lista; desde fuera, 403 GEO (ahí ExoPlayer falla y se avisa)
        return "https://mdstrm.com/live-stream-playlist/$id.m3u8?an=site-mega&at=web-app&av=v7.1.8" +
            "&ref=${enc("https://www.mega.cl/")}&without_cookies=false&dnt=true&access_token=${enc(token)}"
    }

    // 05-12: por qué falló el camino rápido (va al reporte de tiempos, una vez por apertura): si falla siempre, la app
    // termina usando la ventana web, que es lo pesado
    private val httpFailNoted = AtomicBoolean(false)
    private fun httpFailed(paso: String) {
        if (!httpFailNoted.compareAndSet(false, true)) return
        val c = appCtx ?: return
        runCatching { TimingReport.add(c, "mega-http", JSONObject().put("paso", paso)) }
    }

    // access_token de la API de mega.cl con esa serverKey, o null si la rechaza
    private fun tokenFor(id: String, key: String): String? {
        for (base in TOKEN_APIS) {
            val res = httpGet("$base?id=${enc(id)}&ua=${enc(UA)}&type=live&process=access_token&key=${enc(key)}",
                mapOf("Referer" to "https://www.mega.cl/", "Origin" to "https://www.mega.cl")) ?: continue
            runCatching { JSONObject(res).optString("access_token") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }
    // 26-12: Mega se cambió a api-sitios.megamedia.cl (lo dice su reproductor, player-5.0.4); la de antes (api.mega.cl)
    // responde 404 y los canales de Mega caían siempre a la ventana web escondida, lenta y pesada. Queda de respaldo
    private val TOKEN_APIS = listOf("https://api-sitios.megamedia.cl/api/v1/mdstrm", "https://api.mega.cl/api/v1/mdstrm")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // Baja la página de la señal pero CORTA apenas encuentra el serverKey (está a mitad del HTML): así no baja la otra
    // mitad. HttpURLConnection pide y descomprime gzip solo (no ponemos Accept-Encoding a mano)
    private fun fetchServerKey(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000; readTimeout = 12000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html,*/*")
                setRequestProperty("Referer", "https://www.mega.cl/")
            }
            if (conn.responseCode / 100 != 2) return null
            conn.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) KEY_RE.find(line)?.let { return it.groupValues[1] }
            }
            null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun httpGet(url: String, headers: Map<String, String>): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 12000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "*/*")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            if (conn.responseCode / 100 != 2) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    // --------- Respaldo: ventana web escondida que carga la página entera y atrapa el m3u8 ---------
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun capture(a: Activity, id: String): String? = withContext(Dispatchers.Main) {
        if (a.isFinishing || a.isDestroyed) return@withContext null
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return@withContext null
        val got = CompletableDeferred<String>()
        val done = AtomicBoolean(false)
        val ui = Handler(Looper.getMainLooper())

        val box = FrameLayout(a).apply { isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        val web = WebView(a).apply { isFocusable = false; isFocusableInTouchMode = false }
        QuietWeb.mute(web) // nunca suena
        box.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        box.addView(View(a).apply { setBackgroundColor(Color.BLACK) },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(box, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = UA
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadsImagesAutomatically = false
            blockNetworkImage = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        val push = object : Runnable {
            override fun run() {
                if (done.get()) return
                web.evaluateJavascript(
                    "(function(){try{['#onetrust-accept-btn-handler','#accept-recommended-btn-handler','.cookie-accept','#didomi-notice-agree-button'].forEach(function(s){var b=document.querySelector(s);if(b){try{b.click();}catch(e){}}});document.querySelectorAll('video').forEach(function(v){try{v.muted=true;if(v.paused)v.play();}catch(e){}});}catch(e){}})();",
                    null
                )
                ui.postDelayed(this, 700)
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                // Solo la señal pedida (1.9.176): antes aceptaba cualquier live-stream-playlist y, en una página con
                // varias señales, podía quedarse con otra (p. ej. Mega en vez de Meganoticias)
                if (u.contains(".m3u8") && u.contains(id)) {
                    if (done.compareAndSet(false, true)) got.complete(u)
                    return empty()
                }
                if (done.get() || isJunk(u)) return empty()
                return null
            }
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                ui.removeCallbacks(push); ui.postDelayed(push, 700)
            }
        }
        try {
            web.loadUrl(PAGES[id] ?: DEFAULT_PAGE)
            val end = SystemClock.elapsedRealtime() + TIMEOUT_MS
            while (!got.isCompleted && SystemClock.elapsedRealtime() < end && !a.isDestroyed) delay(100)
            if (got.isCompleted) got.await() else null
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                done.set(true)
                ui.removeCallbacks(push)
                web.stopLoading()
                web.webViewClient = WebViewClient()
                root.removeView(box)
                web.destroy()
            }
        }
    }

    private val JUNK_EXT = Regex("\\.(png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf)(\\?|$)")
    private fun isJunk(url: String): Boolean {
        val u = url.lowercase()
        if (u.contains("doubleclick") || u.contains("googletagmanager") || u.contains("google-analytics") ||
            u.contains("googlesyndication") || u.contains("adservice") || u.contains("track.mdstrm") ||
            u.contains("facebook") || u.contains("scorecardresearch") || u.contains("chartbeat") ||
            u.contains("hotjar") || u.contains("amplitude") || u.contains("segment.io")
        ) return true
        return JUNK_EXT.containsMatchIn(u)
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}
