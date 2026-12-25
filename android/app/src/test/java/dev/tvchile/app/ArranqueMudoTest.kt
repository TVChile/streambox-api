package dev.tvchile.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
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

// 05-12 (el usuario: «En mi celular intenté reproducir VisionQuest, esperé y esperé y no pasó nada, tuve que salir y
// volver a reproducir»): el enlace preparado (GnulaHD/Vidara) entregó la lista y después ningún trozo; el reproductor se
// quedó esperando 105 s. Aquí: un enlace guardado cuya lista responde y cuyos trozos NUNCA llegan (la conexión queda
// abierta, como en el reporte). El vigilante de arranque debe dejarlo a los ~20 s y pasar a la API sin volver a pedir
// esa fuente (`disabled=gnula`). La API ofrece primero otro enlace del MISMO servidor muerto (como el «Vidara guardado»):
// se salta sin esperar otra vez, y se reproduce la opción siguiente. Sin el arreglo, el reproductor espera para siempre
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ArranqueMudoTest {
    private class Srv(val handle: (path: String, out: java.io.OutputStream, s: java.net.Socket) -> Unit) {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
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

    // 25-12 (reportes: «sin imagen en 30 s», «sin imagen en 20 s»): el servidor no está mudo, gotea (~3 KB/s): nunca iba a
    // partir y se esperaba 18–30 s. A los ~12 s se pasa a la siguiente fuente
    @Test fun enlaceQueGoteaSeDejaALos12s() {
        val m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4.0,\nseg0.ts\n#EXTINF:4.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        val gotea = Srv { path, out, s ->
            if (path.contains(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", m3u8.toByteArray()) else {
                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: 4000000\r\n\r\n".toByteArray())
                while (true) { out.write(ByteArray(300)); out.flush(); Thread.sleep(10) } // 25 ms reales = 250 ms simulados
            }
        }
        val video = javaClass.classLoader!!.getResourceAsStream("sim/video.mp4")!!.readBytes()
        var port = 0
        val bueno = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt2/play/") -> send(out, s, "application/json", JSONObject().put("url", "http://127.0.0.1:$port/bueno.mp4")
                    .put("contentType", "video/mp4").put("source", "Buena").put("sourceId", "buena").put("attempt", 0).put("remaining", 0).toString().toByteArray())
                path.startsWith("/bueno.mp4") -> send(out, s, "video/mp4", video)
                else -> send(out, s, "application/json", "{}".toByteArray())
            }
        }
        port = bueno.port
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            dev.tvchile.app.tv.SinRed.aplicar()
            Prep.remember(ctx, "/series/tt2:1:1", "http://127.0.0.1:${gotea.port}/gotea.m3u8", true, emptyMap(), "UA", "GnulaHD", "gnula", null)
            val req = JSONObject().put("api", "http://127.0.0.1:$port").put("path", "/series/tt2").put("season", 1).put("episode", 1).put("title", "Serie")
            val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun f(n: String) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
            fun url(): String? = f("link")?.let { l -> l.javaClass.getDeclaredField("url").apply { isAccessible = true }.get(l) as String }
            var simulado = 0L
            val until = System.currentTimeMillis() + 20_000
            while (url()?.endsWith("/bueno.mp4") != true && System.currentTimeMillis() < until) {
                loop.idleFor(java.time.Duration.ofMillis(250)); simulado += 250; Thread.sleep(25)
            }
            val diag = "simulado=$simulado errores=${f("playErrors")}"
            assertEquals("siguió esperando al que gotea $diag", "http://127.0.0.1:$port/bueno.mp4", url())
            assertTrue("tardó $diag", simulado in 11_500..15_500)
            c.pause().stop().destroy(); loop.idle()
        } finally { gotea.close(); bueno.close() }
    }

    @Test fun enlaceMudoPasaASiguienteFuente() {
        val video = javaClass.classLoader!!.getResourceAsStream("sim/video.mp4")!!.readBytes()
        val m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4.0,\nseg0.ts\n#EXTINF:4.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        // Servidor «Vidara» que entrega las listas y nunca los trozos (conexión abierta, muda)
        val muerto = Srv { path, out, s ->
            if (path.contains(".m3u8")) send(out, s, "application/vnd.apple.mpegurl", m3u8.toByteArray()) else Thread.sleep(120_000)
        }
        val pedidosApi = java.util.Collections.synchronizedList(mutableListOf<String>())
        var buenoPort = 0
        // API + la fuente que sí funciona (otro servidor)
        val bueno = Srv { path, out, s ->
            when {
                path.startsWith("/v1/series/tt1/play/") -> {
                    pedidosApi.add(path)
                    // Opción 0: otro enlace del MISMO servidor muerto (como «Vidara guardado»); opción 1: la buena
                    val first = path.contains("attempt=0")
                    val j = if (first) JSONObject().put("url", "http://127.0.0.1:${muerto.port}/otra.m3u8")
                        .put("contentType", "application/vnd.apple.mpegurl").put("source", "Vidara guardado").put("sourceId", "hoster")
                    else JSONObject().put("url", "http://127.0.0.1:$buenoPort/bueno.mp4").put("contentType", "video/mp4")
                        .put("source", "Buena").put("sourceId", "buena")
                    j.put("attempt", if (first) 0 else 1).put("remaining", if (first) 1 else 0)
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
            // El enlace preparado/guardado de GnulaHD (como el de VisionQuest)
            Prep.remember(ctx, "/series/tt1:1:1", "http://127.0.0.1:${muerto.port}/muda.m3u8", true, emptyMap(), "UA", "GnulaHD", "gnula", null)
            val req = JSONObject().put("api", "http://127.0.0.1:$buenoPort").put("path", "/series/tt1").put("season", 1).put("episode", 1)
                .put("title", "Serie · T1:E1")
            val intent = Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())
            Thread.setDefaultUncaughtExceptionHandler { _, e -> errs.add(e.stackTraceToString().take(2500)) }
            val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
            val act = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            fun f(n: String) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(act)
            fun url(): String? = f("link")?.let { l -> l.javaClass.getDeclaredField("url").apply { isAccessible = true }.get(l) as String }
            var simulado = 0L
            val until = System.currentTimeMillis() + 30_000
            while (url()?.endsWith("/bueno.mp4") != true && System.currentTimeMillis() < until) {
                loop.idleFor(java.time.Duration.ofMillis(250)); simulado += 250; Thread.sleep(25)
            }
            val diag = "simulado=$simulado errores=${f("playErrors")} api=$pedidosApi muerto=${muerto.paths} fallas=$errs"
            assertEquals("no pasó a la siguiente fuente (sigue esperando el enlace mudo) $diag", "http://127.0.0.1:$buenoPort/bueno.mp4", url())
            // Una sola espera (~9–11 s desde el 19-12; antes ~20 s): el 2.º enlace del servidor muerto se saltó sin esperar otra vez
            assertTrue("tardó $simulado ms en dejar el enlace mudo · $diag", simulado in 8_500..16_000)
            assertFalse("volvió a esperar al servidor muerto · $diag", muerto.paths.any { it.startsWith("/otra.m3u8") })
            assertTrue("volvió a pedir la fuente que no partió · $diag", pedidosApi.first().let { it.contains("disabled=") && it.contains("gnula") })
            assertTrue(errs.toString(), errs.isEmpty())
            c.pause().stop().destroy(); loop.idle()
        } finally { Thread.setDefaultUncaughtExceptionHandler(antes); muerto.close(); bueno.close() }
    }
}
