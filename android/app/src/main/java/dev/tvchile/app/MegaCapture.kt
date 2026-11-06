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
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

// PRUEBA (resolvedor de Mega / Mediastream, acceso cerrado + geo): abre el reproductor de Mediastream en una ventana
// web OCULTA, con el Referer de mega.cl, espía qué pide y atrapa el enlace m3u8 con su token fresco. No carga la
// página pesada de mega.cl: solo el reproductor. BLOQUEA imágenes/fuentes/publicidad/analítica para gastar lo mínimo
// (REGLA 1). Apenas atrapa el m3u8 lo copia al portapapeles y se cierra: no descarga video. Este mismo mecanismo será
// el resolvedor real al tocar Reproducir (como Nuve+/NetMirror, en el equipo y con la IP de la casa).
class MegaCaptureActivity : Activity() {

    companion object {
        // Señal Mega 2 (id de la transmisión en vivo de Mediastream). En el resolvedor real vendrá del canal.
        private const val LIVE_ID = "631a1d95d3d77c082535e614"
        private const val EMBED = "https://mdstrm.com/live-stream/$LIVE_ID"
        private const val REFERER = "https://www.mega.cl/"
        // Navegador de escritorio (el token de muestra salió del reproductor web, at=web-app)
        private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"
        private const val TIMEOUT_MS = 20000L
    }

    private var web: WebView? = null
    private val done = AtomicBoolean(false)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Panel opaco por delante (el usuario no ve el reproductor); detrás, el WebView a pantalla completa para que el
        // reproductor arranque bien. No reproducimos video: solo esperamos el m3u8.
        val root = FrameLayout(this)
        val w = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(1, 1) // mínimo: no necesitamos pintar video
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
            text = "Capturando la señal de Mega…\n\nEsto abre el reproductor en segundo plano y atrapa el enlace. No se descarga video."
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
        w.loadUrl(EMBED, mapOf("Referer" to REFERER))

        // Si en TIMEOUT_MS no apareció el m3u8, avisamos (probablemente acceso/geo o cambió el reproductor)
        ui.postDelayed({
            if (done.compareAndSet(false, true)) {
                status.text = "No pude atrapar el enlace (puede ser el acceso restringido, el país, o que cambió el reproductor).\n\nDime e intento con la página completa de mega.cl."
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
            loadsImagesAutomatically = false // ni imágenes: gastar lo mínimo
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null

                // El premio: el m3u8 de la transmisión con el token
                if (url.contains("mdstrm.com") && url.contains(".m3u8") &&
                    (url.contains("access_token") || url.contains("live-stream-playlist"))
                ) {
                    capture(url, request.requestHeaders)
                    return empty() // no bajamos video: nos vamos de inmediato
                }

                // Bloquear todo lo que no sirve para conseguir el token (REGLA 1: gastar lo mínimo)
                if (isJunk(url)) return empty()
                return null
            }
        }
    }

    private fun isJunk(url: String): Boolean {
        val u = url.lowercase()
        // Publicidad / analítica / medición
        if (u.contains("google") || u.contains("doubleclick") || u.contains("googletagmanager") ||
            u.contains("google-analytics") || u.contains("track.mdstrm") || u.contains("ampproject") ||
            u.contains("facebook") || u.contains("scorecardresearch") || u.contains("chartbeat")
        ) return true
        // Imágenes / fuentes / estilos (no afectan al token)
        return Regex("\\.(png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf|css)(\\?|$)").containsMatchIn(u)
    }

    private fun empty(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun capture(m3u8: String, headers: Map<String, String>?) {
        if (!done.compareAndSet(false, true)) return
        ui.post {
            val sb = StringBuilder()
            sb.append("M3U8:\n").append(m3u8).append("\n\n")
            sb.append("User-Agent: ").append(UA).append("\n")
            sb.append("Referer: ").append(REFERER).append("\n")
            if (!headers.isNullOrEmpty()) {
                sb.append("\nCabeceras que mandó la ventana:\n")
                headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\n") }
            }
            val txt = sb.toString()
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.setPrimaryClip(ClipData.newPlainText("Mega m3u8", txt))
            status.text = "¡Listo! Copié el enlace al portapapeles.\n\nPégamelo en el chat.\n\n" +
                m3u8.take(90) + "…"
            Toast.makeText(this, "Enlace de Mega copiado", Toast.LENGTH_LONG).show()
            // Soltar el WebView cuanto antes (no deja nada corriendo)
            web?.let { it.stopLoading(); it.loadUrl("about:blank") }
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
