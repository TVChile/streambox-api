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
//   2) un GET a https://api.mega.cl/api/v1/mdstrm?id&ua&type=live&process=access_token&key=<serverKey> devuelve el
//      `access_token` (este servicio lo da aunque se pida desde fuera de Chile);
//   3) se arma el m3u8 https://mdstrm.com/live-stream-playlist/<id>.m3u8?...&access_token=<token>.
// ExoPlayer lo reproduce con Referer https://mdstrm.com/ y agente de escritorio. El bloqueo de país lo aplica el CDN
// del video al pedir la lista/segmentos, así que esto solo reproduce desde Chile (en casa). Son 2 peticiones chicas:
// casi instantáneo. El enlace se reusa 1 h; si el token vence (en vivo), ExoPlayer falla y se pide otro al instante.
//
// RESPALDO: si el camino rápido falla (Mega cambió el serverKey, la API o los parámetros del m3u8), se cae a la
// ventana web escondida que carga la página entera de mega.cl y atrapa el m3u8 (lo validado en la 1.9.59).
//
// Consumo (REGLA 1): 0 en el Worker. Por enlace nuevo, 2 peticiones chicas (la página ~130 KB y la API); 0 mientras
// se reusa. No usa cuentas ni reproducciones.
object Mega {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Safari/537.36"
    const val REFERER = "https://mdstrm.com/"
    private const val TIMEOUT_MS = 35_000L
    private const val REUSE_MS = 60 * 60_000L
    private const val DISK_MS = 90_000L // reabrir la app en menos de 1,5 min reusa el último enlace de Mega al instante

    private val PAGES = mapOf(
        "631a1d95d3d77c082535e614" to "https://www.mega.cl/senal-en-vivo/senal-mega-2/",
        "53d2c1a32640614e62a0e000" to "https://www.mega.cl/senal-en-vivo/",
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
        return if (SystemClock.elapsedRealtime() - h.at < REUSE_MS) h.url else { cache.remove(id); null }
    }

    @Synchronized private fun keep(id: String, url: String) { cache[id] = Hit(url, SystemClock.elapsedRealtime()) }

    // Saca el enlace en segundo plano (la guía, cuando el canal de Mega queda marcado). No hace nada si ya está.
    fun prefetch(a: Activity, id: String) {
        if (cached(id) != null) return
        start(a, id)
    }

    // El m3u8 con token de la transmisión, o null si no se pudo (sin internet, Mega cambió todo…).
    suspend fun resolve(a: Activity, id: String, fresh: Boolean = false): String? {
        if (fresh) {
            forget(id)
        } else {
            cached(id)?.let { return it }
            // "Primera vez" de la sesión: si quedó un enlace guardado en el equipo y es reciente, se usa YA (reabrir la
            // app es instantáneo). Si el token ya venció, ExoPlayer falla y se saca uno fresco solo (megaRetry)
            diskGood(a, id)?.let { keep(id, it); return it }
        }
        return start(a, id).await()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("mega", Context.MODE_PRIVATE)
    private fun persist(c: Context, id: String, url: String) {
        runCatching { prefs(c).edit().putString("u_$id", url).putLong("t_$id", System.currentTimeMillis()).apply() }
    }
    private fun diskGood(c: Context, id: String): String? {
        val p = prefs(c)
        val u = p.getString("u_$id", null) ?: return null
        return if (System.currentTimeMillis() - p.getLong("t_$id", 0L) < DISK_MS) u else null
    }

    @Synchronized private fun start(a: Activity, id: String): Deferred<String?> {
        inflight[id]?.takeIf { it.isActive }?.let { return it }
        val d = scope.async {
            // 1) Camino rápido por HTTP (casi instantáneo). 2) Si falla, la ventana web (respaldo)
            val u = withContext(Dispatchers.IO) { runCatching { resolveHttp(id) }.getOrNull() }
                ?: runCatching { capture(a, id) }.getOrNull()
            if (u != null) { keep(id, u); persist(a, id, u) }
            synchronized(this@Mega) { inflight.remove(id) }
            u
        }
        inflight[id] = d
        return d
    }

    // --------- Camino rápido: como el reproductor de mega.cl, pero sin abrir video ---------
    private fun resolveHttp(id: String): String? {
        val page = PAGES[id] ?: DEFAULT_PAGE
        val key = fetchServerKey(page)?.takeIf { it.isNotBlank() } ?: return null
        val api = "https://api.mega.cl/api/v1/mdstrm?id=${enc(id)}&ua=${enc(UA)}&type=live" +
            "&process=access_token&key=${enc(key)}"
        val res = httpGet(api, mapOf("Referer" to "https://www.mega.cl/", "Origin" to "https://www.mega.cl")) ?: return null
        val token = runCatching { JSONObject(res).optString("access_token") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return null
        // m3u8 maestro con el token (los mismos parámetros fijos que manda el reproductor de Mega). El CDN comprueba
        // el país aquí: desde Chile responde la lista; desde fuera, 403 GEO (ahí ExoPlayer falla y se avisa)
        return "https://mdstrm.com/live-stream-playlist/$id.m3u8?an=site-mega&at=web-app&av=v7.1.8" +
            "&ref=${enc("https://www.mega.cl/")}&without_cookies=false&dnt=true&access_token=${enc(token)}"
    }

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
                if (u.contains(".m3u8") && (u.contains(id) || u.contains("live-stream-playlist"))) {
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
