package dev.tvchile.app

import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

// 20-12 (el usuario: «se demora pero demasiado en descargar y subir al buckets, quiero que sea extremadamente rápido»).
// Un servidor local que entrega ~2 MB/s POR CONEXIÓN (como muchos servidores de video), la API de /v1/mifuente y un
// bucket de mentira. Antes: una conexión (40 MB ≈ 20 s) y la subida recién al final. Ahora: varias conexiones a la vez
// y la subida empieza mientras baja
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DescargaRapidaTest {
    private lateinit var srv: ServerSocket
    private val base get() = "http://127.0.0.1:${srv.localPort}"
    private val file = ByteArray(40 * 1024 * 1024) { ((it * 31 + (it shr 12)) % 251).toByte() }
    private val active = AtomicInteger() // pedidos de video abiertos ahora
    private val maxActive = AtomicInteger()
    private val firstPutAt = AtomicLong(0)
    private val lastVideoAt = AtomicLong(0)
    private val parts = ConcurrentHashMap<Int, ByteArray>()
    @Volatile private var noRange = false
    @Volatile private var limit429 = 0 // > 0: con más conexiones a la vez que esto, 429
    @Volatile private var bytesPerSec = 2L * 1024 * 1024
    @Volatile private var fullBucket = false // el primer bucket (9) está lleno y corta; el otro (10) recibe
    @Volatile private var noneLeft = false
    @Volatile private var twinOther = false
    private val twinBytes = AtomicLong()
    private var assigned: JSONObject? = null
    private var done: JSONArray? = null
    private var aborted = false
    private val stallOnce = ConcurrentHashMap<String, Boolean>()

    // HLS: 30 trozos de 300 KB cifrados con AES-128
    private val key = ByteArray(16) { (it * 7 + 3).toByte() }
    private val plain = (0 until 30).map { i -> ByteArray(300_000) { ((it + i * 13) % 241).toByte() } }
    private val enc = plain.mapIndexed { i, p ->
        val iv = ByteArray(16).also { it[15] = i.toByte() }
        Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(p)
    }

    @Before fun up() {
        Downloader.testFastRetry = true
        Downloader.testPhoneDir = phoneDir.apply { deleteRecursively(); mkdirs() }
        srv = ServerSocket(0, 100, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val so = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { so.use { serve(it) } } }
            }
        }
    }

    @After fun down() { Downloader.testFastRetry = false; Downloader.testGrowMs = 4000; FileParts.testTwin = null; Downloader.testPhoneDir = null; srv.close() }
    private val phoneDir get() = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "telefono")

    private fun readLine(i: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) { val c = i.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.write(c) }
        return b.toString()
    }

    private fun serve(so: Socket) {
        val input = so.getInputStream()
        val first = readLine(input)
        if (first.isEmpty()) return
        val (method, path) = first.split(' ').let { it[0] to it[1] }
        val h = HashMap<String, String>()
        while (true) { val l = readLine(input); if (l.isEmpty()) break; h[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
        // Como Backblaze lleno: responde 403 y corta sin leer lo que se envía (la app ve «Broken pipe»)
        if (method == "PUT" && fullBucket && path.contains("b=9&")) {
            val m = "<Error><Code>AccessDenied</Code><Message>Cannot upload files, storage cap exceeded.</Message></Error>"
            if (h["content-length"]!!.toInt() < 100) input.read(ByteArray(100))
            so.getOutputStream().apply { write("HTTP/1.1 403 X\r\nContent-Length: ${m.length}\r\nConnection: close\r\n\r\n$m".toByteArray()); flush() }
            return
        }
        val body = h["content-length"]?.toInt()?.let { n -> ByteArray(n).also { var o = 0; while (o < n) { val k = input.read(it, o, n - o); if (k < 0) break; o += k } } } ?: ByteArray(0)
        val out = so.getOutputStream()
        fun send(code: Int, bytes: ByteArray, extra: String = "", slow: Boolean = false) {
            out.write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\n${extra}Connection: close\r\n\r\n".toByteArray())
            if (!slow) { out.write(bytes); out.flush(); return }
            var o = 0
            val step = 64 * 1024
            while (o < bytes.size) {
                val k = minOf(step, bytes.size - o)
                out.write(bytes, o, k); out.flush(); o += k
                Thread.sleep(step * 1000L / bytesPerSec)
            }
        }
        when {
            path.startsWith("/v1/mifuente") -> {
                val j = JSONObject(String(body))
                val r = when (j.getString("action")) {
                    "state" -> JSONObject().put("buckets", JSONArray().put(JSONObject().put("id", 7).put("ok", true)))
                    "uploadStart" -> JSONObject().put("key", "descargas/" + j.getString("name")).put("uploadId", "U1")
                        .put("partSize", 4 * 1024 * 1024).put("parts", 1).put("bucket", if ((j.optJSONArray("avoid")?.length() ?: 0) > 0) 10 else 9) // la API la movió a otro bucket
                        .let { if (noneLeft && (j.optJSONArray("avoid")?.length() ?: 0) > 0) JSONObject().put("error", JSONObject().put("message", "No queda espacio en tus buckets")) else it }
                    "uploadUrls" -> {
                        if (!fullBucket) assertEquals(9, j.getInt("bucket"))
                        val a = JSONArray(); for (n in j.getInt("from")..j.getInt("to")) a.put("$base/s3/part?b=${j.getInt("bucket")}&n=$n")
                        JSONObject().put("urls", a)
                    }
                    "uploadDone" -> { done = j.getJSONArray("parts"); JSONObject().put("ok", true) }
                    "uploadAbort" -> { aborted = true; JSONObject().put("ok", true) }
                    "assign" -> { assigned = j; JSONObject().put("ok", true) }
                    else -> JSONObject()
                }
                send(200, r.toString().toByteArray(), "Content-Type: application/json\r\n")
            }
            method == "PUT" && path.startsWith("/s3/part") -> {
                firstPutAt.compareAndSet(0, System.currentTimeMillis())
                val n = path.substringAfter("n=").toInt()
                parts[n] = body
                send(200, ByteArray(0), "ETag: \"e$n\"\r\n")
            }
            path.startsWith("/video.mkv") -> video(h["range"], ::send)
            path.startsWith("/twin.mkv") -> { // el gemelo: mismo archivo, mucho más rápido (o otro archivo)
                val (a, z) = h["range"]!!.removePrefix("bytes=").split('-').let { (x, y) -> x.toInt() to y.toInt() }
                val b = file.copyOfRange(a, minOf(z + 1, file.size))
                if (!twinOther) twinBytes.addAndGet(b.size.toLong())
                send(206, if (twinOther) ByteArray(b.size) else b, "Content-Range: bytes $a-$z/${if (twinOther) 999 else file.size}\r\n")
            }
            path == "/m.m3u8" -> send(200, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nhi.m3u8\n".toByteArray())
            path == "/hi.m3u8" -> {
                val sb = StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n")
                for (i in plain.indices) sb.append("#EXTINF:4,\nseg$i.ts\n")
                sb.append("#EXT-X-ENDLIST\n")
                send(200, sb.toString().toByteArray())
            }
            path == "/k.bin" -> send(200, key)
            path.startsWith("/seg") -> {
                val i = path.removePrefix("/seg").removeSuffix(".ts").toInt()
                val now = active.incrementAndGet()
                maxActive.accumulateAndGet(now, ::maxOf)
                try {
                    // El trozo 7 se queda pegado la primera vez (como el 1 de cada 5 de videoapi.la): lo salva el respaldo
                    if (i == 7 && stallOnce.putIfAbsent("7", true) == null) Thread.sleep(25_000)
                    send(200, enc[i], slow = true)
                } finally { active.decrementAndGet(); lastVideoAt.set(System.currentTimeMillis()) }
            }
            else -> send(404, ByteArray(0))
        }
    }

    private fun video(range: String?, send: (Int, ByteArray, String, Boolean) -> Unit) {
        val now = active.incrementAndGet()
        maxActive.accumulateAndGet(now, ::maxOf)
        try {
            if (limit429 in 1 until now) { send(429, ByteArray(0), "", false); return }
            val n = file.size.toLong()
            if (range == null || noRange) { send(200, file, "Content-Type: video/x-matroska\r\n", true); return }
            val (a, z) = range.removePrefix("bytes=").split('-').let { (x, y) -> x.toLong() to (y.toLongOrNull() ?: (n - 1)).coerceAtMost(n - 1) }
            send(206, file.copyOfRange(a.toInt(), z.toInt() + 1), "Content-Range: bytes $a-$z/$n\r\nContent-Type: video/x-matroska\r\n", true)
        } finally { active.decrementAndGet(); lastVideoAt.set(System.currentTimeMillis()) }
    }

    private fun job(url: String, hls: Boolean, toPhone: Boolean, toBucket: Boolean, nuve: Boolean = false) = DownloadJob(
        jobId = System.nanoTime().toString(), url = url, hls = hls, headers = emptyMap(), ua = "Prueba",
        fileBase = "Película de prueba", label = "Película de prueba", toPhone = toPhone, toBucket = toBucket, isNuve = nuve,
        api = base, key = "", type = "movie", id = "tt0000001", title = "Película de prueba", season = 0, episode = 0,
    )

    private fun uploaded(): ByteArray {
        val out = ByteArrayOutputStream()
        val d = done!!
        for (i in 0 until d.length()) out.write(parts[d.getJSONArray(i).getInt(0)]!!)
        return out.toByteArray()
    }

    private fun runJob(j: DownloadJob): Pair<String, Long> {
        val t0 = System.currentTimeMillis()
        val msg = Downloader(ApplicationProvider.getApplicationContext(), j, { false }) { _, _ -> }.run()
        return msg to System.currentTimeMillis() - t0
    }

    @Test fun archivoPorVariasConexionesYSubeMientrasBaja() {
        val (msg, ms) = runJob(job("$base/video.mkv", hls = false, toPhone = true, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        assertTrue("conexiones a la vez: ${maxActive.get()}", maxActive.get() >= 4)
        // Una conexión tardaría ~20 s (40 MB a 2 MB/s)
        assertTrue("tardó $ms ms", ms < 12_000)
        // La subida empezó antes de que terminara de bajar
        assertTrue("subida ${firstPutAt.get()} · última bajada ${lastVideoAt.get()}", firstPutAt.get() in 1 until lastVideoAt.get())
        assertArrayEquals(file, uploaded())
        assertEquals(10, done!!.length())
        assertEquals("descargas/Película de prueba.mkv", assigned!!.getString("path"))
        assertEquals(9, assigned!!.getInt("bucket"))
        val saved = java.io.File(phoneDir, "Película de prueba.mkv")
        assertArrayEquals(file, saved.readBytes())
    }

    // 27-12 (el usuario: «la descarga es superlenta»): archive.org lento y su gemelo rápido
    @Test fun gemeloRapidoSalvaLaDescarga() {
        bytesPerSec = 150 * 1024 // 40 MB con 6 conexiones: ~45 s
        FileParts.testTwin = { it.replace("/video.mkv", "/twin.mkv") }
        val (msg, ms) = runJob(job("$base/video.mkv", hls = false, toPhone = true, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        println("GEMELO $ms ms, ${twinBytes.get() / 1048576} MB del rápido")
        assertTrue("tardó $ms ms", ms < 12_000)
        assertArrayEquals(file, uploaded())
        assertArrayEquals(file, java.io.File(phoneDir, "Película de prueba.mkv").readBytes())
    }
    @Test fun gemeloConOtroArchivoNoSeUsa() {
        twinOther = true
        FileParts.testTwin = { it.replace("/video.mkv", "/twin.mkv") }
        val (msg, _) = runJob(job("$base/video.mkv", hls = false, toPhone = false, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        assertArrayEquals(file, uploaded())
    }
    // Sin gemelo: si cada conexión rinde poco se abren más
    @Test fun servidorLentoAbreMasConexiones() {
        bytesPerSec = 300 * 1024
        Downloader.testGrowMs = 2500
        val (msg, ms) = runJob(job("$base/video.mkv", hls = false, toPhone = false, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        println("ANCHO $ms ms, ${maxActive.get()} conexiones")
        assertTrue("conexiones: ${maxActive.get()}", maxActive.get() in 12..16)
        assertArrayEquals(file, uploaded())
    }

    // 27-12: con poco espacio Android vacía la caché de la app a mitad de la descarga; antes fallaba con «ENOENT»
    @Test fun aunqueElSistemaVacieLaCache() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        var fin = false
        val t = Thread { while (!fin) { ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() }; Thread.sleep(100) } }.apply { start() }
        try {
            val (msg, _) = runJob(job("$base/video.mkv", hls = false, toPhone = true, toBucket = true))
            assertTrue(msg, msg.startsWith("Listo"))
        } finally { fin = true; t.join() }
        assertTrue("quedó la carpeta de trabajo", ctx.noBackupFilesDir.listFiles().orEmpty().none { it.name.startsWith("dl_") })
    }

    // 27-12 (el usuario con foto: «Broken pipe»): el bucket llegó a su tope → sigue sola en el otro
    @Test fun bucketLlenoSigueEnOtro() {
        fullBucket = true
        val (msg, _) = runJob(job("$base/video.mkv", hls = false, toPhone = false, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        assertArrayEquals(file, uploaded())
        assertEquals(10, assigned!!.getInt("bucket"))
        assertTrue("no soltó las partes del lleno", aborted)
    }
    @Test fun sinEspacioEnNingunBucketLoDice() {
        fullBucket = true; noneLeft = true
        val e = runCatching { runJob(job("$base/video.mkv", hls = false, toPhone = false, toBucket = true)) }.exceptionOrNull()!!
        assertTrue(Downloader.why(e), Downloader.why(e).contains("No queda espacio en tus buckets"))
    }
    @Test fun nuvePorUnaSolaConexion() {
        bytesPerSec = 8L * 1024 * 1024
        val (msg, _) = runJob(job("$base/video.mkv", hls = false, toPhone = false, toBucket = true, nuve = true))
        assertTrue(msg, msg.startsWith("Listo"))
        assertEquals(1, maxActive.get())
        assertArrayEquals(file, uploaded())
    }

    @Test fun servidorSinPartesDeCorrido() {
        noRange = true
        bytesPerSec = 16L * 1024 * 1024
        val (msg, _) = runJob(job("$base/video.mkv", hls = false, toPhone = false, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        assertArrayEquals(file, uploaded())
    }

    @Test fun servidorQueNoQuiereTantasConexiones() {
        limit429 = 2
        bytesPerSec = 8L * 1024 * 1024
        val (msg, _) = runJob(job("$base/video.mkv", hls = false, toPhone = false, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        assertArrayEquals(file, uploaded())
    }

    @Test fun hlsCifradoVariosTrozosATiempoYEnOrden() {
        bytesPerSec = 1L * 1024 * 1024 // cada trozo ~0,3 s
        val (msg, ms) = runJob(job("$base/m.m3u8", hls = true, toPhone = false, toBucket = true))
        assertTrue(msg, msg.startsWith("Listo"))
        assertTrue("trozos a la vez: ${maxActive.get()}", maxActive.get() >= 4)
        // El trozo 7 se queda 25 s pegado: el pedido de respaldo lo trae a los ~6 s
        assertTrue("tardó $ms ms", ms < 15_000)
        val want = ByteArrayOutputStream().apply { plain.forEach { write(it) } }.toByteArray()
        assertArrayEquals(want, uploaded())
        assertEquals("descargas/Película de prueba.ts", assigned!!.getString("path"))
    }

    @Test fun cancelarBorraLasPartesSubidas() {
        bytesPerSec = 1L * 1024 * 1024
        var stop = false
        thread(isDaemon = true) { while (firstPutAt.get() == 0L) Thread.sleep(20); stop = true }
        val r = runCatching {
            Downloader(ApplicationProvider.getApplicationContext(), job("$base/video.mkv", hls = false, toPhone = false, toBucket = true), { stop }) { _, _ -> }.run()
        }
        assertTrue(r.exceptionOrNull().toString(), r.exceptionOrNull() is Downloader.Cancelled)
        assertTrue(aborted)
        assertEquals(null, done)
    }
}
