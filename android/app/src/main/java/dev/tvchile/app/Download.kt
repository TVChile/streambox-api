package dev.tvchile.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentLinkedQueue

// Descargar el video entero desde la app (pedido del usuario, 04-11): guardarlo en el teléfono y/o subirlo al bucket
// de Mi fuente. Reusa el enlace que YA resolvió el reproductor (para Nuve+ no se le pide nada nuevo: REGLA 4), y de
// Nuve+ solo de a uno (no se puede encolar otra mientras haya una descarga). Soporta archivo directo (MP4/MKV) y HLS
// (junta los trozos en un .ts o .mp4, incluso si vienen cifrados AES-128). Los torrents (Peerflix) no se descargan.
//
// Una descarga a la vez. Desde el 20-12 (el usuario: «se demora demasiado, quiero que sea extremadamente rápido») el
// trabajo lo hace Downloader (DownloadEngine.kt): varias conexiones a la vez (Nuve+ sigue con una), sube al bucket y
// guarda en el teléfono MIENTRAS baja. La subida usa los mismos endpoints que /mifuente (uploadStart/uploadUrls/
// uploadDone + assign): el video va del teléfono directo al bucket, nunca por la API (regla 13b).
class DownloadService : Service() {
    companion object {
        const val ACTION_CANCEL = "dev.tvchile.app.CANCEL_DOWNLOAD"
        private const val CHANNEL = "descargas"
        private const val NOTE_ID = 42

        // Cola global: una descarga a la vez. active != null mientras una corre
        private val queue = ConcurrentLinkedQueue<DownloadJob>()
        @Volatile private var active: DownloadJob? = null
        @Volatile private var running: Downloader? = null
        @Volatile private var cancelActive = false
        // 27-12 (el usuario con foto: «No se pudo descargar… open failed: ENOENT»): UN solo hilo de descargas en toda la
        // app. Antes era uno por servicio: si se encolaba otra justo al terminar una, el servicio se cerraba con la nueva
        // andando y la siguiente partía un segundo hilo, que borraba la carpeta de la que iba a medias
        private val workLock = Any()
        private var worker: Thread? = null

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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val id = intent.getStringExtra("id")
            if (id == null || id == active?.jobId) { cancelActive = true; running?.cancel() }
            queue.removeAll { it.jobId == id } // si estaba esperando, se saca de la cola
            return START_NOT_STICKY
        }
        startForegroundNote("Preparando la descarga…", 0, true)
        synchronized(workLock) { if (worker == null) worker = Thread({ run() }, "descargas").also { it.start() } }
        return START_NOT_STICKY
    }

    private fun run() {
        // Con la pantalla apagada (celular) el procesador y el wifi se duermen y la descarga casi se detiene: mientras
        // haya algo bajando o subiendo, despiertos (se sueltan al terminar; tope de 6 h por si algo queda colgado)
        val wake = runCatching {
            (getSystemService(POWER_SERVICE) as android.os.PowerManager)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "tvchile:descarga").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        }.getOrNull()
        @Suppress("DEPRECATION")
        val wifi = runCatching {
            (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
                .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvchile:descarga").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        try {
            while (true) {
                val job = synchronized(workLock) { queue.poll() ?: run { worker = null; null } } ?: break
                active = job
                cancelActive = false
                try {
                    toast("Descargando ${job.label}…")
                    val d = Downloader(applicationContext, job, { cancelActive }) { text, pct -> note(text, maxOf(0, pct), pct < 0) }
                    running = d
                    val done = d.run()
                    dev.tvchile.app.tv.LiveSearch.diagPublic(applicationContext, "descarga", "listo: ${job.label} · ${d.summary}")
                    toast(done)
                    note(done, 100, false, ongoing = false)
                } catch (e: Downloader.Cancelled) {
                    toast("Descarga cancelada")
                    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTE_ID)
                } catch (e: Throwable) {
                    dev.tvchile.app.tv.LiveSearch.diagPublic(applicationContext, "descarga", "${job.label} · ${job.url.substringAfter("//").substringBefore('/')} · ${e.javaClass.simpleName} ${e.message?.take(140)} · libres ${filesDir.usableSpace / 1_000_000} MB")
                    toast("No se pudo descargar: ${Downloader.why(e)}")
                    note("No se pudo descargar ${job.label}: ${Downloader.why(e)}", 0, false, ongoing = false)
                } finally {
                    running = null
                    active = null
                }
            }
        } finally {
            runCatching { if (wake?.isHeld == true) wake.release() }
            runCatching { if (wifi?.isHeld == true) wifi.release() }
            // Si mientras tanto se encoló otra (hilo nuevo), el servicio sigue y lo cierra ella
            ui.post { if (synchronized(workLock) { worker == null }) { stopForegroundCompat(); stopSelf() } }
        }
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
