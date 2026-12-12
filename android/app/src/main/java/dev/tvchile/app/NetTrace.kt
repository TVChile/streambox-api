package dev.tvchile.app

import android.os.SystemClock
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * En qué se va el tiempo de cada pedido por internet mientras parte un video (12-12, el usuario: «se demora en abrir»;
 * «WWE King and Queen of the Ring» tardó 57 s y el reporte solo decía que la 1.ª lista —un texto de 2 KB— demoró 21,5 s,
 * sin saber si fue conectar, cifrar, esperar al servidor o bajar).
 *
 * Desde que se toca Reproducir hasta que el video se ve (o 90 s), cada pedido de la app (API, fuentes, servidor del
 * video; no las imágenes) anota: a los cuántos ms empezó, DNS, conexión, cifrado, cuánto tardó la respuesta en empezar,
 * cuánto bajó y el total, si reusó una conexión abierta y qué parte de la app lo hizo (reproductor, arranque, adelanto…).
 * Va en el reporte «reproducir» (`red`, hasta 20 pedidos; solo si tardó más de 6 s o falló). Solo mide: no cambia nada. 0 peticiones.
 */
object NetTrace {
    private const val MAX = 20
    private const val WINDOW_MS = 90_000L
    // Imágenes y la web: no dicen nada del arranque del video (y serían decenas)
    private val SKIP = Regex("""(^|\.)(image\.tmdb\.org|metahub\.space|tvchile\.pages\.dev)$""")

    @Volatile private var t0 = 0L
    @Volatile private var open = false
    private val rows = ArrayList<String>()
    @Volatile private var dropped = 0

    /** Se abre la ventana: lo que pase desde `startedAt` (elapsedRealtime) cuenta. */
    fun begin(startedAt: Long) = synchronized(rows) { t0 = startedAt; open = true; rows.clear(); dropped = 0 }

    /** Se cierra la ventana y devuelve lo anotado (texto por pedido). */
    fun end(): List<String> = synchronized(rows) {
        open = false
        rows.toList().let { if (dropped > 0) it + "(+$dropped más)" else it }
    }

    private fun active() = open && SystemClock.elapsedRealtime() - t0 < WINDOW_MS

    val factory = EventListener.Factory { call ->
        val host = call.request().url().host()
        if (!active() || SKIP.containsMatchIn(host)) EventListener.NONE else Trace(host, call.request().url().encodedPath(), Thread.currentThread().name)
    }

    private class Trace(val host: String, val path: String, val thread: String) : EventListener() {
        val start = SystemClock.elapsedRealtime()
        var dns = -1L; var dnsAt = 0L
        var tcp = -1L; var tcpAt = 0L
        var tls = -1L; var tlsAt = 0L
        var headersAt = 0L; var resp = -1L
        var bytes = -1L
        var reused = true

        private fun now() = SystemClock.elapsedRealtime()
        override fun dnsStart(call: Call, domainName: String) { dnsAt = now() }
        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) { dns = now() - dnsAt }
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { tcpAt = now(); reused = false }
        override fun secureConnectStart(call: Call) { tls = -1; tlsAt = now(); if (tcp < 0) tcp = tlsAt - tcpAt }
        override fun secureConnectEnd(call: Call, handshake: Handshake?) { tls = now() - tlsAt }
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) { if (tcp < 0) tcp = now() - tcpAt }
        override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
            if (tcp < 0) tcp = now() - tcpAt
        }
        override fun connectionAcquired(call: Call, connection: Connection) {}
        override fun requestHeadersStart(call: Call) { headersAt = now() }
        override fun responseHeadersStart(call: Call) { if (headersAt > 0) resp = now() - headersAt }
        override fun responseBodyEnd(call: Call, byteCount: Long) { bytes = byteCount }
        override fun callEnd(call: Call) = done(null)
        override fun callFailed(call: Call, ioe: IOException) = done(ioe)

        private fun done(e: IOException?) {
            val end = now()
            val sb = StringBuilder()
            sb.append('+').append(start - t0).append(" ").append(short(host)).append(' ').append(kind(path))
            if (bytes >= 0) sb.append(' ').append(if (bytes >= 10_240) "${bytes / 1024}KB" else "${bytes}B")
            if (reused) sb.append(" reusa") else {
                if (dns >= 0) sb.append(" dns").append(dns)
                if (tcp >= 0) sb.append(" tcp").append(tcp)
                if (tls >= 0) sb.append(" tls").append(tls)
            }
            if (resp >= 0) sb.append(" resp").append(resp)
            sb.append(" tot").append(end - start)
            if (e != null) sb.append(" ERROR ").append(e.javaClass.simpleName).append(": ").append(e.message?.take(50))
            sb.append(" (").append(who(thread)).append(')')
            synchronized(rows) {
                if (!open) return
                if (rows.size < MAX) rows.add(sb.toString()) else dropped++
            }
        }
    }

    private fun short(h: String): String = h.split('.').let { if (it.size > 2) it.takeLast(3).joinToString(".") else h }.take(40)

    private fun kind(p: String): String {
        val name = p.substringAfterLast('/')
        return when {
            name.endsWith(".m3u8") -> if (name.startsWith("master") || name.contains("urlset")) "principal" else "lista"
            name.endsWith(".ts") || name.endsWith(".m4s") || name.endsWith(".mp4") || name.endsWith(".css") || name.endsWith(".html") && p.contains("/hls") -> "trozo"
            p.startsWith("/v1/") -> "api" + p.removePrefix("/v1").substringAfterLast('/').let { if (it.length in 1..12) " $it" else "" }
            else -> name.take(24).ifEmpty { "/" }
        }
    }

    // Qué parte de la app hizo el pedido (por el nombre del hilo)
    private fun who(t: String): String = when {
        t.startsWith("ExoPlayer") || t.contains("Loader") -> "reproductor"
        t.startsWith("arranque") -> "arranque"
        t.startsWith("adelanto") -> "adelanto"
        t.startsWith("preparar") -> "preparar"
        else -> t.take(18)
    }
}
