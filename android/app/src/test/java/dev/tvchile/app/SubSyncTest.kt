package dev.tvchile.app

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Subtítulos de afuera que se calzan solos con las voces (28-12). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubSyncTest {
    // Una «película» de mentira: ruido de fondo y voces (tonos de 400–900 Hz al centro) en turnos al azar pero fijos
    private val turns = run {
        val r = java.util.Random(7); val out = ArrayList<SubSync.Cue>(); var t = 5.0
        while (t < 1190) { val d = 0.8 + r.nextDouble() * 3; out += SubSync.Cue(t, t + d, "x".repeat((d * 14).toInt())); t += d + 0.3 + r.nextDouble() * r.nextDouble() * 12 }
        out
    }
    private val sr = 8000
    private fun pcm(from: Int, sec: Int): ByteArray {
        val r = java.util.Random(from.toLong()); val b = ByteBuffer.allocate(sec * sr * 4).order(ByteOrder.LITTLE_ENDIAN); var k = 0
        for (i in 0 until sec * sr) {
            val t = from + i / sr.toDouble()
            while (k < turns.size && turns[k].e < t) k++
            val on = k < turns.size && turns[k].s <= t
            val v = if (on) 0.2 * sin(2 * PI * 600 * t) * (0.6 + 0.4 * sin(2 * PI * 4 * t)) else 0.0
            b.putShort(((v + 0.05 * (r.nextDouble() - 0.5)) * 32000).toInt().toShort()); b.putShort(((v + 0.05 * (r.nextDouble() - 0.5)) * 32000).toInt().toShort())
        }
        return b.array()
    }
    private fun win(from: Int, sec: Int): SubSync.Win { val v = ArrayList<Float>(); SubSync.Voice(sr, 2) { v += it }.add(ByteBuffer.wrap(pcm(from, sec)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()); return SubSync.Win(from.toDouble(), v.toFloatArray()) }
    private fun moved(rate: Double, off: Double) = turns.map { SubSync.Cue((it.s - off) / rate, (it.e - off) / rate, it.text) }

    @Test fun corridoYConOtraVelocidad() {
        val w = listOf(60, 300, 540, 780, 1020).map { win(it, 60) }
        for ((rate, off) in listOf(1.0 to 0.0, 1.0 to -18.4, 25 / 23.976 to 12.7, 23.976 / 25 to 3.0)) {
            val f = SubSync.align(w, moved(rate, off))
            assertTrue("$rate $off → ${f.z} ${f.second}", f.sure)
            for (t in listOf(100.0, 1100.0)) assertEquals(t, f.at((t - off) / rate), 0.25)
        }
        // De otra película: no se acepta
        val r = java.util.Random(99); var t = 0.0
        val other = List(250) { t += 1 + r.nextDouble() * 6; SubSync.Cue(t, t + 1.5, "otra cosa distinta") }
        assertFalse(SubSync.align(w, other).sure)
    }

    @Test fun textoDeSubtitulos() {
        val c = SubSync.parse("1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>¿Vosotros sabéis?</i>\r\n\r\n2\r\n00:01:00,000 --> 00:01:02,000\r\nwww.OpenSubtitles.org\r\n\r\n3\r\n01:00:00,000 --> 01:00:01,000\r\n{\\an8}Vale, tío.\r\n")
        assertEquals(listOf("¿Vosotros sabéis?", "Vale, tío."), c.map { it.text }); assertEquals(3600.0, c[1].s, 0.001)
        assertTrue(SubSync.latinScore(c) < 0)
        assertTrue(SubSync.latinScore(SubSync.parse("1\n00:00:01,000 --> 00:00:02,000\nMiren, ustedes vengan acá.\n")) > 0)
        assertEquals("series/tt0903747:1:2", NetSubs.key("/v1/series/tt0903747", 1, 2)); assertEquals("movie/tt0468569", NetSubs.key("/v1/movies/tt0468569", -1, -1))
    }

    private fun srt(c: List<SubSync.Cue>): ByteArray { fun f(t: Double) = "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, (t / 3600).toInt(), (t / 60).toInt() % 60, t.toInt() % 60, ((t % 1) * 1000).toInt())
        return c.filter { it.s >= 0 }.mapIndexed { i, x -> "${i + 1}\n${f(x.s)} --> ${f(x.e)}\nfrase $i ${x.text}\n" }.joinToString("\n").toByteArray() }
    private class Srv(val s: java.net.ServerSocket, val files: MutableMap<String, ByteArray>) { val url = "http://127.0.0.1:${s.localPort}" }
    private fun serve(sec: Int): Srv {
        val data = ByteBuffer.allocate(44 + sec * sr * 4).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + sec * sr * 4).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(sr).putInt(sr * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(sec * sr * 4)
        data.put(pcm(0, sec))
        val h = Srv(java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")), java.util.concurrent.ConcurrentHashMap(mapOf("/a.wav" to data.array())))
        kotlin.concurrent.thread(isDaemon = true) { while (true) { val s = runCatching { h.s.accept() }.getOrNull() ?: break; kotlin.concurrent.thread(isDaemon = true) { runCatching {
            var from = 0; var path = ""; s.getInputStream().bufferedReader().let { r -> while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; if (path.isEmpty()) path = l.split(' ')[1]; if (l.startsWith("Range", true)) from = l.substringAfter("bytes=").substringBefore('-').trim().toInt() } }
            val o = s.getOutputStream(); val all = h.files[path]
            if (all == null) o.write("HTTP/1.1 404 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            else { o.write("HTTP/1.1 ${if (path == "/a.wav") "206 OK" else "200 OK"}\r\nContent-Range: bytes $from-${all.size - 1}/${all.size}\r\nContent-Length: ${all.size - from}\r\nConnection: close\r\n\r\n".toByteArray()); o.write(all, from, all.size - from) }
            o.flush(); s.close() } } } }
        return h
    }

    // Todo junto: busca, escucha, descarta el que no es, calza el corrido y lo dibuja en el segundo justo; y si ninguno sirve, avisa
    @Test fun eligeElQueCalzaYLoDibuja() {
        val h = serve(1190); val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val r = java.util.Random(5); var t = 0.0
        h.files["/mal.srt"] = srt(List(260) { t += 1 + r.nextDouble() * 6.5; SubSync.Cue(t, t + 1.5, "otra película") })
        h.files["/bien.srt"] = srt(moved(25 / 23.976, 6.0))
        h.files["/movie/tt0000001.json"] = """{"subtitles":[{"url":"${h.url}/mal.srt","lang":"spa"},{"url":"${h.url}/bien.srt","lang":"spa"},{"url":"${h.url}/mal.srt","lang":"eng"},{"url":"${h.url}/x","lang":"fre"}]}""".toByteArray()
        NetSubs.baseForTests = h.url
        val view = androidx.media3.ui.SubtitleView(ctx); var pos = 0L; val seen = ArrayList<ExtSubs.Status>()
        val ext = ExtSubs(ctx, view, VoiceTap(), { pos }) { s, _ -> seen += s }
        var scouts = 0
        fun open() = ext.onVideo("movie/tt0000001", "prueba", 1_190_000L) { skip, w, e -> scouts++
            VoiceScout(ctx, MediaItem.fromUri("${h.url}/a.wav"), DefaultMediaSourceFactory(ctx).setDataSourceFactory(DefaultHttpDataSource.Factory()), VoiceScout.spread(1_190_000L).drop(skip), false, w, e) }
        fun until(ms: Long = 30_000, ok: () -> Boolean) { val t0 = System.currentTimeMillis(); while (!ok() && System.currentTimeMillis() - t0 < ms) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) } }
        fun shown(): String { val f = androidx.media3.ui.SubtitleView::class.java.getDeclaredField("cues").apply { isAccessible = true }; return (f.get(view) as List<*>).joinToString { (it as androidx.media3.common.text.Cue).text.toString() } }
        fun <T> f(n: String): T { @Suppress("UNCHECKED_CAST") return ExtSubs::class.java.getDeclaredField(n).apply { isAccessible = true }.get(ext) as T }
        // Sale al tiro (sin escuchar nada) y después queda en el bueno, que venía a otra velocidad y corrido 6 s
        val t0 = System.currentTimeMillis(); open(); ext.choose("es"); until { ExtSubs.Status.READY in seen }
        println("a la vista en ${System.currentTimeMillis() - t0} ms"); assertTrue("$seen", ExtSubs.Status.READY in seen); assertTrue(System.currentTimeMillis() - t0 < 4000)
        until { f<List<*>?>("hyps") == null }
        assertNull("no se confirmó", f<List<*>?>("hyps")); val fit = f<SubSync.Fit>("fit")
        assertEquals("${fit.rate} ${fit.offset}", 600.0, fit.at((600.0 - 6) / (25 / 23.976)), 0.5)
        val c = turns[150]; pos = ((c.s + c.e) / 2 * 1000).toLong(); until(300) { false }
        assertTrue(shown(), shown().startsWith("frase 1")); assertTrue(shown().contains(c.text))
        pos = ((c.e + turns[151].s) / 2 * 1000).toLong(); if (turns[151].s - c.e > 1) { until(300) { false }; assertEquals("", shown()) }
        // Otra vez el mismo video: el calce guardado, sin escuchar nada
        val n = scouts; seen.clear(); ext.onLinkClosed(); open(); ext.choose("es"); until(5000) { ExtSubs.Status.READY in seen }
        assertTrue(ExtSubs.Status.READY in seen); assertEquals(n, scouts)
        // En inglés solo hay uno que no es de esta película
        seen.clear(); ext.choose("en"); until { ExtSubs.Status.NONE in seen }
        assertTrue("$seen", ExtSubs.Status.NONE in seen); assertFalse(ext.on); assertEquals("", shown())
        ext.release(); h.s.close(); NetSubs.baseForTests = null
    }

    // El que escucha aparte, con un reproductor de verdad (WAV por http): los tramos salen en su lugar exacto y rápido
    // Nadie lo tiene en español: el inglés, ya calzado, traducido de a pedazos (solo lo que viene)
    @Test fun sinEspanolSeTraduceElIngles() {
        val h = serve(1190); val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        h.files["/en.srt"] = srt(turns); h.files["/movie/tt0000009.json"] = """{"subtitles":[{"url":"${h.url}/en.srt","lang":"eng"}]}""".toByteArray()
        NetSubs.baseForTests = h.url
        val view = androidx.media3.ui.SubtitleView(ctx); var pos = 0L; val seen = ArrayList<ExtSubs.Status>(); var asked = 0; var off = false; val keys = ArrayList<String>()
        val ext = ExtSubs(ctx, view, VoiceTap(), { pos }, share = { keys += it.getString("lang") }, translate = { t -> asked++; Thread.sleep(200)
            if (off) org.json.JSONObject("""{"off":true}""") else org.json.JSONObject().put("t", org.json.JSONArray(t.map { "es:$it // dos" })) }) { s, _ -> seen += s }
        fun until(ms: Long, ok: () -> Boolean) { val t0 = System.currentTimeMillis(); while (!ok() && System.currentTimeMillis() - t0 < ms) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) } }
        fun shown(): String { val f = androidx.media3.ui.SubtitleView::class.java.getDeclaredField("cues").apply { isAccessible = true }; return (f.get(view) as List<*>).joinToString { (it as androidx.media3.common.text.Cue).text.toString() } }
        ext.onVideo("movie/tt0000009", "prueba", 1_190_000L) { _, _, _ -> null }
        val c = turns[60]; pos = ((c.s + c.e) / 2 * 1000).toLong()
        ext.choose("es"); assertFalse(ext.showing); until(8000) { ExtSubs.Status.READY in seen }; until(300) { false }
        assertTrue("$seen", ext.showing); assertEquals("es", ext.lang); assertTrue(shown(), shown().startsWith("es:") && shown().endsWith("${c.text}\ndos"))
        until(3000) { false }; assertTrue("pidió todo: $asked", asked < turns.size / SubTr.PIECE)
        // En inglés, tal cual y sin traducir
        val n = asked; ext.choose("en"); until(4000) { shown().isNotEmpty() }; assertTrue(shown(), shown().endsWith(c.text) && !shown().startsWith("es:")); assertEquals(n, asked)
        // Se acabó lo gratis del día: se dice, no queda esperando
        off = true; seen.clear(); ext.choose("es"); until(5000) { ExtSubs.Status.NONE in seen }; assertTrue("$seen", ExtSubs.Status.NONE in seen); assertFalse(ext.on)
        ext.release(); h.s.close(); NetSubs.baseForTests = null
    }

    @Test fun escuchaTramosSinSonar() {
        val sec = 600; val srv = serve(sec)
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val got = ArrayList<SubSync.Win>(); var end = false
        val up = DataSource.Factory { DefaultHttpDataSource.Factory().createDataSource() }
        val plan = listOf(300_000L to 60_000L, 100_000L to 60_000L, 200_000L to 60_000L, 480_000L to 60_000L)
        val sc = VoiceScout(ctx, MediaItem.fromUri("http://127.0.0.1:${srv.s.localPort}/a.wav"), DefaultMediaSourceFactory(ctx).setDataSourceFactory(VoiceScout.gate(up) { true }), plan, false, { got += it }, { end = true })
        val t0 = System.currentTimeMillis(); sc.start()
        while (!end && System.currentTimeMillis() - t0 < 40_000) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) }
        println("tramos ${got.map { it.t0 to it.sec }} en ${System.currentTimeMillis() - t0} ms")
        assertEquals(4, got.size); got.zip(plan).forEach { (g, p) -> assertEquals(p.first / 1000.0, g.t0, 0.2); assertEquals(60.0, g.sec, 0.5) }
        val f = SubSync.align(got, moved(1.0, -7.0)); assertTrue(f.sure); assertEquals(-7.0, f.offset, 0.25)
        srv.s.close()
    }

    // 29-12 (Phineas y Ferb, 9 s corrido a los 2 min): el que escucha aparte no entrega nada → se corrige con lo que va sonando
    @Test fun siElQueEscuchaNoEntregaSeCorrigeConLoQueSuena() {
        val h = serve(1); val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        h.files["/uno.srt"] = srt(moved(1.0, 9.0).filter { it.s > 0 })
        h.files["/movie/tt0000003.json"] = """{"subtitles":[{"url":"${h.url}/uno.srt","lang":"eng"}]}""".toByteArray()
        NetSubs.baseForTests = h.url
        val tap = VoiceTap(); tap.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(sr, 2, androidx.media3.common.C.ENCODING_PCM_16BIT)); tap.flush()
        var pos = 0L; val ext = ExtSubs(ctx, androidx.media3.ui.SubtitleView(ctx), tap, { pos }) { _, _ -> }
        fun <T> f(n: String): T { @Suppress("UNCHECKED_CAST") return ExtSubs::class.java.getDeclaredField(n).apply { isAccessible = true }.get(ext) as T }
        fun run(ms: Long, ok: () -> Boolean = { false }) { val t0 = System.currentTimeMillis(); while (!ok() && System.currentTimeMillis() - t0 < ms) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) } }
        // Uno que nunca entrega: los pedidos esperan para siempre
        ext.onVideo("movie/tt0000003", "x", 1_190_000L) { _, w, e -> VoiceScout(ctx, MediaItem.fromUri("${h.url}/a.wav"), DefaultMediaSourceFactory(ctx).setDataSourceFactory(VoiceScout.gate(DefaultHttpDataSource.Factory()) { false }), VoiceScout.spread(1_190_000L), false, w, e) }
        ext.choose("en"); run(8000) { f<Any?>("scout") != null }; assertNotNull(f<Any?>("scout"))
        val asked = ExtSubs::class.java.getDeclaredField("asked").apply { isAccessible = true }; var at = -1
        for (t in 0 until 90) {
            tap.queueInput(ByteBuffer.allocateDirect(sr * 4).order(ByteOrder.nativeOrder()).put(pcm(t, 1)).also { it.flip() }); tap.output
            pos = t * 1000L + 750; asked.setLong(ext, 0); ext.tick(); run(15)
            if (at < 0 && abs(f<SubSync.Fit>("fit").offset - 9.0) < 0.6) at = t
        }
        println("corregido a los $at s · ${f<SubSync.Fit>("fit").offset}")
        assertTrue("$at", at in 0..70); assertEquals(9.0, f<SubSync.Fit>("fit").offset, 0.6)
        // Se salió y se volvió con el mismo video sin haberlo confirmado: parte ya corregido
        ext.onLinkClosed(); ext.onVideo("movie/tt0000003", "x", 1_190_000L) { _, _, _ -> null }; ext.choose("en"); run(8000) { ext.showing }
        assertEquals(9.0, f<SubSync.Fit>("fit").offset, 0.6)
        ext.release(); h.s.close(); NetSubs.baseForTests = null
    }

    // La pantalla del reproductor de verdad: se elige «Español», escucha lo que el adelanto dejó en el disco y lo dibuja
    @Test fun enLaPantallaDelReproductor() {
        val h = serve(1190); val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        VideoStart.testUnmetered = true
        h.files["/bien.srt"] = srt(moved(1.0, -9.0)); NetSubs.baseForTests = h.url
        h.files["/movie/tt0000002.json"] = """{"subtitles":[{"url":"${h.url}/bien.srt","lang":"spa"}]}""".toByteArray()
        val req = org.json.JSONObject().put("directUrl", "${h.url}/a.wav").put("title", "Prueba").put("path", "/movies/tt0000002").put("api", h.url)
        val a = org.robolectric.Robolectric.buildActivity(PlayerActivity::class.java, android.content.Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup().get()
        val k = PlayerActivity::class.java
        fun <T> f(n: String): T { @Suppress("UNCHECKED_CAST") return k.getDeclaredField(n).apply { isAccessible = true }.get(a) as T }
        fun until(ms: Long, ok: () -> Boolean): Boolean { val t0 = System.currentTimeMillis(); while (System.currentTimeMillis() - t0 < ms) { if (ok()) return true; shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(10) }; return ok() }
        try {
            assertTrue("no abrió ${f<List<String>>("playErrors")} ${f<androidx.media3.common.Player?>("player")?.let { "" + it.playbackState + " " + it.playerError }}", until(20_000) { f<androidx.media3.common.Player?>("player")?.let { it.playbackState == androidx.media3.common.Player.STATE_READY && it.duration > 0 } == true })
            until(3000) { f<Any?>("extLink") != null }
            f<ReadAhead?>("readAhead")!!.onFirstFrame() // aquí no hay imagen: se avisa a mano que ya se ve
            k.getDeclaredMethod("extOn", String::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, "es", false)
            val ext = f<ExtSubs>("ext")
            assertTrue("no calzó (adelanto ${f<ReadAhead?>("readAhead")?.readyMs})", until(45_000) { ext.showing })
            fun fit() = ExtSubs::class.java.getDeclaredField("fit").apply { isAccessible = true }.get(ext) as SubSync.Fit?
            until(30_000) { fit()?.let { abs(it.offset + 9) < 0.35 } == true }
            assertEquals(-9.0, fit()!!.offset, 0.35)
        } finally { a.finish(); h.s.close(); NetSubs.baseForTests = null; VideoStart.testUnmetered = null }
    }

    // El detector de voz: silencio y un tono parejo no son voz, a cualquier velocidad de sonido y cantidad de canales
    @Test fun elDetectorNoSeEngana() {
        VoiceNet.load { ApplicationProvider.getApplicationContext<android.content.Context>().assets.open("voz.bin") }
        assertTrue(VoiceNet.ready)
        for ((hz, ch) in listOf(16000 to 1, 44100 to 2, 48000 to 6)) for (amp in listOf(0.0, 8000.0)) {
            val b = java.nio.ShortBuffer.wrap(ShortArray(hz * ch * 4) { (amp * Math.sin(2 * Math.PI * 440 * (it / ch) / hz)).toInt().toShort() })
            val q = VoiceNet.Talk(hz, ch).apply { add(b) }.hops(100)!!
            assertTrue("$hz $ch $amp ${q.max()}", q.drop(25).all { it < 0.5f })
        }
    }

    // Con audio real, solo a mano: -Psubsync=<carpeta con tdk.<segundo>.wav (16 kHz estéreo) y tdk.<idioma>.<n>.srt>
    @Test fun conPeliculasReales() {
        val dir = File(System.getProperty("subsync") ?: return)
        for (n in listOf("tdk", "shrek")) {
            val w = dir.listFiles()!!.filter { it.name.matches(Regex("$n\\.\\d+\\.wav")) }.map { f ->
                VoiceNet.load { File("src/main/assets/voz.bin").inputStream() }; val tk = VoiceNet.Talk(16000, 2)
                val v = ArrayList<Float>(); val b = f.readBytes(); tk.add(ByteBuffer.wrap(b, 78, b.size - 78).slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()); SubSync.Voice(16000, 2) { v += it }.add(ByteBuffer.wrap(b, 78, b.size - 78).slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer())
                SubSync.Win(f.name.split('.')[1].toDouble(), v.toFloatArray(), tk.hops(v.size)).also { println("${f.name} " + it.q!!.take(400).filterIndexed { i, _ -> i % 50 == 0 }.joinToString { x -> "%.3f".format(x) }) } }
                .map { w -> val a = 750; SubSync.Win(w.t0 + 30, w.v.copyOfRange(a, a + 375), w.q!!.copyOfRange(a, a + 375)) }.take(7) // solo 15 s de cada tramo: 105 s en total
            for (f in dir.listFiles()!!.filter { it.name.startsWith("$n.") && it.name.endsWith(".srt") }.sorted()) {
                val c = SubSync.parse(String(SideSubs.toVtt(f.readBytes()))); val t = System.currentTimeMillis(); val x = SubSync.align(w, c)
                println("${f.name} ${c.size} sure=${x.sure} z=%.3f 2º=%.3f r=%.4f o=%.2f latino=%.1f ${System.currentTimeMillis() - t} ms".format(x.z, x.second, x.rate, x.offset, SubSync.latinScore(c)))
            }
        }
    }

    // Las copias que coinciden entre sí llevan la hora de la película: esa va primero, sin escuchar nada
    @Test fun alTiroElQueCoincideConLosDemas() {
        fun t(l: String, u: String, rate: Double, off: Double) = SubSync.Text(l, u, moved(rate, off).filter { it.s > 0 })
        val h = SubSync.guess(listOf(t("es", "corrido", 1.0, -20.0), t("es", "bueno", 1.0, 0.0), t("en", "e1", 1.0, 0.2), t("en", "e2", 1.0, -0.1), t("es", "pal", 25 / 23.976, 0.0)), "es", 1240.0)
        assertTrue(h.first().x.url, h.first().x.url == "bueno" || h.first().x.url == "pal" && h.first().rate > 1.04)
        assertTrue(h.none { it.x.lang == "en" })
        // Una corrida de 20 s que va primero se corrige apenas se escucha un poco
        val w = listOf(300, 780).map { win(it, 15) }; val bad = h.first { it.x.url == "corrido" && it.rate == 1.0 }
        val (now, _) = SubSync.refine(w, h, 1240.0, SubSync.Pick(bad, 1.0, 0.0))
        val c = moved(1.0, -20.0); assertEquals("${now.h.x.url} ${now.off}", 600.0, when (now.h.x.url) { "corrido" -> (600.0 + 20) * now.rate + now.off; "pal" -> 600 / (25 / 23.976) * now.rate + now.off; else -> 600 * now.rate + now.off }, 0.5)
        assertTrue(c.isNotEmpty())
    }

    // 29-12 (La Bella y la Bestia): el único en español venía 34 s corrido; los demás textos lo dicen, sin escuchar nada
    @Test fun elQueVieneCorridoSaleEnSuHora() {
        fun t(l: String, u: String, off: Double) = SubSync.Text(l, u, moved(1.0, off).filter { it.s > 0 })
        val h = SubSync.guess(listOf(t("es", "corrido", -34.0), t("en", "e1", 0.0), t("en", "e2", 0.2), t("en", "e3", -0.1)), "es", 1240.0).first()
        assertEquals(-34.0, SubSync.Pick(h, 1.0, 0.0).off, 0.4)
        val w = listOf(300, 780, 500).map { win(it, 15) }; val (_, best) = SubSync.refine(w, listOf(h), 1240.0, SubSync.Pick(h, 1.0, 0.0))
        assertEquals(-34.0, SubSync.polish(w, best).off, 0.35)
    }

    // 29-12, otra copia del mismo título (el inglés de otra fuente) con el texto 3,4 s corrido: lo que se confirma es la mejor hora
    @Test fun seConfirmaLaMejorHoraNoLaQueEstabaPuesta() {
        val x = SubSync.Text("en", "u", moved(1.0, -3.4).filter { it.s > 0 }); val h = SubSync.Hyp(x, 1.0, 4.0)
        val w = listOf(300, 780, 500).map { win(it, 15) }
        val (_, best) = SubSync.refine(w, listOf(h), 1240.0, SubSync.Pick(h, 1.0, 0.0)); val p = SubSync.polish(w, best)
        assertEquals("rate ${p.rate}", 600.0, (600 + 3.4) * p.rate + p.o, 0.35)
    }

    // Con títulos reales, solo a mano: -Psubsync=<carpeta con mu/*.json (dur, w: t/v/q, subs: l/c)>. Lo mismo que da subsync.js
    @Test fun alTiroConTitulosReales() {
        val fs = File(System.getProperty("subsync") ?: return, "mu").listFiles { f -> f.name.endsWith(".json") }?.sorted() ?: return
        for (f in fs) {
            val d = org.json.JSONObject(f.readText()); val dur = d.getDouble("dur")
            fun fl(a: org.json.JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
            val w = d.getJSONArray("w").let { a -> List(a.length()) { i -> a.getJSONObject(i).let { SubSync.Win(it.getDouble("t"), fl(it.getJSONArray("v")), fl(it.getJSONArray("q"))) } } }
            val x = d.getJSONArray("subs").let { a -> List(a.length()) { i -> a.getJSONObject(i).let { s -> val c = s.getJSONArray("c"); SubSync.Text(s.getString("l"), s.getString("l") + i, List(c.length()) { k -> c.getJSONArray(k).let { SubSync.Cue(it.getDouble(0), it.getDouble(1), it.getString(3)) } }) } } }
            for (l in listOf("es", "en")) {
                val t0 = System.currentTimeMillis(); val h = SubSync.guess(x, l, dur); if (h.isEmpty()) continue; val ms = System.currentTimeMillis() - t0
                var cur = SubSync.Pick(h[0], 1.0, 0.0); val out = StringBuilder("${f.name} $l ${h[0].x.url} ${"%.3f".format(h[0].rate)}"); var n = 0
                for (k in 1..w.size) { val (a, b) = SubSync.refine(w.take(k), h, dur, cur); cur = a; out.append(" | ${a.h.x.url} %.4f %.1f".format(a.rate, a.o)); if (k >= 3 && b.s > SubSync.SURE) { n = k; break } }
                println("$out listo $n $ms ms")
            }
        }
    }
}
