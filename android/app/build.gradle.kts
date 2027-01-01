import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma fija (keystore en el repositorio): así cada APK nueva se instala encima de la anterior
val signing = Properties().apply { file("../keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    testOptions { unitTests { isIncludeAndroidResources = true; isReturnDefaultValues = true } }
    namespace = "dev.tvchile.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "tv.chile" // 1.9.168+: nombre interno nuevo (pedido del usuario 16-11; antes cl.tvchile desde la 1.9.29): se instala como app nueva
        minSdk = 23
        targetSdk = 35
        versionCode = 641
        versionName = "1.9.601"
        // Dónde está la web y la API (la clave la maneja la web; el reproductor nativo la recibe de ella)
        buildConfigField("String", "WEB_URL", "\"https://tvchile.pages.dev/\"")
        // Solo ARM (1.9.152): TV, cajas y celulares son ARM; las piezas x86 (emuladores de PC) solo agrandaban la APK
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }

    signingConfigs {
        create("release") {
            storeFile = file("../" + (signing.getProperty("storeFile") ?: "tvchile.jks"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // 22-11 (optimización extrema): con el perfil de inicio (src/main/baselineProfiles/startup-prof.txt), R8 deja
            // junto al principio el código que corre al abrir (menos lecturas del almacenamiento al abrir la app)
            experimentalProperties["android.experimental.art-profile-r8-rewriting"] = true
            experimentalProperties["android.experimental.r8.dex-startup-optimization"] = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures { buildConfig = true }

    // Librerías nativas comprimidas dentro de la APK: la de torrents pesa ~30 MB sin comprimir (la APK baja de
    // ~37 MB a la mitad; Android las descomprime una sola vez al instalar)
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Kotlin 2.3: kotlinOptions ya no existe (01-12)
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    // Audio que el equipo no decodifica (AC3, EAC3, DTS, TrueHD…): FFmpeg por software (build de Jellyfin)
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:$media3+1")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3") // canales .mpd (DASH), con o sin DRM (1.9.85)
    implementation("androidx.media3:media3-ui:$media3")
    // Pruebas del reproductor en la computadora (Robolectric), sin equipo: ./gradlew testReleaseUnitTest
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.media3:media3-test-utils:$media3")
    testImplementation("androidx.media3:media3-test-utils-robolectric:$media3")
    testRuntimeOnly("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // 1.9.196: DNS cifrado (DNS sobre HTTPS) cuando el proveedor de internet bloquea un sitio (Net.kt). OkHttp 3.12 (la última con OkUrlFactory):
    // trae OkUrlFactory, así TODAS las conexiones de la app (las propias, ExoPlayer y Glide) pasan por él
    implementation("com.squareup.okhttp3:okhttp:3.12.13")
    implementation("com.squareup.okhttp3:okhttp-urlconnection:3.12.13")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:3.12.13")
    // 1.9.198: motor de conexiones de Chrome (Cronet) de los servicios de Google del equipo (no suma peso a la app),
    // solo para GnulaHD: esconde el nombre del sitio (ECH) y usa HTTP/3, que el proveedor del usuario no bloquea (GnulaNet.kt)
    implementation("com.google.android.gms:play-services-cronet:18.1.1")
    // 20-12 (1.9.497): desviar el navegador del equipo (ventana escondida de Filemoon) al túnel de la app cuando el
    // proveedor bloquea el sitio en su DNS (ProxyController, WebTunnel.kt)
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // 01-12: Telegram como bodega de videos de Mi fuente (Telegram.kt): TDLib, la librería oficial de Telegram, con
    // envoltura de corrutinas. Solo se enciende al ver un video de Telegram. Pesa ~13 MB comprimida (solo ARM)
    implementation("dev.g000sha256:tdl-coroutines-android:18.0.0")
    // App nativa de TV (tv/): Leanback (máximo rendimiento en TV, también en equipos baratos) + Glide para las imágenes
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("com.caverock:androidsvg-aar:1.4") // 07-12: logos en SVG (SvgDecoder)
    // Interfaz nativa del celular (phone/): listas con RecyclerView
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // 14-12 (familias): dibujar el QR de la TV y leer el QR de una imagen (ZXing, solo la parte básica, ~0,5 MB) y, en el
    // celular, escanear con la cámara usando el lector de los servicios de Google (sin pedir permiso de cámara a la app)
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Perfil de arranque (1.9.152): al instalar, Android deja compilado de antemano lo que se usa al abrir (la app y las
    // librerías que traen el suyo: Media3, RecyclerView…). Abre más rápido y gasta menos procesador; nada cambia a la vista
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    // Peerflix (Torrent.kt): motor de torrents libtorrent. Solo ARM (celulares y TV); los x86 casi no existen
    val libtorrent = "2.1.0-39"
    implementation("org.libtorrent4j:libtorrent4j:$libtorrent")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:$libtorrent")
    implementation("org.libtorrent4j:libtorrent4j-android-arm:$libtorrent")
}

// Pruebas con Robolectric sin internet (si su descargador no puede bajar Android): -ProboDir=<carpeta con el jar>
tasks.withType<Test>().configureEach {
    // 09-12: sin -ProboDir usa android/.robo si existe (lo deja ahí scripts/preparar-android.sh)
    ((project.findProperty("roboDir") as String?) ?: rootProject.file(".robo").takeIf { it.isDirectory }?.path)
        ?.let { systemProperty("robolectric.offline", "true"); systemProperty("robolectric.dependency.dir", it) }
    // Capturas de las pantallas del Catálogo (CapturasTest): -Pcapturas=<carpeta donde dejar los PNG>. Sin esto, no corre.
    (project.findProperty("capturas") as String?)?.let { systemProperty("capturas", it); systemProperty("robolectric.pixelCopyRenderMode", "hardware"); maxHeapSize = "3g" }
    // 10-12: FugasTest deja un volcado de memoria de cada pantalla que no se libera (-PfugasDump=<carpeta>)
    (project.findProperty("fugasDump") as String?)?.let { systemProperty("fugasDump", it) }
    (project.findProperty("perfil") as String?)?.let { systemProperty("perfil", it) }
    // Diagnóstico de memoria en una película larga (MemoriaLargaTest): -Pmemoria=<segundos reales>. Sin esto, no corre.
    (project.findProperty("memoria") as String?)?.let { systemProperty("memoria", it) }
    (project.findProperty("subsync") as String?)?.let { systemProperty("subsync", it) } // 28-12: audio real para SubSyncTest
    (project.findProperty("mezcla") as String?)?.let { systemProperty("mezcla", it) } // 29-12: copias de verdad para LatinMixTest
    (project.findProperty("mezclaPar") as String?)?.let { systemProperty("mezclaPar", it) }
}

// 10-12: deja el jar de Android para Robolectric en android/.robo (lo usa scripts/preparar-android.sh: compilar no lo
// baja y Maven Central a veces responde 429 a Robolectric; Gradle sí lo consigue)
tasks.register<Copy>("jarRobolectric") {
    from(configurations.named("releaseUnitTestRuntimeClasspath").map { c -> c.filter { it.name.startsWith("android-all-instrumented") } })
    into(rootProject.file(".robo"))
}
