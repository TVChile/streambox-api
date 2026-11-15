package dev.tvchile.app.tv

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ConcurrentHashMap

// Saltos antes del video (1.9.163, pedido del usuario: «que todos los canales abran lo más rápido posible»): varios
// canales pasan por un redirector antes de su lista (redirector.rudo.video → dps.live: TV+, CHV Noticias, T13, ADN;
// dai.google.com: 13 Cultura, 13 Viajes, 13 Cocina; vtrplay: USA Network). Cada salto es una ida y vuelta más
// (0,2–0,8 s) en cada cambio de canal. La dirección final que entregó el redirector se recuerda en memoria 20 min y
// al volver al canal se va directo a ella. Si esa dirección ya no sirve (antes de la primera imagen), se olvida y se
// abre la original (LiveActivity.onPlayerError). 0 peticiones extra: menos, de hecho.
@UnstableApi
object LiveRedirect {
    private const val TTL_MS = 20 * 60_000L
    private class Hit(val url: String, val at: Long)
    private val memo = ConcurrentHashMap<String, Hit>()

    /** La dirección final recordada para [url], o null */
    fun use(url: String): String? {
        val h = memo[url] ?: return null
        if (SystemClock.elapsedRealtime() - h.at > TTL_MS) { memo.remove(url); return null }
        return h.url
    }
    fun has(url: String) = use(url) != null
    fun forget(url: String) { memo.remove(url) }

    /** Se pone en la fuente de datos del reproductor: anota a dónde terminó cada lista que se pidió con un salto */
    val listener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (!isNetwork) return
            val asked = dataSpec.uri.toString()
            if (!asked.contains(".m3u") && !asked.contains(".mpd")) return // solo listas, no los trozos de video
            val got = source.uri?.toString() ?: return
            if (got != asked && memo[got] == null) memo[asked] = Hit(got, SystemClock.elapsedRealtime())
        }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {}
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }
}
