# La web llama a estos métodos por nombre (WebView.addJavascriptInterface)
-keepclassmembers class dev.tvchile.app.WebBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# DefaultRenderersFactory crea el decodificador FFmpeg por reflexión
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { <init>(...); }
