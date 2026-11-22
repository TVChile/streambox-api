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

    @Volatile private var delayMs = 0L
    // Trozos cuya PRIMERA conexión se queda colgada 20 s (como videoapi.la, 1 de cada 5)
    private val dripOnce: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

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
                        if (delayMs > 0) Thread.sleep(delayMs)
                        if (dripOnce.remove(path)) Thread.sleep(20_000)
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

    // 1.9.278: un MP4 con el índice (moov) al FINAL: además del comienzo se guarda el índice, así el reproductor no tiene que
    // ir al final del archivo y volver antes de mostrar la primera imagen
    @Test fun archivoConIndiceAlFinal() {
        fun box(type: String, size: Int) = java.nio.ByteBuffer.allocate(8).putInt(size).put(type.toByteArray()).array()
        val mdatSize = 6 * 1024 * 1024; val moovSize = 200 * 1024
        val file = box("ftyp", 24) + ByteArray(16) + box("mdat", mdatSize) + ByteArray(mdatSize - 8) { (it % 251).toByte() } +
            box("moov", moovSize) + ByteArray(moovSize - 8) { 7 }
        val ranges = Collections.synchronizedList(mutableListOf<String>())
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        rd.readLine() ?: return@use
                        var range: String? = null
                        while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter("=").trim() }
                        ranges += range ?: "todo"
                        val (a, b) = range?.split("-")?.let { it[0].toInt() to (it.getOrNull(1)?.takeIf { x -> x.isNotEmpty() }?.toInt() ?: (file.size - 1)) } ?: (0 to file.size - 1)
                        val out = so.getOutputStream()
                        val body = file.copyOfRange(a, minOf(b, file.size - 1) + 1)
                        val head = if (range != null) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $a-${a + body.size - 1}/${file.size}\r\n" else "HTTP/1.1 200 OK\r\n"
                        runCatching { out.write((head + "Content-Length: ${body.size}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n").toByteArray() + body) }
                    }
                }
            }
        }
        val url = "http://127.0.0.1:${srv.localPort}/peli.mp4"
        VideoStart.precache(ctx, url, false, emptyMap(), "ua", 0.0, null, 1080)
        val moovAt = 24 + mdatSize // ftyp (24) + mdat
        // El índice quedó en el equipo: se lee aunque el servidor ya no responda
        val dead = DataSource.Factory { object : DataSource {
            override fun open(dataSpec: DataSpec): Long = throw IOException("sin red")
            override fun read(buffer: ByteArray, offset: Int, length: Int) = throw IOException("sin red")
            override fun getUri(): Uri? = null
            override fun close() {}
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
        } }
        val got = DataSourceInputStream(VideoStart.wrap(ctx, dead).createDataSource(),
            DataSpec.Builder().setUri(Uri.parse(url)).setPosition(moovAt.toLong()).setLength(moovSize.toLong()).build()).use { it.readBytes() }
        assertArrayEquals(ranges.toString(), file.copyOfRange(moovAt, moovAt + moovSize), got)
        srv.close()
    }

    // 22-11 (pedidos en paralelo): al tocar Reproducir, la principal, las listas de video y audio, y los primeros trozos
    // se bajan por pasos JUNTOS (3 viajes, no 5); con cada pedido tardando 0,4 s queda todo en ~1,2 s
    @Test fun arranqueEnParalelo() {
        val port = server()
        delayMs = 400
        val url = "http://127.0.0.1:$port/master.m3u8"
        val t0 = System.currentTimeMillis()
        VideoStart.kickstart(ctx, url, emptyMap(), "ua", 0.0, "Spanish", 1080)
        val base = "http://127.0.0.1:$port/"
        val until = t0 + 6000
        while (!(VideoStart.fullyCached(ctx, base + "mid0.ts") && VideoStart.fullyCached(ctx, base + "es0.ts")) && System.currentTimeMillis() < until) Thread.sleep(20)
        val took = System.currentTimeMillis() - t0
        delayMs = 0
        assertTrue("no quedaron los primeros trozos: $asked", VideoStart.fullyCached(ctx, base + "mid0.ts") && VideoStart.fullyCached(ctx, base + "es0.ts"))
        assertTrue("tardó $took ms (de a uno serían ≥ 2000)", took < 1800)
        assertFalse("bajó lo que el reproductor no usa: $asked", asked.any { it.startsWith("hi") || it.startsWith("en") || it == "mid1.ts" })
    }

    // 1.9.287: «Niña Viuda» (videoapi.la) tardó 19 s: el arranque en paralelo bajaba el primer trozo por UNA conexión y
    // esa conexión se quedó colgada. Ahora va por partes con pedido de respaldo: la colgada se vuelve a pedir por otra
    @Test fun arranqueConTrozoColgado() {
        val port = server()
        dripOnce += "mid0.ts"
        val url = "http://127.0.0.1:$port/master.m3u8"
        val base = "http://127.0.0.1:$port/"
        val t0 = System.currentTimeMillis()
        VideoStart.kickstart(ctx, url, emptyMap(), "ua", 0.0, "Spanish", 1080)
        val until = t0 + 15_000
        while (!VideoStart.fullyCached(ctx, base + "mid0.ts") && System.currentTimeMillis() < until) Thread.sleep(20)
        val took = System.currentTimeMillis() - t0
        assertTrue("no quedó el primer trozo: $asked", VideoStart.fullyCached(ctx, base + "mid0.ts"))
        assertTrue("tardó $took ms esperando la conexión colgada", took < 8_000)
    }
}
