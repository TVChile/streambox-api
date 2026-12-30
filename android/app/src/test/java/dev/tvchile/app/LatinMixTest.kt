package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 29-12 (idea del usuario): el video de una copia en inglés con el sonido latino de otra (LatinMix, modo prueba)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class LatinMixTest {
    /** «Música» igual en las dos copias y «voces» distintas encima. */
    private fun sound(sec: Int, from: Double, voice: Int): FloatArray {
        val music = java.util.Random(7); val hits = DoubleArray(1200) { music.nextDouble() * 200 }; val tone = DoubleArray(1200) { 100 + music.nextDouble() * 3500 }
        val v = java.util.Random(voice.toLong()); val vh = DoubleArray(900) { v.nextDouble() * 200 }; val vt = DoubleArray(900) { 150 + v.nextDouble() * 1800 }
        val a = FloatArray(sec * 8000)
        fun add(at: DoubleArray, f: DoubleArray, amp: Double) { for (k in at.indices) { val s = ((at[k] - from) * 8000).toInt(); for (i in 0 until 1600) { val p = s + i; if (p in a.indices) a[p] += (amp * Math.exp(-i / 500.0) * Math.sin(2 * Math.PI * f[k] * i / 8000)).toFloat() } } }
        add(hits, tone, 3000.0); add(vh, vt, 3500.0)
        return a
    }

    @Test fun encuentraElCorrimientoConVocesDistintas() {
        val (at, s, z) = LatinMix.place(LatinMix.shape(sound(80, 20.0, 1)), LatinMix.shape(sound(24, 51.3, 2)))
        assertEquals("parecido $s / $z", 31.3, at, 0.05)
        assertTrue("$s / $z", s > 6.5 && s > z * 1.4)
        val (_, s2, z2) = LatinMix.place(LatinMix.shape(sound(80, 20.0, 1)), LatinMix.shape(FloatArray(24 * 8000) { (java.util.Random(it.toLong()).nextGaussian() * 2000).toFloat() }))
        assertTrue("otra película no puede pasar: $s2 / $z2", s2 < 6.5 || s2 < z2 * 1.4)
    }

    @Test fun cuandoValeLaPena() {
        val m = LatinMix.sizes("#EXT-X-STREAM-INF:BANDWIDTH=979810,RESOLUTION=1920x802\nx\n#EXT-X-STREAM-INF:BANDWIDTH=16000000,RESOLUTION=3840x2160\ny\n#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=17095,RESOLUTION=640x360")
        assertEquals(listOf(1080 to 979810, 2160 to 16000000), m)
        // Medido de verdad (30-12): Volver al Futuro (NetMirror 540p) sí; Matilda (NetMirror 1080p 2 Mb/s contra 1,7) no; El Exorcista sí
        assertTrue(LatinMix.better(540 to 930_000, 1080 to 2_300_000)); assertTrue(!LatinMix.better(1080 to 2_000_000, 1080 to 1_700_000)); assertTrue(LatinMix.better(720 to 1_200_000, 1080 to 2_200_000))
        assertTrue(!LatinMix.better(720 to 2_500_000, 1080 to 2_200_000)); assertTrue(!LatinMix.better(720 to 0, 1080 to 2_000_000))
    }

    /** Con copias de verdad: -Pmezcla="<lista latina>|<referer>|<agente>|<lista inglesa>|<segundos esperados>" (decodifica con ffmpeg). */
    @Test fun conPeliculasDeVerdad() {
        val p = System.getProperty("mezcla").orEmpty(); Assume.assumeTrue(p.isNotEmpty())
        fun ff(adts: ByteArray, pcm: (java.nio.ShortBuffer, Int, Int) -> Unit) {
            val f = java.io.File.createTempFile("mezcla", ".aac").apply { writeBytes(adts) }
            val b = ProcessBuilder("ffmpeg", "-v", "error", "-i", f.path, "-f", "s16le", "-ac", "2", "-ar", "48000", "-").start().inputStream.readBytes(); f.delete()
            pcm(java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(), 48000, 2)
        }
        fun adts(csd: ByteArray, n: Int, frame: (Int, java.nio.ByteBuffer) -> Int): ByteArray {
            val o = java.io.ByteArrayOutputStream(); val aot = (csd[0].toInt() and 0xFF) shr 3; val sfi = ((csd[0].toInt() and 7) shl 1) or ((csd[1].toInt() and 0xFF) shr 7); val ch = (csd[1].toInt() shr 3) and 15
            for (i in 0 until n) { val b = java.nio.ByteBuffer.allocate(16_384); val k = frame(i, b); val l = k + 7
                o.write(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), (((aot - 1) shl 6) or (sfi shl 2) or (ch shr 2)).toByte(), (((ch and 3) shl 6) or (l shr 11)).toByte(), (l shr 3).toByte(), (((l and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())); o.write(b.array(), 0, k) }
            return o.toByteArray()
        }
        VoiceDirect.decodeAac = { csd, _, _, n, frame, pcm -> ff(adts(csd, n, frame), pcm) }
        VoiceDirect.decoder = { s, pcm -> ff(adts(s.csd, s.count, s::frame), pcm) }
        val (lat, ref, ua, en, want) = p.split('|')
        val log = ArrayList<String>(); val t = System.currentTimeMillis()
        val off = LatinMix.offset(LatinMix.open(LatinMix.Copy(lat, OkDataSource.Factory().setUserAgent(ua).setDefaultRequestProperties(if (ref.isEmpty()) emptyMap() else mapOf("Referer" to ref, "Cookie" to "hd=on")))), LatinMix.open(LatinMix.Copy(en, OkDataSource.Factory().setUserAgent(CineCalidad.UA), english = true)), System.getProperty("mezclaPar")?.toIntOrNull() ?: 3) { log += it }
        val t1 = System.currentTimeMillis()
        val x = LatinMix.real(LatinMix.Copy(lat, OkDataSource.Factory().setUserAgent(ua).setDefaultRequestProperties(if (ref.isEmpty()) emptyMap() else mapOf("Referer" to ref, "Cookie" to "hd=on"))), 2160, 3); val y = LatinMix.real(LatinMix.Copy(en, OkDataSource.Factory().setUserAgent(CineCalidad.UA)), 1080, 3)
        log += "latina $x, inglesa $y, gana ${x != null && y != null && LatinMix.better(x, y)}, ${System.currentTimeMillis() - t1} ms"
        println("MEZCLA $off · $log · ${System.currentTimeMillis() - t} ms")
        assertEquals(want.toDouble(), off, 0.12)
    }

    private val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
    private val lista = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        .apply { for (i in 0 until 30) append("#EXTINF:2.000,\ns$i.ts\n"); append("#EXT-X-ENDLIST\n") }.toString().toByteArray()

    private class Srv(val handle: (path: String, out: java.io.OutputStream, s: java.net.Socket) -> Unit) {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val port get() = server.localPort
        val paths: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        init {
            Thread { try { while (true) { val s = server.accept(); Thread { try { serve(s) } catch (_: Exception) {} }.start() } } catch (_: Exception) {} }.start()
        }
        private fun serve(s: java.net.Socket) {
            val ins = s.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val c = ins.read(); if (c < 0) return; head.append(c.toChar()) }
            val path = head.lineSequence().first().split(' ')[1]
            paths.add(path)
            handle(path, s.getOutputStream(), s)
        }
        fun close() { server.close() }
    }

    private fun send(out: java.io.OutputStream, s: java.net.Socket, type: String, body: ByteArray) {
        out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body); out.flush(); s.close()
    }

    /** Decodificadores de mentira (pasan los datos tal cual), como en ReintentoSoloTest. */
    private fun decoders() {
        for ((name, mime, video) in listOf(Triple("prueba.avc", "video/avc", true), Triple("prueba.aac", "audio/mp4a-latm", false))) {
            val fmt = if (video) android.media.MediaFormat.createVideoFormat(mime, 1920, 1080) else android.media.MediaFormat.createAudioFormat(mime, 48000, 2)
            val caps = org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(fmt).setIsEncoder(false)
                .apply { if (video) setProfileLevels(listOf(android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileMain, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444).map { pr -> android.media.MediaCodecInfo.CodecProfileLevel().apply { profile = pr; level = android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51 } }.toTypedArray())
                    .setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }.build()
            org.robolectric.shadows.ShadowMediaCodecList.addCodec(org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false).setCapabilities(caps).build())
            org.robolectric.shadows.ShadowMediaCodec.addDecoder(name, org.robolectric.shadows.ShadowMediaCodec.CodecConfig(256 * 1024, 256 * 1024) { i, o -> i.position(i.limit()); if (video) o.put(0) else o.put(ByteArray(4096)) })
        }
        // Media3 recuerda qué decodificadores hay (para todas las pruebas de la misma tanda): sin esto, una prueba anterior
        // sin decodificadores dejaba «video no compatible» y una posterior heredaba los de mentira (fallas según el orden)
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
    }

    @org.junit.After fun limpiaDecodificadores() {
        androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()
        HostSpeed.clear() // lo medido del servidor local no queda para otras pruebas (MasterTrimTest parte según eso)
    }


    private fun f(act: Any, n: String): Any? = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
    private fun g(o: Any, n: String): Any? = o.javaClass.getDeclaredField(n).apply { isAccessible = true }.get(o)
    private fun pos(act: Any): Long = (f(act, "player") as? androidx.media3.exoplayer.ExoPlayer)?.currentPosition ?: -1

    // La mezcla de verdad en el reproductor: imagen de /en, sonido de /lat corrido; y si /en muere, vuelve a /lat en el mismo punto
    private fun mezcla(offMs: Long, muere: Boolean, relevo: Boolean = false) {
        var act: PlayerActivity? = null; var port = 0
        val srv = Srv { path, out, s ->
            when {
                path.contains("/play") -> send(out, s, "application/json", JSONObject().put("url", "http://127.0.0.1:$port/lat/lista.m3u8").put("contentType", "application/vnd.apple.mpegurl").put("source", "Latina").put("sourceId", "latina").put("attempt", 0).put("remaining", 0).toString().toByteArray())
                path.endsWith(".m3u8") -> send(out, s, "application/vnd.apple.mpegurl", lista)
                path.contains(".ts") -> { val n = Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()
                    if (muere && path.startsWith("/en/") && n >= 8) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); s.close() } else send(out, s, "video/mp2t", segs[n]) }
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>(); dev.tvchile.app.tv.SinRed.aplicar(); decoders()
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt0133093").put("title", "Matrix")
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup(); act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun run(ms: Long, until: () -> Boolean): Boolean { val t = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < t && !until()) {
                f(act!!, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }
                loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(5) }; return until() }
            assertTrue("la latina no partió ${f(act, "playErrors")}", run(30_000) { pos(act) > 4_000 })
            val lat = f(act, "link")!!
            val mixC = lat.javaClass.declaredClasses.firstOrNull { it.simpleName == "Mix" } ?: PlayerActivity::class.java.declaredClasses.first { it.simpleName == "Mix" }
            val mix = mixC.declaredConstructors.first { it.parameterCount == 6 }.apply { isAccessible = true }.newInstance(lat, offMs, "VidNest", 1080, false, false)
            val link = lat.javaClass.declaredConstructors.filter { k -> k.parameterTypes.none { it.simpleName == "DefaultConstructorMarker" } }.maxBy { it.parameterCount }.apply { isAccessible = true }
                .newInstance("http://127.0.0.1:$port/en/lista.m3u8", true, emptyMap<String, String>(), "UA", null, null, null, null, null, null, null, mix)
            if (relevo) {
                // El relevo sin corte: la latina sigue avanzando mientras la otra se arma, y nunca sale la carga
                val old = f(act, "player") as androidx.media3.exoplayer.ExoPlayer; val t0 = pos(act)
                // En la prueba la película corre a saltos de ~3 s entre una revisión y otra (el sonido de mentira no espera)
                PlayerActivity::class.java.getDeclaredField("sideLateMs").apply { isAccessible = true }.set(act, 4_000L)
                PlayerActivity::class.java.declaredMethods.first { it.name == "mixAside" && it.parameterCount == 5 }.apply { isAccessible = true }.invoke(act, link, null, false, false, offMs)
                assertTrue("no se armó de fondo", f(act, "side") != null); assertTrue("cortó al empezar", f(act, "player") === old)
                val logo = f(act, "buffering") as android.view.View; var carga = false; var last = t0; var salto = 0L; var en = -1L
                val ok = run(60_000) {
                    if (logo.visibility == android.view.View.VISIBLE) carga = true
                    val now = pos(act); if (f(act, "player") === old) last = now else if (en < 0) { en = now; salto = now - last - offMs }
                    (if (muere) f(act, "side") == null && now > 20_000 else en >= 0 && now > en + 6_000)
                }
                val d = "pos=${pos(act)} en=$en salto=$salto side=${f(act, "side")} errores=${f(act, "playErrors")} pedidos=${srv.paths.filter { it.startsWith("/en/") }}"
                assertTrue("no terminó · $d", ok); assertTrue("salió la carga · $d", !carga)
                if (muere) { assertTrue("dejó la latina · $d", f(act, "player") === old && f(act, "link") === lat) }
                else { assertTrue("no cambió · $d", g(f(act, "link")!!, "mix") != null); assertTrue("saltó en el tiempo · $d", kotlin.math.abs(f(act, "swapLate") as Long) <= 4_000)
                    assertEquals("una imagen y un sonido", 2, (f(act, "player") as androidx.media3.exoplayer.ExoPlayer).currentTracks.groups.count { it.isSelected }) }
                c.pause().stop().destroy(); return
            }
            val from = pos(act)
            PlayerActivity::class.java.getDeclaredField("position").apply { isAccessible = true }.set(act, from + offMs)
            PlayerActivity::class.java.getDeclaredMethod("play", lat.javaClass, java.lang.Long::class.java).apply { isAccessible = true }.invoke(act, link, null)
            val diag = { "pos=${pos(act)} errores=${f(act, "playErrors")} en=${srv.paths.filter { it.startsWith("/en/") }}" }
            if (!muere) {
                assertTrue("la mezcla no avanzó · ${diag()}", run(40_000) { pos(act) > 14_000 })
                assertTrue("dejó la mezcla · ${diag()}", g(f(act, "link")!!, "mix") != null)
                val p = f(act, "player") as androidx.media3.exoplayer.ExoPlayer
                assertEquals("una imagen y un sonido", 2, p.currentTracks.groups.count { it.isSelected })
                p.seekTo(40_000); assertTrue("no saltó · ${diag()}", run(20_000) { pos(act) > 43_000 })
            } else {
                assertTrue("no volvió a la latina · ${diag()}", run(60_000) { g(f(act, "link")!!, "mix") == null })
                assertTrue("no siguió con la latina · ${diag()}", run(30_000) { pos(act) > 20_000 })
                assertTrue("no quedó en error", f(act, "failed") != true)
            }
            c.pause().stop().destroy()
        } finally { srv.close() }
    }
    @Test fun imagenDeUnaYSonidoDeOtraCorridoAdelante() = mezcla(900, false)
    @Test fun imagenDeUnaYSonidoDeOtraCorridoAtras() = mezcla(-1900, false)
    /** 29-12 (GOAT): el servidor de la copia responde 502 a ratos; se insiste y no se toma por internet lento. */
    // Lo que se compara es lo que el video ES, no lo que dice la lista: aquí dice 3840x2160 y 9 Mb/s
    @Test fun mideDeVerdad() {
        val body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=3840x2160\nlista.m3u8\n".toByteArray()
        val srv = Srv { path, out, s -> if (path.endsWith("todo.m3u8")) send(out, s, "application/vnd.apple.mpegurl", body) else if (path.endsWith(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", lista) else send(out, s, "video/mp2t", segs[Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()]) }
        try {
            val (h, bps) = LatinMix.real(LatinMix.Copy("http://127.0.0.1:${srv.port}/todo.m3u8", OkDataSource.Factory().setAllowCrossProtocolRedirects(true)), 2160, 3)!!
            assertEquals(36, h); val real = segs.sumOf { it.size } * 8 / 60; assertTrue("peso $bps, real $real", bps in real / 2..real * 2)
        } finally { srv.close() }
    }
    /** VidRock con La Bella y la Bestia: los trozos llegan sin decir cuánto pesan. */
    @Test fun mideAunqueNoDigaCuantoPesa() {
        val srv = Srv { path, out, s -> if (path.endsWith(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", lista) else { out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nConnection: close\r\n\r\n".toByteArray()); out.write(segs[Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()]); out.flush(); s.close() } }
        try {
            val (h, bps) = LatinMix.real(LatinMix.Copy("http://127.0.0.1:${srv.port}/lista.m3u8", OkDataSource.Factory()), 2160, 3)!!
            assertEquals(36, h); val real = segs.sumOf { it.size } * 8 / 60; assertTrue("peso $bps, real $real", bps in real / 2..real * 2)
        } finally { srv.close() }
    }
    /** Se pide el inglés y calzar las copias tarda más de lo que se espera: igual termina la imagen latina con el sonido en inglés. */
    @Test fun inglesConLaImagenLatinaAunqueTardeEnCalzar() = tardaEnCalzar(400) // el reloj de la prueba corre ~10 veces más rápido
    @Test fun inglesConLaImagenLatinaCuandoLaInglesaYaSuena() = tardaEnCalzar(0)
    private fun tardaEnCalzar(lista1: Long) {
        val sola = java.util.concurrent.atomic.AtomicBoolean()
        val srv = Srv { path, out, s ->
            if (path.endsWith(".m3u8")) { if (path.startsWith("/en/") && lista1 > 0) Thread.sleep(lista1); send(out, s, "application/vnd.apple.mpegurl", lista) }
            else if (path.contains(".ts")) send(out, s, "video/mp2t", segs[Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()]) else send(out, s, "application/json", "{}".toByteArray()) }
        val port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>(); dev.tvchile.app.tv.SinRed.aplicar(); decoders()
            shadowOf(ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_WIFI, 0, true, true))
            ctx.getSharedPreferences("mezcla", Context.MODE_PRIVATE).edit().putString("3|movie/tt0133093|latina|60|vidrock:60", "900").commit()
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt0133093").put("title", "Matrix").put("directUrl", "http://127.0.0.1:$port/lat/lista.m3u8")
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup(); val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
            fun run(ms: Long, until: () -> Boolean): Boolean { val t = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < t && !until()) { f(act, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }; if (f(act, "altOn") == true) sola.set(true); loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(5) }; return until() }
            fun set(n: String, v: Any?) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.set(act, v)
            assertTrue("no partió", run(20_000) { pos(act) > 2_000 })
            val lat = f(act, "link")!!; set("sourceId", "latina"); set("source", "Latina"); set("sideLateMs", 4_000L)
            val en = lat.javaClass.declaredConstructors.filter { k -> k.parameterTypes.none { it.simpleName == "DefaultConstructorMarker" } }.maxBy { it.parameterCount }.apply { isAccessible = true }
                .newInstance("http://127.0.0.1:$port/en/lista.m3u8", true, emptyMap<String, String>(), "UA", null, null, null, null, null, null, "en", null)
            val item = PlayerActivity::class.java.getDeclaredMethod("itemKey").apply { isAccessible = true }.invoke(act)
            val alt = PlayerActivity::class.java.declaredClasses.first { it.simpleName == "Alt" }.declaredConstructors.first { it.parameterCount == 4 }.apply { isAccessible = true }.newInstance(item, en, "VidRock", "vidrock")
            set("alt", alt)
            fun call(n: String, vararg a: Any?) = PlayerActivity::class.java.declaredMethods.first { it.name == n && it.parameterCount == a.size }.apply { isAccessible = true }.invoke(act, *a)
            if (lista1 > 0) call("switchAudioLang", true, false)
            else { // la inglesa entera ya suena y recién ahora se sabe que la latina se ve mejor
                val was = alt.javaClass.declaredConstructors.first { it.parameterCount == 4 }.apply { isAccessible = true }.newInstance(item, lat, "Latina", "latina")
                call("mixAside", en, alt, true, true, 0L)
                assertTrue("la inglesa no entró", run(30_000) { f(act, "altOn") == true && pos(act) > 0 })
                val done = kotlinx.coroutines.CompletableDeferred<Pair<Long, Boolean>?>(900L to false)
                val go: suspend () -> Unit = { kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { k -> call("langBetter", alt, was, done, k) } }
                kotlinx.coroutines.MainScope().launch { go() }
            }
            val ok = run(60_000) { g(f(act, "link")!!, "mix") != null }
            val d = "pos=${pos(act)} altOn=${f(act, "altOn")} langWhy=${f(act, "langWhy")} side=${f(act, "side")} errores=${f(act, "playErrors")}"
            assertTrue("quedó la inglesa entera · $d", ok); assertEquals(d, true, g(g(f(act, "link")!!, "mix")!!, "reversed")); assertEquals(d, false, f(act, "altOn")); assertEquals(d, "latina", f(act, "sourceId")); assertEquals(true, f(act, "mixOriginal"))
            if (lista1 == 0L) assertTrue(sola.get())
            val p = f(act, "player") as androidx.media3.exoplayer.ExoPlayer
            assertTrue("no siguió · $d", run(20_000) { p.currentTracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.isSelected } && p.volume == 1f })
            assertEquals("sonido en inglés", listOf("1:"), p.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.isSelected }.map { it.mediaTrackGroup.id.take(2) })
            c.pause().stop().destroy()
        } finally { srv.close() }
    }
    @Test fun insisteConLos502() {
        val n = java.util.concurrent.atomic.AtomicInteger()
        val main = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=5500000,RESOLUTION=1920x1080\nlista.m3u8\n".toByteArray()
        val srv = Srv { path, out, s ->
            if (n.incrementAndGet() % 2 == 1) { out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); s.close() }
            else if (path.contains(".ts")) send(out, s, "video/mp2t", segs[3]) else send(out, s, "application/vnd.apple.mpegurl", if (path.contains("lista")) lista else main)
        }
        val was = LatinMix.pauseMs; LatinMix.pauseMs = 5
        try { assertTrue(LatinMix.speed(LatinMix.Copy("http://127.0.0.1:${srv.port}/master.m3u8", OkDataSource.Factory()), 0.1) > 0) } finally { LatinMix.pauseMs = was; srv.close() }
    }
    /** Encontrada mientras se miraba la ficha: al tocar Reproducir se parte de una con ella (sin pedir nada a la API). */
    @Test fun parteDeUnaConLaMejorImagen() = deUna(0)
    /** Se tocó Reproducir con la copia ya calzada pero sin terminar de dejarla lista: se la espera y parte igual de una con ella (30-12). */
    @Test fun seEsperaALaMejorImagen() = deUna(1_500)
    /** 30-12 (el usuario: «que parta lo más rápido posible, idealmente instantánea»): si la mejor imagen todavía se está buscando
     *  o calzando, NO se espera: parte la latina al instante (antes, hasta 6 s con la pantalla de carga) y no cambia a mitad. */
    @Test fun sinCalzarNoSeEspera() {
        var port = 0
        val srv = Srv { path, out, s -> if (path.endsWith(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", lista) else if (path.contains(".ts")) send(out, s, "video/mp2t", segs[Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()]) else if (path.contains("/play")) send(out, s, "application/json", JSONObject().put("url", "http://127.0.0.1:$port/lat/lista.m3u8").put("contentType", "application/vnd.apple.mpegurl").put("source", "Latina").put("sourceId", "latina").put("attempt", 0).put("remaining", 0).toString().toByteArray()) else send(out, s, "application/json", "{}".toByteArray()) }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>(); dev.tvchile.app.tv.SinRed.aplicar(); decoders()
            shadowOf(ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_WIFI, 0, true, true))
            val lat = MixPrep.Latin("http://127.0.0.1:$port/lat/lista.m3u8", emptyMap(), "UA", null, "Latina", "latina")
            // La copia mejor «se sigue buscando» (termina recién en 20 s y todavía no calzó)
            MixPrep.put("/movies/tt0133093", MixPrep.Got(lat, "http://127.0.0.1:$port/en/lista.m3u8", emptyMap(), "UA", "VidNest", 1080, 900, ""), 20_000, calzada = false)
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt0133093").put("title", "Matrix")
            val t0 = System.currentTimeMillis()
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup(); val act = c.get()
            val loop = shadowOf(Looper.getMainLooper()); val t = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < t && f(act, "link") == null) { loop.idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(20) }
            val ms = System.currentTimeMillis() - t0
            assertTrue("no tuvo enlace", f(act, "link") != null)
            assertTrue("esperó a la mejor imagen que aún no calzaba ($ms ms)", ms < 4_000)
            assertTrue("partió con la mejor imagen sin calzar", g(f(act, "link")!!, "mix") == null)
            c.pause().stop().destroy()
        } finally { MixPrep.forget("/movies/tt0133093"); srv.close() }
    }
    private fun deUna(tarda: Long) {
        var port = 0
        val srv = Srv { path, out, s -> if (path.endsWith(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", lista) else if (path.contains(".ts")) send(out, s, "video/mp2t", segs[Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()]) else send(out, s, "application/json", "{}".toByteArray()) }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>(); dev.tvchile.app.tv.SinRed.aplicar(); decoders()
            org.robolectric.shadows.ShadowLog.reset()
            shadowOf(ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_WIFI, 0, true, true))
            val lat = MixPrep.Latin("http://127.0.0.1:$port/lat/lista.m3u8", emptyMap(), "UA", null, "Latina", "latina")
            MixPrep.put("/movies/tt0133093", MixPrep.Got(lat, "http://127.0.0.1:$port/en/lista.m3u8", emptyMap(), "UA", "VidNest", 1080, 900, ""), tarda)
            assertTrue("sin wifi en la prueba", MixPrep.on(ctx))
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt0133093").put("title", "Matrix")
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup(); val act = c.get()
            val loop = shadowOf(Looper.getMainLooper()); val t = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < t && pos(act) < 3_000) { f(act, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }; loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(5) }
            val d = "pos=${pos(act)} errores=${f(act, "playErrors")} pedidos=${srv.paths}"
            assertTrue("no partió · $d", pos(act) >= 3_000); assertTrue("no es la mejor imagen · $d", g(f(act, "link")!!, "mix") != null)
            val p = f(act, "player") as androidx.media3.exoplayer.ExoPlayer
            fun audio() = p.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
            assertEquals("las dos pistas", 2, audio().size); assertTrue("suena la latina", audio().first { it.isSelected }.mediaTrackGroup.id.startsWith("1:"))
            val en = audio().first { it.mediaTrackGroup.id.startsWith("0:") }; val before = pos(act)
            PlayerActivity::class.java.declaredMethods.first { it.name == "select" }.apply { isAccessible = true }.invoke(act, en, 0)
            val t2 = System.currentTimeMillis() + 15_000; while (System.currentTimeMillis() < t2 && pos(act) < before + 4_000) { loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(5) }
            assertTrue("no siguió · ${pos(act)}", pos(act) >= before + 4_000); assertTrue("se abrió de nuevo", f(act, "player") === p); assertTrue(audio().first { it.isSelected }.mediaTrackGroup.id.startsWith("0:"))
            assertTrue("preguntó a la API · $d", srv.paths.none { it.contains("/play") }); assertEquals("latina", f(act, "sourceId"))
            c.pause().stop().destroy()
        } finally { MixPrep.forget("/movies/tt0133093"); srv.close() }
    }
    @Test fun claveDeLosTrozos() {
        assertEquals(16, LatinMix.iv("2a").size); assertEquals(0x2a.toByte(), LatinMix.iv("2a")[15]); assertEquals(0x01.toByte(), LatinMix.iv("0x01000000000000000000000000000002")[0])
    }
    /** La latina se ve mejor y se pide el inglés: su video sigue y el sonido sale de la otra copia; volver al español es otra pista. */
    @Test fun videoLatinoConSonidoEnIngles() {
        val srv = Srv { path, out, s -> if (path.endsWith(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", lista) else if (path.contains(".ts")) send(out, s, "video/mp2t", segs[Regex("/s(\\d+)\\.ts").find(path)!!.groupValues[1].toInt()]) else send(out, s, "application/json", "{}".toByteArray()) }
        val port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>(); dev.tvchile.app.tv.SinRed.aplicar(); decoders()
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt0133093").put("title", "Matrix").put("directUrl", "http://127.0.0.1:$port/lat/lista.m3u8")
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup(); val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
            fun run(ms: Long, until: () -> Boolean): Boolean { val t = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < t && !until()) { f(act, "link")?.let { l -> PlayerActivity::class.java.getDeclaredField("videoFailHandled").apply { isAccessible = true }.set(act, l) }; loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(5) }; return until() }
            assertTrue("no partió", run(20_000) { pos(act) > 2_000 })
            val lat = f(act, "link")!!; val linkC = lat.javaClass; val mixC = PlayerActivity::class.java.declaredClasses.first { it.simpleName == "Mix" }
            val make = linkC.declaredConstructors.filter { k -> k.parameterTypes.none { it.simpleName == "DefaultConstructorMarker" } }.maxBy { it.parameterCount }.apply { isAccessible = true }
            val en = make.newInstance("http://127.0.0.1:$port/en/lista.m3u8", true, emptyMap<String, String>(), "UA", null, null, null, null, null, null, null, null)
            val mix = mixC.declaredConstructors.first { it.parameterCount == 6 }.apply { isAccessible = true }.newInstance(en, -900L, "VidRock", 720, true, true)
            val both = make.newInstance("http://127.0.0.1:$port/lat/lista.m3u8", true, emptyMap<String, String>(), "UA", null, null, null, null, null, null, null, mix)
            PlayerActivity::class.java.getDeclaredField("sideLateMs").apply { isAccessible = true }.set(act, 4_000L)
            PlayerActivity::class.java.declaredMethods.first { it.name == "mixAside" && it.parameterCount == 5 }.apply { isAccessible = true }.invoke(act, both, null, true, true, 0L)
            assertTrue("no tomó el relevo", run(30_000) { g(f(act, "link")!!, "mix") != null })
            val p = f(act, "player") as androidx.media3.exoplayer.ExoPlayer
            fun on(t: Int) = p.currentTracks.groups.filter { it.type == t && it.isSelected }.map { it.mediaTrackGroup.id.take(2) }
            assertTrue("no siguió", run(20_000) { pos(act) > 0 && on(androidx.media3.common.C.TRACK_TYPE_AUDIO).isNotEmpty() })
            assertEquals("sonido en inglés", listOf("1:"), on(androidx.media3.common.C.TRACK_TYPE_AUDIO)); assertEquals("video latino", listOf("0:"), on(androidx.media3.common.C.TRACK_TYPE_VIDEO))
            assertEquals(true, f(act, "mixOriginal"))
            c.pause().stop().destroy()
        } finally { srv.close() }
    }
    @Test fun relevoSinCorte() = mezcla(900, false, relevo = true)
    @Test fun relevoSinCorteAtras() = mezcla(-1900, false, relevo = true)
    @Test fun relevoQueMuereNoSeNota() = mezcla(300, true, relevo = true)
    @Test fun siLaInglesaMuereVuelveALaLatina() = mezcla(300, true)
}
