package dev.tvchile.app

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
// Referer https://mdstrm.com/ y agente de escritorio (validado en la 1.9.59 con MegaCaptureActivity).
//
// Consumo (REGLA 1): 0 en el Worker. Por reproducción, 1 carga de la página (sin imágenes, fuentes, publicidad ni
// analítica) + la petición del token. El enlace se reusa unos minutos (cambiar de canal y volver no recarga la página).
// Si el token vence a mitad de la transmisión (la lista en vivo se recarga cada pocos segundos), quien reproduce lo
// pide de nuevo con fresh = true.
object Mega {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Safari/537.36"
    const val REFERER = "https://mdstrm.com/"
    private const val TIMEOUT_MS = 35_000L
    private const val REUSE_MS = 3 * 60_000L

    // Página de mega.cl de cada transmisión (su JavaScript genera el token). Las que no están aquí usan la página
    // general de la señal en vivo (solo sirve si esa página reproduce esa misma transmisión).
    private val PAGES = mapOf(
        "631a1d95d3d77c082535e614" to "https://www.mega.cl/senal-en-vivo/senal-mega-2/",
        "53d2c1a32640614e62a0e000" to "https://www.mega.cl/senal-en-vivo/",
    )
    private const val DEFAULT_PAGE = "https://www.mega.cl/senal-en-vivo/"

    private class Hit(val url: String, val at: Long)
    private val cache = HashMap<String, Hit>()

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

    // El m3u8 con token de la transmisión, o null si no se pudo (fuera de Chile, cambió la página, sin internet…).
    // Se puede llamar desde cualquier hilo: la ventana web se arma en el hilo principal de la pantalla `a`.
    suspend fun resolve(a: Activity, id: String, fresh: Boolean = false): String? {
        if (!fresh) cached(id)?.let { return it }
        val url = withContext(Dispatchers.Main) { capture(a, id) } ?: return null
        keep(id, url)
        return url
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun capture(a: Activity, id: String): String? {
        if (a.isFinishing || a.isDestroyed) return null
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return null
        val got = CompletableDeferred<String>()
        val done = AtomicBoolean(false)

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
            cacheMode = WebSettings.LOAD_NO_CACHE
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
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                // Saltar banners de cookies y empujar el autoarranque, por si el reproductor espera un toque
                view?.evaluateJavascript(
                    """
                    (function(){
                      try {
                        var sels = ['#onetrust-accept-btn-handler','#accept-recommended-btn-handler',
                          'button[aria-label*="Aceptar"]','button[title*="Aceptar"]','.cookie-accept','#didomi-notice-agree-button'];
                        sels.forEach(function(s){ var b=document.querySelector(s); if(b){ try{b.click();}catch(e){} } });
                        document.querySelectorAll('video').forEach(function(v){ try{ v.muted=true; v.play(); }catch(e){} });
                      } catch(e){}
                    })();
                    """.trimIndent(), null
                )
            }
        }

        return try {
            web.loadUrl(PAGES[id] ?: DEFAULT_PAGE)
            withTimeoutOrNull(TIMEOUT_MS) { got.await() }
        } finally {
            done.set(true)
            web.stopLoading()
            web.webViewClient = WebViewClient()
            root.removeView(box)
            web.destroy()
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
        // Imágenes y fuentes no afectan al token; CSS y scripts SÍ pasan (sin ellos el reproductor podría no arrancar)
        return JUNK_EXT.containsMatchIn(u)
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}
