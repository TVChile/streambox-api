package dev.tvchile.subir

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Clock
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch

/**
 * MKV → MP4 antes de subir (17-12, pedido del usuario: «Avengers: Doomsday de Mi fuente no se puede adelantar» →
 * «¿podrías añadírselo a la app de subir a Telegram, para convertir antes?»).
 *
 * Un MKV sin índice de saltos (`Cues`, pasa con archivos armados a mano o por una tubería de ffmpeg) no se puede
 * adelantar en el reproductor de Android (y en algunas TV). Un MP4 siempre trae su índice (`moov`), y aquí queda al
 * COMIENZO (así parte rápido por Telegram). La conversión NO vuelve a comprimir el video (se copia tal cual: misma
 * calidad, unos minutos); el audio se copia si es AAC y si es Dolby (AC3/E-AC3) u otro que el MP4 no admite, se pasa a
 * AAC. Un MP4 guarda un audio: si el MKV trae varios, queda el español (latino). Por eso solo se convierte el MKV que
 * NO trae índice; el que sí lo trae se sube tal cual (con todos sus audios y subtítulos).
 */
object Remux {
    // ---------- ¿El MKV trae índice? ----------
    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_SEEKHEAD = 0x114D9B74L
    private const val ID_SEEK = 0x4DBBL
    private const val ID_SEEK_ID = 0x53ABL
    private const val ID_SEEK_POS = 0x53ACL
    private const val ID_CUES = 0x1C53BB6BL
    private const val ID_CLUSTER = 0x1F43B675L

    private class Vint(val value: Long, val len: Int)

    private fun vint(b: ByteArray, p: Int, keepMarker: Boolean): Vint? {
        if (p < 0 || p >= b.size) return null
        val first = b[p].toInt() and 0xFF
        if (first == 0) return null
        var len = 1; var mask = 0x80
        while (first and mask == 0) { mask = mask shr 1; len++ }
        if (len > 8 || p + len > b.size) return null
        var v = (if (keepMarker) first else first and (mask - 1)).toLong()
        for (i in 1 until len) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
        return Vint(v, len)
    }

    /**
     * true = el MKV trae índice de saltos; false = no lo trae (hay que convertir); null = no es un MKV o no se pudo
     * saber (se sube tal cual). [head] = el comienzo (64 KB alcanzan); [readAt] lee bytes en una posición.
     */
    fun mkvHasIndex(head: ByteArray, readAt: (Long, Int) -> ByteArray?): Boolean? {
        val ebml = vint(head, 0, true) ?: return null
        if (ebml.value != ID_EBML) return null
        val ebmlSize = vint(head, ebml.len, false) ?: return null
        var p = ebml.len + ebmlSize.len + ebmlSize.value.toInt()
        val seg = vint(head, p, true) ?: return null
        if (seg.value != ID_SEGMENT) return null
        val segSize = vint(head, p + seg.len, false) ?: return null
        val segStart = (p + seg.len + segSize.len).toLong()
        p = segStart.toInt()
        var cuesRel = -1L
        while (p < head.size) {
            val id = vint(head, p, true) ?: return null
            val sz = vint(head, p + id.len, false) ?: return null
            val data = p + id.len + sz.len
            if (id.value == ID_CUES) return true
            if (id.value == ID_CLUSTER) break
            val end = data.toLong() + sz.value
            if (id.value == ID_SEEKHEAD && end <= head.size) seekCues(head, data, end.toInt())?.let { cuesRel = it }
            if (end > head.size) break
            p = end.toInt()
        }
        if (cuesRel < 0) return false
        // El índice que dice el SeekHead: se comprueba que de verdad esté ahí
        val b = readAt(segStart + cuesRel, 4) ?: return null
        return vint(b, 0, true)?.value == ID_CUES
    }

    private fun seekCues(b: ByteArray, from: Int, to: Int): Long? {
        var p = from
        while (p < to) {
            val id = vint(b, p, true) ?: return null
            val sz = vint(b, p + id.len, false) ?: return null
            val data = p + id.len + sz.len
            val end = (data + sz.value).toInt()
            if (id.value == ID_SEEK) {
                var q = data
                var sid = -1L; var pos = -1L
                while (q < end) {
                    val cid = vint(b, q, true) ?: break
                    val csz = vint(b, q + cid.len, false) ?: break
                    val cd = q + cid.len + csz.len
                    if (cd + csz.value > b.size) break
                    when (cid.value) {
                        ID_SEEK_ID -> sid = vint(b, cd, true)?.value ?: -1
                        ID_SEEK_POS -> { var v = 0L; for (i in 0 until csz.value.toInt()) v = (v shl 8) or (b[cd + i].toLong() and 0xFF); pos = v }
                    }
                    q = (cd + csz.value).toInt()
                }
                if (sid == ID_CUES && pos >= 0) return pos
            }
            p = end
        }
        return null
    }

    // ---------- Conversión ----------
    class Failed(msg: String) : IOException(msg)

    /**
     * Pasa [input] a MP4 en [out] (bloquea hasta terminar). [progress] 0–100; [stop] true = cortar.
     * Devuelve si el audio se tuvo que convertir a AAC.
     */
    fun toMp4(ctx: Context, input: Uri, out: File, stop: () -> Boolean, progress: (Int) -> Unit): Boolean {
        out.parentFile?.mkdirs(); out.delete()
        val thread = HandlerThread("remux").apply { start() }
        val h = Handler(thread.looper)
        val done = CountDownLatch(1)
        var error: ExportException? = null
        var result: ExportResult? = null
        var transformer: Transformer? = null
        try {
            h.post {
                // Si el MKV trae varios audios, el español (latino) primero
                val selector = TrackSelector.Factory { c ->
                    DefaultTrackSelector(c, DefaultTrackSelector.Parameters.Builder(c).setPreferredAudioLanguages("es-419", "es", "spa").build())
                }
                val loader = DefaultAssetLoaderFactory(ctx, DefaultDecoderFactory.Builder(ctx).build(), Clock.DEFAULT,
                    DefaultMediaSourceFactory(ctx), DataSourceBitmapLoader(ctx), selector)
                val t = Transformer.Builder(ctx)
                    .setLooper(thread.looper)
                    .setAssetLoaderFactory(loader)
                    .setMuxerFactory(InAppMp4Muxer.Factory()) // índice al comienzo si cabe; archivos de más de 4 GB
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { result = exportResult; done.countDown() }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { error = exportException; done.countDown() }
                    })
                    .build()
                transformer = t
                // Sin quitar ni cambiar nada: el video se copia tal cual
                t.start(EditedMediaItem.Builder(MediaItem.fromUri(input)).build(), out.absolutePath)
            }
            val holder = ProgressHolder()
            while (!done.await(1, java.util.concurrent.TimeUnit.SECONDS)) {
                if (stop()) { h.post { transformer?.cancel() }; throw IOException("detenido") }
                val l = CountDownLatch(1)
                var p = -1
                h.post { runCatching { if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) p = holder.progress }; l.countDown() }
                l.await(2, java.util.concurrent.TimeUnit.SECONDS)
                if (p >= 0) progress(p)
            }
            error?.let { e -> out.delete(); throw Failed(generateSequence<Throwable>(e) { it.cause }.take(4).mapNotNull { it.message }.joinToString(": ").take(200)) }
            if (!out.exists() || out.length() == 0L) throw Failed("no quedó el archivo convertido")
            return result?.audioConversionProcess == ExportResult.CONVERSION_PROCESS_TRANSCODED
        } catch (e: Exception) {
            out.delete(); throw e
        } finally {
            thread.quitSafely()
        }
    }
}
