package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 09-12 (el usuario: «estaba viendo Cómo entrenar a tu dragón y se cerró y me llevó a los canales, 2 veces»; ayer la
// TV box se cerró igual con Dexter: OutOfMemoryError tras 20–25 min de NetMirror). Película larga con la lista de
// NetMirror: mide cuánta memoria queda ocupada a medida que avanza. Solo corre con -Pmemoria=<segundos> (diagnóstico).
// Resultado del 09-12: 100 min «vistos» (61 MB bajados) y la memoria vuelve a su nivel: el reproductor no acumula.
// (Sin vaciar el registro de Robolectric parecía que sí: guarda todo lo anotado.) Por eso se agregó MemWatch
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class MemoriaLargaTest {
    @Test fun peliculaLargaDeNetMirror() {
        if (System.getProperty("memoria") == null) return
        val res = { n: String -> javaClass.classLoader!!.getResourceAsStream("trim/$n")!!.readBytes() }
        val vSegs = (0..2).map { res("v$it.ts") }
        val aSegs = (0..2).map { res("a$it.ts") }
        val n = 3000 // 2 s cada uno: 100 min
        val list = { prefix: String -> buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
            for (i in 0 until n) { if (i > 0 && i % 3 == 0) append("#EXT-X-DISCONTINUITY\n"); append("#EXTINF:2.0,\n$prefix$i.ts\n") }
            append("#EXT-X-ENDLIST\n") } }
        val vList = list("v").toByteArray(); val aList = list("a").toByteArray()
        val master = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-INDEPENDENT-SEGMENTS\n")
            for ((lang, name) in listOf("en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "pt" to "Portuguese", "ja" to "Japanese", "ko" to "Korean", "it" to "Italian"))
                append("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"$name\",LANGUAGE=\"$lang\",AUTOSELECT=YES,URI=\"s-$name.m3u8\"\n")
            val audios = listOf("eng" to "1. English", "spa" to "2. Spanish", "spa" to "3. Spanish", "fra" to "4. French", "deu" to "5. German", "por" to "6. Portuguese")
            for ((i, a) in audios.withIndex())
                append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"${a.first}\",NAME=\"${a.second}\",DEFAULT=${if (i == 0) "YES" else "NO"},URI=\"files/9/a/${i + 1}/${i + 1}.m3u8\"\n")
            append("#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=960x540,AUDIO=\"aac\",SUBTITLES=\"subs\",CLOSED-CAPTIONS=NONE\nv540.m3u8\n")
        }
        val bytes = java.util.concurrent.atomic.AtomicLong()
        val srv = java.net.ServerSocket(0, 200, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val ins = s.getInputStream(); val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) { val c = ins.read(); if (c < 0) return@use; head.append(c.toChar()) }
                    val path = head.lineSequence().first().split(' ')[1].substringBefore('?').removePrefix("/hls")
                    val (type, body) = when {
                        path.contains("/play") -> "application/json" to JSONObject().put("url", "http://127.0.0.1:${srv.localPort}/hls/master.m3u8")
                            .put("contentType", "application/vnd.apple.mpegurl").put("source", "NetMirror").put("sourceId", "netmirror").put("latino", "2. Spanish")
                            .put("headers", JSONObject().put("Referer", "https://net52.cc/")).put("attempt", 0).put("remaining", 0).toString().toByteArray()
                        path.endsWith("master.m3u8") -> "application/vnd.apple.mpegurl" to master.toByteArray()
                        path.startsWith("/files/") && path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl" to aList
                        path.startsWith("/v") && path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl" to vList
                        path.startsWith("/s-") -> "application/vnd.apple.mpegurl" to "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nx.vtt\n#EXT-X-ENDLIST\n".toByteArray()
                        path.endsWith(".vtt") -> "text/vtt" to "WEBVTT\n".toByteArray()
                        path.contains("/v") && path.endsWith(".ts") -> "video/mp2t" to vSegs[path.substringAfterLast("/v").removeSuffix(".ts").toInt() % 3]
                        path.endsWith(".ts") -> "video/mp2t" to aSegs[path.substringAfterLast("/a").removeSuffix(".ts").toInt() % 3]
                        else -> "application/json" to "{}".toByteArray()
                    }
                    // Range (las partes de ParallelHttpDataSource)
                    val rng = Regex("(?i)range: bytes=(\\d+)-(\\d*)").find(head)
                    val out = s.getOutputStream()
                    if (rng != null) {
                        val a = rng.groupValues[1].toInt(); val z = rng.groupValues[2].toIntOrNull()?.coerceAtMost(body.size - 1) ?: (body.size - 1)
                        if (a >= body.size) { out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${body.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                        val part = body.copyOfRange(a, z + 1)
                        out.write("HTTP/1.1 206 Partial Content\r\nContent-Type: $type\r\nContent-Range: bytes $a-$z/${body.size}\r\nContent-Length: ${part.size}\r\nConnection: close\r\n\r\n".toByteArray() + part)
                        bytes.addAndGet(part.size.toLong())
                    } else {
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                        bytes.addAndGet(body.size.toLong())
                    } } } }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        dev.tvchile.app.tv.SinRed.aplicar()
        // Decodificadores de mentira (pasan los datos tal cual): sin ellos, en las pruebas «video no compatible»
        for ((name, mime, video) in listOf(Triple("prueba.avc", "video/avc", true), Triple("prueba.aac", "audio/mp4a-latm", false))) {
            val fmt = if (video) android.media.MediaFormat.createVideoFormat(mime, 1920, 1080) else android.media.MediaFormat.createAudioFormat(mime, 48000, 2)
            val caps = org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(fmt).setIsEncoder(false)
                .apply { if (video) setProfileLevels(listOf(android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileMain, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh).map { pr -> android.media.MediaCodecInfo.CodecProfileLevel().apply { profile = pr; level = android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51 } }.toTypedArray())
                    .setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }.build()
            org.robolectric.shadows.ShadowMediaCodecList.addCodec(org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false).setCapabilities(caps).build())
            org.robolectric.shadows.ShadowMediaCodec.addDecoder(name, org.robolectric.shadows.ShadowMediaCodec.CodecConfig(256 * 1024, 256 * 1024) { i, o -> i.position(i.limit()); if (video) o.put(0) else o.put(ByteArray(4096)) })
        }
        val base = "http://127.0.0.1:${srv.localPort}"
        val req = JSONObject().put("api", base).put("path", "/movies/tt1").put("title", "Película larga")
        val intent = Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        fun f(n: String) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
        val player = { f("player") as? androidx.media3.exoplayer.ExoPlayer }
        val rt = Runtime.getRuntime()
        val until = System.currentTimeMillis() + (System.getProperty("memoria")!!.toLongOrNull() ?: 300) * 1000
        var lastPrint = 0L
        while (System.currentTimeMillis() < until) {
            // sin pantalla de verdad no salen imágenes: que el vigilante de «sin imagen» no deje el enlace
            f("link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
            loop.idleFor(java.time.Duration.ofMillis(200)); Thread.sleep(5)
            val now = System.currentTimeMillis()
            if (now - lastPrint > 15_000) {
                lastPrint = now
                // Robolectric guarda TODO lo que se anota en el registro (en un equipo no): se vacía para medir solo la app
                org.robolectric.shadows.ShadowLog.reset()
                System.gc(); Thread.sleep(100); System.gc()
                val p = player()
                println("MEM pos=${p?.currentPosition?.div(1000)}s estado=${p?.playbackState} link=${f("link")?.toString()?.take(60)} err=${(f("playErrors") as List<*>).takeLast(2)} usada=${(rt.totalMemory() - rt.freeMemory()) / 1048576} MB bajado=${bytes.get() / 1048576} MB hilos=${Thread.activeCount()}")
            }
        }
        System.gc(); Thread.sleep(200); System.gc()
        val pid = java.io.File("/proc/self").canonicalFile.name
        println("MEM PID=$pid")
        val h = ProcessBuilder("jcmd", "$pid", "GC.class_histogram").redirectErrorStream(true).start()
        h.inputStream.bufferedReader().lineSequence().filterIndexed { i, l -> i < 25 || l.contains("tvchile") || l.contains("media3") || l.contains("okhttp") || l.contains("okio") }.take(120).forEach { println("HIST $it") }
        c.pause().stop().destroy(); loop.idle()
        srv.close()
    }
}
