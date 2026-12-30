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
import java.util.concurrent.atomic.AtomicBoolean

// Resolvedor general para canales cuyo m3u8 CAMBIA de servidor cada tanto (p. ej. teleclasica.com): el canal se guarda
// en /tv con la dirección "page:<url de la página>" y la app encuentra el m3u8 ACTUAL sola al reproducir, así nunca
// hay que editar el canal cuando mueven de servidor.
//
// Cómo (como el respaldo de Mega, pero genérico):
//   1) Camino rápido: baja la página y busca un enlace .m3u8 en el HTML (muchos sitios lo dejan a la vista).
//   2) Si no aparece (lo mete un reproductor por JavaScript o un iframe de otro dominio): abre la página en una
//      ventana web escondida y atrapa el primer .m3u8 que pida.
// Luego ExoPlayer reproduce ese m3u8. El último que sirvió se guarda en el equipo SIN vencimiento (1.9.93, pedido del
// usuario: estos m3u8 duran meses) y se usa al instante; solo si deja de reproducir se busca uno nuevo (fresh).
//
// Consumo (REGLA 1): 0 en el Worker (no puede resolverlo: cambia, puede ser http o con certificado propio). En el
// equipo, 1 (o 2) peticiones por enlace nuevo; 0 mientras se reusa.
object LiveResolve {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Safari/537.36"
    private const val TIMEOUT_MS = 30_000L
    private const val REUSE_MS = 60 * 60_000L
    // Acepta también las direcciones escritas dentro de JSON/JS con las barras escapadas ("https:\/\/host\/a.m3u8"),
    // como las deja Playerjs (diferencia.cl, 09-11): antes la barra invertida cortaba la dirección y no se encontraba nada
    private val M3U8_RE = Regex("https?:\\\\?/\\\\?/(?:[^\"'\\s<>()\\\\]|\\\\/)+\\.m3u8(?:[^\"'\\s<>()\\\\]|\\\\/)*", RegexOption.IGNORE_CASE)

    private class Hit(val url: String, val at: Long)
    private val cache = HashMap<String, Hit>()
    private val inflight = HashMap<String, Deferred<String?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun isPage(url: String?) = url != null && url.startsWith("page:", ignoreCase = true)
    fun pageOf(url: String) = url.substring(url.indexOf(':') + 1).trim()

    @Synchronized fun forget(page: String) { cache.remove(page) }

    @Synchronized private fun cached(page: String): String? {
        val h = cache[page] ?: return null
        return if (SystemClock.elapsedRealtime() - h.at < REUSE_MS) h.url else { cache.remove(page); null }
    }

    @Synchronized private fun keep(page: String, url: String) { cache[page] = Hit(url, SystemClock.elapsedRealtime()) }

    // Si ya hay un m3u8 conocido (en memoria, en el equipo o el guardado en el servidor), no se saca nada por
    // adelantado: abrir la ventana escondida en cada arranque o al pasar por el canal hacía lenta la app
    // 05-12: de fondo solo por el camino rápido (HTML): la ventana escondida congelaba la pantalla al volver a En vivo
    // (reportes de trabas: 0,7 s en el TV box). Queda para cuando de verdad se va a ver el canal (`resolve`)
    fun prefetch(a: Activity, page: String) {
        if (cached(page) != null || diskGood(a, page) != null) return
        start(a, page, web = false)
    }

    // m3u8 que ya se sabe que sirve (el guardado en el servidor para todos): queda en memoria y en el equipo
    fun remember(c: Context, page: String, url: String) {
        if (cached(page) == url) return
        keep(page, url)
        if (diskGood(c, page) != url) persist(c, page, url)
    }

    // Solo el camino rápido (HTML + iframes), sin abrir la ventana escondida: para refrescar por detrás sin pesar
    suspend fun resolveHttpOnly(page: String): String? = withContext(Dispatchers.IO) { runCatching { fromHtml(page) }.getOrNull() }

    // El m3u8 actual del canal, o null si no se pudo.
    suspend fun resolve(a: Activity, page: String, fresh: Boolean = false): String? {
        if (fresh) {
            forget(page)
        } else {
            cached(page)?.let { return it }
            diskGood(a, page)?.let { keep(page, it); return it }
        }
        return start(a, page).await()
    }

    private fun start(a: Activity, page: String, web: Boolean = true): Deferred<String?> {
        val http = startHttp(a, page)
        return if (!web) http else scope.async { http.await() ?: startWeb(a, page).await() }
    }

    @Synchronized private fun startHttp(a: Activity, page: String): Deferred<String?> {
        inflight[page]?.takeIf { it.isActive }?.let { return it }
        val d = scope.async {
            val u = withContext(Dispatchers.IO) { runCatching { fromHtml(page) }.getOrNull() }
            if (u != null) { keep(page, u); persist(a, page, u) }
            synchronized(this@LiveResolve) { inflight.remove(page) }
            u
        }
        inflight[page] = d
        return d
    }

    private val webInflight = HashMap<String, Deferred<String?>>()
    @Synchronized private fun startWeb(a: Activity, page: String): Deferred<String?> {
        webInflight[page]?.takeIf { it.isActive }?.let { return it }
        val d = scope.async {
            val u = runCatching { capture(a, page) }.getOrNull()
            if (u != null) { keep(page, u); persist(a, page, u) }
            synchronized(this@LiveResolve) { webInflight.remove(page) }
            u
        }
        webInflight[page] = d
        return d
    }

    private val IFRAME_RE = Regex("<iframe[^>]*\\ssrc=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)

    // Referer que se manda al reproducir (muchos CDN de estos canales exigen el Referer de la página que lo embebe)
    fun referer(page: String) = runCatching { URL(page).let { "${it.protocol}://${it.host}/" } }.getOrNull() ?: page
    fun headers(page: String) = mapOf("Referer" to referer(page))

    // 1) Camino rápido: buscar el m3u8 en el HTML y, si no está, seguir hasta 2 iframes (reproductores embebidos)
    private fun fromHtml(page: String): String? = dig(page, page, 0)

    private fun dig(url: String, referer: String, depth: Int): String? {
        val html = httpGet(url, referer) ?: return null
        // 09-12 (TV+, rudo.video): la página puede traer un m3u8 de adorno que viene vacío (rudo.m3u8) antes del de
        // verdad; se prueba cada uno y gana el primero que de verdad es una lista (#EXTM3U)
        for (m in findAllM3u8(html)) if (isPlaylist(m, url)) return m
        if (depth >= 2) return null
        // seguir los iframes (reproductores): el primero que dé un m3u8 gana
        for (mt in IFRAME_RE.findAll(html).take(3)) {
            val src = mt.groupValues[1].replace("&amp;", "&")
            val abs = absUrl(url, src) ?: continue
            if (abs == url) continue
            dig(abs, url, depth + 1)?.let { return it }
        }
        return null
    }

    internal fun findM3u8(s: String): String? = findAllM3u8(s).firstOrNull()

    // Todos los m3u8 distintos de la página, en orden (como mucho 4)
    internal fun findAllM3u8(s: String): List<String> =
        M3U8_RE.findAll(s).map { it.value.replace("\\/", "/").replace("&amp;", "&") }.distinct().take(4).toList()

    // ¿Responde una lista HLS de verdad? Lee solo el comienzo (unos bytes)
    internal fun isPlaylist(url: String, referer: String?): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000; readTimeout = 6000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                if (referer != null) setRequestProperty("Referer", referer)
            }
            if (conn.responseCode / 100 != 2) return false
            val buf = ByteArray(64)
            var n = 0
            conn.inputStream.use { inp -> while (n < buf.size) { val r = inp.read(buf, n, buf.size - n); if (r <= 0) break; n += r } }
            String(buf, 0, n, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t').startsWith("#EXTM3U")
        } catch (_: Exception) { false } finally { conn?.disconnect() }
    }

    private fun absUrl(base: String, src: String): String? = runCatching {
        when {
            src.startsWith("http", true) -> src
            src.startsWith("//") -> URL(base).protocol + ":" + src
            else -> URL(URL(base), src).toString()
        }
    }.getOrNull()

    private fun httpGet(url: String, referer: String? = null): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 9000; readTimeout = 9000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html,*/*")
                if (referer != null) setRequestProperty("Referer", referer)
            }
            if (conn.responseCode / 100 != 2) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    // 2) Respaldo: ventana web escondida que carga la página y atrapa el primer .m3u8
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun capture(a: Activity, page: String): String? = withContext(Dispatchers.Main) {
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
                    "(function(){try{['#onetrust-accept-btn-handler','#accept-recommended-btn-handler','.cookie-accept','.jw-icon-display','.vjs-big-play-button','button[aria-label*=\"lay\"]'].forEach(function(s){var b=document.querySelector(s);if(b){try{b.click();}catch(e){}}});document.querySelectorAll('video').forEach(function(v){try{v.muted=true;if(v.paused)v.play();}catch(e){}});}catch(e){}})();",
                    null
                )
                ui.postDelayed(this, 700)
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                if (u.contains(".m3u8", true)) {
                    // se llama en un hilo de fondo: se puede comprobar aquí que no sea uno de adorno (vacío)
                    if (!done.get() && !isPlaylist(u, page)) return empty()
                    if (done.compareAndSet(false, true)) got.complete(u)
                    return empty()
                }
                if (done.get() || isJunk(u)) return empty()
                return null
            }
        }
        try {
            web.loadUrl(page)
            // Muchos reproductores (Playerjs, JW, video.js) no piden el m3u8 hasta tocar Reproducir: se lo aprieta
            ui.postDelayed(push, 1500)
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

    private val JUNK_EXT = Regex("\\.(png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf|css)(\\?|$)")
    private fun isJunk(url: String): Boolean {
        val u = url.lowercase()
        if (u.contains("doubleclick") || u.contains("googletagmanager") || u.contains("google-analytics") ||
            u.contains("googlesyndication") || u.contains("adservice") || u.contains("facebook") ||
            u.contains("scorecardresearch") || u.contains("hotjar") || u.contains("amplitude")
        ) return true
        return JUNK_EXT.containsMatchIn(u)
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun prefs(c: Context) = c.getSharedPreferences("liveresolve", Context.MODE_PRIVATE)
    private fun persist(c: Context, page: String, url: String) {
        runCatching { prefs(c).edit().putString("u_$page", url).putLong("t_$page", System.currentTimeMillis()).apply() }
    }
    // El m3u8 conocido del canal (el último que sirvió en este equipo), o null
    fun known(c: Context, page: String): String? = cached(page) ?: diskGood(c, page)

    // El último m3u8 que sirvió, sin vencimiento: si dejó de servir, el reproductor falla y se pide uno nuevo (fresh)
    private fun diskGood(c: Context, page: String): String? = prefs(c).getString("u_$page", null)
}
