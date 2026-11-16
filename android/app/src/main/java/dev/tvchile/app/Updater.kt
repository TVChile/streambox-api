package dev.tvchile.app

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

// La app se actualiza sola (1.9.146, pedido del usuario 14-11: «quiero que la app se actualice sola… también al abrirla»).
//
// - Al abrir la app (y al volver a ella, como mucho cada 10 min) pide /apk/version.json a la web (Pages: archivo
//   estático, gratis, no gasta Worker ni D1: REGLA 1; ~100 bytes). Si hay una versión nueva, baja app.apk UNA vez
//   (una conexión, en segundo plano), comprueba el tamaño y la huella SHA-256 y la deja en filesDir/update/.
// - Con la app abierta: aparece el aviso de Android «¿Quieres actualizar esta app?» → Instalar. No sale mientras se ve
//   una película (PlayerActivity) ni con una descarga en marcha: espera a que se salga. Si se cancela, se vuelve a
//   ofrecer al abrir la app otra vez (como mucho cada 6 h).
// - Al salir de la app (queda en segundo plano): en Android 12+ y si la versión instalada la puso esta misma app (desde
//   la 2.ª actualización automática), se instala sin preguntar nada; al volver a abrirla ya está la nueva.
// - Una vez al día, aunque nadie abra la app (1.9.148, pedido del usuario 14-11: «hazlo», que se actualice en
//   silencio): una tarea de Android (JobScheduler, sin librerías; sobrevive a reinicios) revisa version.json. En
//   Android 12+ (desde la 2.ª actualización) la instala sin preguntar si la app no está a la vista; en los demás
//   equipos solo deja la APK bajada para que el aviso salga al instante al abrirla. En segundo plano la APK solo se
//   baja por wifi/cable (no gasta datos móviles del celular). Consumo: 1 consulta de ~100 bytes a Pages al día.
// - Android exige la firma de siempre (tvchile.jks): una APK con otra firma no se instala.
object Updater {
    private const val TAG = "Updater"
    private const val PREFS = "update"
    private const val CHECK_EVERY_MS = 10 * 60_000L      // al abrir/volver, como mucho una consulta cada 10 min
    private const val ASK_AGAIN_MS = 6 * 3600_000L       // si se canceló el aviso, se vuelve a ofrecer a las 6 h
    private const val ACTION_STATUS = "tv.chile.UPDATE_STATUS"
    private const val JOB_ID = 7301

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Application
    @Volatile private var working = false
    @Volatile private var installing = false
    private var started = 0                 // pantallas de la app visibles
    private var top: Activity? = null       // la que está al frente
    @Volatile private var ready: File? = null   // APK nueva ya bajada y comprobada
    @Volatile private var readyCode = 0

    private fun versionUrl() = BuildConfig.WEB_URL + "apk/version.json"
    private fun apkUrl() = BuildConfig.WEB_URL + "apk/app.apk"
    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dir() = File(app.filesDir, "update").apply { mkdirs() }

    fun init(a: Application) {
        // En las pruebas (Robolectric) no se sale a internet
        if (Build.FINGERPRINT == "robolectric") return
        app = a
        cleanOld()
        schedule()
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(act: Activity) {
                if (started++ == 0) onForeground()
            }
            override fun onActivityResumed(act: Activity) { top = act; main.postDelayed({ maybeAsk() }, 1500) }
            override fun onActivityPaused(act: Activity) { if (top === act) top = null }
            override fun onActivityStopped(act: Activity) {
                if (--started <= 0) { started = 0; onBackground() }
            }
            override fun onActivityCreated(act: Activity, b: Bundle?) {}
            override fun onActivitySaveInstanceState(act: Activity, b: Bundle) {}
            override fun onActivityDestroyed(act: Activity) {}
        })
    }

    // Revisión diaria en segundo plano (persistente: sigue tras reiniciar el equipo)
    private fun schedule() {
        try {
            val js = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && js.getPendingJob(JOB_ID) != null) return
            js.schedule(JobInfo.Builder(JOB_ID, ComponentName(app, UpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(24 * 3600_000L)
                .setPersisted(true)
                .build())
        } catch (e: Exception) { Log.w(TAG, "sin revisión diaria: ${e.message}") }
    }

    // La tarea diaria (otro hilo): revisa, baja si hay wifi/cable y, si se puede sin preguntar, instala
    internal fun runJob(ctx: Context) {
        if (!::app.isInitialized) return
        if (working) return
        working = true
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            check(allowDownload = !cm.isActiveNetworkMetered)
            prefs().edit().putLong("lastCheck", System.currentTimeMillis()).apply()
        } catch (e: Exception) { Log.w(TAG, "revisión diaria: ${e.message}") }
        finally { working = false }
        val f = ready ?: return
        if (started == 0 && !installing && !DownloadService.busy() && canSilent()) {
            installing = true
            commit(f, silent = true)
        }
    }

    // Borra las APK bajadas que ya no sirven (la instalada es igual o más nueva)
    private fun cleanOld() {
        dir().listFiles()?.forEach { f ->
            val code = Regex("""app-(\d+)\.apk""").find(f.name)?.groupValues?.get(1)?.toIntOrNull()
            if (code == null || code <= BuildConfig.VERSION_CODE) f.delete()
        }
    }

    private fun onForeground() {
        val p = prefs()
        val now = System.currentTimeMillis()
        if (now - p.getLong("lastCheck", 0) < CHECK_EVERY_MS && ready == null) return
        if (working) return
        working = true
        Thread({
            try { check(); p.edit().putLong("lastCheck", System.currentTimeMillis()).apply() }
            catch (e: Exception) { Log.w(TAG, "sin actualización: ${e.message}") }
            finally { working = false }
            main.post { if (started > 0) maybeAsk() else onBackground() }
        }, "actualizar").start()
    }

    // Pregunta la versión publicada y, si es nueva, baja la APK (si no está ya bajada)
    private fun check(allowDownload: Boolean = true) {
        val info = JSONObject(get(versionUrl()).toString(Charsets.UTF_8))
        val code = info.optInt("code")
        if (code <= BuildConfig.VERSION_CODE) return
        val size = info.optLong("size")
        val sha = info.optString("sha256").lowercase()
        val file = File(dir(), "app-$code.apk")
        if (file.exists() && file.length() == size && sha256(file) == sha) { setReady(file, code); return }
        if (!allowDownload) return
        val part = File(dir(), "app-$code.part")
        part.delete()
        val c = open(apkUrl())
        try {
            c.inputStream.use { inp -> part.outputStream().use { inp.copyTo(it, 64 * 1024) } }
        } finally { c.disconnect() }
        if (part.length() != size || sha256(part) != sha) {
            part.delete(); throw IllegalStateException("APK incompleta o distinta a la publicada")
        }
        file.delete(); part.renameTo(file)
        setReady(file, code)
    }

    private fun setReady(f: File, code: Int) { readyCode = code; ready = f }

    // Configuración → «Buscar actualizaciones» (1.9.172, pedido del usuario 16-11): revisa al momento, sin esperar
    // a la revisión de cada 10 min ni a la diaria. Si hay una versión nueva la baja (comprobada como siempre) y abre el
    // aviso de Android para instalarla; si no, dice que ya está al día. Consumo: 1 consulta a Pages (+ la APK si hay nueva)
    fun checkNow(a: Activity) {
        val dlg = android.app.AlertDialog.Builder(a).setTitle("Actualizaciones").setMessage("Buscando actualizaciones…")
            .setNegativeButton("Cerrar", null).show()
        fun say(msg: String, installBtn: (() -> Unit)? = null) = main.post {
            if (a.isFinishing || a.isDestroyed) return@post
            dlg.setMessage(msg)
            if (installBtn != null) {
                dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.text = "Instalar"
                dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener { dlg.dismiss(); installBtn() }
                dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
            }
        }
        Thread({
            try {
                val info = JSONObject(get(versionUrl()).toString(Charsets.UTF_8))
                val code = info.optInt("code")
                val name = info.optString("name").ifEmpty { code.toString() }
                if (code <= BuildConfig.VERSION_CODE) {
                    say("Ya tienes la última versión (${BuildConfig.VERSION_NAME}).")
                } else {
                    if (ready == null || readyCode != code) say("Hay una versión nueva: $name.\nBajándola…")
                    while (working) Thread.sleep(200) // la revisión de fondo ya la está bajando: se espera
                    working = true
                    try { check() } finally { working = false }
                    prefs().edit().putLong("lastCheck", System.currentTimeMillis()).apply()
                    val f = ready
                    if (f != null && readyCode == code) {
                        say("Hay una versión nueva: $name (tienes la ${BuildConfig.VERSION_NAME}).") {
                            prefs().edit().putInt("askedCode", code).putLong("askedAt", System.currentTimeMillis()).apply()
                            installing = false // pedido a mano: se vuelve a ofrecer aunque un intento anterior quedara a medias
                            install(f, silent = false)
                        }
                    } else say("No se pudo bajar la versión nueva. Prueba de nuevo en un rato.")
                }
            } catch (e: Exception) {
                Log.w(TAG, "buscar a mano: ${e.message}")
                say("No se pudo revisar. Revisa la conexión a internet y prueba de nuevo.")
            }
        }, "buscar-actualizacion").start()
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        c.setRequestProperty("Cache-Control", "no-cache")
        if (c.responseCode != 200) { c.disconnect(); throw IllegalStateException("HTTP ${c.responseCode}") }
        return c
    }

    private fun get(url: String): ByteArray { val c = open(url); try { return c.inputStream.use { it.readBytes() } } finally { c.disconnect() } }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp -> val b = ByteArray(64 * 1024); while (true) { val n = inp.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ¿Se puede molestar ahora? No mientras se ve una película o hay una descarga en marcha
    private fun busy(): Boolean = top is PlayerActivity || DownloadService.busy()

    // Con la app abierta: el aviso de Android para instalar (el usuario toca «Instalar")
    private fun maybeAsk() {
        val f = ready ?: return
        if (installing || started == 0 || top == null || busy()) return
        val p = prefs()
        val now = System.currentTimeMillis()
        if (p.getInt("askedCode", 0) == readyCode && now - p.getLong("askedAt", 0) < ASK_AGAIN_MS) return
        p.edit().putInt("askedCode", readyCode).putLong("askedAt", now).apply()
        install(f, silent = false)
    }

    // Al salir de la app: sin preguntar, si Android lo permite (12+ y la instaló esta misma app)
    private fun onBackground() {
        val f = ready ?: return
        if (installing || busy() || !canSilent()) return
        install(f, silent = true)
    }

    private fun canSilent(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            app.packageManager.getInstallSourceInfo(app.packageName).installingPackageName == app.packageName
        } catch (e: Exception) { false }
    }

    private fun install(f: File, silent: Boolean) {
        installing = true
        Thread({ commit(f, silent) }, "instalar").start()
    }

    private fun commit(f: File, silent: Boolean) {
            try {
                val pi = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                params.setSize(f.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    params.setRequireUserAction(
                        if (silent) PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                        else PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("app.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out, 64 * 1024) }; s.fsync(out) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                    val intent = Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                    s.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
            } catch (e: Exception) {
                Log.w(TAG, "no se pudo instalar: ${e.message}")
                main.post { installing = false }
            }
    }

    // Respuesta de Android a la instalación
    internal fun onStatus(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                val a = top
                if (confirm != null && a != null) {
                    try { a.startActivity(confirm) } catch (e: Exception) { Log.w(TAG, "aviso: ${e.message}") }
                } else {
                    // En segundo plano Android pidió confirmar: se ofrece al abrir la app
                    prefs().edit().remove("askedAt").apply()
                }
                installing = false
            }
            PackageInstaller.STATUS_SUCCESS -> installing = false // (normalmente la app ya se cerró para actualizarse)
            else -> {
                Log.w(TAG, "instalación: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                installing = false
            }
        }
    }
}

// La revisión diaria: corre en un hilo aparte y avisa a Android al terminar
class UpdateJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        Thread({ try { Updater.runJob(applicationContext) } finally { jobFinished(p, false) } }, "actualizar-diario").start()
        return true
    }
    override fun onStopJob(p: JobParameters) = false
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) = Updater.onStatus(ctx, i)
}
