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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

// Actualizaciones (historia): 1.9.146–1.9.179 se revisaba al abrir y una vez al día, con avisos; en la 1.9.180 (el
// usuario: «las actualizaciones automáticas son muy invasivas») quedó solo a mano: Configuración → «Buscar
// actualizaciones» pide /apk/version.json a la web (Pages, estático: 0 Worker/D1), baja app.apk (comprueba tamaño y
// SHA-256, filesDir/update/) y abre el aviso de Android para instalarla.
// 1.9.493 (19-12, pedido del usuario: «que todos se actualicen solos, sin molestar al usuario, sin que se dé cuenta
// incluso, mejor sin abrir la app»; eligió «C»): en Android 12 o más la app se actualiza SOLA y sin preguntar (ver
// «Actualización sola» abajo); en Android 11 o menos queda como antes (a mano o pedida desde el panel /familias).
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
            // sesiones de instalación preparadas por una vez anterior que no se confirmaron: se sueltan (nunca la de una
            // instalación sola que va en camino: `sessionLock`)
            synchronized(sessionLock) {
                // (nunca la que «Buscar actualizaciones» acaba de preparar: si no, «Instalar» fallaba con «Caller has no
                // access to session», visto en los registros del 19 y 20-12)
                val keep = synchronized(stageLock) { staged?.second }
                if (!silentCommitted) runCatching { a.packageManager.packageInstaller.mySessions.forEach { if (it.sessionId != keep) runCatching { a.packageManager.packageInstaller.abandonSession(it.sessionId) } } }
            }
            runCatching { scheduleSilent(a) }
            runCatching { a.getSharedPreferences("update", Context.MODE_PRIVATE).let { p -> if (p.all.isNotEmpty()) p.edit().clear().apply() } }
            // con el candado de la bajada: nunca se borra el «.part» de una bajada que va en camino (la tarea de fondo)
            runCatching { synchronized(dlLock) { dir().listFiles()?.forEach { f ->
            val code = Regex("""app-(\d+)\.apk""").find(f.name)?.groupValues?.get(1)?.toIntOrNull()
            if (code == null || code <= BuildConfig.VERSION_CODE) f.delete()
            else if (code > (silentFile?.second ?: 0)) silentFile = f to code // ya bajada: se instala al dejar la app
        } } } }, "actualizar-limpiar").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    // Baja la APK de la versión publicada (si no está ya bajada y comprobada) y la devuelve. `progress` recibe el % bajado
    private val dlLock = Any()
    private fun download(code: Int, size: Long, sha: String, progress: (Int) -> Unit = {}): File = synchronized(dlLock) {
        val file = File(dir(), "app-$code.apk")
        if (file.exists() && file.length() == size && sha256(file) == sha) return@synchronized file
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
                    var done = if (append) have else 0L
                    var shown = -1
                    c.inputStream.use { inp -> java.io.FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            val pct = if (size > 0) (done * 100 / size).toInt().coerceIn(0, 100) else 0
                            if (pct != shown) { shown = pct; progress(pct) }
                        }
                    } }
                } finally { c.disconnect() }
                if (part.length() >= size) { last = null; break }
            } catch (e: Exception) { last = e; Thread.sleep(2000L * (i + 1)) }
        }
        last?.let { throw it }
        if (part.length() != size || sha256(part) != sha) {
            part.delete(); throw IllegalStateException("APK incompleta o distinta a la publicada")
        }
        file.delete(); part.renameTo(file)
        file
    }

    // 07-12 (1.9.387; el usuario: «al actualizar baja la app y si me salgo después sale un mensaje de se está buscando,
    // pero cuando baja después no cambia para instalar, tengo que cerrar de nuevo y de nuevo buscar» y «al apretar
    // instalar se demora demasiado en abrir para instalar»):
    // 1) La búsqueda tiene UN estado compartido (`state`) y el cuadro que esté abierto lo muestra: si se cierra y se vuelve
    //    a «Buscar actualizaciones», el cuadro nuevo sigue la misma bajada (con su porcentaje) y al terminar cambia solo a
    //    «Instalar». Si al terminar no hay ningún cuadro abierto, el aviso con «Instalar» sale en la pantalla que esté a la
    //    vista (nunca sobre una película). Si la versión nueva ya estaba bajada, «Instalar» sale al instante.
    // 2) Antes, «Instalar» recién armaba la instalación: copiar la APK (37 MB) a Android, guardarla en disco y armar el
    //    perfil (.dm) tardaba varios segundos en una TV box antes de que saliera el aviso de Android. Ahora todo eso se hace
    //    apenas termina la bajada (`stage`, la sesión queda lista sin confirmar) y «Instalar» solo la confirma: el aviso de
    //    Android sale casi al instante. 0 peticiones nuevas.
    private class State(val text: String, val name: String? = null, val file: File? = null, val error: Boolean = false, val pct: Int = -1)
    @Volatile private var state: State? = null
    @Volatile private var sink: Pair<java.lang.ref.WeakReference<Activity>, NvDialog>? = null // el cuadro abierto
    @Volatile private var staged: Pair<File, Int>? = null // APK y sesión de Android ya preparada (sin confirmar)
    private val stageLock = Any()

    // Configuración → «Buscar actualizaciones» (1.9.172): revisa al momento. Si hay una versión nueva la baja (comprobada)
    // y ofrece «Instalar» (aviso de Android); si no, dice que ya está al día. Consumo: 1 consulta a Pages (+ la APK si hay nueva)
    fun checkNow(a: Activity) {
        if (!::app.isInitialized) app = a.application
        asker = java.lang.ref.WeakReference(a)
        val dlg = NvDialog.build(a, "Actualizaciones").message("Buscando actualizaciones…").button("Cerrar").show()
        sink = java.lang.ref.WeakReference(a) to dlg
        val cur = state
        if (working && cur != null) { paint(a, dlg, cur); return } // ya se está buscando o bajando: este cuadro lo sigue
        if (working) return
        working = true
        state = State("Buscando actualizaciones…")
        Thread({
            try {
                val info = JSONObject(get(versionUrl()).toString(Charsets.UTF_8))
                val code = info.optInt("code")
                val name = info.optString("name").ifEmpty { code.toString() }
                if (code <= BuildConfig.VERSION_CODE) {
                    publish(State("Ya tienes la última versión (${BuildConfig.VERSION_NAME})."))
                } else {
                    publish(State("Versión nueva: $name.\nBajándola…", pct = 0))
                    val f = download(code, info.optLong("size"), info.optString("sha256").lowercase()) { pct ->
                        publish(State("Versión nueva: $name.\nBajándola…", pct = pct))
                    }
                    publish(State("Versión nueva: $name.\nPreparando la instalación…", pct = 100))
                    stage(f)
                    publish(State("Hay una versión nueva: $name (tienes la ${BuildConfig.VERSION_NAME}).", name, f), offer = true)
                }
            } catch (e: Exception) {
                Log.w(TAG, "buscar a mano: ${e.message}")
                // Se avisa al registro qué pasó (1 pedido, solo si falló): así se sabe la causa en cada equipo
                runCatching { dev.tvchile.app.tv.LiveSearch.diagPublic(a, "actualizar", "${e.javaClass.simpleName}: ${e.message} · libre ${dir().usableSpace / 1_048_576} MB") }
                val test = a.getSharedPreferences("player", Context.MODE_PRIVATE).getBoolean("testMode", false)
                val why = if (test) "\n\n(${e.javaClass.simpleName}: ${e.message})" else ""
                if (e is IllegalStateException && e.message?.startsWith("APK") == true) publish(State("La versión nueva se está publicando. Prueba de nuevo en un minuto.$why"))
                else publish(State("No se pudo bajar la versión nueva. Revisa la conexión y vuelve a intentarlo.$why", error = true))
            } finally { working = false }
        }, "buscar-actualizacion").start()
    }

    // 15-12 (pedido del usuario: «solicitarle que actualice la app desde el panel le envía el mensaje de actualizar»):
    // el panel /familias pidió que este equipo se actualice (llega con el aviso de estado, `Presence`). Se busca en
    // silencio; si hay versión nueva se baja, se prepara y sale el cuadro «Instalar» en la pantalla a la vista (nunca
    // sobre una película: al salir de ella). Si ya está al día, no se muestra nada. Consumo: 1 consulta a Pages + la APK
    fun askedByPanel(ctx: Context) {
        if (!::app.isInitialized) app = ctx.applicationContext as Application
        // 20-12 (1.9.496, el usuario: «no se actualiza automáticamente silenciosamente, sino que aparece el popup para
        // actualizar»): el pedido del panel mostraba SIEMPRE el cuadro «Instalar». En Android 12 o más ahora va por la
        // actualización sola: se baja de fondo y se instala sin preguntar apenas la app queda atrás (2 min, `onLeft`);
        // si Android exige preguntar (la versión instalada no la puso la app), el aviso sale una sola vez (`askOnce`)
        if (silentSupported() && Build.FINGERPRINT != "robolectric") {
            Thread({ runCatching { silentRun(ctx, local = false) } }, "actualizar-pedido").apply { priority = Thread.MIN_PRIORITY }.start()
            return
        }
        if (working) return
        state?.file?.let { if (it.exists()) { publish(state!!, offer = true); return } } // ya estaba bajada
        working = true
        Thread({
            try {
                val info = JSONObject(get(versionUrl()).toString(Charsets.UTF_8))
                val code = info.optInt("code")
                val name = info.optString("name").ifEmpty { code.toString() }
                if (code > BuildConfig.VERSION_CODE) {
                    val f = download(code, info.optLong("size"), info.optString("sha256").lowercase())
                    stage(f)
                    publish(State("Hay una versión nueva de la app: $name (tienes la ${BuildConfig.VERSION_NAME}).\nToca «Instalar» para actualizar.", name, f), offer = true)
                }
            } catch (e: Exception) {
                Log.w(TAG, "pedido del panel: ${e.message}")
                runCatching { dev.tvchile.app.tv.LiveSearch.diagPublic(ctx, "actualizar", "pedido del panel · ${e.javaClass.simpleName}: ${e.message}") }
            } finally { working = false }
        }, "actualizar-pedido").start()
    }

    // Lo que no se pudo ofrecer porque se estaba viendo una película: sale al volver a otra pantalla
    @Volatile private var offerLater: State? = null
    fun onResumed(a: Activity) {
        askOnce(a)
        val st = offerLater ?: return
        if (a is PlayerActivity) return
        offerLater = null
        if (st.file?.exists() != true) return
        main.post {
            if (a.isFinishing || a.isDestroyed) return@post
            val d = NvDialog.build(a, "Actualizaciones").message(st.text).button("Cerrar").show()
            sink = java.lang.ref.WeakReference(a) to d
            paint(a, d, st)
        }
    }

    // Muestra el estado en el cuadro abierto; si ya no hay ninguno y `offer`, abre uno nuevo en la pantalla a la vista
    private fun publish(st: State, offer: Boolean = false) {
        state = st
        main.post {
            val a = sink?.first?.get()
            val dlg = sink?.second
            if (a == null) sink = null
            if (a != null && dlg != null && dlg.isShowing && !a.isFinishing && !a.isDestroyed) { paint(a, dlg, st); return@post }
            if (!offer) return@post
            val front = (app as? App)?.front()
            if (front == null || front is PlayerActivity) { offerLater = st; return@post } // nunca sobre una película: al salir de ella
            val d = NvDialog.build(front, "Actualizaciones").message(st.text).button("Cerrar").show()
            sink = java.lang.ref.WeakReference(front) to d
            paint(front, d, st)
        }
    }

    private fun paint(a: Activity, dlg: NvDialog, st: State) {
        dlg.message(st.text)
        dlg.progress(st.pct) // 31-12 (pedido del usuario: «que muestre una barra» al bajar)
        val f = st.file
        when {
            f != null -> dlg.setButtons("Más tarde" to null, "Instalar" to { asker = java.lang.ref.WeakReference(a); install(f) })
            // 09-12 (el usuario: «nunca acceda a la página»): todo dentro de la app, sin mandar a la página de descarga
            st.error -> dlg.setButtons("Cerrar" to null, "Reintentar" to { checkNow(a) })
        }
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

    // 09-12 (el usuario: «la app no actualiza en el TV box»; sin ningún reporte: el instalador de sesiones de Android
    // podía fallar o no mostrar su aviso sin que la app se enterara). Ahora cada paso que falla va al registro
    // (`/v1/diag`, «actualizar») y, si el aviso de Android no aparece en 8 s o la instalación falla, se abre el
    // instalador CLÁSICO de Android con la misma APK (`classic`). Si tampoco, «Reintentar» (nunca manda a la página: pedido del usuario 09-12).
    @Volatile private var installing: File? = null
    @Volatile private var statusSeen = false
    @Volatile private var fellBack = false

    private fun install(f: File) {
        installing = f; statusSeen = false; fellBack = false
        val quiet = silentSupported()
        if (quiet) {
            // Sin aviso de Android: la app se cierra sola al terminar y, si Android lo permite, vuelve a abrirse (OptimizeReceiver)
            asker?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }?.let { a ->
                app.getSharedPreferences("optimize", Context.MODE_PRIVATE).edit().putLong("relaunchAt", System.currentTimeMillis())
                    .putBoolean("relaunchTv", a.javaClass.name.startsWith("dev.tvchile.app.tv.")).apply()
                sink?.second?.dismiss()
                sink = java.lang.ref.WeakReference(a) to NvDialog.build(a, "Actualizando")
                    .message("Instalando la versión nueva…\nLa app se va a cerrar sola. Si no vuelve a abrir, ábrela tú.").button("Cerrar").show()
            }
        }
        Thread({
            val id = synchronized(stageLock) { staged?.takeIf { it.first == f }?.second.also { staged = null } }
            if (id == null || !confirm(id)) commit(f, withProfile = true)
        }, "instalar").start()
        main.postDelayed({
            if (!statusSeen && installing == f) { report("sin respuesta de Android en ${if (quiet) 90 else 8} s"); classic(f) }
        // Sin preguntar no hay aviso que esperar: copiar y revisar 37 MB tarda más de 8 s (los 4 reportes del Samsung), y abrir
        // ahí el instalador clásico mostraba el cuadro igual
        }, if (quiet) 90_000 else 8_000)
    }

    private fun report(what: String) {
        Log.w(TAG, what)
        runCatching { dev.tvchile.app.tv.LiveSearch.diagPublic(app, "actualizar", "instalar ${BuildConfig.VERSION_NAME}: $what · Android ${Build.VERSION.SDK_INT} · ${Build.MANUFACTURER} ${Build.MODEL}") }
    }

    // El instalador de siempre de Android (ACTION_VIEW con la APK): lo que hace abrir el archivo desde un explorador
    private fun classic(f: File) {
        if (fellBack) return
        fellBack = true
        main.post {
            val a = asker?.get()?.takeIf { !it.isFinishing && !it.isDestroyed } ?: (app as? App)?.front()
            try {
                val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".update", f)
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (a != null) a.startActivity(i) else app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                report("instalador clásico: ${e.javaClass.simpleName}: ${e.message}")
                publish(State("No se pudo abrir el instalador de Android en este equipo.", error = true), offer = true)
            }
        }
    }

    // Prepara la instalación sin confirmarla (APK + perfil ya copiados a Android): «Instalar» después solo confirma
    private fun stage(f: File) {
        synchronized(stageLock) {
            if (staged?.first == f) return
            staged?.second?.let { id -> runCatching { app.packageManager.packageInstaller.abandonSession(id) } }
            staged = null
            val id = runCatching { write(f, withProfile = true, self = false) }.onFailure { Log.w(TAG, "preparar: ${it.message}") }.getOrNull()
            if (id != null) staged = f to id
        }
    }

    private fun confirm(id: Int, silent: Intent? = null): Boolean = try {
        app.packageManager.packageInstaller.openSession(id).use { s ->
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val intent = (silent ?: Intent()).setClass(app, UpdateReceiver::class.java).setAction(ACTION_STATUS)
            s.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
        }
        true
    } catch (e: Exception) { report("confirmar: ${e.javaClass.simpleName}: ${e.message}"); runCatching { app.packageManager.packageInstaller.abandonSession(id) }; false }

    // 03-12 (el usuario: «en TV box al iniciar es muy lenta y luego anda mejor»): los reportes de arranque del M96Plus
    // mostraron 6,8–7,3 s en la 1.ª apertura de cada versión nueva (1–3 s las demás). Al instalar una APK suelta, Android
    // deja el código sin optimizar y lo optimiza recién cuando el equipo queda en reposo (una TV box casi nunca lo
    // queda): mientras tanto la app corre «interpretada». Play Store lo evita mandando el perfil de arranque junto con la
    // APK (un archivo .dm); aquí se hace lo mismo: el perfil que trae la APK nueva (assets/dexopt) se pasa al formato de
    // este equipo con la librería de perfiles (DeviceProfileWriter, lo mismo que hace al abrir la app) y va en la misma
    // instalación como «app.dm» → Android compila la app al instalarla. Si Android rechaza la instalación con el perfil,
    // se repite sola sin él (como antes). 0 peticiones.
    @Volatile private var lastApk: File? = null
    @Volatile private var lastHadProfile = false

    private fun commit(f: File, withProfile: Boolean, self: Boolean = false) {
        try {
            val id = write(f, withProfile, self) ?: return
            confirm(id)
        } catch (e: Exception) {
            if (!self) report("preparar (perfil=$withProfile): ${e.javaClass.simpleName}: ${e.message}")
            if (withProfile && !self) commit(f, withProfile = false) // con el perfil falló: como antes, sin él
            else if (!self) classic(f)
        }
    }

    // Arma la sesión de instalación de Android con la APK (y su perfil .dm) y devuelve su número, sin confirmarla
    @Volatile private var lastDm = false // la última sesión armada llevó el perfil (.dm)
    private fun write(f: File, withProfile: Boolean, self: Boolean, silent: Boolean = false): Int? {
        val dm = if (withProfile) runCatching { dexMetadata(f, outDir = dir()) }.onFailure { Log.w(TAG, "perfil: ${it.message}") }.getOrNull() else null
        lastDm = dm != null
        if (!silent) { lastApk = f; lastHadProfile = dm != null && !self } // reinstalarse sin perfil no sirve de nada
        if (self && dm == null) return null
        val pi = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        params.setSize(f.length() + (dm?.length() ?: 0))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setRequireUserAction(
            // 1.9.546 (29-12, el usuario con foto del cuadro «¿Deseas actualizar esta app?»: «hay apps que se actualizan sin
            // que aparezca eso»): también desde «Buscar actualizaciones». Una app se puede actualizar A SÍ MISMA sin preguntar,
            // la haya instalado quien la haya instalado (PackageInstallerSession, `isSelfUpdate`); si Android igual quiere, pregunta
            PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = pi.createSession(params)
        try {
            pi.openSession(id).use { s ->
                s.openWrite("app.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out, 64 * 1024) }; s.fsync(out) }
                if (dm != null) s.openWrite("app.dm", 0, dm.length()).use { out -> dm.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            }
        } catch (e: Exception) { runCatching { pi.abandonSession(id) }; throw e }
        return id
    }

    // ---------- Actualización sola, sin molestar (1.9.493, 19-12; pedido del usuario: «que todos se actualicen solos,
    // sin molestar al usuario, sin que se dé cuenta incluso, mejor sería sin abrir la app»; eligió «C»: Android 11 o menos
    // queda como antes) ----------
    // Android 12 o más deja que una app se actualice a sí misma SIN PREGUNTAR (`USER_ACTION_NOT_REQUIRED` + permiso
    // UPDATE_PACKAGES_WITHOUT_USER_ACTION) si la versión instalada la instaló ella misma (las que llegaron por «Buscar
    // actualizaciones» o por esto mismo).
    // - Cada 6 h, aunque nadie abra la app, una tarea de Android (`SilentUpdateJob`, solo con wifi o cable) lee
    //   version.json; si hay versión nueva la baja (comprobada) y, si la app NO está a la vista ni descargando, la instala
    //   en silencio (Android cierra el proceso de fondo y la próxima vez abre la nueva).
    // - Si la app está a la vista, nada: se instala 2 min después de dejarla (tarea de una vez, `LEAVE_WAIT_MS`) o en la
    //   próxima vuelta. Nunca durante una película (el reproductor está a la vista, también en la ventanita).
    // - Si Android exige preguntar (la versión instalada vino de otro lado: navegador, USB, /apk…), al abrir la app sale
    //   UNA vez por versión «Instalar» explicando que es una sola vez; desde ahí las siguientes van solas.
    // - Cada falla va al registro (/v1/diag, «actualizar»).
    // Consumo: 1 pedido chico a Pages (version.json) cada 6 h por equipo con wifi; la APK (~37 MB) 1 vez por versión.
    // 0 Worker/D1.
    private const val SILENT_JOB_ID = 7302 // cada 6 h
    private const val LEAVE_JOB_ID = 7303  // una vez, al dejar la app con una versión ya bajada
    private const val SILENT_EVERY_MS = 6 * 3600_000L
    private const val LEAVE_WAIT_MS = 2 * 60_000L
    private val silentBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val sessionLock = Any()
    @Volatile private var silentCommitted = false // una instalación sola ya va en Android: no soltar su sesión
    @Volatile private var silentFile: Pair<File, Int>? = null // APK nueva ya bajada y comprobada

    internal fun silentSupported(sdk: Int = Build.VERSION.SDK_INT) = sdk >= Build.VERSION_CODES.S
    private fun autoPrefs() = app.getSharedPreferences("autoupd", Context.MODE_PRIVATE)

    internal fun scheduleSilent(a: Application) {
        val js = a.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (!silentSupported()) { js.cancel(SILENT_JOB_ID); return }
        val cur = js.getPendingJob(SILENT_JOB_ID)
        if (cur != null && cur.intervalMillis == SILENT_EVERY_MS && cur.isPersisted) return // ya está (no se reinicia el reloj)
        js.schedule(JobInfo.Builder(SILENT_JOB_ID, ComponentName(a, SilentUpdateJob::class.java))
            .setPeriodic(SILENT_EVERY_MS, 3600_000L)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setPersisted(true).build())
    }

    /** La tarea de fondo: revisa, baja y, si se puede, instala. `local`: solo instalar lo ya bajado (al dejar la app). */
    internal fun silentRun(ctx: Context, local: Boolean) {
        if (!silentSupported() || Build.FINGERPRINT == "robolectric") return
        if (!::app.isInitialized) app = ctx.applicationContext as Application
        if (!silentBusy.compareAndSet(false, true)) return
        try {
            if (!local) {
                val info = JSONObject(get(versionUrl()).toString(Charsets.UTF_8))
                val code = info.optInt("code")
                if (code <= BuildConfig.VERSION_CODE) return
                silentFile = download(code, info.optLong("size"), info.optString("sha256").lowercase()) to code
            }
            val (f, code) = silentFile ?: newestDownloaded() ?: return
            silentInstall(f, code)
        } catch (e: Exception) {
            Log.w(TAG, "sola: ${e.message}")
        } finally { silentBusy.set(false) }
    }

    private fun newestDownloaded(): Pair<File, Int>? = dir().listFiles()?.mapNotNull { f ->
        Regex("""app-(\d+)\.apk""").matchEntire(f.name)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > BuildConfig.VERSION_CODE }?.let { f to it }
    }?.maxByOrNull { it.second }

    private fun silentInstall(f: File, code: Int) {
        if (!f.exists()) return
        if (((app as? App)?.visibleScreens() ?: 0) > 0) return // a la vista: al dejarla (onLeft) o en la próxima vuelta
        if (DownloadService.busy()) return // una descarga en marcha: no se corta
        val p = autoPrefs()
        // Hasta la 1.9.545 no se intentaba si la versión instalada la puso otro (el instalador de Android, el navegador): Android
        // no lo exige para una app que se actualiza a sí misma. Si igual quiere preguntar, lo dice (`onSilentStatus`)
        if (p.getInt("askCode", 0) == code) return
        val tries = if (p.getInt("triedCode", 0) == code) p.getInt("tries", 0) else 0
        if (tries >= 3) return // ya falló 3 veces con esta versión: queda para «Buscar actualizaciones»
        p.edit().putInt("triedCode", code).putInt("tries", tries + 1).commit()
        silentCommit(f, code, withProfile = true)
    }

    private fun silentCommit(f: File, code: Int, withProfile: Boolean) {
        synchronized(sessionLock) {
            try {
                val id = write(f, withProfile, self = false, silent = true) ?: return
                val extra = Intent().putExtra("silent", true).putExtra("dm", lastDm).putExtra("apk", f.path).putExtra("code", code)
                silentCommitted = true
                if (!confirm(id, extra)) silentCommitted = false
            } catch (e: Exception) {
                silentCommitted = false
                report("sola (perfil=$withProfile): ${e.javaClass.simpleName}: ${e.message}")
                if (withProfile) silentCommit(f, code, withProfile = false)
            }
        }
    }

    private fun onSilentStatus(ctx: Context, i: Intent) {
        if (!::app.isInitialized) app = ctx.applicationContext as Application
        silentCommitted = false
        val code = i.getIntExtra("code", 0)
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            // Android quiere preguntar (la app no la instaló ella): ahora no se muestra nada; al abrir la app, una vez
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val sid = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (sid >= 0) runCatching { app.packageManager.packageInstaller.abandonSession(sid) }
                if (code > 0) autoPrefs().edit().putInt("askCode", code).apply()
                report("sola: Android pide confirmar")
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> {
                val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                val f = i.getStringExtra("apk")?.let { File(it) }
                if (i.getBooleanExtra("dm", false) && f != null && f.exists()) {
                    report("sola: falló con perfil ($st: $msg): sin perfil")
                    Thread({ silentCommit(f, code, withProfile = false) }, "actualizar-solo").start()
                } else report("sola: falló ($st: $msg)")
            }
        }
    }

    /** Se dejó la app (ninguna pantalla a la vista): si hay una versión ya bajada, se instala en 2 min si no se vuelve. */
    fun onLeft(ctx: Context) {
        if (!silentSupported() || Build.FINGERPRINT == "robolectric") return
        if (silentFile == null) return
        runCatching {
            (ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).schedule(
                JobInfo.Builder(LEAVE_JOB_ID, ComponentName(ctx, SilentUpdateJob::class.java))
                    .setMinimumLatency(LEAVE_WAIT_MS).setOverrideDeadline(LEAVE_WAIT_MS + 30 * 60_000L)
                    .setExtras(PersistableBundle().apply { putInt("local", 1) }).build())
        }
    }

    // Android pidió preguntar: al abrir la app (nunca sobre una película), una vez por versión
    private fun askOnce(a: Activity) {
        if (!silentSupported() || !::app.isInitialized || a is PlayerActivity) return
        val p = autoPrefs()
        val code = p.getInt("askCode", 0)
        if (code <= BuildConfig.VERSION_CODE || p.getInt("askedCode", 0) == code) return
        val f = File(dir(), "app-$code.apk")
        if (!f.exists()) return
        p.edit().putInt("askedCode", code).apply()
        main.postDelayed({
            if (a.isFinishing || a.isDestroyed || (app as? App)?.front() !== a) { p.edit().remove("askedCode").apply(); return@postDelayed }
            NvDialog.build(a, "Actualizar la app")
                .message("Hay una versión nueva de la app. Toca «Instalar» esta única vez: desde ahora la app se actualizará sola, sin preguntar.")
                .button("Más tarde")
                .button("Instalar") { asker = java.lang.ref.WeakReference(a); install(f) }
                .show()
        }, 3_000)
    }

    /** El perfil de arranque de la APK nueva, en el formato de este equipo, empaquetado como .dm (zip con «primary.prof»).
     *  null si el equipo no lo admite (Android < 9) o la APK no trae perfil. */
    internal fun dexMetadata(apk: File, sdk: Int = Build.VERSION.SDK_INT, outDir: File = apk.parentFile!!): File? {
        if (sdk < Build.VERSION_CODES.P) return null // .dm en la instalación: desde Android 9
        // «base.apk»: el nombre que tendrá la APK ya instalada (las claves del perfil van con ese nombre)
        val bytes = androidx.profileinstaller.PerfilDm.build(apk, "base.apk", sdk) ?: return null
        val dir = File(outDir, "dm").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "app.dm")
        java.util.zip.ZipOutputStream(out.outputStream()).use { z ->
            val e = java.util.zip.ZipEntry("primary.prof")
            // sin comprimir, como los .dm de Play (ART lo lee directo del zip)
            e.method = java.util.zip.ZipEntry.STORED; e.size = bytes.size.toLong(); e.compressedSize = bytes.size.toLong()
            e.crc = java.util.zip.CRC32().apply { update(bytes) }.value
            z.putNextEntry(e); z.write(bytes); z.closeEntry()
        }
        return out
    }

    // 1.9.340 (el usuario: «debe ser una solución para todos los Android, altos y bajos, instalado de donde sea»): lo de
    // arriba solo sirve si la versión llega por «Buscar actualizaciones». Si la APK se instaló de otro lado (navegador,
    // /apk, USB, otra tienda), Android la deja igual sin optimizar. Al abrir, si Android 9 o más dice que el código sigue
    // sin compilar (`perfil` 0 = sin perfil, 2 = perfil en espera del reposo), se ofrece UNA vez por versión
    // «Optimizar»: la app se vuelve a instalar a sí misma (la MISMA APK que ya está instalada, sin bajar nada, mismos
    // datos) junto con su perfil (.dm) → Android la compila en ese momento. En Android 12+ va sin preguntar donde
    // Android lo permite; si no, sale su aviso «¿Instalar?». Al terminar se vuelve a abrir sola (OptimizeReceiver).
    // Android 7–8 no admite el perfil en la instalación: ahí no se ofrece (la librería deja el perfil para el reposo).
    internal fun shouldOptimize(sdk: Int, code: Int, asked: Int, now: Int) =
        sdk >= Build.VERSION_CODES.P && (code == 0 || code == 2) && asked != now

    fun afterStartup(a: Activity, code: Int) {
        if (Build.FINGERPRINT == "robolectric") return
        val prefs = a.getSharedPreferences("optimize", Context.MODE_PRIVATE)
        if (!shouldOptimize(Build.VERSION.SDK_INT, code, prefs.getInt("asked", 0), BuildConfig.VERSION_CODE)) return
        val info = a.applicationInfo
        if (!info.splitSourceDirs.isNullOrEmpty()) return // instalada en partes: no se puede repetir con una sola APK
        val apk = File(info.sourceDir)
        if (!apk.canRead()) return
        if (!::app.isInitialized) app = a.application
        // 4 s después, para no tapar la primera imagen; solo si la pantalla sigue al frente y no es el reproductor
        main.postDelayed({
            if (a.isFinishing || a.isDestroyed || !a.hasWindowFocus() || a is PlayerActivity) return@postDelayed
            prefs.edit().putInt("asked", BuildConfig.VERSION_CODE).apply()
            NvDialog.build(a, "Abrir más rápido")
                .message("Android todavía no optimizó la app en este equipo, por eso abre lento. " +
                    "¿Optimizarla ahora? Tarda unos segundos: la app se cierra y vuelve a abrir.")
                .button("Ahora no")
                .button("Optimizar") {
                    asker = java.lang.ref.WeakReference(a)
                    // 10-12 (el usuario: «al andar por la app me cambió solo de tv a celular»): se anota qué interfaz estaba
                    // abierta para volver a ella (sin elegir dispositivo, el lanzador normal es el del celular)
                    prefs.edit().putLong("relaunchAt", System.currentTimeMillis())
                        .putBoolean("relaunchTv", a.javaClass.name.startsWith("dev.tvchile.app.tv.")).apply()
                    Thread({ commit(apk, withProfile = true, self = true) }, "optimizar").start()
                }
                .show()
        }, 4_000)
    }

    // Respuesta de Android a la instalación: abre el aviso «¿Instalar?» en la pantalla que pidió buscar
    internal fun onStatus(ctx: Context, i: Intent) {
        if (i.getBooleanExtra("silent", false)) { onSilentStatus(ctx, i); return }
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                statusSeen = true
                if (silentSupported()) { runCatching { sink?.second?.dismiss() }; report("Android pide confirmar igual") }
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: run { report("aviso de Android vacío"); installing?.let { classic(it) }; return }
                val a = asker?.get()
                try {
                    if (a != null && !a.isFinishing) a.startActivity(confirm)
                    else ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) { report("aviso: ${e.javaClass.simpleName}: ${e.message}"); installing?.let { classic(it) } }
            }
            PackageInstaller.STATUS_SUCCESS -> { statusSeen = true }
            PackageInstaller.STATUS_FAILURE_ABORTED -> { statusSeen = true } // la persona dijo que no
            else -> {
                statusSeen = true
                val code = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
                val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                // Si Android rechazó la instalación con el perfil, se repite sola sin él (como era antes)
                val f = lastApk
                if (lastHadProfile && f != null && f.exists()) {
                    report("falló con perfil ($code: $msg): sin perfil")
                    lastHadProfile = false; statusSeen = false; Thread({ commit(f, withProfile = false) }, "instalar").start()
                } else if (installing != null) {
                    report("falló ($code: $msg)"); installing?.let { classic(it) }
                }
            }
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) = Updater.onStatus(ctx, i)
}

// Tras «Optimizar» Android cierra la app para reinstalarla: al terminar la vuelve a abrir (solo si se pidió hace poco)
class OptimizeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val p = ctx.getSharedPreferences("optimize", Context.MODE_PRIVATE)
        val at = p.getLong("relaunchAt", 0)
        if (at == 0L || System.currentTimeMillis() - at > 5 * 60_000) return
        val tv = p.getBoolean("relaunchTv", false)
        p.edit().remove("relaunchAt").remove("relaunchTv").apply()
        // Se vuelve a la MISMA interfaz que estaba abierta: getLaunchIntentForPackage da la del celular (MainActivity) y,
        // en una TV box sin dispositivo elegido, la app quedaba en la interfaz del celular
        val launch = if (tv) Intent(ctx, dev.tvchile.app.tv.TvActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            else ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        runCatching { launch?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
}

// 1.9.493: la tarea de Android que actualiza la app sola (cada 6 h con wifi o cable; o una vez, 2 min después de dejar la app)
class SilentUpdateJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        val local = p.extras.getInt("local", 0) == 1
        Thread({
            runCatching { Updater.silentRun(applicationContext, local) }
            jobFinished(p, false)
        }, "actualizar-solo").apply { priority = Thread.MIN_PRIORITY }.start()
        return true
    }
    override fun onStopJob(p: JobParameters) = true // Android la cortó (se fue el wifi): se vuelve a intentar
}
