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
        // La calidad de partida (≤ 2,8 Mb/s o, si no hay, la más baja: mid), el audio latino (es) y, con wifi, 5 trozos de 4 s (20 s, 31-12); nada de hi
        assertTrue(asked.toString(), asked.containsAll(listOf("master.m3u8", "mid.m3u8", "es.m3u8", "mid0.ts", "mid1.ts", "mid2.ts", "es0.ts", "es2.ts")))
        // 05-12 (MasterTrim): la lista no dice los CODECS, así que el reproductor baja al prepararse también la lista y el
        // 1.er trozo del original (inglés): quedan en el disco, pero solo ese trozo
        assertTrue(asked.toString(), asked.containsAll(listOf("en.m3u8", "en0.ts")))
        assertFalse(asked.toString(), asked.any { it.startsWith("hi") || it == "en1.ts" || it == "mid5.ts" })
        assertEquals(4, VideoStart.playlists(base + "master.m3u8").size)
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

    // 22-11 (pedidos en paralelo): al tocar Reproducir, la principal y las listas de video y audio se bajan por pasos
    // JUNTOS (2 viajes, no 3). 31-12: también el trozo con que se parte (solo el primero): el reproductor se suma y lo lee a
    // medida que llega (SegShare); entre 1.9.289 y 1.9.595 no se pedía aquí porque lo esperaba entero
    @Test fun arranqueEnParalelo() {
        val port = server()
        delayMs = 400
        val url = "http://127.0.0.1:$port/master.m3u8"
        val t0 = System.currentTimeMillis()
        VideoStart.kickstart(ctx, url, emptyMap(), "ua", 0.0, "Spanish", 1080)
        val base = "http://127.0.0.1:$port/"
        val until = t0 + 6000
        while (!(VideoStart.fullyCached(ctx, base + "mid.m3u8") && VideoStart.fullyCached(ctx, base + "es.m3u8")) && System.currentTimeMillis() < until) Thread.sleep(20)
        val took = System.currentTimeMillis() - t0
        Thread.sleep(600) // por si bajara algo más
        delayMs = 0
        assertTrue("no quedaron las listas: $asked", VideoStart.fullyCached(ctx, base + "mid.m3u8") && VideoStart.fullyCached(ctx, base + "es.m3u8"))
        assertTrue("tardó $took ms (de a uno serían ≥ 1200)", took < 1150)
        // (la lista del inglés sí: sin CODECS el reproductor la pide al prepararse, ver MasterTrim)
        assertFalse("bajó trozos o lo que el reproductor no usa: $asked", asked.any { it.endsWith(".ts") && !it.endsWith("0.ts") || it.startsWith("hi") })
        assertTrue("pidió dos veces: $asked", asked.size == asked.distinct().size)
    }

    // 1.9.289 (pedido del usuario: «que la pantalla de carga no espere al primer trozo completo para mostrar imagen»):
    // un trozo de 2 MB de un servidor lento por conexión: los primeros datos (la 1.ª parte, 256 KB, donde va la imagen)
    // le llegan al reproductor mucho antes que el trozo entero (antes la 1.ª parte era de 1 MB)
    @Test fun primeraParteChica() {
        val big = ByteArray(2 shl 20) { (it % 251).toByte() }
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { sock.use { so ->
                    val rd = so.getInputStream().bufferedReader()
                    rd.readLine()
                    var range: String? = null
                    while (true) { val l = rd.readLine() ?: ""; if (l.isEmpty()) break; if (l.lowercase().startsWith("range:")) range = l.substringAfter(':').trim() }
                    val (a, b) = range!!.removePrefix("bytes=").split('-').let { it[0].toInt() to (it[1].toIntOrNull() ?: (big.size - 1)) }
                    val e = minOf(b, big.size - 1)
                    val out = so.getOutputStream()
                    out.write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $a-$e/${big.size}\r\nContent-Length: ${e - a + 1}\r\nConnection: close\r\n\r\n".toByteArray())
                    // 1 MB/s por conexión
                    var o = a
                    while (o <= e) { val n = minOf(32 * 1024, e - o + 1); out.write(big, o, n); out.flush(); o += n; Thread.sleep(31) }
                } } }
            }
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val ds = ParallelHttpDataSource("ua", emptyMap(), pool, HlsPrefetcher(), OkDataSource.Factory().createDataSource())
        val t0 = System.currentTimeMillis()
        ds.open(DataSpec(Uri.parse("http://127.0.0.1:${srv.localPort}/seg1.ts")))
        val buf = ByteArray(16 * 1024)
        assertTrue(ds.read(buf, 0, buf.size) > 0)
        val first = System.currentTimeMillis() - t0
        var total = 0L
        while (true) { val r = ds.read(buf, 0, buf.size); if (r < 0) break; total += r }
        ds.close(); srv.close()
        assertEquals((2 shl 20) - 16 * 1024L, total)
        assertTrue("los primeros datos tardaron $first ms (con 1 MB serían ~1000)", first < 600)
    }

    // 06-12 (el usuario: «GnulaHD se pega mucho»; reportes: «disco 0, bajando 0»): la lista de trozos que dejó en el disco
    // el arranque en paralelo, al leerla el reproductor DEL DISCO, también se avisa al adelanto (antes solo se avisaba al
    // bajarla de internet y el adelanto quedaba sin nada que bajar: de a un trozo por una conexión)
    @Test fun listaDelDiscoSeAvisaAlAdelanto() {
        val port = server()
        val url = "http://127.0.0.1:$port/master.m3u8"
        VideoStart.kickstart(ctx, url, emptyMap(), "ua", 0.0, "Spanish", 1080)
        val base = "http://127.0.0.1:$port/"
        val until = System.currentTimeMillis() + 6000
        while (!VideoStart.fullyCached(ctx, base + "mid.m3u8") && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("no quedó la lista en el disco", VideoStart.fullyCached(ctx, base + "mid.m3u8"))
        Thread.sleep(300)
        asked.clear()
        val pf = HlsPrefetcher()
        val got = Collections.synchronizedList(mutableListOf<String>())
        pf.listener = { u, _ -> got.add(u) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val chain = PlaylistTap.wrap(VideoStart.wrap(ctx, DataSource.Factory { ParallelHttpDataSource("ua", emptyMap(), pool, pf, OkDataSource.Factory().createDataSource()) })) { u, t -> pf.onPlaylist(u, t) }
        val text = DataSourceInputStream(chain.createDataSource(), DataSpec(Uri.parse(base + "mid.m3u8"))).use { it.readBytes() }.toString(Charsets.UTF_8)
        assertTrue(text.contains("#EXTINF"))
        assertFalse("la volvió a pedir a internet: $asked", asked.any { it.startsWith("mid.m3u8") })
        assertEquals(listOf(base + "mid.m3u8"), got.toList())
        // un trozo de video no es lista: no se avisa
        assertEquals(1, got.size)
    }

    // 12-12 (el usuario: «se demora en abrir»; «WWE King and Queen of the Ring», Vimeos, 57 s hasta la imagen): las listas
    // de Vimeos traen 1.049 trozos con direcciones largas (~384 KB cada una; comprimidas, 4 KB). El arranque en paralelo y
    // el comienzo guardado las pedían SIN comprimir. Ahora van comprimidas y quedan bien (texto normal) en el disco; los
    // trozos de video siguen sin comprimir (el largo debe calzar)
    @Test fun listasComprimidas() {
        VideoStart.testUnmetered = true
        val enc = Collections.synchronizedMap(mutableMapOf<String, String>())
        val sentBytes = Collections.synchronizedMap(mutableMapOf<String, Int>())
        val long = "&pg=" + "0123456789abcdef".repeat(20)
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1616069,RESOLUTION=852x480,CODECS=\"avc1.64001f,mp4a.40.2\"\nv.m3u8?x=1\n"
        val media = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
            (1..1049).joinToString("") { "#EXTINF:10.000,\nseg-$it-v1-a2.ts?n=$it$long\n" } + "#EXT-X-ENDLIST\n"
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val rd = so.getInputStream().bufferedReader()
                        val path = (rd.readLine() ?: return@use).split(" ")[1].trimStart('/').substringBefore('?')
                        var ae = ""
                        while (true) { val h = rd.readLine() ?: ""; if (h.isEmpty()) break; if (h.startsWith("Accept-Encoding:", true)) ae = h.substringAfter(':').trim() }
                        enc[path] = ae
                        val plain = when {
                            path.startsWith("master") -> master.toByteArray()
                            path.endsWith(".m3u8") -> media.toByteArray()
                            else -> seg(path)
                        }
                        val gz = path.endsWith(".m3u8") && ae.contains("gzip")
                        val body = if (gz) java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(plain) } }.toByteArray() else plain
                        sentBytes[path] = body.size
                        so.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n" + (if (gz) "Content-Encoding: gzip\r\n" else "") + "Connection: close\r\n\r\n").toByteArray() + body)
                    }
                }
            }
        }
        val base = "http://127.0.0.1:${srv.localPort}/"
        val dead = DataSource.Factory { object : DataSource {
            override fun open(dataSpec: DataSpec): Long = throw IOException("sin red")
            override fun read(buffer: ByteArray, offset: Int, length: Int) = throw IOException("sin red")
            override fun getUri(): Uri? = null
            override fun close() {}
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {}
        } }
        fun fromDisk(u: String) = DataSourceInputStream(VideoStart.wrap(ctx, dead).createDataSource(), VideoStart.listSpec(u)).use { it.readBytes() }.toString(Charsets.UTF_8)
        // 1) Arranque en paralelo
        VideoStart.kickstart(ctx, base + "master.m3u8", emptyMap(), "ua", 0.0, null, 1080)
        val until = System.currentTimeMillis() + 6000
        while (!VideoStart.fullyCached(ctx, base + "v.m3u8?x=1") && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("no quedó la lista del video: $enc", VideoStart.fullyCached(ctx, base + "v.m3u8?x=1"))
        assertTrue("la principal sin comprimir: ${enc["master.m3u8"]}", enc["master.m3u8"].orEmpty().contains("gzip"))
        assertTrue("la del video sin comprimir: ${enc["v.m3u8"]}", enc["v.m3u8"].orEmpty().contains("gzip"))
        assertTrue("bajó ${sentBytes["v.m3u8"]} bytes (sin comprimir: ${media.length})", (sentBytes["v.m3u8"] ?: Int.MAX_VALUE) < 40_000)
        assertEquals("en el disco no quedó el texto de la lista", media, fromDisk(base + "v.m3u8?x=1"))
        // 2) Comienzo guardado (al abrir la ficha): las listas comprimidas y los trozos sin comprimir
        enc.clear()
        VideoStart.precache(ctx, base + "master2.m3u8", true, emptyMap(), "ua", 0.0, null, 1080)
        assertTrue("principal: ${enc["master2.m3u8"]}", enc["master2.m3u8"].orEmpty().contains("gzip"))
        assertEquals("trozo: $enc", "identity", enc["seg-2-v1-a2.ts"]) // el 1 ya venía en camino desde el arranque
        assertEquals(master, fromDisk(base + "master2.m3u8"))
        srv.close()
    }
}
