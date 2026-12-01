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
import kotlinx.coroutines.Job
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
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    job.state = "error"; job.error = e.message ?: e.javaClass.simpleName
                }
                Jobs.update(this, job)
            }
        } finally {
            runningId = null
            release()
            finish()
        }
    }

    private suspend fun upload(job: UploadJob) {
        val c = run { show(job, "Conectando con Telegram…", -1); Tg.awaitReady(this) }
        val dir = File(filesDir, "subir/${job.id}").apply { mkdirs() }
        val stopped = { stopping }
        // Enlaces: primero se trae el video (o se averigua cuánto pesa)
        var remote: Fetch.Remote? = null
        if (job.src == "torrent" && job.local.isEmpty()) {
            val f = Fetch.torrent(job.link, File(dir, "torrent"), stopped) { t, p -> show(job, t, p) }
            job.o.put("local", f.absolutePath).put("name", f.name).put("size", f.length())
            Jobs.update(this, job)
        }
        if (job.src == "url" && job.local.isEmpty()) {
            show(job, "Revisando el enlace…", -1)
            val r = Fetch.probe(job.link)
            remote = r
            if (job.size <= 0) { job.o.put("name", r.name).put("size", r.size); Jobs.update(this, job) }
            if (!r.ranges) {
                // El servidor no deja pedir por partes: se baja entero primero
                val whole = File(dir, "entero/${job.name}").apply { parentFile?.mkdirs() }
                val need = job.size + (if (job.size > UploadJob.PART) UploadJob.PART else 0) + 150_000_000L
                val free = dir.usableSpace + whole.length()
                if (free < need) throw Exception("Falta espacio en el teléfono: hacen falta ${gb(need)} libres y hay ${gb(free)}.")
                Fetch.range(r, 0, job.size, whole, stopped) { d -> show(job, "Bajando del enlace: ${gb(d)} de ${gb(job.size)}", (d * 100 / job.size).toInt()) }
                job.o.put("local", whole.absolutePath)
                Jobs.update(this, job)
            }
        }
        val n = job.parts
        var i = job.msgs.size
        while (i < n) {
            val from = i * UploadJob.PART
            val len = minOf(UploadJob.PART, job.size - from)
            val partName = if (n == 1) job.name else "${job.name}.${(i + 1).toString().padStart(3, '0')}"
            val tag = if (n == 1) "" else " (parte ${i + 1} de $n)"
            // Ya bajado y de una sola parte: se sube tal cual (sin copiarlo)
            val file = if (n == 1 && job.local.isNotEmpty()) File(job.local) else File(dir, partName)
            if (file.length() != len) {
                val free = dir.usableSpace + file.length()
                if (free < len + 150_000_000L) throw Exception("Falta espacio en el teléfono: hacen falta ${gb(len + 150_000_000L)} libres y hay ${gb(free)}.")
                val r = remote
                if (job.src == "url" && job.local.isEmpty() && r != null) {
                    Fetch.range(r, from, len, file, stopped) { d -> show(job, "Bajando del enlace$tag: ${gb(d)} de ${gb(len)}", (d * 100 / len).toInt()) }
                } else {
                    copy(job, from, len, file) { done -> show(job, "Preparando$tag…", (done * 100 / len).toInt()) }
                }
            }
            show(job, "Subiendo$tag…", 0)
            val doc = InputMessageDocument(InputDocument(InputFileLocal(file.absolutePath), null, true), FormattedText(partName, emptyArray<TextEntity>()))
            val tmp = c.sendMessage(job.chatId, null, null, null, null, doc).ok()
            val fileId = (tmp.content as? MessageDocument)?.document?.document?.id
            var last = -1
            while (true) {
                val r = Tg.sent.remove(tmp.id)
                if (r != null) { job.addMsg(r.getOrThrow() shr 20); break } // id de Telegram = id de TDLib / 2^20
                val up = fileId?.let { Tg.uploaded[it] } ?: 0L
                val p = if (len > 0) (up * 100 / len).toInt().coerceIn(0, 99) else 0
                if (p != last) { last = p; show(job, "Subiendo$tag…", p) }
                delay(700)
            }
            fileId?.let { runCatching { c.deleteFile(it) }; Tg.uploaded.remove(it) }
            file.delete()
            Jobs.update(this, job) // la parte quedó subida (si se corta, se sigue desde la siguiente)
            i++
        }
        dir.deleteRecursively()
        // Asignar al título en Mi fuente
        show(job, "Guardando en Mi fuente…", -1)
        val body = JSONObject(job.o.getJSONObject("title").toString())
            .put("action", "assignTelegram").put("channel", job.channel.toString()).put("file", job.name)
        val msgs = job.msgs
        if (msgs.size == 1) body.put("msg", msgs[0].toString()) else body.put("msgs", JSONArray(msgs.map { it.toString() }))
        var err: Exception? = null
        repeat(4) { k ->
            try { Cfg.ensure(this); Cfg.post("/v1/mifuente", body); return } catch (e: Exception) { err = e; delay(3000L * (k + 1)) }
        }
        throw Exception("Se subió a Telegram, pero no se pudo guardar en Mi fuente: ${err?.message}. Toca «Seguir» para reintentar.")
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
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "subir:upload").apply { acquire(12 * 3600_000L) }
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
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(NOTE, n)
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
