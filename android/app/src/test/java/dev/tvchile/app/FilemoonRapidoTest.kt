package dev.tvchile.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

// Filemoon rápido (06-12): un servidor de mentira hace de Filemoon («Byse»): /api/videos/<código> entrega la dirección
// del master cifrada con AES-GCM (clave en key_parts, como el de verdad) y el master responde 404 la 1.ª vez. La app
// debe descifrarla, reintentar el master y elegir el audio en español, sin abrir ninguna ventana.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FilemoonRapidoTest {
    private lateinit var srv: ServerSocket
    private val masterHits = AtomicInteger()
    private val apiHits = AtomicInteger()
    private val sinVideo = AtomicInteger()
    private fun b64u(b: ByteArray) = android.util.Base64.encodeToString(b,
        android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    private fun playback(url: String, version: Int?): JSONObject {
        val rnd = SecureRandom()
        val key = ByteArray(32).also(rnd::nextBytes)
        val iv = ByteArray(12).also(rnd::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val blob = c.doFinal("﻿{\"sources\":[{\"url\":\"$url\"}]}".toByteArray())
        val parts = JSONArray()
        if (version == null) { parts.put(b64u(key.copyOfRange(0, 16))); parts.put(b64u(key.copyOfRange(16, 32))) }
        else {
            // 30 trozos señuelo; la clave de verdad en [v-1] y [30-v]
            val list = MutableList(31) { b64u(ByteArray(16).also(rnd::nextBytes)) }
            list[version - 1] = b64u(key.copyOfRange(0, 16)); list[30 - version] = b64u(key.copyOfRange(16, 32))
            list.forEach { parts.put(it) }
        }
        return JSONObject().put("iv", b64u(iv)).put("payload", b64u(blob)).put("key_parts", parts).apply { version?.let { put("version", "$it") } }
    }

    @Volatile private var version: Int? = 7

    @Before fun up() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${srv.localPort}"
        CineCalidad.fastHosts = listOf(base)
        CineCalidad.masterRetryMs = 10
        thread(isDaemon = true) {
            while (!srv.isClosed) {
                val s = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use { sock ->
                        val head = sock.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }
                        val path = head.firstOrNull()?.split(" ")?.getOrNull(1) ?: "/"
                        val (st, body) = when {
                            path == "/api/videos/falsa" -> { apiHits.incrementAndGet(); 200 to JSONObject().put("playback", playback("$base/hls/falsa.m3u8", version)).toString() }
                            // la 1.ª dirección da el 404 de SprintCDN; la 2.ª (vuelta siguiente) entrega el video
                            path == "/api/videos/tarda" -> { val n = apiHits.incrementAndGet(); 200 to JSONObject().put("playback", playback(if (n == 1) "$base/hls/falsa.m3u8" else "$base/hls/master.m3u8", version)).toString() }
                            path == "/hls/falsa.m3u8" -> 404 to "<!doctype html><title>404 – SprintCDN</title>"
                            path == "/api/videos/abc123" -> 200 to JSONObject().put("playback", playback("$base/hls/master.m3u8", version)).toString()
                            path == "/hls/master.m3u8" && masterHits.incrementAndGet() == 1 -> 404 to "no"
                            path == "/hls/master.m3u8" -> 200 to "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Español\",LANGUAGE=\"es\"\n#EXT-X-STREAM-INF:BANDWIDTH=5000000,AUDIO=\"a\"\nv.m3u8\n"
                            else -> { if (path.startsWith("/api/videos/")) sinVideo.incrementAndGet(); 404 to "no" }
                        }
                        val b = body.toByteArray()
                        sock.getOutputStream().apply {
                            write("HTTP/1.1 $st X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush()
                        }
                    }
                }
            }
        }
    }

    @After fun down() { CineCalidad.fastHosts = null; CineCalidad.fastRounds = 4; CineCalidad.resetFast(); srv.close() }

    // 25-12: Filemoon responde 404 a TODO código en /api/videos: con 2 videos distintos el camino rápido se salta (la
    // ventana parte de inmediato). Un solo código que no existe no lo apaga, ni el mismo repetido
    @Test fun siFilemoonRechazaTodoSeSaltaElCaminoRapido() {
        assertNull(CineCalidad.direct("uno")); assertNull(CineCalidad.direct("uno"))
        assertNotNull(CineCalidad.direct("abc123")) // responde: sigue encendido y se olvida lo anterior
        assertNull(CineCalidad.direct("dos")); assertNull(CineCalidad.direct("tres"))
        val antes = sinVideo.get()
        assertNull(CineCalidad.direct("cuatro"))
        assertEquals("ya no debía preguntar", antes, sinVideo.get())
    }

    @Test fun descifraYEligeEspanol() {
        val v = CineCalidad.direct("abc123")!!
        assertEquals("http://127.0.0.1:${srv.localPort}/hls/master.m3u8", v.url)
        assertEquals("Español", v.latino)
        assertEquals(2, masterHits.get())
    }

    @Test fun claveEnTodasLasPartes() {
        version = null
        assertEquals("Español", CineCalidad.direct("abc123")!!.latino)
    }

    @Test fun codigoQueNoExisteDevuelveNada() {
        assertNull(CineCalidad.direct("nada"))
    }

    // 20-12 (1.9.496): el «404 – SprintCDN» no siempre es definitivo (en el Samsung, 6 s después con una dirección nueva
    // el video salió): se pide una dirección nueva por vuelta, nunca se apaga el camino rápido
    @Test fun el404SeReintentaConUnaDireccionNueva() {
        val v = CineCalidad.direct("tarda")!!
        assertEquals("http://127.0.0.1:${srv.localPort}/hls/master.m3u8", v.url)
        assertEquals(2, apiHits.get())
    }

    @Test fun siSiempreDa404SeRindeTrasLasVueltas() {
        CineCalidad.fastRounds = 3
        assertNull(CineCalidad.direct("falsa"))
        assertEquals(3, apiHits.get())
        apiHits.set(0)
        assertNotNull(CineCalidad.direct("abc123")) // y no queda apagado: el siguiente sí se intenta
    }

    @Test fun seCortaSiLaVentanaGano() {
        assertNull(CineCalidad.direct("falsa") { apiHits.get() >= 1 })
        assertEquals(1, apiHits.get())
    }
}
