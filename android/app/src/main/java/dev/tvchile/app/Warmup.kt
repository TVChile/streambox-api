package dev.tvchile.app

import kotlinx.coroutines.launch

// 05-12 (el usuario: «sigue habiendo mucho cuello de botella al inicio, que funcione extremadamente rápido»): al abrir la
// app, mientras Android arma la primera pantalla, un hilo aparte deja CARGADAS las piezas grandes que En vivo usa en sus
// primeros cientos de ms (reproductor de video, listas, corrutinas). Cargar una clase la primera vez (leerla, comprobarla
// e iniciarla) se pagaba en el hilo de la pantalla, una detrás de otra; los reportes de arranque del TV box mostraban ~1 s
// entre que En vivo se crea y que el canal empieza a abrirse. Ahora eso corre en paralelo en otro núcleo: si la pantalla
// llega a una pieza que el hilo está cargando, solo espera lo que falte (nunca más que antes). No cambia nada de lo que se
// ve ni pide nada a internet. Las piezas de librerías se cargan e inician; las propias solo se leen (sin correr su código).
object Warmup {
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        Bg.thread("precalentar", android.os.Process.THREAD_PRIORITY_DEFAULT) { classes() }
    }

    /**
     * 16-12: trabajadores de corrutinas creados de antemano en el hilo de arranque. El despachador de corrutinas crea un
     * hilo nuevo EN el hilo que pide el trabajo cuando no tiene uno libre (muchas veces la pantalla: un reporte de la TV box
     * de Entel mostró 2,4 s del hilo de la pantalla dentro de crear uno al abrir En vivo). Con 6 trabajos de fondo a la vez
     * quedan ~6 trabajadores; duermen 10 min sin trabajo (App) y la pantalla los encuentra listos.
     */
    fun workers() {
        kotlinx.coroutines.runBlocking {
            repeat(6) { launch(kotlinx.coroutines.Dispatchers.IO) { Thread.sleep(40) } }
            repeat(2) { launch(kotlinx.coroutines.Dispatchers.Default) { Thread.sleep(20) } }
        }
    }

    /** Las clases grandes cargadas (lo llama el hilo de arranque, Boot). */
    fun classes() {
        started = true
        run {
            val loader = Warmup::class.java.classLoader
            // Corrutinas: la primera vez arma el despachador principal y el de fondo (incluye buscar la fábrica de Android)
            runCatching { kotlinx.coroutines.Dispatchers.Main; kotlinx.coroutines.Dispatchers.IO }
            // 05-12: la zona horaria de Chile (la guía calcula AHORA con ella): la 1.ª vez lee los datos de zonas horarias
            // del sistema (0,3 s en el TV box, con la pantalla esperando al pintar la guía)
            runCatching { java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("America/Santiago")).get(java.util.Calendar.DAY_OF_WEEK) }
            // 16-12: el lector de dibujos en vector (logos blancos y logos SVG): la 1.ª vez carga e inicia muchas clases
            // (en el TV box, parte de los 0,6 s que la pantalla esperaba al abrir En vivo). Se lee y se dibuja uno mínimo
            runCatching {
                val svg = com.caverock.androidsvg.SVG.getFromString("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 2 2'><path d='M0 0h2v2z' fill='#fff'/></svg>")
                svg.renderToCanvas(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)))
            }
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
            // 05-12 (reporte de trabas del Xiaomi TV: 0,47 s en el hilo de la pantalla al armar el reproductor del 1.er
            // canal, leyendo clases): también las piezas DASH/DRM (Chilevisión y otros) y las propias que arma En vivo.
            // Las propias solo se LEEN (sin iniciarlas: no corre nada de su código en este hilo)
            val more = arrayOf(
                "androidx.media3.exoplayer.dash.DashMediaSource", "androidx.media3.exoplayer.dash.manifest.DashManifestParser",
                "androidx.media3.exoplayer.drm.DefaultDrmSessionManager", "androidx.media3.exoplayer.ExoPlayerImpl",
                "androidx.media3.exoplayer.ExoPlayerImplInternal", "androidx.media3.extractor.ts.TsExtractor",
                "androidx.media3.exoplayer.mediacodec.MediaCodecRenderer",
                "dev.tvchile.app.OkDataSource", "dev.tvchile.app.tv.GatedLoadControl", "dev.tvchile.app.tv.LiveErrorPolicy",
                "dev.tvchile.app.tv.LiveGain", "dev.tvchile.app.tv.LiveRenderersFactory", "dev.tvchile.app.tv.LiveRewind",
                "dev.tvchile.app.tv.LiveRewind\$SourceFactory", "dev.tvchile.app.tv.LiveDrm", "dev.tvchile.app.tv.LiveKeyStart",
                "dev.tvchile.app.tv.LiveMaster", "dev.tvchile.app.tv.SimMaster", "dev.tvchile.app.tv.LiveBandwidth",
                "dev.tvchile.app.tv.LiveRedirect", "dev.tvchile.app.tv.Tunnel", "dev.tvchile.app.tv.LiveLight",
            )
            for (n in more) runCatching { Class.forName(n, n.startsWith("androidx."), loader) }
        }
    }
}
