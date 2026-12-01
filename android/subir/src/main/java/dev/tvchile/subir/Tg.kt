package dev.tvchile.subir

import android.content.Context
import android.os.Build
import android.util.Log
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.AuthorizationState
import dev.g000sha256.tdl.dto.AuthorizationStateClosed
import dev.g000sha256.tdl.dto.AuthorizationStateReady
import dev.g000sha256.tdl.dto.AuthorizationStateWaitOtherDeviceConfirmation
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPassword
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPhoneNumber
import dev.g000sha256.tdl.dto.AuthorizationStateWaitTdlibParameters
import dev.g000sha256.tdl.dto.ChatListMain
import dev.g000sha256.tdl.dto.ChatMemberStatusAdministrator
import dev.g000sha256.tdl.dto.ChatMemberStatusCreator
import dev.g000sha256.tdl.dto.ChatTypeSupergroup
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Telegram con TDLib (la librería oficial). Entra SOLO, igual que la app de TV: pide un inicio por QR (sin mostrarlo)
 * y la API lo aprueba con su propia sesión (POST /v1/telegram approve). Esta app queda con su propia sesión (filesDir/tdlib).
 */
object Tg {
    private const val TAG = "Subir"

    @Volatile private var client: TdlClient? = null
    @Volatile var ready = false; private set
    @Volatile var lastError: String? = null; private set
    @Volatile private var password: String? = null
    @Volatile private var approvedLink: String? = null
    private lateinit var app: Context
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
        Log.w(TAG, "error interno: ${e.message}"); lastError = e.message ?: e.javaClass.simpleName
    })
    private val handled = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Avance de subida de cada archivo (id de TDLib → bytes subidos). */
    val uploaded = ConcurrentHashMap<Int, Long>()
    /** Mensajes ya enviados: id provisorio → id definitivo de TDLib (o el error). */
    val sent = ConcurrentHashMap<Long, Result<Long>>()

    fun <T> TdlResult<T>.ok(): T = when (this) {
        is TdlResult.Success -> result
        is TdlResult.Failure -> throw Exception(message.ifEmpty { "error $code" })
    }

    @Synchronized
    fun start(ctx: Context): TdlClient {
        client?.let { return it }
        app = ctx.applicationContext
        lastError = null
        val c = TdlClient.create()
        client = c
        scope.launch { runCatching { c.setLogVerbosityLevel(1) } }
        scope.launch { c.authorizationStateUpdates.collect { onState(c, it.authorizationState) } }
        scope.launch { c.fileUpdates.collect { u -> uploaded[u.file.id] = u.file.remote.uploadedSize } }
        scope.launch { c.messageSendSucceededUpdates.collect { u -> sent[u.oldMessageId] = Result.success(u.message.id) } }
        scope.launch { c.messageSendFailedUpdates.collect { u -> sent[u.oldMessageId] = Result.failure(Exception(u.error.message.ifEmpty { "error ${u.error.code}" })) } }
        scope.launch { (c.getAuthorizationState() as? TdlResult.Success)?.let { onState(c, it.result) } }
        return c
    }

    private suspend fun onState(c: TdlClient, s: AuthorizationState) {
        val tag = s.javaClass.simpleName + ((s as? AuthorizationStateWaitOtherDeviceConfirmation)?.link ?: "")
        if (!handled.add(tag)) return
        try {
            when (s) {
                is AuthorizationStateWaitTdlibParameters -> {
                    Cfg.ensure(app)
                    val cfg = Cfg.post("/v1/telegram", JSONObject().put("action", "app"))
                    password = cfg.optString("password").ifEmpty { null }
                    val dir = File(app.filesDir, "tdlib").apply { mkdirs() }
                    val files = File(app.filesDir, "tdfiles").apply { mkdirs() }
                    c.setTdlibParameters(false, dir.absolutePath, files.absolutePath, ByteArray(0),
                        true, true, false, false, cfg.getInt("apiId"), cfg.getString("apiHash"),
                        "es", "${Build.MANUFACTURER} ${Build.MODEL}".trim(), "Android ${Build.VERSION.RELEASE}", "Subir " + BuildConfig.VERSION_NAME).ok()
                }
                is AuthorizationStateWaitPhoneNumber -> c.requestQrCodeAuthentication(LongArray(0)).ok()
                is AuthorizationStateWaitOtherDeviceConfirmation -> {
                    if (approvedLink == s.link) return
                    approvedLink = s.link
                    Cfg.post("/v1/telegram", JSONObject().put("action", "approve").put("token", s.link))
                }
                is AuthorizationStateWaitPassword -> {
                    val pw = password ?: throw Exception("la cuenta tiene verificación en dos pasos: conéctala de nuevo en /telegram")
                    c.checkAuthenticationPassword(pw).ok()
                }
                is AuthorizationStateReady -> { ready = true; lastError = null }
                is AuthorizationStateClosed -> { ready = false; synchronized(this) { if (client === c) client = null }; handled.clear() }
                else -> fail(c, "Telegram pide un paso que la app no sabe hacer (${s.javaClass.simpleName})")
            }
        } catch (e: Throwable) {
            fail(c, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fail(c: TdlClient, why: String) {
        Log.w(TAG, "no se pudo entrar: $why")
        lastError = why
        ready = false
        scope.launch { runCatching { c.close() } }
        synchronized(this) { if (client === c) client = null }
        handled.clear()
        approvedLink = null
    }

    /** Espera a estar dentro de Telegram (la 1.ª vez entra solo). */
    suspend fun awaitReady(ctx: Context, timeoutMs: Long = 60_000): TdlClient {
        val c = start(ctx)
        val until = System.currentTimeMillis() + timeoutMs
        while (!ready) {
            lastError?.let { throw Exception(it) }
            if (client !== c) throw Exception("Telegram se cerró")
            if (System.currentTimeMillis() > until) throw Exception("Telegram tardó demasiado en conectar")
            delay(250)
        }
        return c
    }

    class Channel(val chatId: Long, val supergroupId: Long, val title: String)

    /** Canales donde esta cuenta puede publicar (es dueña o administradora con permiso de publicar). */
    suspend fun channels(ctx: Context): List<Channel> {
        val c = awaitReady(ctx)
        runCatching { c.loadChats(ChatListMain(), 200) }
        val ids = c.getChats(ChatListMain(), 200).ok().chatIds
        val out = ArrayList<Channel>()
        for (id in ids) {
            val chat = (c.getChat(id) as? TdlResult.Success)?.result ?: continue
            val t = chat.type as? ChatTypeSupergroup ?: continue
            if (!t.isChannel) continue
            val sg = (c.getSupergroup(t.supergroupId) as? TdlResult.Success)?.result ?: continue
            val canPost = when (val st = sg.status) {
                is ChatMemberStatusCreator -> true
                is ChatMemberStatusAdministrator -> st.rights.canPostMessages
                else -> false
            }
            if (canPost) out.add(Channel(id, t.supergroupId, chat.title))
        }
        return out
    }
}
