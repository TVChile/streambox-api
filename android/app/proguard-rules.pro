# La web llama a estos métodos por nombre (WebView.addJavascriptInterface)
-keepclassmembers class dev.tvchile.app.WebBridge {
    @android.webkit.JavascriptInterface <methods>;
}
