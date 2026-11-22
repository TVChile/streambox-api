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

# 1.9.230 (registro de cierres): en los errores, las clases y funciones de la app con su nombre real y la línea del
# archivo (antes salía «e1.d» u «o.a» y costaba encontrar la causa). La app se sigue achicando igual
-keepattributes SourceFile,LineNumberTable
-keepnames class dev.tvchile.app.** { *; }

# 1.9.260: decodificador de AV1 por software (dav1d). Media3 busca Libgav1VideoRenderer por su nombre (reflexión) y la
# librería nativa lee campos de VideoDecoderOutputBuffer y llama métodos nativos por su nombre
-keep class androidx.media3.decoder.av1.Libgav1VideoRenderer { <init>(...); }
-keepclasseswithmembernames class * { native <methods>; }
-keep class androidx.media3.decoder.VideoDecoderOutputBuffer { *; }
-keep class androidx.media3.decoder.av1.Dav1dDecoder { *; }
-keep class androidx.media3.decoder.DecoderInputBuffer { java.nio.ByteBuffer data; }
-keep class androidx.media3.decoder.Buffer { void setFlags(int); }

# 1.9.277 (optimización extrema): R8 puede volver públicos o fusionar métodos privados para meterlos dentro de quien los
# llama (menos saltos y menos código: medido, ~3.000 instrucciones menos en la APK). Los chequeos de nulos de Kotlin R8
# ya los sacaba solo (medido: 0 en la APK), no hace falta nada más
-allowaccessmodification
