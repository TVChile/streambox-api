import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// «LG de prueba» (16-12, pedido del usuario: «yo no tengo LG pero mi familia sí; ¿es posible tener una APK que replique
// la ipk, que se pueda actualizar y todo?»). Corre EL MISMO paquete de la LG (la .ipk) dentro de Android: la página de
// la app en una ventana web y su servicio (webos/service/service.js) con Node metido en la APK (nodejs-mobile).
// Al abrir baja la .ipk más nueva publicada (antes de aprobarla para las TV): así se prueba antes de aprobar.
// libnode.so no va en git (60 MB por tipo de procesador): lo deja scripts/lgprueba-node.sh.
val signing = Properties().apply { file("../keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "dev.tvchile.lgprueba"
    compileSdk = 35
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "tv.chile.lgprueba"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_shared") } }
    }

    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    // Las librerías comprimidas dentro de la APK (Node pesa 60 MB por procesador sin comprimir)
    packaging { jniLibs { useLegacyPackaging = true } }
    // Sin lint vital al armar: lee la carpeta de assets (donde va la .ipk copiada) y Gradle lo rechaza
    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// La .ipk publicada va dentro de la APK (primer arranque sin internet); después se baja la más nueva
val copyIpk by tasks.registering(Copy::class) {
    from("../../public/app/lg/tvchile.ipk")
    into("src/main/assets")
}
tasks.matching { it.name != "copyIpk" && it.name != "clean" && !it.name.startsWith("prepareKotlin") }.configureEach { dependsOn(copyIpk) }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
