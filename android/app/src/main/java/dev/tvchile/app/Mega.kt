package dev.tvchile.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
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
import java.util.concurrent.atomic.AtomicBoolean

// Resolvedor de los canales de Mega (Mediastream, acceso cerrado + solo Chile). El canal se guarda en /tv con una
// dirección especial "mega:<id de la transmisión>" (p. ej. mega:631a1d95d3d77c082535e614 = Señal Mega 2): el Worker
// no puede sacar el enlace (está fuera de Chile y el token va atado a la IP del que mira), así que lo saca el equipo
// al tocar Reproducir, con la IP de la casa, como Nuve+/NetMirror.
//
// Cómo: abre la PÁGINA COMPLETA de mega.cl en una ventana web escondida (a tamaño real, detrás de un panel negro:
// en 1x1 el reproductor no arranca), deja que su JavaScript pida el token y atrapa el .m3u8 que pide su reproductor.
// No baja video: la petición del m3u8 se corta ahí mismo y la ventana se destruye. Luego ExoPlayer lo reproduce con
// Referer https://mdstrm.com/ y agente de escritorio (validado en la 1.9.59).
//
// Rapidez (1.9.61, el usuario: "se demora demasiado en cargar"):
// - Modo liviano: solo deja pasar mega.cl y Mediastream (sin publicidad, analítica ni nada de terceros, que es lo que
//   más tarda). Si en 12 s no sale el enlace, se prueba la página entera y se recuerda en el equipo (7 días).
// - El arranque del video se empuja apenas empieza la página (no se espera a que termine de cargar todo).
// - El enlace se reusa hasta 1 h: si ya venció, ExoPlayer falla al instante y se pide uno nuevo (fresh = true).
// - prefetch(): la guía lo saca en segundo plano cuando el canal de Mega queda marcado, así al tocarlo ya está.
//   Si ya hay uno sacándose, se espera ese (nunca dos ventanas a la vez).
//
// Consumo (REGLA 1): 0 en el Worker. Por enlace nuevo, 1 carga de la página (sin imágenes, fuentes, publicidad ni
// analítica) + la petición del token; 0 mientras se reusa.
object Mega {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Safari/537.36"
    const val REFERER = "https://mdstrm.com/"
    private const val TIMEOUT_MS = 35_000L
    private const val LIGHT_MS = 12_000L
    private const val REUSE_MS = 60 * 60_000L
    private const val FULL_DAYS_MS = 7 * 24 * 3_600_000L

    // Página de mega.cl de cada transmisión (su JavaScript genera el token). Las que no están aquí usan la página
    // general de la señal en vivo (solo sirve si esa página reproduce esa misma transmisión).
    private val PAGES = mapOf(
        "631a1d95d3d77c082535e614" to "https://www.mega.cl/senal-en-vivo/senal-mega-2/",
        "53d2c1a32640614e62a0e000" to "https://www.mega.cl/senal-en-vivo/",
    )
    private const val DEFAULT_PAGE = "https://www.mega.cl/senal-en-vivo/"

    private class Hit(val url: String, val at: Long)
    private val cache = HashMap<String, Hit>()
    private val inflight = HashMap<String, Deferred<String?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun isMega(url: String?) = url != null && url.startsWith("mega:", ignoreCase = true)
    fun idOf(url: String) = url.substringAfter(':').trim()
    fun headers() = mapOf("Referer" to REFERER)

    // Olvida el enlace guardado (p. ej. porque el token venció)
    @Synchronized fun forget(id: String) { cache.remove(id) }

    @Synchronized private fun cached(id: String): String? {
        val h = cache[id] ?: return null
        return if (SystemClock.elapsedRealtime() - h.at < REUSE_MS) h.url else { cache.remove(id); null }
    }

    @Synchronized private fun keep(id: String, url: String) { cache[id] = Hit(url, SystemClock.elapsedRealtime()) }

    // Despierta el motor de la ventana web (lo más lento la primera vez) sin pedir nada a internet
    fun warm(ctx: Context) {
        Handler(Looper.getMainLooper()).post { runCatching { WebView(ctx).destroy() } }
    }

    // Saca el enlace en segundo plano (la guía, cuando el canal de Mega queda marcado). No hace nada si ya hay uno.
    fun prefetch(a: Activity, id: String) {
        if (cached(id) != null) return
        start(a, id)
    }

    // El m3u8 con token de la transmisión, o null si no se pudo (fuera de Chile, cambió la página, sin internet…).
    // Se puede llamar desde cualquier hilo: la ventana web se arma en el hilo principal de la pantalla `a`.
    suspend fun resolve(a: Activity, id: String, fresh: Boolean = false): String? {
        if (fresh) forget(id) else cached(id)?.let { return it }
        return start(a, id).await()
    }

    @Synchronized private fun start(a: Activity, id: String): Deferred<String?> {
        inflight[id]?.takeIf { it.isActive }?.let { return it }
        val d = scope.async {
            val u = runCatching { capture(a, id) }.getOrNull()
            if (u != null) keep(id, u)
            synchronized(this@Mega) { inflight.remove(id) }
            u
        }
        inflight[id] = d
        return d
    }

    private fun prefs(c: Context) = c.getSharedPreferences("mega", Context.MODE_PRIVATE)

    private suspend fun capture(a: Activity, id: String): String? {
        val p = prefs(a)
        val full = System.currentTimeMillis() - p.getLong("fullAt", 0L) < FULL_DAYS_MS
        if (!full) {
            val t0 = SystemClock.elapsedRealtime()
            capture(a, id, light = true, LIGHT_MS)?.let { return it }
            if (a.isDestroyed) return null
            // No salió en modo liviano: la página necesita algo de terceros. Se usa la entera y se recuerda
            val u = capture(a, id, light = false, TIMEOUT_MS - (SystemClock.elapsedRealtime() - t0))
            if (u != null) p.edit().putLong("fullAt", System.currentTimeMillis()).apply()
            return u
        }
        return capture(a, id, light = false, TIMEOUT_MS)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun capture(a: Activity, id: String, light: Boolean, timeoutMs: Long): String? {
        if (a.isFinishing || a.isDestroyed || timeoutMs <= 0) return null
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return null
        val got = CompletableDeferred<String>()
        val done = AtomicBoolean(false)
        val ui = Handler(Looper.getMainLooper())

        // Ventana web a pantalla completa DETRÁS de todo, tapada por un panel negro: el usuario no la ve, pero tiene
        // tamaño real y el reproductor de la página arranca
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
            loadsImagesAutomatically = false // sin imágenes: gastar lo mínimo
            blockNetworkImage = true
            cacheMode = WebSettings.LOAD_DEFAULT // los scripts del sitio quedan en caché: la próxima vez carga más rápido
        }

        // Saltar banners de cookies y empujar el autoarranque, por si el reproductor espera un toque. Se repite cada
        // 0,7 s desde que empieza la página (no se espera a que termine de cargar todo, que es lo lento)
        val push = object : Runnable {
            override fun run() {
                if (done.get()) return
                web.evaluateJavascript(
                    """
                    (function(){
                      try {
                        var sels = ['#onetrust-accept-btn-handler','#accept-recommended-btn-handler',
                          'button[aria-label*="Aceptar"]','button[title*="Aceptar"]','.cookie-accept','#didomi-notice-agree-button'];
                        sels.forEach(function(s){ var b=document.querySelector(s); if(b){ try{b.click();}catch(e){} } });
                        document.querySelectorAll('video').forEach(function(v){ try{ v.muted=true; if(v.paused) v.play(); }catch(e){} });
                      } catch(e){}
                    })();
                    """.trimIndent(), null
                )
                ui.postDelayed(this, 700)
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                // El premio: el m3u8 de ESTA transmisión, ya con el token. Se atrapa y no se baja nada más.
                if (u.contains(".m3u8") && (u.contains(id) || u.contains("live-stream-playlist"))) {
                    if (done.compareAndSet(false, true)) got.complete(u)
                    return empty()
                }
                if (done.get() || isJunk(u)) return empty()
                if (light && !isOwn(request.url)) return empty()
                return null
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                ui.removeCallbacks(push); ui.postDelayed(push, 700)
            }
        }

        return try {
            web.loadUrl(PAGES[id] ?: DEFAULT_PAGE)
            val end = SystemClock.elapsedRealtime() + timeoutMs
            // Se espera el enlace; se deja de esperar si la pantalla se cierra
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

    // Lo de Mega y de Mediastream (su reproductor y el token)
    private fun isOwn(u: Uri): Boolean {
        val h = u.host?.lowercase() ?: return false
        return h == "mega.cl" || h.endsWith(".mega.cl") || h == "mdstrm.com" || h.endsWith(".mdstrm.com") ||
            h.endsWith("mediastre.am") || h.endsWith("megamedia.cl")
    }

    private val JUNK_EXT = Regex("\\.(png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf)(\\?|$)")

    private fun isJunk(url: String): Boolean {
        val u = url.lowercase()
        if (u.contains("doubleclick") || u.contains("googletagmanager") || u.contains("google-analytics") ||
            u.contains("googlesyndication") || u.contains("adservice") || u.contains("track.mdstrm") ||
            u.contains("facebook") || u.contains("scorecardresearch") || u.contains("chartbeat") ||
            u.contains("hotjar") || u.contains("amplitude") || u.contains("segment.io")
        ) return true
        // Imágenes y fuentes no afectan al token; CSS y scripts SÍ pasan (sin ellos el reproductor podría no arrancar)
        return JUNK_EXT.containsMatchIn(u)
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}
