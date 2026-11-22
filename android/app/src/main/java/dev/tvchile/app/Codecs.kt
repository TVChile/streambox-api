package dev.tvchile.app

import android.media.MediaCodecList

// 1.9.287 (optimización extrema): lo que el equipo sabe decodificar se lee UNA vez, de fondo al abrir la app. Antes, cada
// vez que se tocaba Reproducir se armaba la lista de decodificadores del sistema 3 a 5 veces (para decirle a la API qué
// formatos ve el equipo, y para Nuve+ y los torrents) y otra al primer sonido (FFmpeg sí/no), en el momento en que el
// usuario espera el video; en una TV box la primera lectura cuesta decenas o cientos de ms. Mismas respuestas.
object Codecs {
    /** Tipos (mime, en minúsculas) con decodificador «normal» (REGULAR_CODECS): los que usa el reproductor. */
    val regular: Set<String> by lazy { types(MediaCodecList.REGULAR_CODECS) }
    /** Tipos con cualquier decodificador (ALL_CODECS): para decidir si FFmpeg hace falta. */
    val all: Set<String> by lazy { types(MediaCodecList.ALL_CODECS) }

    private fun types(kind: Int): Set<String> = runCatching {
        MediaCodecList(kind).codecInfos.filter { !it.isEncoder }.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toHashSet()
    }.getOrDefault(emptySet())

    fun has(mime: String): Boolean = mime.lowercase() in regular

    /** Códecs con un decodificador que soporta 3840×2160 a 30 cuadros (se calcula una vez) */
    val uhd: String by lazy {
        listOf("video/avc" to "h264", "video/hevc" to "h265", "video/av01" to "av1").filter { (mime, _) ->
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    !info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } &&
                        runCatching { info.getCapabilitiesForType(mime).videoCapabilities?.areSizeAndRateSupported(3840, 2160, 30.0) == true }.getOrDefault(false)
                }
            }.getOrDefault(false)
        }.joinToString(",") { it.second }
    }

    /** Lo llama App.onCreate: se lee todo en un hilo de fondo, así el primer Reproducir ya lo tiene. */
    fun warm() {
        Thread({ runCatching { regular; all; uhd } }, "codecs").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }
}
