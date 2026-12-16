package dev.tvchile.app.tv

/** Tamaño al que se leen los fondos (1.9.235: 960x540 en equipos de poca memoria). Aparte de CatalogUi (05-12): así
 *  App.onCreate lo fija sin cargar CatalogUi en el hilo de la pantalla. */
object BackSize {
    @JvmField @Volatile var w = 1280
    @JvmField @Volatile var h = 720
    /** Equipo de poca memoria (16 MB para imágenes): lo que se deja listo de antemano no entra a la memoria (16-12) */
    @JvmField @Volatile var tight = false
    fun small() { w = 960; h = 540; tight = true }
}
