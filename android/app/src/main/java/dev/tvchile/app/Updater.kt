package dev.tvchile.app

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

// Actualizaciones SOLO A MANO (1.9.180, pedido del usuario 17-11: «las actualizaciones automáticas son muy invasivas»,
// eligió la opción de Configuración). Antes (1.9.146–1.9.179) la app revisaba al abrir, una vez al día en segundo plano
// y en Android 12+ se instalaba sola: todo eso se quitó. Ahora solo Configuración → «Buscar actualizaciones» pide
// /apk/version.json a la web (Pages, estático: 0 Worker/D1), y si hay versión nueva baja app.apk (comprueba tamaño y
// SHA-256, filesDir/update/) y abre el aviso de Android para instalarla. Nada corre solo.
// - Android exige la firma de siempre (tvchile.jks): una APK con otra firma no se instala.
object Updater {
    private const val TAG = "Updater"
    private const val ACTION_STATUS = "tv.chile.UPDATE_STATUS"
    private const val JOB_ID = 7301 // la revisión diaria de las versiones anteriores: se cancela al abrir

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Application
    @Volatile private var working = false
    @Volatile private var asker: java.lang.ref.WeakReference<Activity>? = null // la pantalla que pidió buscar

    // 1.9.209 (el usuario vio «No se pudo revisar o bajar» justo después de varias publicaciones seguidas): la dirección
    // lleva la versión, así el servidor nunca entrega una APK guardada de antes que no calza con version.json
    private fun versionUrl() = BuildConfig.WEB_URL + "apk/version.json?t=" + System.currentTimeMillis() / 60_000
    private fun apkUrl(code: Int) = BuildConfig.WEB_URL + "apk/app.apk?v=" + code
    private fun dir() = File(app.filesDir, "update").apply { mkdirs() }

    fun init(a: Application) {
        if (Build.FINGERPRINT == "robolectric") return
        app = a
        // Sin nada automático: se cancela la revisión diaria que dejaron las versiones anteriores y se borran las APK viejas
        // 1.9.287: todo de fondo (antes la llamada al sistema y el borrado de ajustes iban en el hilo de la pantalla al abrir)
        Thread({
            runCatching { (a.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancel(JOB_ID) }
            runCatching { a.getSharedPreferences("update", Context.MODE_PRIVATE).let { p -> if (p.all.isNotEmpty()) p.edit().clear().apply() } }
            runCatching { dir().listFiles()?.forEach { f ->
            val code = Regex("""app-(\d+)\.apk""").find(f.name)?.groupValues?.get(1)?.toIntOrNull()
            if (code == null || code <= BuildConfig.VERSION_CODE) f.delete()
        } } }, "actualizar-limpiar").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    // Baja la APK de la versión publicada (si no está ya bajada y comprobada) y la devuelve
    private fun download(code: Int, size: Long, sha: String): File {
        val file = File(dir(), "app-$code.apk")
        if (file.exists() && file.length() == size && sha256(file) == sha) return file
        val part = File(dir(), "app-$code.part")
        part.delete()
        // 1.9.217 (el usuario vio «No se pudo revisar o bajar»): hasta 3 intentos, sin empezar de cero si se cortó
        var last: Exception? = null
        for (i in 0 until 3) {
            try {
                val have = part.length()
                val c = URL(apkUrl(code)).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 30_000; c.setRequestProperty("Cache-Control", "no-cache")
                if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
                try {
                    val rc = c.responseCode
                    if (rc != 200 && rc != 206) throw IllegalStateException("HTTP $rc al bajar la APK")
                    val append = rc == 206 && have > 0
                    c.inputStream.use { inp -> java.io.FileOutputStream(part, append).use { inp.copyTo(it, 64 * 1024) } }
                } finally { c.disconnect() }
                if (part.length() >= size) { last = null; break }
            } catch (e: Exception) { last = e; Thread.sleep(2000L * (i + 1)) }
        }
        last?.let { throw it }
        if (part.length() != size || sha256(part) != sha) {
            part.delete(); throw IllegalStateException("APK incompleta o distinta a la publicada")
        }
        file.delete(); part.renameTo(file)
        return file
    }

    // Configuración → «Buscar actualizaciones» (1.9.172): revisa al momento. Si hay una versión nueva la baja (comprobada)
    // y ofrece «Instalar» (aviso de Android); si no, dice que ya está al día. Consumo: 1 consulta a Pages (+ la APK si hay nueva)
    fun checkNow(a: Activity) {
        if (!::app.isInitialized) app = a.application
        asker = java.lang.ref.WeakReference(a)
        // 1.9.209: con el diseño de la app (NvDialog, demo «A» elegida por el usuario)
        val dlg = NvDialog.build(a, "Actualizaciones").message("Buscando actualizaciones…").button("Cerrar").show()
        fun say(msg: String, installBtn: (() -> Unit)? = null) = main.post {
            if (a.isFinishing || a.isDestroyed) return@post
            dlg.message(msg)
            if (installBtn != null) dlg.setButtons("Más tarde" to null, "Instalar" to installBtn)
        }
        if (working) { say("Ya se está buscando. Espera un momento."); return }
        working = true
        Thread({
            try {
                val info = JSONObject(get(versionUrl()).toString(Charsets.UTF_8))
                val code = info.optInt("code")
                val name = info.optString("name").ifEmpty { code.toString() }
                if (code <= BuildConfig.VERSION_CODE) {
                    say("Ya tienes la última versión (${BuildConfig.VERSION_NAME}).")
                } else {
                    say("Hay una versión nueva: $name.\nBajándola…")
                    val f = download(code, info.optLong("size"), info.optString("sha256").lowercase())
                    say("Hay una versión nueva: $name (tienes la ${BuildConfig.VERSION_NAME}).") { install(f) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "buscar a mano: ${e.message}")
                // Se avisa al registro qué pasó (1 pedido, solo si falló): así se sabe la causa en cada equipo
                runCatching { dev.tvchile.app.tv.LiveSearch.diagPublic(a, "actualizar", "${e.javaClass.simpleName}: ${e.message} · libre ${dir().usableSpace / 1_048_576} MB") }
                val test = a.getSharedPreferences("player", Context.MODE_PRIVATE).getBoolean("testMode", false)
                val why = if (test) "\n\n(${e.javaClass.simpleName}: ${e.message})" else ""
                if (e is IllegalStateException && e.message?.startsWith("APK") == true) say("La versión nueva se está publicando. Prueba de nuevo en un minuto.$why")
                // Si no se pudo, se ofrece bajarla desde la página (el navegador del equipo)
                else main.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    dlg.message("No se pudo bajar la versión nueva desde aquí. Puedes bajarla desde la página de descarga.$why")
                    dlg.setButtons("Cerrar" to null, "Abrir la página" to {
                        runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(BuildConfig.WEB_URL + "apk"))) }
                    })
                }
            } finally { working = false }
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

    private fun install(f: File) { Thread({ commit(f) }, "instalar").start() }

    private fun commit(f: File) {
            try {
                val pi = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                params.setSize(f.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("app.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out, 64 * 1024) }; s.fsync(out) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                    val intent = Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                    s.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
            } catch (e: Exception) { Log.w(TAG, "no se pudo instalar: ${e.message}") }
    }

    // Respuesta de Android a la instalación: abre el aviso «¿Instalar?» en la pantalla que pidió buscar
    internal fun onStatus(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                val a = asker?.get()
                try {
                    if (a != null && !a.isFinishing) a.startActivity(confirm)
                    else ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) { Log.w(TAG, "aviso: ${e.message}") }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Log.w(TAG, "instalación: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) = Updater.onStatus(ctx, i)
}
