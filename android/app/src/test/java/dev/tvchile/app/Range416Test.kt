package dev.tvchile.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

// 1.9.248 (reportes de trabadas: «Response code: 416» en videoapi.la): pedir un trozo desde su final (lo anterior ya
// estaba en el disco) no es un error, es «no queda nada»; y un trozo bajado por adelantado no cuenta como velocidad de
// internet (el reproductor creía tener cientos de Mb/s y subía a una calidad que no alcanzaba)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Range416Test {
    private lateinit var srv: ServerSocket
    private val body = ByteArray(300_000) { (it % 251).toByte() }

    @Before fun up() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.use { so ->
                            val rd = so.getInputStream().bufferedReader()
                            rd.readLine() ?: return@use
                            var range = ""
                            while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim() }
                            val (a, b) = range.removePrefix("bytes=").split('-').map { it.toLong() }
                            val out = so.getOutputStream()
                            if (a >= body.size) {
                                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${body.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            } else {
                                val end = minOf(b, body.size - 1L)
                                val part = body.copyOfRange(a.toInt(), end.toInt() + 1)
                                out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${part.size}\r\nContent-Range: bytes $a-$end/${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(part)
                            }
                            out.flush()
                        }
                    }
                }
            }
        }
    }

    @After fun down() { srv.close() }

    private fun source(prefetcher: HlsPrefetcher = HlsPrefetcher()) =
        ParallelHttpDataSource("UA", emptyMap(), Executors.newFixedThreadPool(2), prefetcher, DefaultHttpDataSource.Factory().createDataSource())

    @Test fun desdeElFinalNoEsError() {
        val ds = source()
        val len = ds.open(DataSpec.Builder().setUri(Uri.parse("http://127.0.0.1:${srv.localPort}/seg.ts")).setPosition(body.size.toLong()).build())
        assertEquals(0L, len)
        assertEquals(C.RESULT_END_OF_INPUT, ds.read(ByteArray(10), 0, 10))
        ds.close()
    }

    @Test fun loBajadoPorAdelantadoNoCuentaComoVelocidad() {
        val pf = HlsPrefetcher()
        val url = "http://127.0.0.1:${srv.localPort}/seg2.ts"
        pf.onPlaylist("http://127.0.0.1:${srv.localPort}/list.m3u8", "#EXTM3U\n#EXTINF:10,\nseg1.ts\n#EXTINF:10,\nseg2.ts\n")
        // seg1 abre y deja seg2 bajándose por adelantado
        val first = source(pf)
        first.open(DataSpec(Uri.parse("http://127.0.0.1:${srv.localPort}/seg1.ts"))); first.close()
        Thread.sleep(1500)
        val counted = AtomicLong()
        val ds = source(pf)
        ds.addTransferListener(object : TransferListener {
            override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) { counted.addAndGet(bytesTransferred.toLong()) }
            override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        })
        ds.open(DataSpec(Uri.parse(url)))
        val buf = ByteArray(65536); var got = 0L
        while (true) { val n = ds.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; got += n }
        ds.close()
        assertEquals(body.size.toLong(), got)
        assertEquals(0L, counted.get()) // ya estaba bajado: no es velocidad de internet
        pf.shutdown()
    }
}
