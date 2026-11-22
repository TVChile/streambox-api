package dev.tvchile.app

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities

// 22-11 (optimización, pedido del usuario: «hazlo»): en películas y series FFmpeg (la librería de sonido de reserva,
// ~1,4 MB nativa + su memoria) ya NO se carga si el equipo sabe decodificar ese sonido solo. Antes se cargaba en cada
// película: el reproductor le pregunta a cada pieza si sabe tocar el sonido, y la de FFmpeg, para responder, cargaba
// su librería aunque el equipo ya tuviera el suyo (casi siempre: AAC, Dolby). Ahora la pregunta pasa por aquí: si el
// equipo tiene decodificador propio para ese tipo de sonido, FFmpeg dice «no» sin cargarse (igual se usaba el del
// equipo, que va primero); si no lo tiene (p. ej. DTS o TrueHD en muchos celulares), FFmpeg responde como siempre.
// Lo mismo que En vivo hace desde la 1.9.183 (LiveRenderersFactory.platformAudioOk), pero tipo por tipo. 0 peticiones.
@UnstableApi
object FfmpegGate {
    /** Los tipos de sonido que el equipo decodifica solo (se lee una vez) */
    val platform: Set<String> by lazy {
        runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).codecInfos
                .filter { !it.isEncoder }.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
        }.getOrDefault(emptySet())
    }

    /** Envuelve la pieza de FFmpeg de la lista (si está) */
    fun wrap(out: ArrayList<Renderer>) {
        for (i in out.indices) {
            val r = out[i]
            if (r.trackType == C.TRACK_TYPE_AUDIO && r.javaClass.name.contains("Ffmpeg", ignoreCase = true)) out[i] = Gated(r)
        }
    }

    private class Gated(inner: Renderer) : ForwardingRenderer(inner) {
        private val caps = inner.capabilities
        private val gatedCaps = object : RendererCapabilities {
            override fun getName(): String = caps.name
            override fun getTrackType(): Int = caps.trackType
            override fun supportsFormat(format: Format): Int {
                val mime = format.sampleMimeType?.lowercase()
                if (mime != null && mime in platform) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
                return caps.supportsFormat(format)
            }
            override fun supportsMixedMimeTypeAdaptation(): Int = caps.supportsMixedMimeTypeAdaptation()
            override fun setListener(listener: RendererCapabilities.Listener) {
                caps.setListener { listener.onRendererCapabilitiesChanged(this@Gated) }
            }
            override fun clearListener() = caps.clearListener()
        }
        override fun getCapabilities(): RendererCapabilities = gatedCaps
    }
}
