package dev.tvchile.app

import android.os.SystemClock
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * En qué se va el tiempo de cada imagen que llega por internet (16-12, el usuario: «las imágenes del carrusel, logos y
 * pósters se demoran en cargar»; los reportes solo decían que el fondo de la ficha salía 2,4–2,9 s después de abrirla en
 * la TV box, sin saber si fue la fila de Glide, conectar, el servidor o bajarla).
 *
 * Cada pedido del cliente de imágenes (Net.imageClient) anota cuándo empezó, cuánto tardó en conectar (0 si reusó una
 * conexión abierta), cuándo llegó la respuesta, cuándo terminó de bajar y cuánto pesó. Quien muestra la imagen (ficha,
 * banner del Catálogo) lo busca por su dirección y lo manda en su reporte de tiempos. Solo mide: no cambia nada y no
 * guarda nada en el equipo. 0 peticiones.
 */
object ImgStat {
    class T(val url: String) {
        @Volatile var start = 0L; @Volatile var conn = 0L; @Volatile var headers = 0L; @Volatile var end = 0L
        @Volatile var bytes = 0L; @Volatile var failed: String? = null
        private var connAt = 0L
        internal fun connStart() { if (connAt == 0L) connAt = SystemClock.elapsedRealtime() } // desde el DNS
        internal fun connEnd() { if (connAt > 0) conn = SystemClock.elapsedRealtime() - connAt }
    }

    // Las últimas 120 imágenes pedidas (unos KB)
    private val map = object : LinkedHashMap<String, T>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, T>?) = size > 120
    }

    /** Cuándo se bajó la última imagen por internet (elapsedRealtime): si fue hace poco, las conexiones siguen abiertas. */
    @Volatile var lastNetAt = 0L

    /** Lo anotado de esta dirección, si el pedido empezó después de [since] (elapsedRealtime). */
    fun of(url: String?, since: Long = 0L): T? = url?.let { u -> synchronized(map) { map[u] }?.takeIf { it.start >= since } }

    /** Los números de una imagen para un reporte: cola de Glide, conectar, esperar respuesta, bajar, KB y qué pasó después. */
    fun describe(out: org.json.JSONObject, prefix: String, url: String?, askedAt: Long, readyAt: Long) {
        val t = of(url, askedAt) ?: return
        out.put("${prefix}Cola", t.start - askedAt)
        out.put("${prefix}Con", t.conn)
        if (t.headers > 0) out.put("${prefix}Resp", t.headers - t.start)
        if (t.end > 0 && t.headers > 0) out.put("${prefix}Baja", t.end - t.headers)
        if (t.end > 0 && readyAt >= t.end) out.put("${prefix}Deco", readyAt - t.end)
        out.put("${prefix}Kb", t.bytes / 1024)
        t.failed?.let { out.put("${prefix}Falla", it.take(80)) }
    }

    /** De dónde la sacó Glide, en palabras cortas para el reporte. */
    fun source(ds: com.bumptech.glide.load.DataSource): String = when (ds) {
        com.bumptech.glide.load.DataSource.MEMORY_CACHE -> "memoria"
        com.bumptech.glide.load.DataSource.RESOURCE_DISK_CACHE -> "disco"
        com.bumptech.glide.load.DataSource.DATA_DISK_CACHE -> "disco-original"
        com.bumptech.glide.load.DataSource.REMOTE -> "red"
        else -> "equipo"
    }

    val factory = EventListener.Factory { call -> Listener(T(call.request().url().toString())) }

    private class Listener(val t: T) : EventListener() {
        override fun callStart(call: Call) {
            t.start = SystemClock.elapsedRealtime()
            synchronized(map) { map[t.url] = t }
        }
        override fun dnsStart(call: Call, domainName: String) = t.connStart()
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) = t.connStart()
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) = t.connEnd()
        override fun secureConnectEnd(call: Call, handshake: Handshake?) = t.connEnd()
        override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) { t.connEnd(); t.failed = "conectar: ${ioe.javaClass.simpleName}" }
        override fun connectionAcquired(call: Call, connection: Connection) {}
        override fun responseHeadersEnd(call: Call, response: okhttp3.Response) { t.headers = SystemClock.elapsedRealtime() }
        override fun responseBodyEnd(call: Call, byteCount: Long) {
            t.bytes = byteCount; t.end = SystemClock.elapsedRealtime(); lastNetAt = t.end
        }
        override fun callFailed(call: Call, ioe: IOException) { if (t.failed == null) t.failed = "${ioe.javaClass.simpleName}: ${ioe.message ?: ""}" }
    }
}
