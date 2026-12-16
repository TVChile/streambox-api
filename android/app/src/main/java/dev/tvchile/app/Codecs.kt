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
    val all: Set<String> by lazy { types(MediaCodecList.ALL_CODECS).also { allReady = it } }

    // 05-12 (el usuario: «sigue bastante lento»): en el TV box, la PRIMERA lectura de la lista de decodificadores del
    // sistema tardó 7,5 s, y En vivo la esperaba en el hilo de la pantalla al armar el reproductor (para decidir si
    // cargar FFmpeg). Esto devuelve la lista solo si ya está leída, sin esperar nunca; si no está, quien pregunta
    // decide sin ella (ver LiveRenderersFactory). Se lee de fondo como siempre (warm).
    @Volatile var allReady: Set<String>? = null
        private set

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

    /** Cuánto tardó en abrirse y cerrarse el primer decodificador de video del proceso (ms; -1 si no se hizo). */
    @Volatile var openMs = -1L

    // 04-12 (el usuario: «sigue muy lenta al abrir»): en los reportes del TV box, el decodificador del PRIMER canal de cada
    // apertura en frío tardaba 2,1–2,2 s en encenderse (los siguientes, 0,2–0,3 s): es lo que cuesta, la primera vez en el
    // proceso, cargar las piezas del chip de video. Se hace YA, de fondo y en paralelo con la lista de canales y el video que
    // se baja: se abre un decodificador H.264 (y uno de audio AAC) y se cierra al instante, sin configurarlo ni mostrar nada.
    // Cuando el canal lo pide, ya está cargado. Una vez por proceso. 0 peticiones
    fun openDecoders() {
        if (android.os.Build.FINGERPRINT == "robolectric" || openMs >= 0) return
        Bg.thread("deco-listo", android.os.Process.THREAD_PRIORITY_DEFAULT) { openDecodersNow() }
    }

    private fun openDecodersNow() {
        if (openMs >= 0) return
        openMs = 0
        val t = android.os.SystemClock.elapsedRealtime()
        runCatching { android.media.MediaCodec.createDecoderByType("video/avc").release() }
        openMs = android.os.SystemClock.elapsedRealtime() - t
        runCatching { android.media.MediaCodec.createDecoderByType("audio/mp4a-latm").release() }
    }

    /** Lo llama App.onCreate: se lee todo en un hilo de fondo, así el primer Reproducir ya lo tiene. */
    /** 16-12: lo mismo que [warm] pero aquí mismo (lo llama el hilo de arranque, Boot); la parte 4K va después ([warmUhd]). */
    fun warmNow() {
        if (android.os.Build.FINGERPRINT == "robolectric") return
        runCatching { all; regular }
        openDecodersNow()
    }
    fun warmUhd() { if (android.os.Build.FINGERPRINT != "robolectric") runCatching { uhd } }

    fun warm() {
        // 05-12: un solo hilo y en orden: primero la lista (la necesita el primer canal) y recién después se abren los
        // decodificadores de prueba. Antes iban en dos hilos a la vez y peleaban el mismo servicio del sistema (y la lista,
        // con prioridad mínima, quedaba al final: el TV box tardó 7,5 s)
        if (android.os.Build.FINGERPRINT == "robolectric") return
        Thread({
            runCatching { all; regular }
            openDecodersNow()
            runCatching { uhd }
        }, "codecs").apply { isDaemon = true }.start()
    }
}
