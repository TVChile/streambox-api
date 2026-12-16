pluginManagement {
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
    }
}
rootProject.name = "TVChile"
include(":app")
include(":subir") // 01-12: app aparte para subir películas a Telegram (pedido del usuario: «debe ser una app aparte»)
include(":lgprueba") // 16-12: la app de LG (la .ipk) corriendo en Android, para probarla antes de aprobarla
