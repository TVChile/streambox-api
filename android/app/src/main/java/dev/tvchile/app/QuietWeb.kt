package dev.tvchile.app

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** 30-12 (el usuario: «en la app se escuchan cosas de fondo»): las ventanas web escondidas (Filemoon, Voe, Vidhide, VidNest, Mega y
 *  los canales `page:`) dejan que la página reproduzca sola y nadie las callaba: se oía su publicidad o su video, también desde la
 *  ficha. Toda ventana escondida se calla ANTES de abrir la página. Con un navegador del equipo viejo (sin esa función), un script
 *  que corre antes que los de la página, en todos sus marcos, deja mudo cada video y sonido apenas parte. */
object QuietWeb {
    fun mute(web: WebView) {
        val done = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO).also { if (it) WebViewCompat.setAudioMuted(web, true) }
        }.getOrDefault(false)
        if (!done) runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(web, SCRIPT, setOf("*"))
        }
    }

    // `play` cubre los que parten por código; las escuchas, los que parten solos; y si la página pide sonido, sigue mudo
    const val SCRIPT = "(function(){try{var P=HTMLMediaElement.prototype,play=P.play,d=Object.getOwnPropertyDescriptor(P,'muted');" +
        "function hush(m){try{d.set.call(m,true)}catch(e){}}" +
        "Object.defineProperty(P,'muted',{configurable:true,enumerable:true,get:function(){return d.get.call(this)},set:function(){hush(this)}});" +
        "P.play=function(){hush(this);return play.apply(this,arguments)};" +
        "['loadstart','play','playing','volumechange'].forEach(function(n){window.addEventListener(n,function(e){var m=e.target;if(m&&m.play&&!m.muted)hush(m)},true)})" +
        "}catch(e){}})()"
}
