package dev.tvchile.app

// 05-12 (el usuario: «sigue habiendo mucho cuello de botella al inicio, que funcione extremadamente rápido»): al abrir la
// app, mientras Android arma la primera pantalla, un hilo aparte deja CARGADAS las piezas grandes que En vivo usa en sus
// primeros cientos de ms (reproductor de video, listas, corrutinas). Cargar una clase la primera vez (leerla, comprobarla
// e iniciarla) se pagaba en el hilo de la pantalla, una detrás de otra; los reportes de arranque del TV box mostraban ~1 s
// entre que En vivo se crea y que el canal empieza a abrirse. Ahora eso corre en paralelo en otro núcleo: si la pantalla
// llega a una pieza que el hilo está cargando, solo espera lo que falte (nunca más que antes). No cambia nada de lo que se
// ve ni pide nada a internet. Solo piezas de librerías (sin código propio que pueda depender del hilo de la pantalla).
object Warmup {
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        Thread({
            val loader = Warmup::class.java.classLoader
            // Corrutinas: la primera vez arma el despachador principal y el de fondo (incluye buscar la fábrica de Android)
            runCatching { kotlinx.coroutines.Dispatchers.Main; kotlinx.coroutines.Dispatchers.IO }
            // 05-12: la zona horaria de Chile (la guía calcula AHORA con ella): la 1.ª vez lee los datos de zonas horarias
            // del sistema (0,3 s en el TV box, con la pantalla esperando al pintar la guía)
            runCatching { java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("America/Santiago")).get(java.util.Calendar.DAY_OF_WEEK) }
            val classes = arrayOf<Class<*>>(
                androidx.media3.common.MediaItem::class.java,
                androidx.media3.exoplayer.ExoPlayer.Builder::class.java,
                androidx.media3.exoplayer.DefaultRenderersFactory::class.java,
                androidx.media3.exoplayer.DefaultLoadControl::class.java,
                androidx.media3.exoplayer.trackselection.DefaultTrackSelector::class.java,
                androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection::class.java,
                androidx.media3.exoplayer.video.MediaCodecVideoRenderer::class.java,
                androidx.media3.exoplayer.audio.MediaCodecAudioRenderer::class.java,
                androidx.media3.exoplayer.audio.DefaultAudioSink::class.java,
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory::class.java,
                androidx.media3.exoplayer.hls.HlsMediaSource::class.java,
                androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser::class.java,
                androidx.media3.exoplayer.upstream.DefaultBandwidthMeter::class.java,
                androidx.media3.ui.PlayerView::class.java,
                androidx.recyclerview.widget.RecyclerView::class.java,
                androidx.recyclerview.widget.LinearLayoutManager::class.java,
            )
            for (c in classes) runCatching { Class.forName(c.name, true, loader) }
        }, "precalentar").start()
    }
}
