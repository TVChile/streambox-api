package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

// Descarga cada trozo de un HLS (segmentos de ~10 s y hasta 7 MB en videoapi.la) en partes de CHUNK bytes por
// varias conexiones a la vez (como los gestores de descargas). Con una sola conexión y mucha latencia (Chile ↔
// su CDN) no se alcanza la velocidad del video y se traba; en paralelo, sí. Las listas (.m3u8) van por la
// conexión normal (upstream). Si el servidor no acepta pedidos por partes (200 en vez de 206), se usa la
// respuesta entera.
@UnstableApi
class ParallelHttpDataSource(
    private val ua: String,
    private val headers: Map<String, String>,
    private val pool: ExecutorService,
    private val upstream: DataSource,
) : BaseDataSource(true) {
    companion object {
        private const val CHUNK = 1L shl 20 // 1 MB por parte
        private const val CONNECT_MS = 15_000
        private const val READ_MS = 20_000
        private val RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")
    }

    private var spec: DataSpec? = null
    private var delegate: DataSource? = null
    private var parts: List<Future<ByteArray>> = emptyList()
    private var cur: ByteArray? = null
    private var curIdx = 0
    private var curPos = 0
    private var remaining = 0L
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        val path = dataSpec.uri.path.orEmpty()
        if (path.endsWith(".m3u8") || dataSpec.uri.scheme?.startsWith("http") != true) {
            delegate = upstream
            return upstream.open(dataSpec)
        }
        spec = dataSpec
        transferInitializing(dataSpec)
        val start = dataSpec.position
        val wanted = dataSpec.length
        val firstEnd = if (wanted != C.LENGTH_UNSET.toLong()) minOf(start + wanted - 1, start + CHUNK - 1) else start + CHUNK - 1
        // 1.ª parte (a la vez dice el tamaño total)
        val (first, total) = fetch(dataSpec, start, firstEnd)
        val end = when {
            first.whole -> start + first.bytes.size - 1
            wanted != C.LENGTH_UNSET.toLong() -> start + wanted - 1
            total > 0 -> total - 1
            else -> start + first.bytes.size - 1
        }
        val list = mutableListOf<Future<ByteArray>>(FutureTask(Callable { first.bytes }).also { it.run() })
        var from = start + first.bytes.size
        while (from <= end) {
            val a = from
            val b = minOf(end, from + CHUNK - 1)
            list += pool.submit(Callable { fetchRetry(dataSpec, a, b) })
            from = b + 1
        }
        parts = list
        remaining = end - start + 1
        started = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        delegate?.let { return it.read(buffer, offset, length) }
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        var c = cur
        while (c == null || curPos >= c.size) {
            if (curIdx >= parts.size) return C.RESULT_END_OF_INPUT
            c = try {
                parts[curIdx].get()
            } catch (e: ExecutionException) {
                val cause = e.cause
                throw if (cause is HttpDataSource.HttpDataSourceException) cause
                else HttpDataSource.HttpDataSourceException.createForIOException(cause as? IOException ?: IOException(cause), spec!!, HttpDataSource.HttpDataSourceException.TYPE_READ)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
            cur = c
            curIdx++
            curPos = 0
        }
        val n = minOf(length.toLong(), (c.size - curPos).toLong(), remaining).toInt()
        System.arraycopy(c, curPos, buffer, offset, n)
        curPos += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = delegate?.uri ?: spec?.uri

    override fun close() {
        delegate?.let {
            delegate = null
            it.close()
            return
        }
        parts.forEach { it.cancel(true) }
        parts = emptyList()
        cur = null
        curIdx = 0
        curPos = 0
        if (started) {
            started = false
            transferEnded()
        }
        spec = null
    }

    private class Part(val bytes: ByteArray, val whole: Boolean)

    private fun fetchRetry(s: DataSpec, from: Long, to: Long): ByteArray =
        try {
            fetch(s, from, to).first.bytes
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            throw e
        } catch (e: IOException) {
            fetch(s, from, to).first.bytes // un corte en una parte: se reintenta una vez
        }

    // Una parte [from, to]. Devuelve los bytes y el tamaño total del archivo (o -1 si no se sabe)
    private fun fetch(s: DataSpec, from: Long, to: Long): Pair<Part, Long> {
        val conn = try {
            (URL(s.uri.toString()).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_MS
                readTimeout = READ_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", ua)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                s.httpRequestHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                setRequestProperty("Range", "bytes=$from-$to")
            }
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, s, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        }
        try {
            val code = conn.responseCode
            if (code != 200 && code != 206) {
                val body = runCatching { conn.errorStream?.use { it.readBytes() } }.getOrNull() ?: ByteArray(0)
                throw HttpDataSource.InvalidResponseCodeException(code, conn.responseMessage, null, conn.headerFields, s, body)
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            if (code == 200) {
                // Sin pedidos por partes: vino el archivo entero
                val skip = from.coerceAtMost(bytes.size.toLong()).toInt()
                return Part(bytes.copyOfRange(skip, bytes.size), true) to bytes.size.toLong()
            }
            val total = RANGE.find(conn.getHeaderField("Content-Range").orEmpty())?.groupValues?.get(3)?.toLongOrNull() ?: -1L
            return Part(bytes, false) to total
        } catch (e: HttpDataSource.HttpDataSourceException) {
            throw e
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, s, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        } finally {
            conn.disconnect()
        }
    }
}
