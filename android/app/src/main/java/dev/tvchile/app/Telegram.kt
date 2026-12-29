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
    // Si TDLib ya baja de corrido y le faltan menos de esto para llegar al punto pedido, se le deja seguir (no se corta)
    private const val NEAR_BYTES = 6L * 1024 * 1024
    // Equipos con poco espacio (04-12, reporte de «El Príncipe de Egipto», SDMC DECO ENTEL con 1,2 GB libres y un archivo
    // de 5,8 GB): TDLib guarda TODO lo que baja, así que al avanzar llena el disco; Android le borra la caché y TDLib ya
    // no puede crear su carpeta temporal → la bajada se cuelga para siempre. Cuando queda poco espacio se borra lo ya
    // visto de la parte y se vuelve a bajar desde un poco antes de donde se lee (como el «diferido» de En vivo).
    private const val RECLAIM_STEP = 64L * 1024 * 1024    // no recuperar más seguido que cada 64 MB vistos
    private const val MB = 1024L * 1024
    // 05-12 (pedido del usuario: «que Telegram funcione en TV box chinos: poco almacenamiento, poca CPU y RAM, internet
    // muy lento»). Cuánto se baja por delante de donde se ve depende del espacio libre del equipo al abrir el video:
    // un cuarto de lo libre (dejando 150 MB para el sistema), entre 16 MB y 512 MB. Con espacio, la ventana grande es
    // la que salva al internet lento: mientras se ve (o en pausa) Telegram sigue bajando varios minutos por delante.
    // Con poco espacio, ventana chica y se recupera disco antes de que se llene.
    private const val AHEAD_MIN = 16L * MB
    private const val AHEAD_MAX = 512L * MB
    @Volatile private var AHEAD = 128L * MB
    @Volatile private var lowFree = 500L * MB // con menos libre que esto se recupera disco (lo ya visto se borra)
    // Si al abrir un video queda menos que esto libre, se vacían antes los otros guardados de la app (comienzos de
    // películas y lo guardado de En vivo para retroceder), que se vuelven a armar solos después
    private const val FREE_UP_BELOW = 1536L * MB

    class NotFound(msg: String) : Exception(msg)

    /** Una parte del video (un mensaje del canal). */
    class Part(val fileId: Int, val size: Long)

    /** El video ya ubicado en Telegram (lo que necesita el reproductor). Un video de más de 2 GB va en varias partes
     *  (mensajes seguidos, 1.9.313): se leen como si fueran un solo archivo, una detrás de otra. */
    class FileInfo(val chat: Long, val msg: Long, val parts: List<Part>, val mime: String, val name: String) {
        val size: Long = parts.sumOf { it.size }
        // MKV con la lista de pistas al final (MkvTracksFix): lo que se muestra distinto al leer; se calcula una vez
        @Volatile var patches: List<MkvTracksFix.Patch> = emptyList()
        @Volatile var cut = false // 23-12: el archivo subido quedó incompleto (ver MkvTracksFix.beyondEnd)
        @Volatile var fixTried = false
        // 05-12: el comienzo (64 KB) y el final con el índice (≤ 2 MB) se leen una vez al abrir y quedan en memoria: el
        // reproductor los pide de nuevo (cabecera, índice al final) y salen al instante, sin ir al disco ni a Telegram,
        // y sin cortar la bajada de la parte que se va a ver (antes, ir a leer el índice al final paraba la 1.ª parte)
        @Volatile var head: ByteArray? = null
        @Volatile var tail: ByteArray? = null
        @Volatile var tailAt = -1L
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
        idleJob?.cancel(); idleJob = null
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
        idleJob?.cancel(); idleJob = null
        val c = awaitReady(ctx, apiBase, apiKey)
        // Ya preparado al abrir la ficha (comienzo, índice y primeros MB bajados): se usa tal cual
        preparedFor(t)?.let { f -> planSpace(ctx, f.size); prepJob?.cancel(); prepJob = null; prepared = null; note("preparado al abrir la ficha"); return f }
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
                FileInfo(chat, msgs[0], parts, mime, name).also { planSpace(ctx, it.size) }
            }
        }
    }

    // ---- Preparar al abrir la ficha (05-12, pedido del usuario: que Telegram parta rápido en TV box lentos) ----
    // Al abrir la ficha de un título de Mi fuente en Telegram, de fondo: se enciende TDLib, se ubica el video, se lee el
    // comienzo y el índice del final (quedan en memoria) y se bajan los primeros [PREP_BYTES] de la 1.ª parte. Al tocar
    // Reproducir, el reproductor ya tiene todo lo del arranque: parte al instante aunque el internet o el equipo sean
    // lentos. Solo uno preparado a la vez; si no se reproduce en 10 min, lo bajado se borra. Nunca mientras se ve un
    // video de Telegram (no le quita internet a lo que se ve). Consumo: 0 a la API; ~16–18 MB de Telegram por ficha.
    private const val PREP_BYTES = 16L * MB
    @Volatile private var prepared: Pair<String, FileInfo>? = null
    @Volatile private var prepJob: kotlinx.coroutines.Job? = null
    private fun keyOf(t: JSONObject): String =
        t.optString("channel") + ":" + (t.optJSONArray("msgs")?.toString() ?: t.optLong("msg").toString())
    private fun preparedFor(t: JSONObject): FileInfo? = prepared?.takeIf { it.first == keyOf(t) }?.second

    fun prepare(ctx: Context, t: JSONObject, apiBase: String, apiKey: String) {
        idleJob?.cancel(); idleJob = null
        // Se está viendo algo de Telegram (no lo preparado): solo conectar, para no quitarle internet a lo que se ve
        val mine = prepared?.second?.parts?.map { it.fileId }.orEmpty()
        if (current.any { it !in mine }) { warm(ctx, apiBase, apiKey); return }
        val k = keyOf(t)
        if (prepared?.first == k) return
        dropPrepared()
        prepJob = scope.launch {
            try {
                val f = open(ctx, t, apiBase, apiKey)
                prepared = k to f
                DataSource(f).warmStart()
                kotlinx.coroutines.delay(10 * 60_000L)
                if (prepared?.second === f) { Log.i(TAG, "preparado sin usar: se borra"); dropPrepared() }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Throwable) { Log.w(TAG, "no se pudo preparar: ${e.message}") }
        }
    }

    private fun dropPrepared() {
        val p = prepared ?: return
        prepared = null
        prepJob?.cancel(); prepJob = null
        for (part in p.second.parts) drop(part.fileId)
        scheduleIdleClose()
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
                    // el comienzo ya está en memoria (fixMkv): sirve aunque lo bajado ya se haya borrado
                    (fi.head?.let { h -> h.copyOf(minOf(3000, h.size)).joinToString("") { "%02x".format(it) } }
                        ?: hex(fi.parts[0].fileId, 0, 3000))?.let { j.put("inicioHex", it) }
                    fi.tail?.let { t -> j.put("finalEn", fi.tailAt).put("finalHex", t.copyOf(minOf(600, t.size)).joinToString("") { "%02x".format(it) }) }
                    j.put("tamano", fi.size)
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
    private fun download(fileId: Int, offset: Long, limit: Long = AHEAD, size: Long = 0) {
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
        // 05-12 (reporte del Xiaomi TV con «Santa Cláusula»): con la ventana más allá del final de la parte (el índice del
        // MKV está en los últimos 118 KB y se pedían 128 MB), TDLib bajaba lo que faltaba desde el COMIENZO de la parte
        // (32 MB que nadie iba a leer, peleándole el internet lento al reproductor). La ventana termina en el final.
        val lim = if (size > 0) maxOf(1L, minOf(limit, size - offset)) else limit
        runBlocking(Dispatchers.IO) { c.downloadFile(fileId, 32, offset, lim, false).ok() }.let { local[fileId] = it.local }
    }

    /** Cuántos bytes seguidos hay ya bajados desde [offset]. */
    private fun prefix(fileId: Int, offset: Long): Long {
        val c = client ?: throw Exception("Telegram se cerró")
        return runBlocking(Dispatchers.IO) { c.getFileDownloadedPrefixSize(fileId, offset).ok().size }
    }

    /** ¿Queda poco espacio libre en el disco del equipo? (se mira como mucho cada 3 s: preguntarle al sistema en cada
     *  lectura era caro en equipos lentos) */
    @Volatile private var lowAt = 0L
    @Volatile private var lowVal = false
    private fun lowSpace(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lowAt > 3000) { lowVal = runCatching { app.cacheDir.usableSpace }.getOrDefault(Long.MAX_VALUE) < lowFree; lowAt = now }
        return lowVal
    }

    /** Borra lo ya bajado de [fileId] y lo vuelve a pedir desde [fromOffset]: recupera el disco de lo ya visto.
     *  25-12 (reportes de «Mi pobre angelito» y «El regalo prometido» en la TV box, 4 veces: a los ~14 min «open failed:
     *  ENOENT» y la película se cortaba): se borraba con la bajada EN MARCHA; TDLib seguía creyendo que el archivo viejo
     *  existía (y que tenía 200 MB bajados) y la app iba a abrir un archivo borrado. Ahora primero se detiene la bajada, se
     *  borra, se espera a que TDLib diga que ya no tiene nada y recién ahí se vuelve a pedir. */
    private fun reclaim(fileId: Int, fromOffset: Long, size: Long) {
        val c = client ?: return
        note("recupera disco: borra parte=$fileId, sigue desde=$fromOffset")
        runBlocking(Dispatchers.IO) {
            runCatching { c.cancelDownloadFile(fileId, false) }
            runCatching { c.deleteFile(fileId) }
            for (i in 0 until 20) {
                val l = (runCatching { c.getFile(fileId) }.getOrNull() as? TdlResult.Success)?.result?.local
                if (l == null || (!l.isDownloadingActive && l.downloadedSize == 0L)) break
                kotlinx.coroutines.delay(100)
            }
        }
        local.remove(fileId)
        if (fromOffset < size) download(fileId, fromOffset, size = size)
    }

    /** Cuánto bajar por delante y con cuánto libre recuperar disco. 29-12 (el usuario con «Ratatouille»: «no precarga más
     *  adelante, eso da miedo»): con wifi o cable y espacio de sobra se baja la película ENTERA, como las demás fuentes. */
    internal fun windowFor(free: Long, size: Long, wifi: Boolean): Pair<Long, Long> {
        if (wifi && size > 0 && free > size + 1024 * MB) return size to 500 * MB
        val a = ((free - 150 * MB) / 4).coerceIn(AHEAD_MIN, if (wifi) 3 * AHEAD_MAX else AHEAD_MAX)
        return a to maxOf(2 * a, 150 * MB)
    }

    /** Hasta qué byte del video está bajado de corrido desde [pos] (0 = no se sabe). [got]: (desde, seguidos) de cada parte. */
    internal fun readyTo(sizes: List<Long>, pos: Long, got: (Int) -> Pair<Long, Long>?): Long {
        var start = 0L; var end = 0L
        for (i in sizes.indices) {
            if (pos < start + sizes[i]) {
                val (from, n) = got(i) ?: return end
                if (from > maxOf(0L, pos - start) || start + from + n <= pos) return end
                end = start + minOf(from + n, sizes[i])
                if (end < start + sizes[i]) return end
            }
            start += sizes[i]
        }
        return end
    }
    /** Lo mismo para el video que se ve. */
    fun readyTo(f: FileInfo): Long = readyTo(f.parts.map { it.size }, readPos) { i -> local[f.parts[i].fileId]?.let { it.downloadOffset to it.downloadedPrefixSize } }

    /** Al abrir un video: con poco espacio se vacían antes los otros guardados de la app, y la ventana de bajada y el
     *  punto en que se recupera disco se fijan según lo que quede libre. */
    private fun planSpace(ctx: Context, size: Long) {
        val dir = ctx.applicationContext.cacheDir
        var free = runCatching { dir.usableSpace }.getOrDefault(0L)
        if (free < FREE_UP_BELOW) {
            fun empty(c: androidx.media3.datasource.cache.Cache?) = runCatching { c?.keys?.toList()?.forEach { k -> runCatching { c.removeResource(k) } } }
            empty(runCatching { VideoStart.cache(ctx) }.getOrNull())
            runCatching { dev.tvchile.app.tv.LiveRewind.freeSpace(ctx) }
            val after = runCatching { dir.usableSpace }.getOrDefault(free)
            note("poco espacio: ${free / MB} MB libres → ${after / MB} MB tras vaciar lo guardado de la app")
            free = after
        }
        windowFor(free, size, VideoStart.unmetered(ctx)).let { (a, l) -> AHEAD = a; lowFree = l }
        lowAt = 0L
        note("libres ${free / MB} MB · ventana ${AHEAD / MB} MB")
    }

    // 05-12: en equipos con poca RAM, TDLib (~30–80 MB) se apaga 1 min después de dejar de usarlo (en los demás, a los
    // 10 min); al próximo video vuelve a encender solo con la sesión guardada (~1–2 s, sin volver a entrar)
    @Volatile private var idleJob: kotlinx.coroutines.Job? = null
    private fun scheduleIdleClose() {
        val c = client ?: return
        val wait = if (runCatching { dev.tvchile.app.tv.LiveLight.weakDevice(app) }.getOrDefault(false)) 60_000L else 600_000L
        idleJob?.cancel()
        idleJob = scope.launch {
            kotlinx.coroutines.delay(wait)
            if (current.isEmpty() && client === c) {
                Log.i(TAG, "sin uso: se apaga TDLib para liberar memoria")
                ready = false
                synchronized(this@Telegram) { if (client === c) client = null }
                handled.clear(); approvedLink = null
                runCatching { c.close() }
            }
        }
    }

    /** Al salir del reproductor (o pasar a otra fuente): se corta la bajada y se borra lo bajado (todas las partes). */
    fun release() {
        if (current.isEmpty()) { if (client != null) scheduleIdleClose(); return }
        prepared = null; prepJob?.cancel(); prepJob = null // lo preparado se borra junto con lo demás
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
        scheduleIdleClose()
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
        private var started = false
        private var pos = 0L // posición en el video entero
        private var remaining = 0L
        private var raf: RandomAccessFile? = null
        private var rafPath: String? = null
        private var avail = 0L // bytes seguidos ya bajados desde pos, dentro de la parte actual
        private var part = -1 // parte que se está bajando/leyendo
        private var lastReclaim = 0L // posición en la que se recuperó disco por última vez
        // 25-12: al recuperar disco, lo que ya estaba bajado POR DELANTE se sigue leyendo del archivo borrado (abierto, el
        // sistema lo conserva hasta cerrarlo): no se vuelve a bajar nada y la película no se detiene
        private var old: RandomAccessFile? = null
        private var oldEnd = 0L // hasta dónde sirve (posición dentro de la parte)
        private var lost = 0 // veces seguidas que el archivo no estaba
        private var nextAsked = false // la parte siguiente ya se empezó a bajar
        private var windowFrom = -1L // desde dónde se le pidió a TDLib la ventana actual
        // 05-12 (reporte del Xiaomi TV: «Santa Cláusula» de Telegram nunca arrancaba): el lector de MKV pide de a 1–8
        // bytes al leer el índice del final (~118 KB) y cada pedido iba al disco y preguntaba el espacio libre: en ese TV
        // leyó apenas 15–37 KB en 20 s y se daba por perdido. Ahora se lee del disco de a 64 KB y lo chico sale de memoria
        private val buf = ByteArray(64 * 1024)
        private var bufStart = 0L // posición (en el video entero) del primer byte de buf
        private var bufLen = 0
        private val starts = LongArray(f.parts.size).also { var a = 0L; for (i in f.parts.indices) { it[i] = a; a += f.parts[i].size } }

        private fun partAt(p: Long): Int { var i = f.parts.size - 1; while (i > 0 && starts[i] > p) i--; return i }

        // Que TDLib baje la parte de pos desde ahí (si cambió de parte o de punto)
        private fun follow() {
            val i = partAt(pos)
            if (i != part) {
                // Al pasar a la parte siguiente, la anterior se borra (equipos con poco espacio: cada parte pesa ~2 GB)
                if (part >= 0 && i == part + 1) drop(f.parts[part].fileId)
                closeOld()
                part = i; avail = 0; lastReclaim = 0L; nextAsked = false; windowFrom = pos - starts[i]
                try { download(f.parts[i].fileId, windowFrom, size = f.parts[i].size) } catch (e: Exception) { throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
            } else {
                reclaimIfLow()
                // Deslizar la ventana hacia adelante cuando ya se consumió la mitad: TDLib conserva lo ya bajado y solo
                // trae lo nuevo, así siempre hay búfer por delante sin re-bajar nada (bueno para internet lento).
                val inPart = pos - starts[part]
                // Esta parte ya está entera: se empieza la siguiente (antes, recién al llegar a ella)
                val l = local[f.parts[part].fileId]; val left = f.parts[part].size - inPart
                val whole = l != null && l.downloadOffset + l.downloadedPrefixSize >= f.parts[part].size
                if (whole) {
                    if (!nextAsked && part + 1 < f.parts.size && AHEAD - left > AHEAD_MIN / 2) {
                        nextAsked = true; val n = f.parts[part + 1]
                        runCatching { download(n.fileId, 0, AHEAD - left, n.size) }
                    }
                } else if (windowFrom in 0 until inPart - AHEAD / 2) {
                    windowFrom = inPart
                    runCatching { download(f.parts[part].fileId, inPart, size = f.parts[part].size) }
                }
            }
        }

        // Equipos con poco espacio y una parte más grande que el disco libre: TDLib guarda TODO lo bajado, así que al
        // avanzar se llena el disco y la película se pega. Cada 192 MB vistos, si queda poco espacio, se borra lo ya
        // visto de esta parte y se sigue desde donde termina lo ya bajado (reabriendo el archivo). Como la
        // ventana va acotada (AHEAD), al recuperar se re-baja poco: bueno también para internet lento.
        private fun reclaimIfLow() {
            val inPart = pos - starts[part]
            if (old != null || inPart - lastReclaim < RECLAIM_STEP || !lowSpace()) return
            lastReclaim = inPart
            val p = f.parts[part]
            val ahead = runCatching { prefix(p.fileId, inPart) }.getOrDefault(0L)
            val keep = if (ahead > 0) runCatching { fileAt(p.fileId) }.getOrNull() else null
            if (keep != null) { old = keep; oldEnd = inPart + ahead; raf = null } else raf?.close()
            raf = null; rafPath = null; bufLen = 0 // el archivo se borró y se vuelve a crear: reabrir
            val from = if (keep != null) oldEnd else inPart
            reclaim(p.fileId, from, p.size)
            windowFrom = from
            avail = 0
        }

        private fun closeOld() { runCatching { old?.close() }; old = null; oldEnd = 0L }

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            pos = dataSpec.position
            note("abrir pos=$pos largo=${dataSpec.length}")
            if (f.size > 0 && pos > f.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else f.size - pos
            avail = 0; part = -1; bufLen = 0
            if (!f.fixTried) fixMkv()
            // El índice del final ya está en memoria: no se le pide nada a Telegram (así sigue bajando la parte que se va
            // a ver). El comienzo sí arranca la bajada desde ahí (es lo que viene después)
            if (remaining > 0) when (memAt(pos)) {
                0 -> follow()
                1 -> runCatching { follow() } // lo que sigue: si no se pudo pedir ahora, se pide al pasar al disco
            }
            transferStarted(dataSpec); started = true
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            if ((pos < bufStart || pos >= bufStart + bufLen) && !fromMemory()) {
                // Lo que hay en memoria ya se leyó: se trae el trozo siguiente del disco (lo ya bajado por TDLib)
                follow()
                val p = f.parts[part]
                val inPart = pos - starts[part]
                if (old != null && inPart >= oldEnd) { closeOld(); avail = 0 } // se terminó: ahí recién se libera el disco
                val kept = old
                if (kept == null && avail <= 0) waitData()
                val room = if (kept != null) oldEnd - inPart else min(avail, p.size - inPart)
                val n = min(min(buf.size.toLong(), remaining), room).toInt()
                val file = try { kept ?: fileAt(p.fileId) } catch (e: java.io.FileNotFoundException) { null }
                if (file == null) {
                    // El archivo ya no está (lo borró Android por falta de espacio o quedó una dirección vieja): se le
                    // vuelve a pedir a Telegram desde este punto en vez de cortar la película
                    raf = null; rafPath = null; avail = 0; bufLen = 0
                    if (++lost > 3) throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
                    note("el archivo no estaba: se pide de nuevo desde=$inPart")
                    reclaim(p.fileId, inPart, p.size); windowFrom = inPart
                    return 0
                }
                file.seek(inPart)
                val got = file.read(buf, 0, n)
                if (got <= 0) { if (kept != null) closeOld(); avail = 0; bufLen = 0; return 0 }
                lost = 0
                if (f.patches.isNotEmpty()) MkvTracksFix.apply(f.patches, pos, buf, 0, got)
                bufStart = pos; bufLen = got; if (kept == null) avail -= got
            }
            val at = (pos - bufStart).toInt()
            val got = min(min(length.toLong(), remaining), (bufLen - at).toLong()).toInt()
            System.arraycopy(buf, at, buffer, offset, got)
            pos += got; remaining -= got
            readPos = pos; readTotal += got; lastReadAt = System.currentTimeMillis()
            bytesTransferred(got)
            return got
        }

        /** Preparar: comienzo e índice a memoria y los primeros MB de la 1.ª parte bajados (sin esperar a que lleguen). */
        fun warmStart() {
            if (!f.fixTried) fixMkv()
            val from = (f.head?.size ?: 0).toLong().coerceAtMost(f.parts[0].size)
            download(f.parts[0].fileId, from, PREP_BYTES, f.parts[0].size)
        }

        /** ¿pos cae en lo guardado en memoria? 1 = comienzo, 2 = final (índice), 0 = no */
        private fun memAt(p: Long): Int {
            val h = f.head; val t = f.tail
            if (h != null && p < h.size) return 1
            if (t != null && f.tailAt >= 0 && p >= f.tailAt && p < f.tailAt + t.size) return 2
            return 0
        }

        /** Llena buf con lo que está en memoria (comienzo o índice del final), si pos cae ahí. */
        private fun fromMemory(): Boolean {
            val which = memAt(pos)
            if (which == 0) return false
            val src = (if (which == 1) f.head else f.tail) ?: return false
            val base = if (which == 1) 0L else f.tailAt
            val at = (pos - base).toInt()
            val n = min(min(buf.size.toLong(), remaining), (src.size - at).toLong()).toInt()
            if (n <= 0) return false
            System.arraycopy(src, at, buf, 0, n)
            if (f.patches.isNotEmpty()) MkvTracksFix.apply(f.patches, pos, buf, 0, n)
            bufStart = pos; bufLen = n
            avail = 0 // lo seguido en el disco se vuelve a medir al pasar al disco
            return true
        }

        // Espera hasta que haya algo bajado justo en pos (TDLib avisa cada avance de la bajada).
        // 18-12 (reporte de «Avengers: Doomsday» en MP4: al adelantar iba «frase por frase» y cargaba siempre): antes se
        // esperaba 3 s antes de pedirle a TDLib el punto nuevo, y después se le volvía a pedir CADA 3 s aunque ya estuviera
        // bajando justo ahí. Cada pedido nuevo corta lo que TDLib tenía en camino; las respuestas que llegan tarde se botan
        // y, pasados 256 KB botados, TDLib cierra la conexión («Too many dropped packets») y reconecta: la bajada no
        // avanzaba nunca. Ahora: si TDLib no está bajando hacia este punto (saltar adelante o atrás), se le pide AL TIRO;
        // si ya baja hacia aquí, se le deja tranquilo y solo se vuelve a pedir si pasan 10 s sin avanzar nada.
        private fun waitData() {
            val id = f.parts[part].fileId
            val until = System.currentTimeMillis() + DATA_WAIT_MS
            var asked = 0L
            var lastPrefix = -1L
            var movedAt = System.currentTimeMillis()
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
                val l = local[id]
                val front = if (l != null) l.downloadOffset + l.downloadedPrefixSize else -1L
                if (front != lastPrefix) { lastPrefix = front; movedAt = now }
                val coming = l != null && l.isDownloadingActive && l.downloadOffset <= inPart && inPart - front <= NEAR_BYTES
                val ask = if (!coming) now - asked > 1000 else now - movedAt > 10_000 && now - asked > 10_000
                if (ask) {
                    windowFrom = inPart
                    runCatching { download(id, inPart, size = f.parts[part].size) }
                    asked = now; movedAt = now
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
                f.head = head
                // El final que se va a pedir (índice + lista de pistas) de UNA vez: queda bajado en TDLib y el reproductor
                // lo lee al instante cuando va a buscar el índice
                val tailAt = MkvTracksFix.tailStart(head)?.takeIf { f.size - it in 1..2_000_000 }
                val tail = tailAt?.let { readAbs(it, (f.size - it).toInt()) }
                if (tail != null && tailAt != null) { f.tailAt = tailAt; f.tail = tail }
                MkvTracksFix.plan(head, f.size) { at, n ->
                    if (tail != null && tailAt != null && at >= tailAt && at + n <= f.size) tail.copyOfRange((at - tailAt).toInt(), (at - tailAt).toInt() + n)
                    else readAbs(at, n)
                }
            }.onFailure { note("revisar MKV falló: ${it.message?.take(60)}") }.getOrNull()
            if (patches != null) { f.patches = patches; note("MKV con las pistas al final: se ponen al comienzo") }
            // 23-12: archivo cortado (el índice apunta más allá del final): se ve lo que hay, sin ir a buscar el índice
            f.head?.let { h -> MkvTracksFix.beyondEnd(h, f.size) }?.let { cut ->
                f.patches = f.patches + cut; f.cut = true
                note("archivo CORTADO: el índice apunta más allá de ${f.size / 1_000_000} MB; se ve sin índice")
                if (::app.isInitialized) report(app, "archivo cortado", f)
            }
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
                download(p.fileId, inPart, maxOf(take.toLong(), 4L * 1024 * 1024), p.size) // solo el trozo pedido (índice/cabecera MKV), no 128 MB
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
            raf?.close(); raf = null; rafPath = null; closeOld()
            // 23-12: transferEnded solo si el abrir llegó a transferStarted (si falló antes —posición fuera del archivo—, el
            // medidor de velocidad se caía con NullPointerException y tapaba el error de verdad)
            if (uri != null) { uri = null; if (started) { started = false; transferEnded() } }
        }
    }
}
