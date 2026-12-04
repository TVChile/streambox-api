package dev.tvchile.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.AuthorizationState
import dev.g000sha256.tdl.dto.AuthorizationStateClosed
import dev.g000sha256.tdl.dto.AuthorizationStateReady
import dev.g000sha256.tdl.dto.AuthorizationStateWaitOtherDeviceConfirmation
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPassword
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPhoneNumber
import dev.g000sha256.tdl.dto.AuthorizationStateWaitTdlibParameters
import dev.g000sha256.tdl.dto.MessageDocument
import dev.g000sha256.tdl.dto.MessageVideo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Mi fuente en Telegram (01-12, pedido del usuario tras ver TeleDrive). El video está en un canal de la cuenta de
 * Telegram de la casa; la API dice qué mensaje es ({ channel, chat, msg }) y aquí se baja por trozos mientras se ve.
 *
 * Inicio de sesión SOLO, sin que nadie escriba nada (pedido del usuario: «que los dispositivos no tengan que iniciar uno
 * por uno»): este equipo le pide a Telegram un inicio por QR (sin mostrarlo) y manda el código a la API
 * (POST /v1/telegram approve), que lo aprueba con su propia sesión. Cada equipo queda con SU sesión (guardada en
 * filesDir/tdlib): una misma sesión usada desde varios lugares a la vez la anula Telegram.
 *
 * Usa TDLib (la librería oficial de Telegram) por medio de tdl-coroutines. Se enciende solo cuando hace falta (el
 * primer video de Telegram); nunca al abrir la app. Lo bajado va a cacheDir/tdfiles y se borra al salir del reproductor.
 * Consumo: 0 a la API por video (salvo 1 aviso de aprobación la primera vez de cada equipo); el video va de Telegram
 * directo al equipo.
 */
object Telegram {
    private const val TAG = "Telegram"
    private const val READY_WAIT_MS = 30_000L
    private const val DATA_WAIT_MS = 30_000L
    // Equipos con poco espacio (04-12, reporte de «El Príncipe de Egipto», SDMC DECO ENTEL con 1,2 GB libres y un archivo
    // de 5,8 GB): TDLib guarda TODO lo que baja, así que al avanzar llena el disco; Android le borra la caché y TDLib ya
    // no puede crear su carpeta temporal → la bajada se cuelga para siempre. Cuando queda poco espacio se borra lo ya
    // visto de la parte y se vuelve a bajar desde un poco antes de donde se lee (como el «diferido» de En vivo).
    private const val LOW_FREE_BYTES = 500L * 1_000_000   // menos de ~500 MB libres: recuperar disco
    private const val RECLAIM_BACK = 4L * 1024 * 1024     // se dejan 4 MB atrás por si el reproductor retrocede un poco
    private const val RECLAIM_STEP = 192L * 1024 * 1024   // no recuperar más seguido que cada 192 MB vistos
    private const val AHEAD = 128L * 1024 * 1024          // cuánto se baja por delante de donde se ve (~2 min de video)

    class NotFound(msg: String) : Exception(msg)

    /** Una parte del video (un mensaje del canal). */
    class Part(val fileId: Int, val size: Long)

    /** El video ya ubicado en Telegram (lo que necesita el reproductor). Un video de más de 2 GB va en varias partes
     *  (mensajes seguidos, 1.9.313): se leen como si fueran un solo archivo, una detrás de otra. */
    class FileInfo(val chat: Long, val msg: Long, val parts: List<Part>, val mime: String, val name: String) {
        val size: Long = parts.sumOf { it.size }
        // MKV con la lista de pistas al final (MkvTracksFix): lo que se muestra distinto al leer; se calcula una vez
        @Volatile var patches: List<MkvTracksFix.Patch> = emptyList()
        @Volatile var fixTried = false
    }

    @Volatile private var client: TdlClient? = null
    // Un error dentro de TDLib nunca cierra la app: se anota y el video pasa a otra fuente
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        Log.w(TAG, "error interno: ${e.message}"); lastError = e.message ?: e.javaClass.simpleName; synchronized(lock) { lock.notifyAll() }
    })
    private val lock = Object()
    @Volatile private var ready = false
    @Volatile private var lastError: String? = null
    @Volatile private var api = ""
    @Volatile private var key = ""
    @Volatile private var password: String? = null
    @Volatile private var approvedLink: String? = null
    private val local = ConcurrentHashMap<Int, dev.g000sha256.tdl.dto.LocalFile>()
    private val current = java.util.Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>()) // lo que se bajó para el reproductor
    private lateinit var app: Context

    private fun <T> TdlResult<T>.ok(): T = when (this) {
        is TdlResult.Success -> result
        is TdlResult.Failure -> throw Exception(message.ifEmpty { "error $code" })
    }

    /** Enciende TDLib y entra (si hace falta) de fondo; no espera. */
    fun warm(ctx: Context, apiBase: String, apiKey: String) {
        try { start(ctx, apiBase, apiKey) } catch (e: Throwable) { Log.w(TAG, "no se pudo encender: ${e.message}") }
    }

    @Synchronized
    private fun start(ctx: Context, apiBase: String, apiKey: String): TdlClient {
        if (apiBase.isNotEmpty()) api = apiBase.trimEnd('/')
        if (apiKey.isNotEmpty()) key = apiKey
        client?.let { return it }
        app = ctx.applicationContext
        lastError = null
        val c = TdlClient.create()
        client = c
        // Registro propio de TDLib en un archivo chico (avisos y errores): va en el reporte de un video que no parte
        scope.launch {
            runCatching { c.setLogStream(dev.g000sha256.tdl.dto.LogStreamFile(File(app.filesDir, "tdlib.log").absolutePath, 1_000_000L, false)) }
            runCatching { c.setLogVerbosityLevel(2) }
        }
        scope.launch { c.authorizationStateUpdates.collect { onState(c, it.authorizationState) } }
        scope.launch {
            c.fileUpdates.collect { u ->
                local[u.file.id] = u.file.local
                synchronized(lock) { lock.notifyAll() }
            }
        }
        // Por si el primer aviso de estado salió antes de escuchar
        scope.launch { (c.getAuthorizationState() as? TdlResult.Success)?.let { onState(c, it.result) } }
        return c
    }

    private val handled = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private suspend fun onState(c: TdlClient, s: AuthorizationState) {
        val tag = s.javaClass.simpleName + ((s as? AuthorizationStateWaitOtherDeviceConfirmation)?.link ?: "")
        if (!handled.add(tag)) return
        Log.i(TAG, "estado ${s.javaClass.simpleName}")
        try {
            when (s) {
                is AuthorizationStateWaitTdlibParameters -> {
                    val cfg = apiCall(JSONObject().put("action", "app"))
                    password = cfg.optString("password").ifEmpty { null }
                    val dir = File(app.filesDir, "tdlib").apply { mkdirs() }
                    val files = File(app.cacheDir, "tdfiles").apply { mkdirs() }
                    c.setTdlibParameters(false, dir.absolutePath, files.absolutePath, ByteArray(0),
                        true, true, false, false, cfg.getInt("apiId"), cfg.getString("apiHash"),
                        "es", "${Build.MANUFACTURER} ${Build.MODEL}".trim(), "Android ${Build.VERSION.RELEASE}", BuildConfig.VERSION_NAME).ok()
                }
                // Equipo nuevo: inicio por QR, aprobado por la API (nadie escanea nada)
                is AuthorizationStateWaitPhoneNumber -> c.requestQrCodeAuthentication(LongArray(0)).ok()
                is AuthorizationStateWaitOtherDeviceConfirmation -> {
                    if (approvedLink == s.link) return
                    approvedLink = s.link
                    apiCall(JSONObject().put("action", "approve").put("token", s.link))
                }
                is AuthorizationStateWaitPassword -> {
                    val pw = password ?: apiCall(JSONObject().put("action", "app")).optString("password").ifEmpty { null }
                        ?: throw Exception("la cuenta tiene verificación en dos pasos: conéctala de nuevo en /telegram")
                    c.checkAuthenticationPassword(pw).ok()
                }
                is AuthorizationStateReady -> { ready = true; lastError = null; synchronized(lock) { lock.notifyAll() } }
                is AuthorizationStateClosed -> { ready = false; synchronized(this) { if (client === c) client = null }; handled.clear() }
                else -> fail(c, "Telegram pide un paso que la app no sabe hacer (${s.javaClass.simpleName})")
            }
        } catch (e: Throwable) {
            fail(c, e.message ?: e.javaClass.simpleName)
        }
    }

    // Algo falló al entrar: se apaga (así no queda pidiendo códigos de fondo) y el próximo video lo vuelve a intentar
    private fun fail(c: TdlClient, why: String) {
        Log.w(TAG, "no se pudo entrar: $why")
        lastError = why
        synchronized(lock) { lock.notifyAll() }
        scope.launch { runCatching { c.close() } }
        synchronized(this) { if (client === c) client = null }
        handled.clear()
        approvedLink = null
    }

    private fun apiCall(body: JSONObject): JSONObject {
        if (api.isEmpty()) throw Exception("sin dirección de la API")
        val c = URL("$api/v1/telegram" + (if (key.isNotEmpty()) "?key=" + Uri.encode(key) else "")).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val txt = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            val j = runCatching { JSONObject(txt) }.getOrElse { JSONObject() }
            if (!j.optBoolean("ok")) throw Exception(j.optString("error").ifEmpty { "la API respondió ${c.responseCode}" })
            return j
        } finally { c.disconnect() }
    }

    /** Espera a que este equipo esté dentro de Telegram (la 1.ª vez: entra solo). Bloquea. */
    private fun awaitReady(ctx: Context, apiBase: String, apiKey: String): TdlClient {
        val c = start(ctx, apiBase, apiKey)
        val until = System.currentTimeMillis() + READY_WAIT_MS
        synchronized(lock) {
            while (!ready) {
                lastError?.let { throw Exception(it) }
                if (client !== c) throw Exception("Telegram se cerró")
                val left = until - System.currentTimeMillis()
                if (left <= 0) throw Exception("Telegram tardó demasiado en conectar")
                lock.wait(min(left, 500L))
            }
        }
        return c
    }

    /** Ubica el video del mensaje ({ channel, chat, msg, msgs? } del play). Bloquea: llamar fuera del hilo principal. */
    fun open(ctx: Context, t: JSONObject, apiBase: String, apiKey: String): FileInfo {
        val c = awaitReady(ctx, apiBase, apiKey)
        val channel = t.optString("channel").toLongOrNull() ?: throw NotFound("falta el canal")
        val msgs = t.optJSONArray("msgs")?.let { a -> (0 until a.length()).map { a.getLong(it) } } ?: listOf(t.optLong("msg"))
        return runBlocking(Dispatchers.IO) {
            withTimeout(20_000L + 5_000L * msgs.size) {
                // El canal: TDLib lo arma con su id (la cuenta es miembro). Mensaje: id de Telegram × 2^20 en TDLib
                val chat = c.createSupergroupChat(channel, false).ok().id
                var mime = ""; var name = ""
                val parts = msgs.map { msg ->
                    val m = when (val r = c.getMessage(chat, msg shl 20)) {
                        is TdlResult.Success -> r.result
                        is TdlResult.Failure -> throw NotFound("el mensaje $msg ya no está en el canal (${r.message})")
                    }
                    val (file, mi, na) = when (val content = m.content) {
                        is MessageVideo -> Triple(content.video.video, content.video.mimeType, content.video.fileName)
                        is MessageDocument -> Triple(content.document.document, content.document.mimeType, content.document.fileName)
                        else -> throw NotFound("el mensaje $msg no tiene un video")
                    }
                    if (name.isEmpty()) { mime = mi; name = na }
                    local[file.id] = file.local
                    Part(file.id, if (file.size > 0) file.size else file.expectedSize)
                }
                if (parts.any { it.size <= 0 }) throw NotFound("una parte del video no tiene tamaño")
                FileInfo(chat, msgs[0], parts, mime, name)
            }
        }
    }

    // ---- Reporte de un video de Telegram que no parte (02-12, el usuario: «Mi pobre angelito de Telegram no abre») ----
    // Lo que se le pidió a Telegram (abrir, bajar desde, esperas) con la hora, y el estado de cada parte: se manda a
    // /v1/diag?src=pegada (se lee en /v1/diag?list=1 → stalls). Como mucho 1 por video. Consumo: 1 petición por caso
    private val trail = ArrayDeque<String>()
    // Hasta dónde leyó el reproductor (para el reporte)
    @Volatile var readPos = 0L
    @Volatile var readTotal = 0L
    @Volatile var lastReadAt = 0L
    /** Lo que sabe el reproductor (lo llena PlayerActivity en el hilo principal antes de mandar el reporte). */
    @Volatile var playerInfo: JSONObject? = null
    private var trailStart = 0L
    @Volatile private var reported = false
    fun note(s: String) = synchronized(trail) {
        val now = System.currentTimeMillis()
        if (trail.isEmpty()) trailStart = now
        trail.addLast("${now - trailStart}ms $s")
        while (trail.size > 40) trail.removeFirst()
    }
    /** Nuevo video: se empieza el registro de cero. */
    fun newPlay() { synchronized(trail) { trail.clear() }; reported = false; readPos = 0; readTotal = 0; lastReadAt = 0; playerInfo = null }

    fun report(ctx: Context, why: String, f: FileInfo?) {
        if (reported) return
        reported = true
        val app = ctx.applicationContext
        Thread({
            runCatching {
                val j = JSONObject().put("src", "telegram").put("why", why).put("ready", ready).put("error", lastError ?: "")
                f?.let { fi ->
                    j.put("name", fi.name).put("mime", fi.mime).put("msg", fi.msg)
                    j.put("parts", org.json.JSONArray(fi.parts.map { p ->
                        val l = local[p.fileId]
                        JSONObject().put("id", p.fileId).put("size", p.size).put("path", !l?.path.isNullOrEmpty())
                            .put("puede", l?.canBeDownloaded).put("bajando", l?.isDownloadingActive).put("completo", l?.isDownloadingCompleted)
                            .put("desde", l?.downloadOffset).put("seguido", l?.downloadedPrefixSize).put("bajado", l?.downloadedSize)
                    }))
                }
                j.put("pasos", org.json.JSONArray(synchronized(trail) { trail.toList() }))
                j.put("leidoHasta", readPos).put("leidoMb", readTotal / 1_000_000)
                    .put("ultimaLecturaHaceMs", if (lastReadAt > 0) System.currentTimeMillis() - lastReadAt else -1)
                playerInfo?.let { j.put("reproductor", it) }
                // Encabezado del archivo (donde van las pistas) y el comienzo de la última parte, en hexadecimal, para revisarlos
                f?.let { fi ->
                    fun hex(id: Int, from: Long, n: Int): String? = runCatching {
                        val path = local[id]?.path?.takeIf { it.isNotEmpty() } ?: return null
                        RandomAccessFile(path, "r").use { r ->
                            if (r.length() <= from) return null
                            val b = ByteArray(min(n.toLong(), r.length() - from).toInt()); r.seek(from); r.readFully(b)
                            b.joinToString("") { "%02x".format(it) }
                        }
                    }.getOrNull()
                    hex(fi.parts[0].fileId, 0, 3000)?.let { j.put("inicioHex", it) }
                    if (fi.parts.size > 1) {
                        val last = fi.parts.last()
                        hex(last.fileId, (last.size - 30331).coerceAtLeast(0), 96)?.let { j.put("colaHex", it) }
                    }
                }
                j.put("libreMb", File(app.cacheDir, "tdfiles").let { d -> d.mkdirs(); d.usableSpace / 1_000_000 })
                // Lo último del registro de TDLib (avisos y errores)
                runCatching { File(app.filesDir, "tdlib.log").readLines().takeLast(12).map { it.take(200) } }.getOrNull()
                    ?.let { j.put("tdlib", org.json.JSONArray(it)) }
                kotlinx.coroutines.runBlocking { dev.tvchile.app.tv.Api.ensureConfig(app) }
                val base = dev.tvchile.app.tv.Api.base().trimEnd('/')
                if (base.isEmpty()) return@runCatching
                val u = "$base/v1/diag?src=pegada&key=" + Uri.encode(dev.tvchile.app.tv.Api.key()) + "&v=" + Uri.encode(BuildConfig.VERSION_NAME) +
                    "&msg=" + Uri.encode("telegram: $why · ${f?.name ?: ""}")
                val c = URL(u).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("Content-Type", "application/json")
                val body = JSONObject().put("events", org.json.JSONArray().put(j))
                    .put("device", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                try { c.responseCode } finally { c.disconnect() }
            }
        }, "telegram-reporte").apply { isDaemon = true }.start()
    }

    /** Pide a Telegram que baje una ventana desde [offset] (por defecto [AHEAD] bytes). Si ya bajaba en otro punto, se mueve ahí. */
    private fun download(fileId: Int, offset: Long, limit: Long = AHEAD) {
        val c = client ?: throw Exception("Telegram se cerró")
        // La carpeta de TDLib puede desaparecer si Android limpia la caché por falta de espacio: sin ella TDLib no puede
        // crear su carpeta temporal («Creation of directory …/tdfiles/temp/ failed») y la bajada se cuelga para siempre
        // (reporte de «El Príncipe de Egipto», 04-12). Se recrea antes de cada bajada para que siempre pueda escribir.
        runCatching { File(app.cacheDir, "tdfiles").mkdirs() }
        note("bajar parte=$fileId desde=$offset")
        // 02-12 (reporte de «Mi pobre angelito»): el reproductor lee el índice al final del archivo (2.ª parte) y vuelve
        // al comienzo; TDLib seguía bajando la 2.ª parte ENTERA (1 GB) de fondo, peleándole el internet a la que se ve.
        // Se lee de a una parte a la vez: las otras paran (lo ya bajado queda y no se borra)
        for (other in current) if (other != fileId) runCatching { runBlocking(Dispatchers.IO) { c.cancelDownloadFile(other, false) } }
        current.add(fileId)
        // 04-12 (pedido del usuario: «muchos equipos son chinos con poco… almacenamiento y hasta poco internet»): se baja
        // SOLO una ventana por delante (limit), no el archivo entero. Así en equipos con poco espacio el disco no se
        // llena, y en internet lento no se gasta bajando de más lo que quizá ni se llegue a ver. La ventana se desliza
        // hacia adelante a medida que se reproduce (TDLib conserva lo ya bajado: deslizar no re-baja nada).
        runBlocking(Dispatchers.IO) { c.downloadFile(fileId, 32, offset, limit, false).ok() }.let { local[fileId] = it.local }
    }

    /** Cuántos bytes seguidos hay ya bajados desde [offset]. */
    private fun prefix(fileId: Int, offset: Long): Long {
        val c = client ?: throw Exception("Telegram se cerró")
        return runBlocking(Dispatchers.IO) { c.getFileDownloadedPrefixSize(fileId, offset).ok().size }
    }

    /** ¿Queda poco espacio libre en el disco del equipo? */
    private fun lowSpace(): Boolean =
        runCatching { app.cacheDir.usableSpace }.getOrDefault(Long.MAX_VALUE) < LOW_FREE_BYTES

    /** Borra lo ya bajado de [fileId] y lo vuelve a pedir desde [fromOffset]: recupera el disco de lo ya visto. */
    private fun reclaim(fileId: Int, fromOffset: Long) {
        val c = client ?: return
        note("recupera disco: borra parte=$fileId, baja de nuevo desde=$fromOffset")
        runCatching { runBlocking(Dispatchers.IO) { c.deleteFile(fileId) } }
        local.remove(fileId)
        download(fileId, fromOffset)
    }

    /** Al salir del reproductor (o pasar a otra fuente): se corta la bajada y se borra lo bajado (todas las partes). */
    fun release() {
        if (current.isEmpty()) return
        val ids = current.toList()
        current.clear()
        val c = client ?: return
        scope.launch {
            for (id in ids) {
                runCatching { c.cancelDownloadFile(id, false) }
                runCatching { c.deleteFile(id) }
                local.remove(id)
            }
        }
    }

    private fun drop(id: Int) {
        val c = client ?: return
        current.remove(id)
        scope.launch { runCatching { c.cancelDownloadFile(id, false) }; runCatching { c.deleteFile(id) }; local.remove(id) }
    }

    /** Lector para ExoPlayer: lee del archivo que TDLib va bajando; si el trozo aún no está, lo espera. Con varias
     *  partes, la posición del video se traduce a (parte, posición dentro de la parte) y al terminar una se sigue con
     *  la siguiente; solo se baja la parte que se está leyendo. */
    class DataSource(private val f: FileInfo) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var pos = 0L // posición en el video entero
        private var remaining = 0L
        private var raf: RandomAccessFile? = null
        private var rafPath: String? = null
        private var avail = 0L // bytes seguidos ya bajados desde pos, dentro de la parte actual
        private var part = -1 // parte que se está bajando/leyendo
        private var lastReclaim = 0L // posición en la que se recuperó disco por última vez
        private var windowFrom = -1L // desde dónde se le pidió a TDLib la ventana actual
        private val starts = LongArray(f.parts.size).also { var a = 0L; for (i in f.parts.indices) { it[i] = a; a += f.parts[i].size } }

        private fun partAt(p: Long): Int { var i = f.parts.size - 1; while (i > 0 && starts[i] > p) i--; return i }

        // Que TDLib baje la parte de pos desde ahí (si cambió de parte o de punto)
        private fun follow() {
            val i = partAt(pos)
            if (i != part) {
                // Al pasar a la parte siguiente, la anterior se borra (equipos con poco espacio: cada parte pesa ~2 GB)
                if (part >= 0 && i == part + 1) drop(f.parts[part].fileId)
                part = i; avail = 0; lastReclaim = 0L; windowFrom = pos - starts[i]
                try { download(f.parts[i].fileId, windowFrom) } catch (e: Exception) { throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
            } else {
                reclaimIfLow()
                // Deslizar la ventana hacia adelante cuando ya se consumió la mitad: TDLib conserva lo ya bajado y solo
                // trae lo nuevo, así siempre hay búfer por delante sin re-bajar nada (bueno para internet lento).
                val inPart = pos - starts[part]
                if (windowFrom in 0 until inPart - AHEAD / 2) {
                    windowFrom = inPart
                    runCatching { download(f.parts[part].fileId, inPart) }
                }
            }
        }

        // Equipos con poco espacio y una parte más grande que el disco libre: TDLib guarda TODO lo bajado, así que al
        // avanzar se llena el disco y la película se pega. Cada 192 MB vistos, si queda poco espacio, se borra lo ya
        // visto de esta parte y se vuelve a bajar desde 4 MB antes de donde se lee (reabriendo el archivo). Como la
        // ventana va acotada (AHEAD), al recuperar se re-baja poco: bueno también para internet lento.
        private fun reclaimIfLow() {
            val inPart = pos - starts[part]
            if (inPart - lastReclaim < RECLAIM_STEP || !lowSpace()) return
            lastReclaim = inPart
            val from = maxOf(0L, inPart - RECLAIM_BACK)
            reclaim(f.parts[part].fileId, from)
            windowFrom = from
            raf?.close(); raf = null; rafPath = null // el archivo se borró y se vuelve a crear: reabrir
            avail = 0
        }

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            pos = dataSpec.position
            note("abrir pos=$pos largo=${dataSpec.length}")
            if (f.size > 0 && pos > f.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else f.size - pos
            avail = 0; part = -1
            if (!f.fixTried) fixMkv()
            if (remaining > 0) follow()
            transferStarted(dataSpec)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            follow()
            if (avail <= 0) waitData()
            val p = f.parts[part]
            val inPart = pos - starts[part]
            val n = min(min(length.toLong(), remaining), min(avail, p.size - inPart)).toInt()
            val file = fileAt(p.fileId) ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
            file.seek(inPart)
            val got = file.read(buffer, offset, n)
            if (got <= 0) { avail = 0; return 0 }
            if (f.patches.isNotEmpty()) MkvTracksFix.apply(f.patches, pos, buffer, offset, got)
            pos += got; remaining -= got; avail -= got
            readPos = pos; readTotal += got; lastReadAt = System.currentTimeMillis()
            bytesTransferred(got)
            return got
        }

        // Espera hasta que haya algo bajado justo en pos (TDLib avisa cada avance de la bajada)
        private fun waitData() {
            val id = f.parts[part].fileId
            val until = System.currentTimeMillis() + DATA_WAIT_MS
            var asked = System.currentTimeMillis()
            while (true) {
                val inPart = pos - starts[part]
                avail = try { prefix(id, inPart) } catch (e: Exception) { throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
                if (avail > 0) return
                val now = System.currentTimeMillis()
                if (now > until) {
                    note("sin datos 30 s parte=$id en=$inPart")
                    if (::app.isInitialized) report(app, "sin datos en 30 s", f)
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
                }
                // Si TDLib dejó de bajar (o baja otro punto), se le vuelve a pedir este
                // 02-12: también si TDLib dice que está bajando: puede haber dejado un hueco justo aquí (bajó 36 MB y lo
                // seguido quedó en 2 MB por 30 s); pedir de nuevo este punto lo pone primero
                if (now - asked > 3000) {
                    windowFrom = inPart
                    runCatching { download(id, inPart) }
                    asked = now
                }
                synchronized(lock) { lock.wait(150) }
            }
        }

        // 02-12: MKV con la lista de pistas al final (reporte de «Mi pobre angelito»). Una vez por video: se lee el
        // comienzo (64 KB) y, si hace falta, la lista del final (~2 KB) y se arma lo que se mostrará distinto
        private fun fixMkv() = synchronized(f) {
            if (f.fixTried) return@synchronized
            f.fixTried = true
            val patches = runCatching {
                val head = readAbs(0, minOf(65_536L, f.size).toInt()) ?: return@runCatching null
                // El final que se va a pedir (índice + lista de pistas) de UNA vez: queda bajado en TDLib y el reproductor
                // lo lee al instante cuando va a buscar el índice
                val tailAt = MkvTracksFix.tailStart(head)?.takeIf { f.size - it in 1..2_000_000 }
                val tail = tailAt?.let { readAbs(it, (f.size - it).toInt()) }
                MkvTracksFix.plan(head, f.size) { at, n ->
                    if (tail != null && tailAt != null && at >= tailAt && at + n <= f.size) tail.copyOfRange((at - tailAt).toInt(), (at - tailAt).toInt() + n)
                    else readAbs(at, n)
                }
            }.onFailure { note("revisar MKV falló: ${it.message?.take(60)}") }.getOrNull()
            if (patches != null) { f.patches = patches; note("MKV con las pistas al final: se ponen al comienzo") }
            part = -1 // lo que se pidió bajar para revisar no es lo que sigue: follow() vuelve a pedir
        }

        // Bytes del video entero en [at, at+n) (pueden cruzar partes): los pide a Telegram y espera que lleguen
        private fun readAbs(at: Long, n: Int): ByteArray? {
            val out = ByteArray(n)
            var done = 0
            while (done < n) {
                val abs = at + done
                val i = partAt(abs)
                val p = f.parts[i]
                val inPart = abs - starts[i]
                val take = minOf((n - done).toLong(), p.size - inPart).toInt()
                if (take <= 0) return null
                download(p.fileId, inPart, maxOf(take.toLong(), 4L * 1024 * 1024)) // solo el trozo pedido (índice/cabecera MKV), no 128 MB
                val until = System.currentTimeMillis() + DATA_WAIT_MS
                while (prefix(p.fileId, inPart) < take) {
                    if (System.currentTimeMillis() > until) return null
                    synchronized(lock) { lock.wait(150) }
                }
                val path = local[p.fileId]?.path?.takeIf { it.isNotEmpty() } ?: return null
                RandomAccessFile(path, "r").use { r -> r.seek(inPart); r.readFully(out, done, take) }
                done += take
            }
            return out
        }

        private fun fileAt(id: Int): RandomAccessFile? {
            val path = local[id]?.path?.takeIf { it.isNotEmpty() } ?: return null
            if (path != rafPath) { raf?.close(); raf = RandomAccessFile(path, "r"); rafPath = path }
            return raf
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            raf?.close(); raf = null; rafPath = null
            if (uri != null) { uri = null; transferEnded() }
        }
    }
}
