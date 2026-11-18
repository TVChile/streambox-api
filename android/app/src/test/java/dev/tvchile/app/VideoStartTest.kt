package dev.tvchile.app

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

// Comienzo del video guardado (1.9.175): la calidad que elegirá el reproductor, el audio latino y ~10 s de trozos
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoStartTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun seg(name: String) = ByteArray(1000) { (name.hashCode() + it).toByte() }

    private fun server(): Int {
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val master = """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="en.m3u8"
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Spanish",LANGUAGE="spa",URI="es.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=1920x1080,AUDIO="a"
hi.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,AUDIO="a"
mid.m3u8
"""
        fun media(p: String) = "#EXTM3U\n" + (0 until 10).joinToString("") { "#EXTINF:4.0,\n${p}$it.ts\n" } + "#EXT-X-ENDLIST\n"
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val path = (rd.readLine() ?: return@use).split(" ")[1].trimStart('/')
                        while ((rd.readLine() ?: "").isNotEmpty()) { }
                        asked += path
                        val b = when {
                            path == "master.m3u8" -> master.toByteArray()
                            path.endsWith(".m3u8") -> media(path.removeSuffix(".m3u8")).toByteArray()
                            else -> seg(path)
                        }
                        so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        return srv.localPort
    }

    @Test fun guardaElComienzo() {
        VideoStart.testUnmetered = true
        val port = server()
        val base = "http://127.0.0.1:$port/"
        VideoStart.precache(ctx, base + "master.m3u8", true, emptyMap(), "ua", 0.0, "Spanish", 1080)
        // La calidad de partida (≤ 2,8 Mb/s o, si no hay, la más baja: mid), el audio latino (es) y 3 trozos de 4 s (≥ 10 s); nada de hi ni del inglés
        assertTrue(asked.toString(), asked.containsAll(listOf("master.m3u8", "mid.m3u8", "es.m3u8", "mid0.ts", "mid1.ts", "mid2.ts", "es0.ts", "es2.ts")))
        assertFalse(asked.any { it.startsWith("hi") || it.startsWith("en") || it == "mid3.ts" })
        assertEquals(3, VideoStart.playlists(base + "master.m3u8").size)
        // El reproductor los lee del equipo aunque el servidor ya no responda
        val dead = DataSource.Factory { object : DataSource {
            override fun open(dataSpec: DataSpec): Long = throw IOException("sin red")
            override fun read(buffer: ByteArray, offset: Int, length: Int) = throw IOException("sin red")
            override fun getUri(): Uri? = null
            override fun close() {}
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
        } }
        val ds = VideoStart.wrap(ctx, dead).createDataSource()
        val got = DataSourceInputStream(ds, DataSpec(Uri.parse(base + "mid1.ts"))).use { it.readBytes() }
        assertArrayEquals(seg("mid1.ts"), got)
    }

    // 1.9.206: también con datos móviles (pedido del usuario: «comienzo guardado con datos»)
    @Test fun conDatosMovilesTambienGuarda() {
        VideoStart.testUnmetered = false
        val port = server()
        VideoStart.precache(ctx, "http://127.0.0.1:$port/master.m3u8", true, emptyMap(), "ua", 0.0, null, 1080)
        assertTrue(asked.toString(), asked.containsAll(listOf("master.m3u8", "mid.m3u8", "mid0.ts")))
        assertFalse(asked.any { it.startsWith("hi") })
        VideoStart.testUnmetered = null
    }
}
