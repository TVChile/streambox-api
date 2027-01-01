package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

// 22-11 (optimización, pedido del usuario: «hazlo»): el reproductor le pide el video DIRECTO a OkHttp. Antes iba por
// DefaultHttpDataSource → HttpURLConnection → OkUrlFactory → OkHttp: una capa intermedia de Android que traduce cada
// pedido, copia las cabeceras dos veces y arma objetos de más en cada trozo (varios por segundo). Ahora es el mismo
// cliente de siempre (Net.client: mismo DNS para sitios bloqueados, mismas conexiones guardadas para reusar), sin la
// capa del medio. Se porta igual que DefaultHttpDataSource: mismas cabeceras, rango, saltos entre http y https,
// 416 = «no queda nada», servidor que ignora el rango (salta lo que sobra) y los mismos errores para el reproductor.
// 0 peticiones nuevas.
@UnstableApi
class OkDataSource private constructor(
    private val client: OkHttpClient,
    private val split: (() -> OkHttpClient)?, // 26-12: conexiones separadas para un servidor de video lento (Net.splits)
    private val userAgent: String?,
    private val defaults: HttpDataSource.RequestProperties,
    private val gate: Int = -1, // 29-12: 0 o 1 = pide su lugar en el servidor (HostGate); -1 = no (Nuve+, En vivo, licencias)
) : BaseDataSource(true), HttpDataSource {

    /** Igual que DefaultHttpDataSource.Factory (mismos nombres), para cambiarlo sin tocar nada más. */
    class Factory : HttpDataSource.Factory {
        private val defaults = HttpDataSource.RequestProperties()
        private var ua: String? = null
        private var connectMs = 8000L
        private var readMs = 8000L
        private var listener: TransferListener? = null
        @Volatile private var built: OkHttpClient? = null
        @Volatile private var quick: OkHttpClient? = null
        private var live = false
        private var gate = -1
        /** Pide su lugar en el servidor antes de conectar (HostGate): 0 = el reproductor, 1 = adelanto. */
        fun setGate(prio: Int) = apply { gate = prio }
        private var quickReadMs = 0L
        /** En vivo (08-12): HTTP/1.1 con su propio guardado de conexiones (Net.liveClient). */
        fun setLive() = apply { live = true; built = null; quick = null }
        /** Mientras [useQuick] diga que sí (el canal aún no se ve), los pedidos nuevos esperan como mucho [ms] sin
         *  recibir nada: una conexión trabada se deja enseguida y el reintento va por otra. */
        @Volatile var useQuick: () -> Boolean = { false }
        fun setQuickReadMs(ms: Int, cond: () -> Boolean) = apply { quickReadMs = ms.toLong(); useQuick = cond; quick = null }

        fun setUserAgent(ua: String?) = apply { this.ua = ua }
        fun setConnectTimeoutMs(ms: Int) = apply { connectMs = ms.toLong(); built = null }
        fun setReadTimeoutMs(ms: Int) = apply { readMs = ms.toLong(); built = null }
        fun setTransferListener(l: TransferListener?) = apply { listener = l }
        // OkHttp sigue los saltos entre http y https siempre (como allowCrossProtocolRedirects = true)
        @Suppress("UNUSED_PARAMETER") fun setAllowCrossProtocolRedirects(allow: Boolean) = this
        override fun setDefaultRequestProperties(props: Map<String, String>) = apply { defaults.clearAndSet(props) }

        // newBuilder comparte las conexiones guardadas y el DNS del cliente de la app: solo cambian los tiempos
        private fun base(): OkHttpClient = if (live) Net.liveClient else Net.client
        private fun client(): OkHttpClient {
            if (quickReadMs > 0 && useQuick()) return quick ?: base().newBuilder()
                .connectTimeout(minOf(connectMs, quickReadMs + 2000), TimeUnit.MILLISECONDS).readTimeout(quickReadMs, TimeUnit.MILLISECONDS)
                .build().also { quick = it }
            return built ?: base().newBuilder()
                .connectTimeout(connectMs, TimeUnit.MILLISECONDS).readTimeout(readMs, TimeUnit.MILLISECONDS)
                .build().also { built = it }
        }

        private var builtSplit: OkHttpClient? = null
        private fun splitClient() = builtSplit ?: Net.splitClient.newBuilder().connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS).build().also { builtSplit = it }

        override fun createDataSource(): OkDataSource =
            OkDataSource(client(), if (live) null else ({ splitClient() }), ua, defaults, gate).also { ds -> listener?.let { ds.addTransferListener(it) } }
    }

    private val props = HttpDataSource.RequestProperties()
    private var spec: DataSpec? = null
    private var response: Response? = null
    private var call: Call? = null
    private var stream: InputStream? = null
    private var opened = false
    private var toSkip = 0L
    private var wholeOnly = false
    private var toRead = 0L
    private var readSoFar = 0L

    override fun getUri(): Uri? = response?.let { Uri.parse(it.request().url().toString()) } ?: spec?.uri
    override fun getResponseCode(): Int = response?.code() ?: -1
    override fun getResponseHeaders(): Map<String, List<String>> = response?.headers()?.toMultimap() ?: emptyMap()
    override fun setRequestProperty(name: String, value: String) { props.set(name, value) }
    override fun clearRequestProperty(name: String) { props.remove(name) }
    override fun clearAllRequestProperties() { props.clear() }

    private var slot: HostGate.Slot? = null
    private fun free() { slot?.let { slot = null; HostGate.release(it) } }

    // 29-12: con [gate], un rechazo por demasiadas conexiones a la vez no es un error: se espera y se pide otra vez
    override fun open(dataSpec: DataSpec): Long {
        if (gate < 0) return open0(dataSpec)
        free()
        var tries = 0
        while (true) {
            val sl = HostGate.acquire(dataSpec.uri.host, gate)
            slot = sl
            sl.onCut { call?.cancel() }
            try {
                return open0(dataSpec).also { HostGate.ok(sl) }
            } catch (e: IOException) {
                val rest = if (e is InvalidResponseCodeException && e.responseCode in intArrayOf(403, 429, 503) && !HostGate.firm(dataSpec.uri.host, e.responseCode)) { HostGate.refused(sl); HostGate.denied(sl, tries++) } else -1L
                free()
                if (sl.preempted) throw InterruptedIOException("cedió su lugar")
                if (rest < 0) throw e
                try { Thread.sleep(rest * (gate + 1)) } catch (x: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
            }
        }
    }

    private fun open0(dataSpec: DataSpec): Long {
        spec = dataSpec
        readSoFar = 0; toSkip = 0
        transferInitializing(dataSpec)
        val req = buildRequest(dataSpec)
        val resp: Response
        try {
            val c = if (split != null && Net.splits(dataSpec.uri.host, defaults.snapshot + props.snapshot)) split.invoke() else client
            call = c.newCall(req)
            resp = call!!.execute()
        } catch (e: IOException) {
            throw openError(e, dataSpec)
        }
        response = resp
        val code = resp.code()
        val body = resp.body()
        if (code !in 200..299) {
            if (code == 416) {
                // Se pidió desde el final del archivo: no queda nada (no es un error), como DefaultHttpDataSource
                val size = HttpUtil.getDocumentSize(resp.header("Content-Range"))
                if (dataSpec.position == size) {
                    closeQuietly()
                    opened = true
                    transferStarted(dataSpec)
                    return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else 0
                }
            }
            val bytes = runCatching { body?.bytes() }.getOrNull() ?: ByteArray(0)
            val headers = resp.headers().toMultimap()
            closeQuietly()
            val cause = if (code == 416) DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) else null
            throw InvalidResponseCodeException(code, resp.message(), cause, headers, dataSpec, bytes)
        }
        // El servidor ignoró el rango (respondió 200 entero): se salta lo que no se pidió
        // (25-12: ok.ru responde 200 aunque SÍ entrega la parte pedida; lo dice su Content-Range: no hay nada que saltar)
        if (wholeOnly && !ParallelHttpDataSource.isWhole(code, resp.header("Content-Range"))) {
            closeQuietly()
            throw HttpDataSourceException(IOException("el servidor solo entrega una parte del trozo"), dataSpec, PlaybackException.ERROR_CODE_IO_UNSPECIFIED, HttpDataSourceException.TYPE_OPEN)
        }
        if (dataSpec.position != 0L && ParallelHttpDataSource.isWhole(code, resp.header("Content-Range"))) toSkip = dataSpec.position
        val gzip = resp.header("Content-Encoding")?.equals("gzip", true) == true
        toRead = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length
        else if (gzip) C.LENGTH_UNSET.toLong()
        else {
            val len = HttpUtil.getContentLength(resp.header("Content-Length"), resp.header("Content-Range"))
            if (len != C.LENGTH_UNSET.toLong()) len - toSkip else C.LENGTH_UNSET.toLong()
        }
        stream = body?.byteStream()
        opened = true
        transferStarted(dataSpec)
        try {
            skipFully(toSkip, dataSpec)
        } catch (e: HttpDataSourceException) {
            closeQuietly(); throw e
        }
        return toRead
    }

    private fun buildRequest(ds: DataSpec): Request {
        val b = Request.Builder().url(ds.uri.toString())
        for ((k, v) in defaults.snapshot) b.header(k, v)
        for ((k, v) in props.snapshot) b.header(k, v)
        for ((k, v) in ds.httpRequestHeaders) b.header(k, v)
        // 01-01 («Gnula está ultramega pegado»): la caché de Vidara guarda lo PRIMERO que se pide de un trozo y después lo entrega a
        // todos: lo que escucha para calzar los subtítulos pedía «desde la mitad» y el reproductor quedaba recibiendo solo esa mitad
        // (42 s parado). A esos servidores se les pide siempre el trozo entero y se salta lo que no hace falta
        wholeOnly = !ds.uri.path.orEmpty().endsWith(".m3u8") && ParallelHttpDataSource.isWholeOnly(ds, HashMap(defaults.snapshot).apply { putAll(props.snapshot) })
        if (!wholeOnly) HttpUtil.buildRangeRequestHeader(ds.position, ds.length)?.let { b.header("Range", it) }
        userAgent?.let { b.header("User-Agent", it) }
        // Sin gzip salvo que el reproductor lo permita (los trozos de video no se comprimen y el largo debe calzar)
        if (!ds.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) b.header("Accept-Encoding", "identity")
        val body = ds.httpBody
        when {
            body != null -> b.method(ds.httpMethodString, RequestBody.create(null as MediaType?, body))
            ds.httpMethod == DataSpec.HTTP_METHOD_POST -> b.method("POST", RequestBody.create(null as MediaType?, ByteArray(0)))
            else -> b.method(ds.httpMethodString, null)
        }
        return b.build()
    }

    private fun openError(e: IOException, ds: DataSpec): HttpDataSourceException {
        val code = when (e) {
            is SocketTimeoutException -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            is UnknownHostException -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            is InterruptedIOException -> PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            else -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        }
        return HttpDataSourceException(e, ds, code, HttpDataSourceException.TYPE_OPEN)
    }

    private fun skipFully(n: Long, ds: DataSpec) {
        if (n <= 0) return
        val buf = ByteArray(16 * 1024)
        var left = n
        val s = stream ?: return
        try {
            while (left > 0) {
                val r = s.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                if (r == -1) throw HttpDataSourceException(ds, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, HttpDataSourceException.TYPE_OPEN)
                left -= r
                bytesTransferred(r)
                if (gate != 1) ParallelHttpDataSource.received.addAndGet(r.toLong())
            }
        } catch (e: IOException) {
            if (e is HttpDataSourceException) throw e
            throw HttpDataSourceException(e, ds, PlaybackException.ERROR_CODE_IO_UNSPECIFIED, HttpDataSourceException.TYPE_OPEN)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        var len = length
        if (toRead != C.LENGTH_UNSET.toLong()) {
            val left = toRead - readSoFar
            if (left == 0L) return C.RESULT_END_OF_INPUT
            len = minOf(len.toLong(), left).toInt()
        }
        val s = stream ?: return C.RESULT_END_OF_INPUT
        val r = try { s.read(buffer, offset, len) } catch (e: IOException) {
            // 11-12: un trozo de GTD que se corta a mitad: el próximo pedido va a otro servidor hermano (LiveEdges)
            dev.tvchile.app.tv.LiveEdges.readFailed(response, e)
            if (slot?.preempted == true) throw InterruptedIOException("cedió su lugar") // el reproductor lo necesitaba
            throw HttpDataSourceException.createForIOException(e, spec ?: DataSpec(Uri.EMPTY), HttpDataSourceException.TYPE_READ)
        }
        if (r == -1) return C.RESULT_END_OF_INPUT
        readSoFar += r
        bytesTransferred(r)
        if (gate != 1) ParallelHttpDataSource.received.addAndGet(r.toLong()) // 05-12: vigilante de arranque (¿llega algo?). 29-12: lo de fondo (gate 1: subtítulos, mejor imagen) no cuenta: hacía parecer viva a una fuente muda
        return r
    }

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
            closeQuietly()
        } else closeQuietly()
        free()
        response = null
        spec = null
    }

    private fun closeQuietly() {
        runCatching { stream?.close() }
        runCatching { response?.body()?.close() }
        stream = null
        call = null
    }
}
