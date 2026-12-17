package dev.tvchile.subir

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import dev.g000sha256.tdl.dto.FormattedText
import dev.g000sha256.tdl.dto.InputDocument
import dev.g000sha256.tdl.dto.InputFileLocal
import dev.g000sha256.tdl.dto.InputMessageDocument
import dev.g000sha256.tdl.dto.MessageDocument
import dev.g000sha256.tdl.dto.TextEntity
import dev.tvchile.subir.Tg.ok
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Lo que hay que subir: el video (elegido en el equipo), el canal y el título de Mi fuente. Se guarda en el equipo
 * (prefs «jobs») con las partes ya subidas, así si Android cierra la app se sigue desde la parte que faltaba.
 */
class UploadJob(val o: JSONObject) {
    val id get() = o.getString("id")
    val uri: Uri get() = Uri.parse(o.getString("uri"))
    /** De dónde sale: file (elegido en el teléfono), url (enlace directo) o torrent (magnet o .torrent). */
    val src get() = o.optString("src", "file")
    val link get() = o.optString("link")
    /** El video ya bajado al teléfono (torrent, o enlace que no deja pedir por partes). */
    val local get() = o.optString("local")
    val name get() = o.getString("name")
    val size get() = o.getLong("size")
    val chatId get() = o.getLong("chat")
    val channel get() = o.getLong("channel")
    val label get() = o.optString("label")
    var state: String get() = o.optString("state", "wait"); set(v) { o.put("state", v) } // wait | run | done | error
    var error: String get() = o.optString("error"); set(v) { o.put("error", v) }
    val msgs: MutableList<Long> get() = o.optJSONArray("msgs")?.let { a -> (0 until a.length()).map { a.getLong(it) }.toMutableList() } ?: mutableListOf()
    fun addMsg(m: Long) { o.put("msgs", (o.optJSONArray("msgs") ?: JSONArray()).put(m)) }
    val parts get() = ((size + PART - 1) / PART).toInt().coerceAtLeast(1)

    companion object {
        /** Tamaño de cada parte: menos de 2 GB (2.097.152.000 bytes es lo máximo de Telegram sin Premium). */
        const val PART = 2_000_000_000L
    }
}

object Jobs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jobs", Context.MODE_PRIVATE)

    @Synchronized fun all(ctx: Context): MutableList<UploadJob> {
        val a = runCatching { JSONArray(prefs(ctx).getString("list", "[]")) }.getOrElse { JSONArray() }
        return (0 until a.length()).map { UploadJob(a.getJSONObject(it)) }.toMutableList()
    }

    @Synchronized fun save(ctx: Context, list: List<UploadJob>) {
        val a = JSONArray(); list.forEach { a.put(it.o) }
        prefs(ctx).edit().putString("list", a.toString()).commit()
    }

    @Synchronized fun update(ctx: Context, job: UploadJob) {
        val list = all(ctx)
        val i = list.indexOfFirst { it.id == job.id }
        if (i >= 0) list[i] = job else list.add(job)
        save(ctx, list)
    }

    @Synchronized fun remove(ctx: Context, id: String) = save(ctx, all(ctx).filter { it.id != id })
}

/**
 * Sube de a un video, en segundo plano, con un aviso fijo (sigue aunque se salga de la app o se apague la pantalla).
 * Cada parte (o el video entero si pesa menos de 2 GB) se copia a la memoria de la app y se manda al canal como
 * documento; al quedar enviada se borra la copia. Al terminar todas, se asigna al título en Mi fuente (1 pedido a la API).
 */
class UploadService : Service() {
    private var worker: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    @Volatile private var stopping = false

    companion object {
        private const val CHANNEL = "subir"
        private const val NOTE = 1
        const val ACTION_STOP = "stop"
        /** Lo que se muestra en pantalla (lo lee MainActivity). */
        @Volatile var status = ""
        @Volatile var pct = -1
        @Volatile var runningId: String? = null

        fun start(ctx: Context) {
            val i = Intent(ctx, UploadService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground("Preparando…", -1)
        if (intent?.action == ACTION_STOP) {
            stopping = true
            worker?.cancel(); worker = null
            Jobs.all(this).filter { it.state == "run" }.forEach { it.state = "error"; it.error = "Detenido. Toca «Seguir» para continuar."; Jobs.update(this, it) }
            finish(); return START_NOT_STICKY
        }
        if (worker?.isActive != true) { stopping = false; worker = Tg.scope.launch { loop() } }
        return START_STICKY
    }

    private suspend fun loop() {
        acquire()
        try {
            while (true) {
                val job = Jobs.all(this).firstOrNull { it.state == "wait" || it.state == "run" } ?: break
                runningId = job.id
                job.state = "run"; job.error = ""; Jobs.update(this, job)
                try {
                    upload(job)
                    job.state = "done"; status = "Listo: ${job.label}"; pct = 100
                    job.o.remove("tries")
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val why = e.message ?: e.javaClass.simpleName
                    val tries = job.o.optInt("tries") + 1
                    // Cortes de internet y fallas pasajeras: se reintenta solo (esperando que vuelva internet), hasta 8
                    // veces con espera creciente. Lo que no se arregla esperando (sin espacio, torrent sin gente) no
                    if (!stopping && tries <= 8 && retryable(why)) {
                        job.o.put("tries", tries)
                        job.state = "wait"; job.error = "Se cortó ($why). Reintentando sola…"
                        Jobs.update(this, job)
                        waitToRetry(job, tries)
                        continue
                    }
                    job.state = "error"; job.error = why
                }
                Jobs.update(this, job)
            }
        } finally {
            runningId = null
            release()
            finish()
        }
    }

    private fun retryable(why: String) = !why.startsWith("Falta espacio") && !why.contains("detenido") &&
        !why.contains("no se encontró el torrent") && !why.contains("no avanza") && !why.contains("abre una página") &&
        !why.contains("no trae archivos") && !why.contains("Elige el título")

    // Espera creciente (30 s, 1, 2, 4… hasta 15 min) y, si no hay internet, hasta que vuelva
    private suspend fun waitToRetry(job: UploadJob, tries: Int) {
        val until = System.currentTimeMillis() + minOf(15 * 60_000L, 30_000L shl (tries - 1))
        while (!stopping && (System.currentTimeMillis() < until || !online())) {
            show(job, if (online()) "Reintentando en un momento…" else "Sin internet: sigue sola cuando vuelva", -1)
            delay(5_000)
        }
    }

    private fun online(): Boolean = runCatching {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        if (Build.VERSION.SDK_INT >= 23) cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        else @Suppress("DEPRECATION") cm.activeNetworkInfo?.isConnected == true
    }.getOrDefault(true)

    // Lo que se ve en el aviso mientras se sube una parte y se prepara la siguiente a la vez
    @Volatile private var upText = ""
    @Volatile private var dlText = ""
    @Volatile private var upPct = -1

    private fun showBoth(job: UploadJob) {
        val t = listOf(upText, dlText).filter { it.isNotEmpty() }.joinToString(" · ")
        show(job, t.ifEmpty { "Trabajando…" }, upPct)
    }

    private suspend fun upload(job: UploadJob) = kotlinx.coroutines.coroutineScope {
        upText = ""; dlText = ""; upPct = -1
        val c = run { show(job, "Conectando con Telegram…", -1); Tg.awaitReady(this@UploadService) }
        val dir = File(filesDir, "subir/${job.id}").apply { mkdirs() }
        val stopped = { stopping }
        var remote: Fetch.Remote? = null
        var torrent: Fetch.TorrentRun? = null
        try {
            if (job.src == "torrent" && !job.o.optBoolean("localDone")) {
                val t = Fetch.TorrentRun(job.link, File(dir, "torrent"), File(filesDir, "torrent_dht.bin")).start()
                torrent = t
                // Espera a saber qué archivo es (nombre y tamaño)
                while (t.file == null) {
                    t.error?.let { throw it }
                    if (stopping) throw Exception("detenido")
                    show(job, t.status, -1); delay(1000)
                }
                job.o.put("local", t.file!!.absolutePath).put("name", t.file!!.name).put("size", t.size)
                Jobs.update(this@UploadService, job)
            }
            if (job.src == "url" && job.local.isEmpty()) {
                show(job, "Revisando el enlace…", -1)
                val r = withContext(Dispatchers.IO) { Fetch.probe(job.link) }
                remote = r
                if (job.size <= 0) { job.o.put("name", r.name).put("size", r.size); Jobs.update(this@UploadService, job) }
                if (!r.ranges) {
                    // El servidor no deja pedir por partes: se baja entero primero (una conexión)
                    val whole = File(dir, "entero/${job.name}").apply { parentFile?.mkdirs() }
                    val need = job.size + (if (job.size > UploadJob.PART) UploadJob.PART else 0) + 150_000_000L
                    val free = dir.usableSpace + whole.length()
                    if (free < need) throw Exception("Falta espacio en el teléfono: hacen falta ${gb(need)} libres y hay ${gb(free)}.")
                    val wholeRate = Fetch.Rate()
                    withContext(Dispatchers.IO) { Fetch.range(r, 0, job.size, whole, stopped) { d -> val bps = wholeRate.update(d); show(job, "Bajando del enlace: ${d * 100 / job.size}% · ${gb(d)} de ${gb(job.size)} · ${Fetch.mbs(bps)} · ${Fetch.left(job.size - d, bps)}", (d * 100 / job.size).toInt()) } }
                    job.o.put("local", whole.absolutePath).put("localDone", true)
                    Jobs.update(this@UploadService, job)
                }
            }
            // 17-12 (Avengers: Doomsday no se podía adelantar): un MKV sin índice de saltos se pasa a MP4 antes de
            // subirlo (Remux.kt; el video no se vuelve a comprimir). El que trae índice se sube tal cual
            if (!job.o.optBoolean("mkvChecked") && job.msgs.isEmpty() && job.name.endsWith(".mkv", true)) {
                show(job, "Revisando el video…", -1)
                val read = reader(job, remote, torrent, dir)
                val has = withContext(Dispatchers.IO) { read(0, minOf(65_536L, job.size).toInt())?.let { Remux.mkvHasIndex(it, read) } }
                if (has == false && convertMkv(job, dir, remote, torrent)) {
                    torrent?.let { t -> withContext(Dispatchers.IO) { t.stop(); t.file?.delete() } }
                    torrent = null; remote = null
                }
                job.o.put("mkvChecked", true)
                Jobs.update(this@UploadService, job)
            }
            val n = job.parts
            fun partFile(i: Int): File {
                val name = if (n == 1) job.name else "${job.name}.${(i + 1).toString().padStart(3, '0')}"
                // Ya bajado y de una sola parte: se sube tal cual (sin copiarlo)
                return if (n == 1 && job.local.isNotEmpty()) File(job.local) else File(dir, name)
            }
            // Deja lista la parte i (bajándola, esperando al torrent o copiándola). Bloquea; corre en IO
            fun prepare(i: Int, setText: (String) -> Unit) {
                val from = i * UploadJob.PART
                val len = minOf(UploadJob.PART, job.size - from)
                val file = partFile(i)
                val tag = if (n == 1) "" else "parte ${i + 1}: "
                val t = torrent
                if (t != null) {
                    t.focus(from, from + len)
                    while (!t.have(from, from + len)) {
                        t.error?.let { throw it }
                        if (stopping) throw IOException("detenido")
                        setText(t.status); Thread.sleep(1000)
                    }
                    if (n == 1) return // se sube el archivo del torrent tal cual
                }
                if (file.length() == len && !File(file.path + ".ok").exists()) return
                val free = dir.usableSpace + file.length()
                if (free < len + 150_000_000L) throw IOException("Falta espacio en el teléfono: hacen falta ${gb(len + 150_000_000L)} libres y hay ${gb(free)}.")
                val r = remote
                if (job.src == "url" && job.local.isEmpty() && r != null) {
                    val rate = Fetch.Rate()
                    Fetch.range(r, from, len, file, stopped) { d ->
                        val bps = rate.update(d)
                        setText("Bajando ${tag}${d * 100 / len}% · ${gb(d)} de ${gb(len)} · ${Fetch.mbs(bps)} · ${Fetch.left(len - d, bps)}")
                    }
                } else {
                    copy(job, from, len, file) { d -> setText("Preparando ${tag}${(d * 100 / len)}%") }
                }
            }
            var i = job.msgs.size
            var ahead: kotlinx.coroutines.Deferred<Unit>? = null
            while (i < n) {
                val from = i * UploadJob.PART
                val len = minOf(UploadJob.PART, job.size - from)
                val file = partFile(i)
                val tag = if (n == 1) "" else " (parte ${i + 1} de $n)"
                // La parte actual: la que ya se venía preparando, o se prepara ahora
                val cur = ahead ?: async(Dispatchers.IO) { prepare(i) { t -> dlText = t; showBoth(job) } }
                ahead = null
                while (cur.isActive) { delay(500); showBoth(job) }
                cur.await()
                dlText = ""
                // Mientras sube esta, se prepara la siguiente (si hay espacio para las dos)
                if (i + 1 < n) {
                    val nextLen = minOf(UploadJob.PART, job.size - (i + 1) * UploadJob.PART)
                    val torrentLeft = torrent?.let { if (it.finished) 0L else (it.size - it.downloaded) } ?: 0L
                    if (dir.usableSpace - torrentLeft > nextLen + 300_000_000L) {
                        val k = i + 1
                        ahead = async(Dispatchers.IO) { prepare(k) { t -> dlText = t; showBoth(job) } }
                    }
                }
                upText = "Subiendo$tag"; upPct = 0; showBoth(job)
                val upRate = Fetch.Rate()
                val partName = file.name
                val doc = InputMessageDocument(InputDocument(InputFileLocal(file.absolutePath), null, true), FormattedText(partName, emptyArray<TextEntity>()))
                val tmp = c.sendMessage(job.chatId, null, null, null, null, doc).ok()
                val fileId = (tmp.content as? MessageDocument)?.document?.document?.id
                while (true) {
                    val r = Tg.sent.remove(tmp.id)
                    if (r != null) { job.addMsg(r.getOrThrow() shr 20); break } // id de Telegram = id de TDLib / 2^20
                    if (stopping) throw Exception("detenido")
                    val up = fileId?.let { Tg.uploaded[it] } ?: 0L
                    upPct = if (len > 0) (up * 100 / len).toInt().coerceIn(0, 99) else 0
                    val ubps = upRate.update(up)
                    upText = "Subiendo$tag $upPct% · ${Fetch.mbs(ubps)} · ${Fetch.left(len - up, ubps)}"
                    showBoth(job)
                    delay(700)
                }
                upText = ""; upPct = -1
                fileId?.let { runCatching { c.deleteFile(it) }; Tg.uploaded.remove(it) }
                file.delete()
                Jobs.update(this@UploadService, job) // la parte quedó subida (si se corta, se sigue desde la siguiente)
                i++
            }
            ahead?.cancel()
        } finally {
            torrent?.let { t -> withContext(Dispatchers.IO) { t.stop() } }
        }
        dir.deleteRecursively()
        // Asignar al título en Mi fuente
        show(job, "Guardando en Mi fuente…", -1)
        val body = JSONObject(job.o.getJSONObject("title").toString())
            .put("action", "assignTelegram").put("channel", job.channel.toString()).put("file", job.name)
        val msgs = job.msgs
        if (msgs.size == 1) body.put("msg", msgs[0].toString()) else body.put("msgs", JSONArray(msgs.map { it.toString() }))
        var err: Exception? = null
        for (k in 0 until 4) {
            try { withContext(Dispatchers.IO) { Cfg.ensure(this@UploadService); Cfg.post("/v1/mifuente", body) }; return@coroutineScope } catch (e: Exception) { err = e; delay(3000L * (k + 1)) }
        }
        throw Exception("Se subió a Telegram, pero no se pudo guardar en Mi fuente: ${err?.message}. Toca «Seguir» para reintentar.")
    }

    // Lee bytes del video (para revisar si el MKV trae índice), venga de donde venga
    private fun reader(job: UploadJob, remote: Fetch.Remote?, torrent: Fetch.TorrentRun?, dir: File): (Long, Int) -> ByteArray? = { at, n ->
        runCatching {
            val t = torrent
            when {
                job.local.isNotEmpty() -> java.io.RandomAccessFile(job.local, "r").use { r -> ByteArray(n).also { r.seek(at); r.readFully(it) } }
                t != null -> {
                    t.focus(at, at + n)
                    val until = System.currentTimeMillis() + 10 * 60_000L
                    while (!t.have(at, at + n)) {
                        t.error?.let { throw it }
                        if (stopping || System.currentTimeMillis() > until) throw IOException("detenido")
                        Thread.sleep(1000)
                    }
                    java.io.RandomAccessFile(t.file!!, "r").use { r -> ByteArray(n).also { r.seek(at); r.readFully(it) } }
                }
                remote != null -> {
                    val tmp = File(dir, "revisar.bin")
                    try { Fetch.range(remote, at, n.toLong(), tmp, { stopping }) {}; tmp.readBytes().takeIf { it.size == n } } finally { tmp.delete() }
                }
                else -> (contentResolver.openFileDescriptor(job.uri, "r") ?: return@runCatching null).use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { inp -> inp.channel.position(at); ByteArray(n).also { b ->
                        var d = 0; while (d < n) { val r = inp.read(b, d, n - d); if (r < 0) return@runCatching null; d += r } } }
                }
            }
        }.getOrNull()
    }

    /** MKV sin índice → MP4 (el video se copia tal cual). true = quedó convertido; false = se sube el MKV como venía. */
    private suspend fun convertMkv(job: UploadJob, dir: File, remote: Fetch.Remote?, torrent: Fetch.TorrentRun?): Boolean {
        val tag = "Convirtiendo a MP4 para poder adelantar"
        var ours: File? = null // lo bajado para convertir (se borra al terminar)
        val input: Uri = when {
            job.local.isNotEmpty() -> Uri.fromFile(File(job.local))
            torrent != null -> {
                torrent.focus(0, job.size)
                while (!torrent.have(0, job.size)) {
                    torrent.error?.let { throw it }
                    if (stopping) throw IOException("detenido")
                    show(job, "Bajando entero para convertirlo: ${torrent.status}", -1); delay(1000)
                }
                Uri.fromFile(torrent.file!!)
            }
            remote != null -> {
                val need = job.size * 2 + 300_000_000L
                if (dir.usableSpace < need) { show(job, "Sin espacio para convertirlo: se sube el MKV como viene", -1); return false }
                val whole = File(dir, "entero/${job.name}").apply { parentFile?.mkdirs() }
                val rate = Fetch.Rate()
                withContext(Dispatchers.IO) { Fetch.range(remote, 0, job.size, whole, { stopping }) { d -> val bps = rate.update(d); show(job, "Bajando para convertirlo: ${d * 100 / job.size}% · ${Fetch.mbs(bps)} · ${Fetch.left(job.size - d, bps)}", (d * 100 / job.size).toInt()) } }
                job.o.put("local", whole.absolutePath).put("localDone", true); Jobs.update(this, job)
                ours = whole
                Uri.fromFile(whole)
            }
            else -> job.uri
        }
        if (dir.usableSpace < job.size + 300_000_000L) { show(job, "Sin espacio para convertirlo: se sube el MKV como viene", -1); return false }
        val out = File(dir, "mp4/" + job.name.dropLast(4) + ".mp4")
        return try {
            show(job, "$tag…", -1)
            withContext(Dispatchers.IO) { Remux.toMp4(this@UploadService, input, out, { stopping }) { p -> show(job, "$tag: $p%", p) } }
            ours?.delete()
            job.o.put("local", out.absolutePath).put("localDone", true).put("name", out.name).put("size", out.length()).put("converted", true)
            Jobs.update(this, job)
            true
        } catch (e: Remux.Failed) {
            // No se pudo (formato raro, el teléfono no tiene el decodificador del audio…): se sube el MKV como venía
            job.o.put("convertError", e.message ?: "")
            show(job, "No se pudo convertir (${e.message}): se sube el MKV", -1)
            false
        }
    }

    // Copia [from, from+len) del video a la memoria de la app (Telegram necesita un archivo propio)
    private fun copy(job: UploadJob, from: Long, len: Long, to: File, progress: (Long) -> Unit) {
        val pfd = if (job.local.isNotEmpty()) android.os.ParcelFileDescriptor.open(File(job.local), android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            else contentResolver.openFileDescriptor(job.uri, "r") ?: throw Exception("No se pudo abrir el video (¿se borró o se movió?)")
        pfd.use {
            FileInputStream(it.fileDescriptor).use { input ->
                val ch = input.channel
                ch.position(from)
                FileOutputStream(to).use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    var lastShown = 0L
                    while (done < len) {
                        val r = input.read(buf, 0, minOf(buf.size.toLong(), len - done).toInt())
                        if (r < 0) throw Exception("El video se terminó antes de lo esperado")
                        out.write(buf, 0, r)
                        done += r
                        if (done - lastShown > 20_000_000) { lastShown = done; progress(done) }
                    }
                    out.fd.sync()
                }
            }
        }
    }

    private fun gb(b: Long) = String.format(java.util.Locale.US, "%.1f GB", b / 1e9)

    private fun show(job: UploadJob, text: String, p: Int) {
        status = text; pct = p
        val n = Jobs.all(this).count { it.state == "wait" }
        note("${job.label}: $text" + if (n > 0) " · $n en espera" else "", p)
    }

    private fun acquire() {
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "subir:upload").apply { acquire(24 * 3600_000L) }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "subir:upload").apply { acquire() }
    }

    private fun release() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }; wake = null
        runCatching { wifi?.takeIf { it.isHeld }?.release() }; wifi = null
    }

    private fun finish() {
        val err = Jobs.all(this).count { it.state == "error" }
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_DETACH) else @Suppress("DEPRECATION") stopForeground(false)
        note(if (err > 0) "Terminó con $err video(s) con error. Ábrela para ver qué pasó." else status.ifEmpty { "Listo" }, -2)
        stopSelf()
    }

    private fun foreground(text: String, p: Int) {
        val n = build(text, p, true)
        // Android 14+: tipo «uso especial» (no tiene el tope de 6 h por día que Android 15 le pone a «sincronizar datos»)
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(NOTE, n)
    }

    private fun note(text: String, p: Int) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE, build(text, p, p != -2))
    }

    private fun build(text: String, p: Int, ongoing: Boolean): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Subidas", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        b.setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("Subir a Telegram").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setOngoing(ongoing).setOnlyAlertOnce(true)
        if (p >= 0 && ongoing) b.setProgress(100, p, false) else if (ongoing) b.setProgress(0, 0, true)
        if (ongoing) {
            val stop = PendingIntent.getService(this, 1, Intent(this, UploadService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            @Suppress("DEPRECATION") b.addAction(0, "Detener", stop)
        }
        if (!ongoing) b.setSmallIcon(android.R.drawable.stat_sys_upload_done)
        return b.build()
    }
}
