package dev.tvchile.lgprueba

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * «LG de prueba»: la app de LG tal cual (la página de la .ipk) en una ventana web de Android, con su servicio
 * corriendo en Node (NodeService). Lo propio de Android que hace falta es poco:
 *  - Teclas del control: flechas, OK y números llegan solos; Atrás → 461, CH+/CH− → 33/34, Play/Pausa → 463 o 10252,
 *    colores, Guía, Info y Subtítulos → los códigos de LG (como tizen/tizen.js hace en Samsung).
 *  - Salir: window.webOS.platformBack (lo que la app llama en la LG).
 *  - Video HLS de películas: la ventana web de Android no siempre lo abre sola; si no, se abre con Shaka (la misma
 *    librería que la app ya trae para En vivo). Por eso el video no es 100 % el reproductor de la LG.
 *  - Actualizar: al abrir baja la .ipk más nueva publicada (antes de aprobarla para las TV) y se reinicia sola.
 */
class LgActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var msg: TextView
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var inputFocused = false
    private var loadedDir: File? = null
    private var lastCheck = 0L

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        web = WebView(this)
        msg = TextView(this).apply { setTextColor(Color.parseColor("#C8C8CC")); textSize = 22f; gravity = Gravity.CENTER; text = "Abriendo la app de LG…" }
        root.addView(web, FrameLayout.LayoutParams(-1, -1)); root.addView(msg, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        web.setBackgroundColor(Color.BLACK)
        web.isFocusable = true; web.isFocusableInTouchMode = true
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            @Suppress("DEPRECATION") allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION") allowUniversalAccessFromFileURLs = true // como la LG: la app pide a otros sitios sin CORS
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = false; loadWithOverviewMode = false
            userAgentString = "$userAgentString LGPrueba"
        }
        web.addJavascriptInterface(Bridge(), "LgPrueba")
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !request.url.toString().startsWith("file:")
            override fun onPageFinished(view: WebView, url: String) { view.evaluateJavascript(GLUE, null); msg.visibility = View.GONE }
        }
        start()
    }

    /** Paquete listo → Node encendido → la página (cuando el servicio ya contesta, como en la TV). */
    private fun start() {
        thread(name = "lg-arranque") {
            val dir = try { Pkg.ensure(this) } catch (e: Exception) { ui.post { msg.text = "No se pudo abrir el paquete de LG: ${e.message}" }; return@thread }
            startService(Intent(this, NodeService::class.java))
            waitForService(15000)
            ui.post { load(dir) }
            checkUpdate()
        }
    }

    private fun load(dir: File) {
        loadedDir = dir
        web.loadUrl("file://" + File(dir, "app/index.html").absolutePath)
        web.requestFocus()
    }

    private fun waitForService(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", 47811), 500) }; return true } catch (_: Exception) { Thread.sleep(250) }
        }
        return false
    }

    /** Versión nueva publicada → se baja, se reinicia el servicio y se recarga la página (como mucho 1 vez cada 10 min). */
    private fun checkUpdate() {
        if (System.currentTimeMillis() - lastCheck < 10 * 60000) return
        lastCheck = System.currentTimeMillis()
        thread(name = "lg-actualizar") {
            val v = try { Pkg.update(this) } catch (e: Exception) { null } ?: return@thread
            ui.post { Toast.makeText(this, "Actualizando la app de LG a la versión $v…", Toast.LENGTH_LONG).show() }
            restartNode()
            waitForService(15000)
            val dir = Pkg.currentDir(this) ?: return@thread
            ui.post { load(dir) }
        }
    }

    private fun restartNode() {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.runningAppProcesses?.firstOrNull { it.processName == "$packageName:node" }?.let { Process.killProcess(it.pid) }
        Thread.sleep(600)
        startService(Intent(this, NodeService::class.java))
    }

    override fun onResume() { super.onResume(); if (loadedDir != null) thread { checkUpdate() } }

    // ---------- teclas del control → códigos de LG ----------
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (loadedDir == null) return super.dispatchKeyEvent(e)
        val code = lgCode(e.keyCode) ?: return super.dispatchKeyEvent(e)
        if (inputFocused && code != 461) return super.dispatchKeyEvent(e) // escribiendo: el teclado de Android manda
        val type = when (e.action) { KeyEvent.ACTION_DOWN -> "keydown"; KeyEvent.ACTION_UP -> "keyup"; else -> return true }
        web.evaluateJavascript("window.__lgKey&&__lgKey('$type',$code,${e.repeatCount > 0})", null)
        return true
    }

    private fun lgCode(k: Int): Int? = when (k) {
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> 461
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> 33
        KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> 34
        KeyEvent.KEYCODE_MEDIA_PLAY -> 415
        KeyEvent.KEYCODE_MEDIA_PAUSE -> 19
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> -1 // 463 en En vivo, 10252 en películas (lo decide la página)
        KeyEvent.KEYCODE_MEDIA_STOP -> 413
        KeyEvent.KEYCODE_MEDIA_REWIND -> 412
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> 417
        KeyEvent.KEYCODE_PROG_RED -> 403
        KeyEvent.KEYCODE_PROG_GREEN -> 404
        KeyEvent.KEYCODE_PROG_YELLOW -> 405
        KeyEvent.KEYCODE_PROG_BLUE -> 406
        KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_TV_INPUT -> 458
        KeyEvent.KEYCODE_INFO -> 457
        KeyEvent.KEYCODE_CAPTIONS -> 460
        else -> null
    }

    inner class Bridge {
        @JavascriptInterface fun exit() { ui.post { finishAndRemoveTask() } }
        @JavascriptInterface fun input(on: Boolean) { inputFocused = on }
    }

    override fun onDestroy() { web.destroy(); super.onDestroy() }

    companion object {
        /** Lo que la LG trae de fábrica y Android no: salir, teclas con código de LG, foco en campos de texto y HLS. */
        private val GLUE = """
(function(){
  if (window.__lgGlue) return; window.__lgGlue = true;
  window.webOS = window.webOS || {}; webOS.platformBack = function(){ LgPrueba.exit(); };
  window.close = function(){ LgPrueba.exit(); };
  window.__lgKey = function(type, k, rep){
    if (k === -1) k = (window.App && App.section && App.section() === 'vod') ? 10252 : 463;
    var ev = document.createEvent('Event'); ev.initEvent(type, true, true);
    ev.keyCode = k; ev.which = k; ev.repeat = rep; ev.__tv = true;
    (document.activeElement || document.body).dispatchEvent(ev);
  };
  function isInput(el){ return el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA'); }
  document.addEventListener('focusin', function(e){ LgPrueba.input(isInput(e.target)); }, true);
  document.addEventListener('focusout', function(){ setTimeout(function(){ LgPrueba.input(isInput(document.activeElement)); }, 0); }, true);
  // HLS en <video src>: la LG lo abre sola; si esta ventana web no, con Shaka (ya viene en la app)
  var probe = document.createElement('video');
  if (probe.canPlayType('application/vnd.apple.mpegurl') || !window.shaka) return;
  var d = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
  function hls(u){ var s = u; try { s = decodeURIComponent(u); } catch (e) {} return /\.m3u8|mpegurl/i.test(s); }
  function drop(el){ if (el.__shk) { try { el.__shk.destroy(); } catch (e) {} el.__shk = null; el.__hls = null; } }
  Object.defineProperty(HTMLMediaElement.prototype, 'src', { configurable: true,
    get: function(){ return this.__hls || d.get.call(this); },
    set: function(u){
      var el = this; drop(el);
      if (u && hls(String(u))) {
        el.__hls = String(u);
        var p = new shaka.Player(el); el.__shk = p;
        p.load(el.__hls).catch(function(){ if (el.__shk === p) el.dispatchEvent(new Event('error')); });
        return;
      }
      d.set.call(el, u);
    } });
  var rm = Element.prototype.removeAttribute;
  HTMLMediaElement.prototype.removeAttribute = function(n){ if (String(n).toLowerCase() === 'src') drop(this); return rm.call(this, n); };
})();
""".trimIndent()
    }
}
