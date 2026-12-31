package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 30-12 (el usuario: «que una película/serie parta lo más rápido posible, idealmente instantánea, obvio que no se pegue
// después»). Mide el arranque con un servidor que se porta como uno lejano (los de Europa desde Chile): cada conexión nueva
// tarda en abrirse (TCP + cifrado) y cada pedido tarda en contestar. Anota cada pedido (cuándo, por qué conexión y qué) y
// cuándo el video queda listo. Con eso se ven los pasos que van uno detrás de otro y los pedidos repetidos.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ArranqueRapidoTest {
    private val CONNECT_MS = 300L // abrir una conexión (TCP + cifrado) a un servidor lejano
    private val RTT_MS = 150L // lo que tarda en contestar cada pedido
    private val BYTES_PER_SEC = 1_500_000 // lo que entrega UNA conexión
    private val SEG_BYTES = 700 * 1024 // cada trozo de 2 s, rellenado hasta aquí (como uno de ~2,8 Mb/s)

    private val segs = (0 until 30).map { pad(javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes()) }
    private val lista = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        .apply { for (i in 0 until 30) append("#EXTINF:2.000,\ns$i.ts\n"); append("#EXT-X-ENDLIST\n") }.toString()
    private var master = "#EXTM3U\n#EXT-X-VERSION:3\n" +
        "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS=\"avc1.42c00a,mp4a.40.2\"\nv720/lista.m3u8\n" +
        "#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,CODECS=\"avc1.42c00a,mp4a.40.2\"\nv360/lista.m3u8\n"

    // Trozo MPEG-TS rellenado con paquetes nulos (PID 0x1FFF: el lector los salta) hasta SEG_BYTES
    private fun pad(ts: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(SEG_BYTES + 188)
        out.write(ts)
        val nul = ByteArray(188) { 0xFF.toByte() }.also { it[0] = 0x47; it[1] = 0x1F; it[2] = 0xFF.toByte(); it[3] = 0x10 }
        while (out.size() + 188 <= SEG_BYTES) out.write(nul)
        return out.toByteArray()
    }

    class Hit(val t: Long, val conn: Int, val path: String, val range: String?)

    /** Servidor HTTP/1.1 con conexiones que se reusan, demora al abrir cada una, demora por pedido y velocidad por conexión. */
    private var inParts = false
    private inner class Lejos(val routes: (String) -> Pair<String, ByteArray>?) {
        val server = java.net.ServerSocket(0, 100, java.net.InetAddress.getByName("127.0.0.1"))
        val port get() = server.localPort
        val t0 = System.currentTimeMillis()
        val hits: MutableList<Hit> = java.util.Collections.synchronizedList(mutableListOf())
        private val conns = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var closed = false
        init {
            Thread { try { while (true) { val s = server.accept(); val id = conns.incrementAndGet(); Thread { try { serve(s, id) } catch (_: Exception) {} finally { runCatching { s.close() } } }.start() } } catch (_: Exception) {} }.start()
        }
        private fun serve(s: java.net.Socket, id: Int) {
            Thread.sleep(CONNECT_MS)
            val ins = java.io.BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()
            while (!closed) {
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) { val c = ins.read(); if (c < 0) return; head.append(c.toChar()) }
                val lines = head.lines()
                val path = lines.first().split(' ')[1]
                val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter(':')?.trim()
                hits.add(Hit(System.currentTimeMillis() - t0, id, path, range))
                Thread.sleep(RTT_MS)
                if (inParts && path.contains("/play")) {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
                    val v = JSONObject().put("url", "http://127.0.0.1:$port/hls/master.m3u8").put("contentType", "application/vnd.apple.mpegurl").put("source", "Mi fuente").put("sourceId", "mifuente")
                    for ((wait, l) in listOf(0L to JSONObject().put("early", JSONObject(v.toString()).put("mine", true)), 3_000L to JSONObject(v.toString()).put("attempt", 0).put("remaining", 0).put("race", org.json.JSONArray()))) {
                        Thread.sleep(wait); val b = "$l\n".toByteArray(); out.write("${b.size.toString(16)}\r\n".toByteArray() + b + "\r\n".toByteArray()); out.flush()
                    }
                    out.write("0\r\n\r\n".toByteArray()); out.flush(); continue
                }
                val r = routes(path)
                if (r == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush(); continue }
                val (type, body) = r
                var from = 0; var to = body.size - 1
                val m = range?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) }
                if (m != null) { from = m.groupValues[1].toInt(); if (m.groupValues[2].isNotEmpty()) to = minOf(to, m.groupValues[2].toInt()) }
                if (from > to) { out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${body.size}\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush(); continue }
                val len = to - from + 1
                val hdr = if (m != null) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-$to/${body.size}\r\n" else "HTTP/1.1 200 OK\r\n"
                out.write("${hdr}Content-Type: $type\r\nContent-Length: $len\r\nAccept-Ranges: bytes\r\n\r\n".toByteArray())
                // velocidad por conexión: de a 16 KB
                var p = from
                val chunk = 16 * 1024
                while (p <= to) {
                    val n = minOf(chunk, to - p + 1)
                    out.write(body, p, n); out.flush(); p += n
                    Thread.sleep(n * 1000L / BYTES_PER_SEC)
                }
            }
        }
        fun close() { closed = true; server.close() }
        fun timeline(): String = synchronized(hits) { hits.sortedBy { it.t }.joinToString("\n") { "  +${it.t} c${it.conn} ${it.path}${it.range?.let { r -> " [$r]" } ?: ""}" } }
    }

    private fun video(path: String): Pair<String, ByteArray>? = when {
        path.endsWith("/master.m3u8") -> "application/vnd.apple.mpegurl" to master.toByteArray()
        path.endsWith("/lista.m3u8") -> "application/vnd.apple.mpegurl" to lista.toByteArray()
        path.endsWith(".ts") -> Regex("/s(\\d+)\\.ts").find(path)?.groupValues?.get(1)?.toInt()?.let { "video/mp2t" to segs[it] }
        else -> null
    }

    private fun f(act: Any, n: String): Any? = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)

    /** Decodificadores de mentira (pasan los datos tal cual), como en SinDatosAMitadTest. */
    private fun decoders() {
        for ((name, mime, video) in listOf(Triple("prueba.avc", "video/avc", true), Triple("prueba.aac", "audio/mp4a-latm", false))) {
            val fmt = if (video) android.media.MediaFormat.createVideoFormat(mime, 1920, 1080) else android.media.MediaFormat.createAudioFormat(mime, 48000, 2)
            val caps = org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(fmt).setIsEncoder(false)
                .apply { if (video) setProfileLevels(listOf(android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileMain, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh).map { pr -> android.media.MediaCodecInfo.CodecProfileLevel().apply { profile = pr; level = android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51 } }.toTypedArray())
                    .setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }.build()
            org.robolectric.shadows.ShadowMediaCodecList.addCodec(org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false).setCapabilities(caps).build())
            org.robolectric.shadows.ShadowMediaCodec.addDecoder(name, org.robolectric.shadows.ShadowMediaCodec.CodecConfig(256 * 1024, 256 * 1024) { i, o -> i.position(i.limit()); if (video) o.put(0) else o.put(ByteArray(4096)) })
        }
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
    }

    @org.junit.After fun limpia() {
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
        HostSpeed.clear()
        VideoStart.testUnmetered = null
    }

    private class Run(val readyMs: Long, val firstSegMs: Long, val timeline: String, val dups: List<String>, val afterTap: List<String>)

    /**
     * Abre el reproductor y mide hasta que queda listo. [prepare]: lo que se hace antes de tocar Reproducir (con la dirección
     * del video); [waitPrep]: si se espera a que eso termine antes de tocar Reproducir.
     */
    private fun measure(name: String, prepare: ((Context, String) -> Unit)?, waitPrep: Boolean, remember: Boolean = false, parts: Boolean = false): Run {
        var port = 0
        inParts = parts
        val srv = Lejos { path ->
            when {
                // La API por partes: Mi fuente al tiro y la respuesta entera recién 3 s después (31-12)
                parts && path.startsWith("/v1/movies/tt9/play") -> null
                path.startsWith("/v1/movies/tt9/play") -> "application/json" to JSONObject().put("url", "http://127.0.0.1:$port/hls/master.m3u8")
                    .put("contentType", "application/vnd.apple.mpegurl").put("source", "Lejos").put("sourceId", "lejos").put("attempt", 0).put("remaining", 0).toString().toByteArray()
                path.startsWith("/hls/") -> video(path)
                path.startsWith("/v1/") -> "application/json" to "{}".toByteArray()
                else -> null
            }
        }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            VideoStart.testUnmetered = true
            decoders()
            val url = "http://127.0.0.1:$port/hls/master.m3u8"
            var prepThread: Thread? = null
            // El enlace ya preparado (como el que deja Prep al abrir la ficha): se usa directo, sin la API
            if (remember) Prep.remember(ctx, "/movies/tt9", url, true, emptyMap(), "UA", "Lejos", "lejos", null)
            if (prepare != null) {
                prepThread = Thread { runCatching { prepare(ctx, url) } }.also { it.start() }
                if (waitPrep) prepThread.join(30_000)
            }
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt9").put("title", "Prueba")
            val tap = System.currentTimeMillis() - srv.t0
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            val until = System.currentTimeMillis() + 30_000
            val ev = java.util.Collections.synchronizedList(mutableListOf<String>())
            var hooked: Any? = null
            fun now() = System.currentTimeMillis() - srv.t0 - tap
            while (f(act, "loaded") != true && f(act, "failed") != true && System.currentTimeMillis() < until) {
                (f(act, "player") as? androidx.media3.exoplayer.ExoPlayer)?.takeIf { it !== hooked }?.let { p -> hooked = p
                    ev += "+${now()} reproductor armado"
                    p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                        override fun onLoadStarted(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, i: androidx.media3.exoplayer.source.LoadEventInfo, d: androidx.media3.exoplayer.source.MediaLoadData, retryCount: Int) { ev += "+${now()} empieza ${d.dataType} ${i.dataSpec.uri.path}" }
                        override fun onLoadCompleted(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, i: androidx.media3.exoplayer.source.LoadEventInfo, d: androidx.media3.exoplayer.source.MediaLoadData) { ev += "+${now()} termina ${d.dataType} ${i.dataSpec.uri.path} (${i.loadDurationMs} ms)" }
                        override fun onPlaybackStateChanged(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, st: Int) { ev += "+${now()} estado $st cargado=${p.totalBufferedDuration}" }
                        override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, n: String, a: Long, b: Long) { ev += "+${now()} decodificador listo" }
                    })
                }
                f(act, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
                loop.idleFor(java.time.Duration.ofMillis(10)); Thread.sleep(10)
            }
            val ready = System.currentTimeMillis() - srv.t0 - tap
            println("eventos:\n" + synchronized(ev) { ev.joinToString("\n") { "    $it" } })
            val pl = f(act, "player") as? androidx.media3.exoplayer.ExoPlayer
            val ctl = f(act, "loadCtl") as? RebufferLoadControl
            println("al quedar listo: cargado=${pl?.totalBufferedDuration} ms, meta de partida=${ctl?.startGoalUs?.div(1000)} ms, via=${f(act, "tVia")}")
            val firstSeg = synchronized(srv.hits) { srv.hits.filter { it.path.endsWith(".ts") && it.t >= tap }.minOfOrNull { it.t } ?: -1L }.let { if (it >= 0) it - tap else -1 }
            // Pedidos repetidos DESPUÉS de tocar Reproducir: la misma dirección y el mismo rango pedidos más de una vez
            val dups = synchronized(srv.hits) { srv.hits.filter { it.t >= tap - 50 }.groupBy { it.path + "|" + (it.range ?: "") }.filter { it.value.size > 1 }.map { "${it.key} x${it.value.size}" } }
            val afterTap = synchronized(srv.hits) { srv.hits.filter { it.t >= tap }.map { it.path.substringBefore('?') } }
            val r = Run(ready, firstSeg, srv.timeline(), dups, afterTap)
            println("=== $name: listo a los ${r.readyMs} ms de tocar Reproducir (1.er trozo pedido a los ${r.firstSegMs} ms; tocó a los $tap ms) falló=${f(act, "failed")}\n${r.timeline}\nrepetidos: ${r.dups}")
            c.pause().stop().destroy(); loop.idle()
            prepThread?.join(5_000)
            return r
        } finally { srv.close() }
    }

    private fun precache(ctx: Context, url: String) =
        VideoStart.precache(ctx, url, true, emptyMap(), "UA", 0.0, null, 1080)

    // Sin nada preparado: la API, la lista principal, la del video y el primer trozo, todo al tocar Reproducir
    @Test fun frio() {
        val r = measure("frío", null, false)
        assertTrue("no partió (${r.readyMs} ms)", r.readyMs in 0..20_000)
        assertTrue("pidió dos veces lo mismo: ${r.dups}", r.dups.isEmpty())
    }

    // 31-12: sin nada preparado y el título es de Mi fuente: parte con lo que la API adelanta, sin esperar la respuesta entera (aquí
    // tarda 3 s más; antes se esperaba completa)
    @Test fun miFuenteNoEsperaElResto() {
        val r = measure("Mi fuente adelantada", null, false, parts = true)
        assertTrue("esperó la respuesta entera (${r.readyMs} ms, 1.er trozo a los ${r.firstSegMs})", r.firstSegMs in 0..2_900)
        assertTrue("no partió (${r.readyMs} ms)", r.readyMs in 0..20_000)
    }

    // Preparado al abrir la ficha y con el comienzo ya guardado: sale casi al instante, sin pedir a internet el primer trozo
    @Test fun preparadoYGuardado() {
        val r = measure("preparado y guardado", { ctx, url -> precache(ctx, url) }, true, remember = true)
        assertTrue("el primer trozo no salió del disco: ${r.afterTap}", r.afterTap.none { it.endsWith("/s0.ts") })
        assertTrue("tardó ${r.readyMs} ms con todo guardado", r.readyMs in 0..1_200)
    }

    // 30-12: entre que se guardó el comienzo (al abrir la ficha) y que se tocó Reproducir cambió lo que se sabe de la velocidad
    // de ese servidor (se vio otro capítulo del mismo servidor): antes el reproductor partía en OTRA calidad y lo guardado no
    // servía (pedía la lista y el primer trozo de esa otra). Ahora parte en la guardada y sube después si alcanza
    @Test fun siCambioLaVelocidadUsaLaGuardada() {
        val r = measure("cambió la velocidad", { ctx, url ->
            precache(ctx, url)
            HostSpeed.init(ctx); HostSpeed.record(url, 1_500_000) // ahora parece más lento: «partiría» en 360p
        }, true, remember = true)
        assertTrue("bajó otra calidad que la guardada: ${r.afterTap}", r.afterTap.none { it.endsWith("/lista.m3u8") || it.endsWith("/s0.ts") })
        assertTrue("tardó ${r.readyMs} ms con todo guardado", r.readyMs in 0..1_200)
    }

    // Se toca Reproducir mientras se está guardando el comienzo: no se pide dos veces lo mismo ni se tira lo que venía bajando
    @Test fun tocaMientrasSeGuarda() {
        val r = measure("toca mientras se guarda", { ctx, url -> precache(ctx, url) }, false, remember = true)
        assertTrue("no partió (${r.readyMs} ms)", r.readyMs in 0..20_000)
        assertTrue("pidió dos veces lo mismo: ${r.dups}", r.dups.isEmpty())
        assertTrue("pidió dos veces una lista: ${r.afterTap}", r.afterTap.filter { it.endsWith(".m3u8") }.let { it.size == it.distinct().size })
    }
}
