package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 11-12 (el usuario: «se demora harto en reproducir una película, Amenaza explosiva se demora harto, mucho»): GnulaHD
// entregó un Vidara en un servidor lentísimo y la app lo esperó 45 s, con Nuve+ YA lista desde la carrera. Aquí: la API da
// primero un enlace cuyo servidor (127.0.0.2) entrega la lista al instante y los trozos A GOTAS (1 KB por segundo), y en la
// carrera otra opción que funciona (127.0.0.1). El rescate rápido debe pasar a la que ya está lista a los ~10 s (antes:
// 45 s), anotar el servidor lento (SlowHosts) y no volver a pedirle nada a la API
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class RescateRapidoTest {
    private class Srv(addr: String, val handle: (path: String, out: java.io.OutputStream, s: java.net.Socket) -> Unit) {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName(addr))
        val port get() = server.localPort
        val paths: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        private val keep = java.util.Collections.synchronizedList(mutableListOf<java.net.Socket>())
        init {
            Thread { try { while (true) { val s = server.accept(); keep.add(s); Thread { try { serve(s) } catch (_: Exception) {} }.start() } } catch (_: Exception) {} }.start()
        }
        private fun serve(s: java.net.Socket) {
            val ins = s.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val c = ins.read(); if (c < 0) return; head.append(c.toChar()) }
            val path = head.lineSequence().first().split(' ')[1]
            paths.add(path)
            handle(path, s.getOutputStream(), s)
        }
        fun close() { server.close(); keep.forEach { try { it.close() } catch (_: Exception) {} } }
    }

    private fun send(out: java.io.OutputStream, s: java.net.Socket, type: String, body: ByteArray) {
        out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body); out.flush(); s.close()
    }

    @Test fun arranqueAGotasPasaALaYaLista() {
        val video = javaClass.classLoader!!.getResourceAsStream("sim/video.mp4")!!.readBytes()
        val ts = javaClass.classLoader!!.getResourceAsStream("rewind/s0.ts")!!.readBytes()
        val m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4.0,\nseg0.ts\n#EXTINF:4.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        // Servidor lento: la lista al instante, los trozos a 1 KB por segundo (de verdad, no simulado)
        val lento = Srv("127.0.0.2") { path, out, s ->
            if (path.contains(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", m3u8.toByteArray())
            else {
                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${ts.size}\r\nConnection: close\r\n\r\n".toByteArray())
                var i = 0
                while (i < ts.size) { val n = minOf(1024, ts.size - i); out.write(ts, i, n); out.flush(); i += n; Thread.sleep(1000) }
                s.close()
            }
        }
        val pedidosApi = java.util.Collections.synchronizedList(mutableListOf<String>())
        var buenoPort = 0
        val bueno = Srv("127.0.0.1") { path, out, s ->
            when {
                path.startsWith("/v1/movies/tt9/play") -> {
                    pedidosApi.add(path)
                    val j = JSONObject().put("url", "http://127.0.0.2:${lento.port}/lenta.m3u8").put("contentType", "application/vnd.apple.mpegurl")
                        .put("source", "Lenta").put("sourceId", "lenta").put("attempt", 0).put("remaining", 1)
                        .put("race", JSONArray().put(JSONObject().put("attempt", 1).put("url", "http://127.0.0.1:$buenoPort/bueno.mp4")
                            .put("contentType", "video/mp4").put("source", "Buena").put("sourceId", "buena").put("verified", true)))
                    send(out, s, "application/json", j.toString().toByteArray())
                }
                path.startsWith("/bueno.mp4") -> send(out, s, "video/mp4", video)
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        buenoPort = bueno.port
        val antes = Thread.getDefaultUncaughtExceptionHandler()
        val errs = java.util.Collections.synchronizedList(mutableListOf<String>())
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            SlowHosts.init(ctx); SlowHosts.reset(); SlowHosts.allowLocal = true
            val req = JSONObject().put("api", "http://127.0.0.1:$buenoPort").put("path", "/movies/tt9").put("title", "Amenaza")
            val intent = Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())
            Thread.setDefaultUncaughtExceptionHandler { _, e -> errs.add(e.stackTraceToString().take(2500)) }
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun f(n: String) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
            fun url(): String? = f("link")?.let { l -> l.javaClass.getDeclaredField("url").apply { isAccessible = true }.get(l) as String }
            // Primero se elige la lenta (la de más arriba)
            var simulado = 0L
            var t = System.currentTimeMillis() + 15_000
            while (url()?.contains("/lenta.m3u8") != true && System.currentTimeMillis() < t) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
            assertTrue("no eligió primero la lenta: ${url()} ${f("playErrors")}", url()?.contains("/lenta.m3u8") == true)
            t = System.currentTimeMillis() + 30_000
            while (url()?.endsWith("/bueno.mp4") != true && System.currentTimeMillis() < t) {
                loop.idleFor(java.time.Duration.ofMillis(250)); simulado += 250; Thread.sleep(25)
            }
            val g = { v: Any, n: String -> v.javaClass.getDeclaredField(n).apply { isAccessible = true }.get(v) }
            val runs = (f("runs") as Map<*, *>).entries.joinToString { e -> "${e.key}:done=${g(e.value!!, "done")} link=${g(e.value!!, "link") != null}" }
            val diag = "simulado=$simulado errores=${f("playErrors")} api=$pedidosApi lento=${lento.paths} runs=[$runs] tried=${f("tried")} attempt=${f("attempt")} fallas=$errs"
            println("rescate: $diag")
            assertEquals("no pasó a la que ya estaba lista $diag", "http://127.0.0.1:$buenoPort/bueno.mp4", url())
            assertTrue("tardó $simulado ms en dejar la lenta (antes 45 s) · $diag", simulado in 8_000..13_000)
            assertEquals("volvió a la API (la buena ya estaba lista) · $diag", 1, pedidosApi.size)
            assertTrue("no anotó el servidor lento", SlowHosts.isSlow("127.0.0.2"))
            assertFalse("anotó el servidor bueno", SlowHosts.isSlow("127.0.0.1"))
            assertTrue(errs.toString(), errs.isEmpty())
            c.pause().stop().destroy(); loop.idle()
        } finally { Thread.setDefaultUncaughtExceptionHandler(antes); lento.close(); bueno.close(); SlowHosts.reset(); SlowHosts.allowLocal = false }
    }

    // 27-12 (el usuario: «si selecciono manualmente NetMirror tampoco abre con ella»): elegida a mano se abre ella, aunque
    // su servidor esté anotado como lento y haya fallado antes en este título, y aunque la API ofrezca otra ya lista
    @Test fun laElegidaAManoSeAbreAunqueEsteVetada() {
        val video = javaClass.classLoader!!.getResourceAsStream("sim/video.mp4")!!.readBytes()
        val elegida = Srv("127.0.0.2") { _, out, s -> send(out, s, "video/mp4", video) }
        var port = 0
        val srv = Srv("127.0.0.1") { path, out, s ->
            when {
                path.startsWith("/v1/movies/tt7/play") -> send(out, s, "application/json", JSONObject().put("url", "http://127.0.0.1:$port/otra.mp4").put("contentType", "video/mp4")
                    .put("source", "Otra").put("sourceId", "otra").put("attempt", 0).put("remaining", 1)
                    .put("race", JSONArray().put(JSONObject().put("attempt", 1).put("url", "http://127.0.0.2:${elegida.port}/mia.mp4")
                        .put("contentType", "video/mp4").put("source", "Mia").put("sourceId", "mia").put("verified", true))).toString().toByteArray())
                path.startsWith("/otra.mp4") -> send(out, s, "video/mp4", video)
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            SlowHosts.init(ctx); SlowHosts.reset(); SlowHosts.allowLocal = true
            SlowHosts.mark("127.0.0.2")
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/movies/tt7").put("title", "Prueba")
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun campo(n: String) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }
            fun url(): String? = campo("link").get(act)?.let { l -> l.javaClass.getDeclaredField("url").apply { isAccessible = true }.get(l) as String }
            fun espera(fin: String) { val t = System.currentTimeMillis() + 12_000; while (url()?.endsWith(fin) != true && System.currentTimeMillis() < t) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(15) } }
            espera("/otra.mp4")
            assertTrue("no partió con la otra: ${url()}", url()?.endsWith("/otra.mp4") == true)
            campo("goneHosts").set(act, "/movies/tt7" to hashSetOf("127.0.0.2:${elegida.port}"))
            campo("knownSources").get(act).let { @Suppress("UNCHECKED_CAST") (it as MutableMap<String, String>).remove("otra") } // la app aún no conocía la otra
            PlayerActivity::class.java.getDeclaredMethod("switchSource", String::class.java).apply { isAccessible = true }.invoke(act, "mia")
            espera("/mia.mp4")
            for (i in 0 until 20) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10) }
            assertEquals("no abrió con la elegida · ${campo("playErrors").get(act)}", "http://127.0.0.2:${elegida.port}/mia.mp4", url())
            c.pause().stop().destroy(); loop.idle()
        } finally { elegida.close(); srv.close(); SlowHosts.reset(); SlowHosts.allowLocal = false }
    }

    // 12-12 (el usuario con «Animal»: «queda cargando y da error de sin internet»): la lista responde pero el servidor de
    // los trozos rechaza la conexión. Con internet en la casa eso es la FUENTE: 1 reintento y la siguiente (ya lista en la
    // carrera), nunca la pantalla «Sin conexión a internet» tras 6 reintentos
    @Test fun servidorQueNoContestaNoEsSinInternet() {
        val video = javaClass.classLoader!!.getResourceAsStream("sim/video.mp4")!!.readBytes()
        val cerrado = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.2")).let { val p = it.localPort; it.close(); p }
        val m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4.0,\nhttp://127.0.0.2:$cerrado/seg0.ts\n#EXTINF:4.0,\nhttp://127.0.0.2:$cerrado/seg1.ts\n#EXT-X-ENDLIST\n"
        val pedidosApi = java.util.Collections.synchronizedList(mutableListOf<String>())
        var port = 0
        val srv = Srv("127.0.0.1") { path, out, s ->
            when {
                path.startsWith("/v1/series/tt8/play") -> {
                    pedidosApi.add(path)
                    val j = JSONObject().put("url", "http://127.0.0.1:$port/caida.m3u8").put("contentType", "application/vnd.apple.mpegurl")
                        .put("source", "Caida").put("sourceId", "caida").put("attempt", 0).put("remaining", 1)
                        .put("race", JSONArray().put(JSONObject().put("attempt", 1).put("url", "http://127.0.0.1:$port/bueno.mp4")
                            .put("contentType", "video/mp4").put("source", "Buena").put("sourceId", "buena").put("verified", true)))
                    send(out, s, "application/json", j.toString().toByteArray())
                }
                path.startsWith("/caida.m3u8") -> send(out, s, "application/vnd.apple.mpegurl", m3u8.toByteArray())
                path.startsWith("/bueno.mp4") -> send(out, s, "video/mp4", video)
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = srv.port
        val antes = Thread.getDefaultUncaughtExceptionHandler()
        val errs = java.util.Collections.synchronizedList(mutableListOf<String>())
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            SlowHosts.init(ctx); SlowHosts.reset()
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/series/tt8").put("season", 1).put("episode", 1).put("title", "Animal · T1:E1")
            val intent = Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())
            Thread.setDefaultUncaughtExceptionHandler { _, e -> errs.add(e.stackTraceToString().take(2500)) }
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun f(n: String) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
            fun url(): String? = f("link")?.let { l -> l.javaClass.getDeclaredField("url").apply { isAccessible = true }.get(l) as String }
            var simulado = 0L
            var falloAntes = false
            var llego = false
            val t = System.currentTimeMillis() + 40_000
            // De a 100 ms y mirando ANTES de avanzar: en el simulador, la fuente buena a veces dice «video no compatible»
            // (sin decodificador cuando corren varias pruebas juntas); eso es de la prueba, no de la app
            while (System.currentTimeMillis() < t) {
                if (url()?.endsWith("/bueno.mp4") == true) { llego = true; break }
                if (f("failed") == true) { falloAntes = true; break }
                loop.idleFor(java.time.Duration.ofMillis(100)); simulado += 100; Thread.sleep(10)
            }
            val diag = "simulado=$simulado errores=${f("playErrors")} api=$pedidosApi fallas=$errs"
            println("servidor caído: $diag")
            assertFalse("mostró la pantalla de error antes de probar la otra fuente · $diag", falloAntes)
            assertTrue("no pasó a la fuente que funciona · $diag", llego)
            assertTrue("tardó $simulado ms (antes 6 reintentos, más de 1 min) · $diag", simulado < 30_000)
            assertTrue("no anotó por qué · $diag", f("playErrors").toString().contains("no respondió"))
            assertTrue(errs.toString(), errs.isEmpty())
            c.pause().stop().destroy(); loop.idle()
        } finally { Thread.setDefaultUncaughtExceptionHandler(antes); srv.close(); SlowHosts.reset() }
    }
}
