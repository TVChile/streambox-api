package dev.tvchile.app

import android.os.Process
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

// 20-12 (el usuario: «One Piece la última temporada no carga!!!»). Los capítulos nuevos de One Piece solo están en
// AnimeNeon (japonés), en Filemoon, y Filemoon solo entrega el video de verdad a su propio reproductor: la app lo abre
// en la ventana escondida (CineCalidad.capture). En la casa del usuario esa ventana quedaba SIEMPRE en blanco: los
// reportes «ventana» traían la página en «about:blank», sin ningún pedido después de la página, sin error y con el
// agente de fábrica del navegador (la página nunca llegó a abrirse); desde la sesión, con Chromium, la misma página da
// el video en 6 s. Es lo de GnulaHD (1.9.196): el proveedor de internet bloquea el dominio de Filemoon cambiando su
// dirección en SU DNS por la de su servidor de bloqueo (con el certificado de otro sitio); la app ya lo esquiva en sus
// propios pedidos (Net: DNS cifrado), pero el navegador del equipo usa el DNS del equipo, ve el certificado ajeno y
// cancela la página sin avisar nada (el error de certificado no pasa por onReceivedError).
//
// Arreglo: mientras la ventana está abierta y su sitio está bloqueado, el navegador del equipo sale por un túnel en
// 127.0.0.1 (ProxyController de androidx.webkit). El túnel solo hace el CONNECT: busca la dirección con el DNS de la
// app (Net.dns: la del DNS del equipo, salvo los sitios bloqueados, que van por DNS cifrado) y pasa los bytes tal cual.
// La conexión segura sigue siendo del navegador de punta a punta (él revisa el certificado; el túnel no ve nada), así
// que pedidos, cuerpos, cookies y todo lo que hace la página funcionan como siempre. Solo HTTPS; solo durante la
// ventana (después se quita y se cierra). Navegadores del equipo sin esa función (muy viejos): como antes.
// Consumo: 0 API; 1 consulta de DNS cifrado por sitio bloqueado (30 min en memoria); nada más que lo que ya pedía la página.
object WebTunnel {
    private const val TAG = "WebTunnel"
    private const val IDLE_MS = 120_000
    private const val CONNECT_MS = 8_000
    private val lock = Any()
    @Volatile private var server: ServerSocket? = null
    private val sockets: MutableSet<Socket> = java.util.Collections.newSetFromMap(ConcurrentHashMap())
    /** Lo que pasa por el túnel (para el reporte de la ventana): sitio → «cifrado»/«normal». */
    @Volatile var onHost: ((String, Boolean) -> Unit)? = null

    /** ¿El navegador del equipo deja desviar su salida? (WebView 72+, casi todos) */
    fun supported(): Boolean = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) }.getOrDefault(false)

    /** Enciende el puerto local (si no estaba) y devuelve su número. Toca la red: nunca desde la pantalla. */
    internal fun start(): Int = synchronized(lock) {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = ss
        Bg.thread("tunel", Process.THREAD_PRIORITY_DEFAULT) { accept(ss) }
        ss.localPort
    }

    /** Apaga el puerto y corta todo lo que seguía abierto. */
    internal fun stop() = synchronized(lock) {
        runCatching { server?.close() }
        server = null
        sockets.toList().forEach { runCatching { it.close() } }
        sockets.clear()
    }

    /**
     * Desvía el navegador del equipo (todas sus ventanas, solo HTTPS) al túnel. true si quedó puesto. Se llama con una
     * ventana ya creada (el motor del navegador tiene que estar cargado).
     */
    suspend fun enable(): Boolean {
        if (!supported()) return false
        val port = withContext(Dispatchers.IO) { runCatching { start() }.getOrNull() } ?: return false
        val ready = CompletableDeferred<Unit>()
        val ok = withContext(Dispatchers.Main) {
            runCatching {
                val cfg = ProxyConfig.Builder().addProxyRule("127.0.0.1:$port", ProxyConfig.MATCH_HTTPS).build()
                ProxyController.getInstance().setProxyOverride(cfg, { it.run() }) { ready.complete(Unit) }
            }.onFailure { Log.w(TAG, "no se pudo desviar el navegador: $it") }.isSuccess
        }
        if (!ok) { withContext(Dispatchers.IO) { stop() }; return false }
        withTimeoutOrNull(2_000) { ready.await() }
        return true
    }

    /** Quita el desvío (el navegador vuelve a salir directo) y apaga el túnel. */
    suspend fun disable() {
        val done = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            runCatching { ProxyController.getInstance().clearProxyOverride({ it.run() }) { done.complete(Unit) } }.onFailure { done.complete(Unit) }
        }
        withTimeoutOrNull(1_500) { done.await() }
        withContext(Dispatchers.IO) { stop() }
    }

    private fun accept(ss: ServerSocket) {
        while (!ss.isClosed) {
            val c = try { ss.accept() } catch (_: IOException) { break }
            sockets += c
            Bg.thread("tunel-c", Process.THREAD_PRIORITY_DEFAULT) { handle(c) }
        }
    }

    private fun handle(c: Socket) {
        var up: Socket? = null
        try {
            c.soTimeout = 15_000
            val inp = c.getInputStream()
            val out = c.getOutputStream()
            val head = readHead(inp) ?: return
            val parts = head.substringBefore("\r\n").split(' ')
            if (parts.size < 2 || !parts[0].equals("CONNECT", true)) { reply(out, "405 Method Not Allowed"); return }
            val (host, port) = authority(parts[1]) ?: run { reply(out, "400 Bad Request"); return }
            val ips = try { Net.dns.lookup(host) } catch (_: Exception) { reply(out, "502 Bad Gateway"); return }
            val s = connect(ips, port) ?: run { reply(out, "502 Bad Gateway"); return }
            up = s
            sockets += s
            runCatching { onHost?.invoke(host, Net.isBlocked(host)) }
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            out.flush()
            c.soTimeout = IDLE_MS
            s.soTimeout = IDLE_MS
            Bg.thread("tunel-b", Process.THREAD_PRIORITY_DEFAULT) { pump(s.getInputStream(), out, c, s) }
            pump(inp, s.getOutputStream(), c, s)
        } catch (_: Exception) {
            close(c, up)
        } finally {
            if (up == null) close(c, null)
        }
    }

    /** Lee la cabecera del pedido al túnel de a un byte (así no se come nada de lo que viene después). */
    internal fun readHead(inp: InputStream): String? {
        val b = StringBuilder()
        while (b.length < 8192) {
            val x = inp.read()
            if (x < 0) return null
            b.append(x.toChar())
            if (b.endsWith("\r\n\r\n")) return b.toString()
        }
        return null
    }

    /** «sitio:puerto» o «[ipv6]:puerto» (sin puerto, 443). */
    internal fun authority(a: String): Pair<String, Int>? {
        if (a.startsWith("[")) {
            val end = a.indexOf(']').takeIf { it > 0 } ?: return null
            val port = a.substring(end + 1).removePrefix(":").toIntOrNull() ?: 443
            return a.substring(1, end) to port
        }
        val i = a.lastIndexOf(':')
        val host = if (i > 0) a.substring(0, i) else a
        val port = if (i > 0) a.substring(i + 1).toIntOrNull() ?: return null else 443
        if (host.isEmpty() || host.contains(':') || port !in 1..65535) return null
        return host to port
    }

    private fun connect(ips: List<InetAddress>, port: Int): Socket? {
        for (ip in ips.take(3)) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(ip, port), CONNECT_MS)
                s.tcpNoDelay = true
                return s
            } catch (_: IOException) { runCatching { s.close() } }
        }
        return null
    }

    private fun pump(from: InputStream, to: OutputStream, a: Socket, b: Socket?) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                to.write(buf, 0, n)
                to.flush()
            }
        } catch (_: IOException) {
        } finally {
            close(a, b)
        }
    }

    private fun reply(out: OutputStream, status: String) = runCatching {
        out.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun close(a: Socket, b: Socket?) {
        runCatching { a.close() }; sockets -= a
        if (b != null) { runCatching { b.close() }; sockets -= b }
    }
}
