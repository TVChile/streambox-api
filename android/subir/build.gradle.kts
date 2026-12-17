import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// App aparte (01-12, pedido del usuario: «el navegador a veces se cierra por la RAM y se pierde lo avanzado; una app
// puede seguir subiendo en segundo plano» y «debe ser una app aparte»). Sube películas y capítulos a un canal de
// Telegram (partidas solas si pasan de 2 GB) y las asigna en Mi fuente. Misma firma que la app de TV.
val signing = Properties().apply { file("../keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    testOptions { unitTests { isReturnDefaultValues = true } }
    namespace = "dev.tvchile.subir"
    compileSdk = 35

    defaultConfig {
        applicationId = "tv.chile.subir"
        minSdk = 23
        targetSdk = 35
        versionCode = 9
        versionName = "1.8"
        buildConfigField("String", "WEB_URL", "\"https://tvchile.pages.dev/\"")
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures { buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("dev.g000sha256:tdl-coroutines-android:18.0.0")
    // 17-12: MKV sin índice de saltos → MP4 antes de subir (Remux.kt): copia el video sin recomprimir
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    // Torrents (magnet o .torrent): libtorrent, la misma de la app de TV, sin compartir (Fetch.kt). Solo ARM
    val libtorrent = "2.1.0-39"
    implementation("org.libtorrent4j:libtorrent4j:$libtorrent")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:$libtorrent")
    implementation("org.libtorrent4j:libtorrent4j-android-arm:$libtorrent")
}
