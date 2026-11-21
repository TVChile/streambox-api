package dev.tvchile.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// Descargar el video entero desde la app (pedido del usuario, 04-11): guardarlo en el teléfono y/o subirlo al bucket
// de Mi fuente. Reusa el enlace que YA resolvió el reproductor (para Nuve+ no se le pide nada nuevo: REGLA 4), y de
// Nuve+ solo de a uno (no se puede encolar otra mientras haya una descarga). El video baja por UNA conexión, como
// un reproductor normal (REGLA 4). Soporta archivo directo (MP4/MKV) y HLS (junta los trozos en un .ts o .mp4,
// incluso si vienen cifrados AES-128). Los torrents (Peerflix) no se descargan por aquí.
//
// Una descarga a la vez (un solo hilo): así nunca se abusa de la fuente. La subida al bucket usa los mismos
// endpoints que la página /mifuente (uploadStart/uploadUrls/uploadDone + assign): el video va del teléfono directo
// al bucket, nunca por la API (regla 13b).
class DownloadService : Service() {
    companion object {
        const val ACTION_CANCEL = "dev.tvchile.app.CANCEL_DOWNLOAD"
        private const val CHANNEL = "descargas"
        private const val NOTE_ID = 42

        // Cola global: una descarga a la vez. active != null mientras una corre
        private val queue = ConcurrentLinkedQueue<DownloadJob>()
        @Volatile private var active: DownloadJob? = null
        @Volatile private var cancelActive = false

        // ¿Se puede encolar una de Nuve+? Solo si no hay nada en marcha (de a uno, sin apilar: REGLA 4)
        fun canQueueNuve(): Boolean = active == null && queue.isEmpty()

        fun busy(): Boolean = active != null || queue.isNotEmpty()

        fun enqueue(ctx: Context, job: DownloadJob) {
            queue.add(job)
            val i = Intent(ctx, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val id = intent.getStringExtra("id")
            if (id == null || id == active?.jobId) cancelActive = true
            queue.removeAll { it.jobId == id } // si estaba esperando, se saca de la cola
            return START_NOT_STICKY
        }
        startForegroundNote("Preparando la descarga…", 0, true)
        if (worker?.isAlive != true) {
            worker = Thread { run() }.also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun run() {
        try {
            while (true) {
                val job = queue.poll() ?: break
                active = job
                cancelActive = false
                try {
                    process(job)
                } catch (e: Cancelled) {
                    toast("Descarga cancelada")
                } catch (e: Exception) {
                    toast("No se pudo descargar: ${why(e)}")
                    note("No se pudo descargar ${job.label}: ${why(e)}", 0, false, ongoing = false)
                } finally {
                    active = null
                }
            }
        } finally {
            ui.post { stopForegroundCompat(); stopSelf() }
        }
    }

    // ---------- Una descarga ----------
    private fun process(job: DownloadJob) {
        toast("Descargando ${job.label}…")
        val tmp = File(cacheDir, "dl_${job.jobId}.part")
        tmp.delete()
        val ext = try {
            if (job.hls) downloadHls(job, tmp) else downloadDirect(job, tmp)
        } catch (e: Cancelled) {
            tmp.delete(); throw e
        }
        val fileName = safeName(job.fileBase) + ext
        val mime = mimeOf(ext)

        if (job.toBucket) {
            note("Subiendo ${job.label} a tu fuente…", 0, true)
            uploadToBucket(job, tmp, fileName, mime) { pct -> note("Subiendo ${job.label}… ${pct}%", pct, false) }
        }
        var savedWhere: String? = null
        if (job.toPhone) {
            note("Guardando ${job.label} en el teléfono…", 100, false)
            savedWhere = saveToPhone(tmp, fileName, mime)
        }
        tmp.delete()

        val done = when {
            job.toBucket && job.toPhone -> "Listo: ${job.label} subido a tu fuente y guardado en el teléfono."
            job.toBucket -> "Listo: ${job.label} subido a tu fuente. Ya aparece en la app."
            else -> "Listo: ${job.label} guardado en el teléfono${savedWhere?.let { " ($it)" } ?: ""}."
        }
        toast(done)
        note(done, 100, false, ongoing = false)
    }

    // ---------- Archivo directo (MP4/MKV/…) ----------
    // Una sola conexión, con reanudación por Range si el archivo ya tenía algo (cortes de red)
    private fun downloadDirect(job: DownloadJob, tmp: File): String {
        var ext = extOfUrl(job.url)
        var tries = 0
        var lastHave = -1L
        while (true) {
            checkCancel()
            var have = if (tmp.exists()) tmp.length() else 0L
            if (have > lastHave) { if (lastHave >= 0) tries = 0; lastHave = have } // avanzó: los intentos vuelven a cero
            val c = open(job.url, job.headers, job.ua, if (have > 0) have else null)
            try {
                val code = c.responseCode
                if (code == 416) return ext.ifEmpty { ".mp4" } // ya estaba completo
                if (code != 200 && code != 206) {
                    if (code == 403 || code == 401) throw IOException("el enlace venció, vuelve a tocar Descargar")
                    throw IOException("HTTP $code")
                }
                if (code == 200 && have > 0) { tmp.delete(); have = 0 } // el servidor no acepta Range: desde cero
                contentExt(c)?.let { ext = it }
                val cl = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                val total = if (cl > 0) cl + have else -1L
                c.inputStream.use { input ->
                    java.io.FileOutputStream(tmp, have > 0).use { out ->
                        val buf = ByteArray(1 shl 16)
                        var done = have
                        var lastShown = 0L
                        while (true) {
                            checkCancel()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0 && done - lastShown > 2_000_000) {
                                lastShown = done
                                note("Descargando ${job.label}… ${(done * 100 / total).toInt()}%", (done * 100 / total).toInt(), false)
                            }
                        }
                    }
                }
                return ext.ifEmpty { ".mp4" }
            } catch (e: Cancelled) {
                throw e
            } catch (e: IOException) {
                if (e.message?.contains("venció") == true || tries >= TRIES) throw e
                pause(tries++) // corte de red o servidor que dejó de responder: se reintenta y se reanuda
            } finally {
                c.disconnect()
            }
        }
    }

    // ---------- HLS (m3u8): junta los trozos en un solo archivo ----------
    private fun downloadHls(job: DownloadJob, tmp: File): String {
        var playlistUrl = job.url
        var text = getText(playlistUrl, job)
        // Lista maestra: se elige la mejor calidad (más ancho de banda) y se baja su lista de trozos
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variant = pickVariant(text, playlistUrl) ?: throw IOException("no encontré la lista de video")
            playlistUrl = variant
            text = getText(playlistUrl, job)
        }
        val lines = text.lines()
        val mapUri = lines.firstOrNull { it.startsWith("#EXT-X-MAP") }?.let { attr(it, "URI")?.let { u -> resolve(playlistUrl, u) } }
        val ext = if (mapUri != null) ".mp4" else ".ts"
        // Cifrado AES-128 (si lo hay): clave e IV
        var key: ByteArray? = null
        var ivAttr: String? = null
        lines.firstOrNull { it.startsWith("#EXT-X-KEY") && !it.contains("METHOD=NONE") }?.let { line ->
            if (!line.contains("AES-128", true)) throw IOException("el video está protegido de una forma que no puedo descargar")
            key = attr(line, "URI")?.let { getBytes(resolve(playlistUrl, it), job) } ?: throw IOException("no pude leer la clave del video")
            ivAttr = attr(line, "IV")
        }
        var seq = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
        val segs = lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { resolve(playlistUrl, it) }
        if (segs.isEmpty()) throw IOException("la lista no tiene trozos de video")

        java.io.FileOutputStream(tmp).use { out ->
            mapUri?.let { out.write(getBytes(it, job)) } // cabecera (fMP4)
            segs.forEachIndexed { i, seg ->
                checkCancel()
                var bytes = getBytes(seg, job)
                key?.let { k -> bytes = decryptAes(bytes, k, iv(ivAttr, seq)) }
                out.write(bytes)
                seq++
                val pct = (i + 1) * 100 / segs.size
                if (i % 2 == 0 || i == segs.size - 1) note("Descargando ${job.label}… ${pct}% (parte ${i + 1}/${segs.size})", pct, false)
            }
        }
        return ext
    }

    private fun pickVariant(master: String, base: String): String? {
        val lines = master.lines()
        var best = -1L
        var bestUri: String? = null
        for (i in lines.indices) {
            if (lines[i].startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val uri = lines.getOrNull(i + 1)?.takeIf { it.isNotBlank() && !it.startsWith("#") }
                if (uri != null && bw >= best) { best = bw; bestUri = uri }
            }
        }
        return bestUri?.let { resolve(base, it) }
    }

    // ---------- Subir al bucket (mismos endpoints que /mifuente) ----------
    private fun uploadToBucket(job: DownloadJob, file: File, name: String, mime: String, progress: (Int) -> Unit) {
        val buckets = api(job, JSONObject().put("action", "state")).optJSONArray("buckets") ?: JSONArray()
        var bucketId = -1
        for (i in 0 until buckets.length()) {
            val b = buckets.optJSONObject(i) ?: continue
            if (b.optBoolean("ok")) { bucketId = b.optInt("id"); break }
        }
        if (bucketId < 0) throw IOException("no tienes ningún bucket en Mi fuente (agrégalo en la web, en /mifuente)")

        val size = file.length()
        val start = api(job, JSONObject().put("action", "uploadStart").put("bucket", bucketId)
            .put("name", name).put("size", size).put("type", mime).put("folder", "descargas"))
        if (start.has("error")) throw IOException(start.optJSONObject("error")?.optString("message") ?: "no se pudo abrir la subida")
        val key = start.getString("key")
        val uploadId = start.getString("uploadId")
        val partSize = start.getLong("partSize")
        val parts = start.getInt("parts")
        val etags = JSONArray()
        var n = 1
        while (n <= parts) {
            val to = minOf(parts, n + 49)
            val urls = api(job, JSONObject().put("action", "uploadUrls").put("bucket", bucketId)
                .put("key", key).put("uploadId", uploadId).put("from", n).put("to", to)).getJSONArray("urls")
            for (j in 0 until urls.length()) {
                checkCancel()
                val part = n + j
                val etag = putPart(urls.getString(j), file, (part - 1) * partSize, minOf(size, part.toLong() * partSize))
                etags.put(JSONArray().put(part).put(etag))
                progress((part * 100 / parts))
            }
            n = to + 1
        }
        val done = api(job, JSONObject().put("action", "uploadDone").put("bucket", bucketId)
            .put("key", key).put("uploadId", uploadId).put("parts", etags))
        if (done.has("error")) throw IOException(done.optJSONObject("error")?.optString("message") ?: "no se pudieron juntar las partes")
        // Asignarlo al título (la API comprueba que responda como video). Si falla, el archivo igual queda en el bucket
        val assign = JSONObject().put("action", "assign").put("bucket", bucketId).put("path", key)
            .put("type", job.type).put("id", job.id).put("title", job.title)
        if (job.type == "series") assign.put("season", job.season).put("episode", job.episode)
        val a = api(job, assign)
        if (a.has("error")) throw IOException("subido, pero no se pudo asignar (${a.optJSONObject("error")?.optString("message")}). Asígnalo a mano en /mifuente")
    }

    // Una parte al bucket con el enlace firmado (PUT); devuelve el ETag. Reintenta si se corta
    private fun putPart(url: String, file: File, from: Long, toExclusive: Long): String {
        val len = toExclusive - from
        for (tries in 0..3) {
            checkCancel()
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                connectTimeout = 20000
                readTimeout = 60000
                setFixedLengthStreamingMode(len)
            }
            try {
                FileInputStream(file).use { input ->
                    input.skip(from)
                    c.outputStream.use { out ->
                        val buf = ByteArray(1 shl 16)
                        var left = len
                        while (left > 0) {
                            checkCancel()
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) break
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                }
                val code = c.responseCode
                val etag = c.getHeaderField("ETag")
                if (code in 200..299 && etag != null) return etag
                if (tries >= 3) throw IOException("el bucket rechazó una parte (HTTP $code)")
            } catch (e: Cancelled) {
                throw e
            } catch (e: IOException) {
                if (tries >= 3) throw e
            } finally {
                c.disconnect()
            }
            sleep(2000L * (tries + 1))
        }
        throw IOException("no se pudo subir una parte")
    }

    // Llama a /v1/mifuente con la clave de la API (cuerpo JSON)
    private fun api(job: DownloadJob, body: JSONObject): JSONObject {
        val url = "${job.api.trimEnd('/')}/v1/mifuente" + (if (job.key.isNotEmpty()) "?key=${enc(job.key)}" else "")
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 40000
            setRequestProperty("Content-Type", "text/plain")
        }
        return try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "{}"
            JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    // ---------- Guardar en el teléfono ----------
    private fun saveToPhone(tmp: File, name: String, mime: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("no pude crear el archivo en Descargas")
            resolver.openOutputStream(uri).use { out -> FileInputStream(tmp).use { it.copyTo(out!!) } }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return "carpeta Descargas"
        }
        // Android viejo: carpeta de la app (sin pedir permisos)
        val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        val out = File(dir, name)
        FileInputStream(tmp).use { input -> out.outputStream().use { input.copyTo(it) } }
        return out.absolutePath
    }

    // ---------- HTTP y utilidades ----------
    private fun open(urlStr: String, headers: Map<String, String>, ua: String, rangeFrom: Long?): HttpURLConnection {
        val c = URL(urlStr).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", ua)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        rangeFrom?.let { c.setRequestProperty("Range", "bytes=$it-") }
        return c
    }

    private fun getBytes(urlStr: String, job: DownloadJob): ByteArray {
        for (tries in 0..TRIES) {
            checkCancel()
            val c = open(urlStr, job.headers, job.ua, null)
            try {
                val code = c.responseCode
                if (code in 200..299) return c.inputStream.use { it.readBytes() }
                if (code == 403 || code == 401) throw IOException("el enlace venció, vuelve a tocar Descargar")
                if (tries >= TRIES) throw IOException("HTTP $code")
            } catch (e: Cancelled) {
                throw e
            } catch (e: IOException) {
                if (e.message?.contains("venció") == true || tries >= TRIES) throw e
            } finally {
                c.disconnect()
            }
            pause(tries)
        }
        throw IOException("no respondió")
    }

    private fun getText(urlStr: String, job: DownloadJob) = String(getBytes(urlStr, job))

    private fun decryptAes(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    // IV del EXT-X-KEY (0x…) o, si no hay, el número de secuencia en 16 bytes
    private fun iv(attr: String?, seq: Long): ByteArray {
        attr?.removePrefix("0x")?.removePrefix("0X")?.let { hex ->
            return ByteArray(16) { i -> ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte() }
        }
        val b = ByteArray(16)
        for (i in 0 until 8) b[15 - i] = (seq shr (8 * i)).toByte()
        return b
    }

    private fun attr(line: String, name: String): String? =
        Regex("$name=\"([^\"]*)\"").find(line)?.groupValues?.get(1) ?: Regex("$name=([^,\\s]+)").find(line)?.groupValues?.get(1)

    private fun resolve(base: String, ref: String): String =
        if (ref.startsWith("http")) ref else URL(URL(base), ref).toString()

    private fun extOfUrl(u: String): String {
        val path = u.substringBefore('?').substringBefore('#').lowercase()
        return Regex("\\.(mkv|mp4|m4v|webm|mov|avi|ts|m2ts)$").find(path)?.value ?: ""
    }

    private fun contentExt(c: HttpURLConnection): String? = when (c.contentType?.substringBefore(';')?.trim()?.lowercase()) {
        "video/mp4" -> ".mp4"; "video/x-matroska", "application/x-matroska" -> ".mkv"
        "video/webm" -> ".webm"; "video/mp2t" -> ".ts"; "video/quicktime" -> ".mov"; else -> null
    }

    private fun mimeOf(ext: String) = when (ext) {
        ".mkv" -> "video/x-matroska"; ".webm" -> "video/webm"; ".ts" -> "video/mp2t"
        ".mov" -> "video/quicktime"; ".avi" -> "video/x-msvideo"; else -> "video/mp4"
    }

    private fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").replace(Regex("\\s+"), " ").trim().take(120).ifEmpty { "video" }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private class Cancelled : Exception()
    private fun checkCancel() { if (cancelActive) throw Cancelled() }
    private fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) {} }

    // 21-11 (el usuario: «No se pudo descargar Los Simpson… timeout»): antes 4 intentos en ~20 s y se perdía todo lo
    // bajado. Ahora hasta 12 intentos por trozo con espera creciente (2 s → 30 s, ~5 min en total) y, si no hay internet,
    // se espera a que vuelva (hasta 10 min) sin gastar intentos
    private val TRIES = 12

    private fun pause(tries: Int) {
        val until = System.currentTimeMillis() + 10 * 60_000L
        while (!online() && System.currentTimeMillis() < until) { checkCancel(); sleep(2000) }
        val wait = minOf(30_000L, 2000L * (tries + 1))
        var waited = 0L
        while (waited < wait) { checkCancel(); sleep(500); waited += 500 }
    }

    private fun online(): Boolean = runCatching {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    /** El error en palabras simples (antes salía «timeout» en inglés). */
    private fun why(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "el servidor del video dejó de responder. Prueba de nuevo en un rato"
        is java.net.UnknownHostException, is java.net.ConnectException -> "no hay conexión con el servidor del video"
        is javax.net.ssl.SSLException -> "falló la conexión segura con el servidor del video"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "error desconocido"
    }
    private fun toast(msg: String) = ui.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }

    // ---------- Notificación ----------
    private fun startForegroundNote(text: String, pct: Int, indeterminate: Boolean) {
        ensureChannel()
        val n = buildNote(text, pct, indeterminate, ongoing = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTE_ID, n)
        }
    }

    private fun note(text: String, pct: Int, indeterminate: Boolean, ongoing: Boolean = true) {
        ensureChannel()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID, buildNote(text, pct, indeterminate, ongoing))
    }

    private fun buildNote(text: String, pct: Int, indeterminate: Boolean, ongoing: Boolean): android.app.Notification {
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Descargas")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
        if (ongoing) {
            b.setProgress(100, pct, indeterminate)
            val cancel = Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL).putExtra("id", active?.jobId)
            val pi = android.app.PendingIntent.getService(this, 0, cancel,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) android.app.PendingIntent.FLAG_IMMUTABLE else 0))
            b.addAction(0, "Cancelar", pi)
        } else {
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
        }
        return b.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "Descargas", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_DETACH) else @Suppress("DEPRECATION") stopForeground(false)
    }
}

// Lo que hace falta para una descarga. Se arma en PlayerActivity con el enlace ya resuelto y los datos del título
data class DownloadJob(
    val jobId: String, // identificador de ESTA descarga (archivo temporal, cancelar)
    val url: String,
    val hls: Boolean,
    val headers: Map<String, String>,
    val ua: String,
    val fileBase: String, // nombre del archivo sin extensión
    val label: String, // para los avisos
    val toPhone: Boolean,
    val toBucket: Boolean,
    val isNuve: Boolean,
    // Para subir al bucket y asignar el título
    val api: String,
    val key: String,
    val type: String, // "movie" | "series"
    val id: String, // ttXXXX del título
    val title: String,
    val season: Int,
    val episode: Int,
)
