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

    class NotFound(msg: String) : Exception(msg)

    /** El video ya ubicado en Telegram (lo que necesita el reproductor). */
    class FileInfo(val chat: Long, val msg: Long, val fileId: Int, val size: Long, val mime: String, val name: String)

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
    @Volatile private var current: Int? = null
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
        scope.launch { runCatching { c.setLogVerbosityLevel(1) } }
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

    /** Ubica el video del mensaje ({ channel, chat, msg } del play). Bloquea: llamar fuera del hilo principal. */
    fun open(ctx: Context, t: JSONObject, apiBase: String, apiKey: String): FileInfo {
        val c = awaitReady(ctx, apiBase, apiKey)
        val channel = t.optString("channel").toLongOrNull() ?: throw NotFound("falta el canal")
        val msg = t.optLong("msg")
        return runBlocking(Dispatchers.IO) {
            withTimeout(20_000) {
                // El canal: TDLib lo arma con su id (la cuenta es miembro). Mensaje: id de Telegram × 2^20 en TDLib
                val chat = c.createSupergroupChat(channel, false).ok().id
                val m = when (val r = c.getMessage(chat, msg shl 20)) {
                    is TdlResult.Success -> r.result
                    is TdlResult.Failure -> throw NotFound("el mensaje $msg ya no está en el canal (${r.message})")
                }
                val content = m.content
                val (file, mime, name) = when (content) {
                    is MessageVideo -> Triple(content.video.video, content.video.mimeType, content.video.fileName)
                    is MessageDocument -> Triple(content.document.document, content.document.mimeType, content.document.fileName)
                    else -> throw NotFound("el mensaje $msg no tiene un video")
                }
                local[file.id] = file.local
                val size = if (file.size > 0) file.size else file.expectedSize
                FileInfo(chat, msg, file.id, size, mime, name)
            }
        }
    }

    /** Pide a Telegram que baje desde [offset] (hasta el final). Si ya bajaba en otro punto, se mueve ahí. */
    private fun download(fileId: Int, offset: Long) {
        val c = client ?: throw Exception("Telegram se cerró")
        current = fileId
        runBlocking(Dispatchers.IO) { c.downloadFile(fileId, 32, offset, 0, false).ok() }.let { local[fileId] = it.local }
    }

    /** Cuántos bytes seguidos hay ya bajados desde [offset]. */
    private fun prefix(fileId: Int, offset: Long): Long {
        val c = client ?: throw Exception("Telegram se cerró")
        return runBlocking(Dispatchers.IO) { c.getFileDownloadedPrefixSize(fileId, offset).ok().size }
    }

    /** Al salir del reproductor (o pasar a otra fuente): se corta la bajada y se borra lo bajado. */
    fun release() {
        val id = current ?: return
        current = null
        val c = client ?: return
        scope.launch {
            runCatching { c.cancelDownloadFile(id, false) }
            runCatching { c.deleteFile(id) }
            local.remove(id)
        }
    }

    /** Lector para ExoPlayer: lee del archivo que TDLib va bajando; si el trozo aún no está, lo espera. */
    class DataSource(private val f: FileInfo) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var pos = 0L
        private var remaining = 0L
        private var raf: RandomAccessFile? = null
        private var rafPath: String? = null
        private var avail = 0L // bytes seguidos ya bajados desde pos (de la última consulta)

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            pos = dataSpec.position
            if (f.size > 0 && pos > f.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else f.size - pos
            avail = 0
            try { download(f.fileId, pos) } catch (e: Exception) { throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
            transferStarted(dataSpec)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            if (avail <= 0) waitData()
            val n = min(min(length.toLong(), remaining), avail).toInt()
            val file = fileAt() ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
            file.seek(pos)
            val got = file.read(buffer, offset, n)
            if (got <= 0) { avail = 0; return 0 }
            pos += got; remaining -= got; avail -= got
            bytesTransferred(got)
            return got
        }

        // Espera hasta que haya algo bajado justo en pos (TDLib avisa cada avance de la bajada)
        private fun waitData() {
            val until = System.currentTimeMillis() + DATA_WAIT_MS
            var asked = System.currentTimeMillis()
            while (true) {
                avail = try { prefix(f.fileId, pos) } catch (e: Exception) { throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
                if (avail > 0) return
                val now = System.currentTimeMillis()
                if (now > until) throw DataSourceException(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
                // Si TDLib dejó de bajar (o baja otro punto), se le vuelve a pedir este
                val l = local[f.fileId]
                if (now - asked > 3000 && (l == null || !l.isDownloadingActive || l.downloadOffset > pos)) {
                    runCatching { download(f.fileId, pos) }
                    asked = now
                }
                synchronized(lock) { lock.wait(150) }
            }
        }

        private fun fileAt(): RandomAccessFile? {
            val path = local[f.fileId]?.path?.takeIf { it.isNotEmpty() } ?: return null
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
