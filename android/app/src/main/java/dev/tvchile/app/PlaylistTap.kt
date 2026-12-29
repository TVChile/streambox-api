package dev.tvchile.app

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream

// 06-12 (el usuario: «GnulaHD se pega mucho»; reportes de trabadas de «One Piece: Heroines», Vidara, 1080p de 5 Mb/s
// con ~2 Mb/s por conexión: «disco 0, bajando 0», o sea el adelanto al disco NO bajaba nada y el reproductor pedía de a
// un trozo por una conexión). Causa: desde el arranque en paralelo (VideoStart.kickstart, 22-11) la lista de trozos del
// video queda en el disco ANTES de que el reproductor la pida; el reproductor la lee del disco y ParallelHttpDataSource
// (que era quien avisaba las listas al HlsPrefetcher → ReadAhead) nunca la ve. Este paso va por FUERA del disco y avisa
// cada lista m3u8 que lee el reproductor, venga de donde venga (internet, disco o memoria). 0 pedidos nuevos.
class PlaylistTap(private val inner: DataSource, private val onPlaylist: (String, String) -> Unit) : DataSource {
    companion object {
        private const val MAX_BYTES = 4 * 1024 * 1024 // una lista nunca pesa tanto: si pasa, no se guarda

        fun wrap(up: DataSource.Factory, onPlaylist: (String, String) -> Unit) = DataSource.Factory { PlaylistTap(up.createDataSource(), onPlaylist) }

        fun isPlaylist(uri: Uri?) = uri?.path.orEmpty().endsWith(".m3u8", ignoreCase = true)
    }

    private var uri: Uri? = null
    private var buf: ByteArrayOutputStream? = null
    private var whole = false

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        // Solo la lista ENTERA (desde el comienzo): un pedazo suelto no sirve para saber los trozos
        whole = dataSpec.position == 0L
        buf = if (whole && isPlaylist(dataSpec.uri)) ByteArrayOutputStream() else null
        return inner.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = inner.read(buffer, offset, length)
        buf?.let { b -> if (n > 0) { if (b.size() + n > MAX_BYTES) buf = null else b.write(buffer, offset, n) } }
        return n
    }

    override fun getUri(): Uri? = inner.uri

    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

    override fun close() {
        val b = buf
        val u = uri
        buf = null
        try { inner.close() } finally {
            if (b != null && u != null && b.size() > 0) runCatching {
                val text = b.toString(Charsets.UTF_8.name())
                if (text.contains("#EXTINF") || text.contains("#EXT-X-STREAM-INF")) onPlaylist(u.toString(), text)
            }
        }
    }
}
