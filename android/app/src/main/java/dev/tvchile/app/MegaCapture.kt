package dev.tvchile.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.content.Intent
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

// PRUEBA (resolvedor de Mega / Mediastream, acceso cerrado + geo de Chile): abre la PÁGINA COMPLETA de mega.cl en
// una ventana web oculta (a pantalla completa detrás del panel, con la IP de la casa), deja que su reproductor
// arranque y genere el token, y atrapa el m3u8 ya con el token para copiarlo al portapapeles. El token lo pone el
// JavaScript del sitio (an=site-mega, access_token…), no el reproductor suelto; por eso hay que cargar la página.
// Gasta lo mínimo razonable (REGLA 1): bloquea imágenes, fuentes, publicidad y analítica; deja pasar solo el HTML,
// los scripts del reproductor y la petición del token. Se apaga apenas atrapa el enlace, sin descargar video.
// Este mismo mecanismo será el resolvedor real al tocar Reproducir (en el equipo), como Nuve+/NetMirror.
class MegaCaptureActivity : Activity() {

    companion object {
        // Página de la Señal Mega 2 (su reproductor genera el token desde ahí)
        private const val PAGE = "https://www.mega.cl/senal-en-vivo/senal-mega-2/"
        // Navegador de escritorio (el token de muestra salió del reproductor web, at=web-app)
        private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"
        private const val TIMEOUT_MS = 35000L
    }

    private var web: WebView? = null
    private val done = AtomicBoolean(false)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)
        // WebView a pantalla completa DETRÁS del panel: así el reproductor tiene tamaño real y arranca el video
        // (en 1x1 u oculto muchos reproductores no parten). El usuario solo ve el panel opaco.
        val w = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        web = w
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(48, 48, 48, 48)
        }
        status = TextView(this).apply {
            text = "Capturando la señal de Mega…\n\nAbre el reproductor de Mega en segundo plano y atrapa el enlace. Puede tardar unos segundos. No se descarga video."
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
        }
        val cancel = Button(this).apply {
            text = "Cancelar"
            setOnClickListener { finish() }
        }
        panel.addView(status)
        panel.addView(cancel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 40 })

        root.addView(w)
        root.addView(panel)
        setContentView(root)

        setupWeb(w)
        w.loadUrl(PAGE)

        ui.postDelayed({
            if (done.compareAndSet(false, true)) {
                status.text = "No pude atrapar el enlace (puede ser el acceso restringido, el país, o que cambió el reproductor).\n\nDime e intento de otra forma."
            }
        }, TIMEOUT_MS)
    }

    private fun setupWeb(w: WebView) {
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = UA
            @Suppress("DEPRECATION")
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadsImagesAutomatically = false // sin imágenes: gastar lo mínimo
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null

                // El premio: el m3u8 de la transmisión (lleva token). Lo atrapamos y nos vamos.
                if (url.contains(".m3u8") &&
                    (url.contains("mdstrm") || url.contains("access_token") || url.contains("live-stream"))
                ) {
                    capture(url, request.requestHeaders)
                    return empty() // no bajamos video
                }

                // Bloquear lo que no sirve para el token (REGLA 1). OJO: NO bloqueamos CSS ni scripts: el
                // reproductor podría no arrancar sin ellos.
                if (isJunk(url)) return empty()
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                // Empujar el autoarranque y saltar banners de cookies, por si el reproductor espera un toque.
                view?.evaluateJavascript(
                    """
                    (function(){
                      try {
                        var sels = ['#onetrust-accept-btn-handler','.ot-sdk-container #accept-recommended-btn-handler',
                          'button[aria-label*="Aceptar"]','button[title*="Aceptar"]','.cookie-accept','#didomi-notice-agree-button'];
                        sels.forEach(function(s){ var b=document.querySelector(s); if(b){ try{b.click();}catch(e){} } });
                        var vs=document.querySelectorAll('video'); vs.forEach(function(v){ try{ v.muted=true; v.play(); }catch(e){} });
                      } catch(e){}
                    })();
                    """.trimIndent(), null
                )
            }
        }
    }

    private fun isJunk(url: String): Boolean {
        val u = url.lowercase()
        if (u.contains("doubleclick") || u.contains("googletagmanager") || u.contains("google-analytics") ||
            u.contains("googlesyndication") || u.contains("adservice") || u.contains("track.mdstrm") ||
            u.contains("facebook") || u.contains("scorecardresearch") || u.contains("chartbeat") ||
            u.contains("hotjar") || u.contains("amplitude") || u.contains("segment.io")
        ) return true
        // Imágenes y fuentes (no afectan al token); CSS y scripts SÍ pasan
        return Regex("\\.(png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf)(\\?|$)").containsMatchIn(u)
    }

    private fun empty(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun capture(m3u8: String, headers: Map<String, String>?) {
        if (!done.compareAndSet(false, true)) return
        ui.post {
            val sb = StringBuilder()
            sb.append("M3U8:\n").append(m3u8).append("\n\n")
            sb.append("User-Agent: ").append(UA).append("\n")
            sb.append("Referer: https://www.mega.cl/\n")
            if (!headers.isNullOrEmpty()) {
                sb.append("\nCabeceras que mandó la ventana:\n")
                headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\n") }
            }
            val txt = sb.toString()
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.setPrimaryClip(ClipData.newPlainText("Mega m3u8", txt))
            status.text = "¡Listo! Copié el enlace y abro el reproductor…"
            Toast.makeText(this, "Enlace de Mega copiado", Toast.LENGTH_LONG).show()
            web?.let { it.stopLoading(); it.loadUrl("about:blank") }

            // Probar que reproduce en el reproductor de la app (ExoPlayer), con las mismas cabeceras que funcionaron.
            val play = JSONObject()
                .put("native", true).put("live", true)
                .put("directUrl", m3u8)
                .put("title", "Mega 2").put("name", "Mega 2")
                .put("directUa", UA)
                .put("headers", JSONObject().put("Referer", "https://mdstrm.com/"))
            startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, play.toString()))
            finish()
        }
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        web?.apply {
            stopLoading()
            (parent as? ViewGroup)?.removeView(this)
            destroy()
        }
        web = null
        super.onDestroy()
    }
}
