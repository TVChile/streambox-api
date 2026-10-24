package dev.tvchile.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

// La app es la web de TV Chile (catálogo, búsqueda, fichas: lo mismo que en el navegador y se actualiza sola)
// con el reproductor nativo (PlayerActivity): la web le pasa el play por el puente "TVChileAndroid".
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = settings.userAgentString + " TVChileApp/" + BuildConfig.VERSION_NAME
            addJavascriptInterface(WebBridge(this@MainActivity), "TVChileAndroid")
            webViewClient = object : WebViewClient() {
                // Los enlaces a otros sitios se abren afuera; la web de TV Chile, aquí
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    if (url.host == android.net.Uri.parse(BuildConfig.WEB_URL).host) return false
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                    return true
                }
            }
        }
        setContentView(web)
        // NetMirror: si ya se usó y su pase venció, se saca otro en segundo plano (así el play no espera ~40 s)
        NetMirror.init(this)
        NetMirror.warmUp()
        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(BuildConfig.WEB_URL)

        // Atrás: lo maneja la web (cierra la ficha, la búsqueda…); en el inicio, sale de la app
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    // Al volver del reproductor: la web guarda dónde quedó (fila "Continuar viendo")
    override fun onResume() {
        super.onResume()
        PlayerActivity.pendingProgress?.let { web.evaluateJavascript("(function(o){window.onNativeProgress&&window.onNativeProgress(o.pos,o.dur,o)})($it)", null) }
        PlayerActivity.pendingProgress = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}

// Lo que la web puede pedirle a la app
class WebBridge(private val activity: MainActivity) {
    @JavascriptInterface
    fun version(): String = BuildConfig.VERSION_NAME

    // json: { api, key, path, season?, episode?, title, disabled?, start? } (ver play() en public/app/app.js)
    @JavascriptInterface
    fun play(json: String) {
        activity.runOnUiThread {
            activity.startActivity(Intent(activity, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, json))
        }
    }
}
