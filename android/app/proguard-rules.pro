# La web llama a estos métodos por nombre (WebView.addJavascriptInterface)
-keepclassmembers class dev.tvchile.app.WebBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# DefaultRenderersFactory crea el decodificador FFmpeg por reflexión
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { <init>(...); }

# libtorrent (Torrent.kt): la parte nativa llama a las clases de Java por nombre (SWIG/JNI)
-keep class org.libtorrent4j.swig.** { *; }
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**

# 1.9.196: OkHttp 3.12 (Net.kt, DNS cifrado). Su elección de plataforma usa reflexión: se conserva entera
-keep class okhttp3.internal.platform.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
