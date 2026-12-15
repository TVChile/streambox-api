package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/**
 * 15-12 (pedido del usuario: «más control de los equipos en el panel familia, como una red social: conectado /
 * desconectado (última conexión), pedirle que actualice la app desde el panel y saber su historial de canales y
 * películas/series»; y «saber qué equipos están conectados a qué familia y a qué perfil»).
 *
 * Mientras la app está a la vista, cada 5 min (y 30 s después de empezar a ver otra cosa) manda a la API
 * (`POST /v1/fam` `presence`) que está conectada, con qué perfil y qué se ve; al dejar la app avisa que se desconectó.
 * Lo que se vio 1 minuto o más (un canal, una película, un capítulo) va al historial del equipo. La respuesta puede
 * traer un pedido del panel («update»): se ofrece instalar la versión nueva (nunca sobre una película: al salir de ella).
 *
 * Qué se ve lo dice la pantalla que esté abierta (`Watching`): el reproductor, En vivo de la TV y del celular. Se mira
 * cada 15 s en el hilo de la pantalla (leer el reproductor no cuesta nada).
 *
 * Consumo (REGLA 1): con la app abierta, 1 petición cada 5 min (+1 al cambiar lo que se ve, juntado 30 s; +1 al cerrar);
 * la API escribe como mucho ~6 veces por hora por equipo. Con la app cerrada, nada.
 */
object Presence {
    /** Lo que se está viendo: t «v» película/serie o «l» canal; k clave (movie:tt…, series:tt…, canal:<id>). */
    data class Item(val t: String, val k: String, val n: String, val ep: String = "")

    /** Una pantalla que muestra un video dice qué es (null = nada en este momento: pausa larga, cargando, menú). */
    interface Watching { fun watching(): Item? }

    private const val PREFS = "presence"
    private const val PING_MS = 5 * 60_000L
    private const val SAMPLE_MS = 15_000L
    private const val CHANGE_MS = 30_000L
    private const val MIN_LOG_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context
    private var screen: WeakReference<Activity>? = null
    private var foreground = false

    // Lo que se ve ahora, desde cuándo (reloj de pared y de la app) y cuánto rato contado
    private var cur: Item? = null
    private var curAt = 0L
    private var curMs = 0L
    private var lastSample = 0L
    private var sentKey: String? = null

    fun init(ctx: Context) { app = ctx.applicationContext }

    /** La pantalla que está a la vista (o en la ventanita) y puede estar mostrando algo. */
    fun screenStarted(a: Activity) { if (a is Watching) screen = WeakReference(a) }
    fun screenStopped(a: Activity) {
        if (screen?.get() === a) { sample(); screen = null; sample() }
    }

    /** La app pasó a estar a la vista. */
    fun appStarted() {
        if (!::app.isInitialized || foreground) return
        foreground = true
        lastSample = SystemClock.elapsedRealtime()
        main.removeCallbacks(tick); main.postDelayed(tick, SAMPLE_MS)
        main.removeCallbacks(ping); main.postDelayed(ping, 3_000) // al abrir: «conectado» (después de hello)
    }

    /** La app quedó atrás (ninguna pantalla a la vista): lo visto va al historial y se avisa «desconectado». */
    fun appStopped() {
        if (!foreground) return
        sample(); close()
        foreground = false
        main.removeCallbacks(tick); main.removeCallbacks(ping); main.removeCallbacks(changed)
        send(on = false)
    }

    private val tick = object : Runnable {
        override fun run() { sample(); if (foreground) main.postDelayed(this, SAMPLE_MS) }
    }
    private val ping = object : Runnable {
        override fun run() { if (!foreground) return; sample(); send(on = true); main.removeCallbacks(this); main.postDelayed(this, PING_MS) }
    }
    private val changed = Runnable { if (foreground && sentKey != keyOf(cur)) { send(on = true); main.removeCallbacks(ping); main.postDelayed(ping, PING_MS) } }

    private fun keyOf(i: Item?) = i?.let { "${it.k}|${it.ep}" }

    // Mira qué se ve. Si cambió, lo anterior (si duró 1 min o más) pasa al historial
    private fun sample() {
        val now = SystemClock.elapsedRealtime()
        val w = runCatching { (screen?.get() as? Watching)?.watching() }.getOrNull()
        if (keyOf(w) == keyOf(cur)) { if (cur != null) curMs += now - lastSample }
        else {
            close()
            cur = w; curAt = System.currentTimeMillis(); curMs = 0
            if (foreground) { main.removeCallbacks(changed); main.postDelayed(changed, CHANGE_MS) }
        }
        lastSample = now
    }

    // Cierra lo que se veía: con 1 min o más queda en la lista para mandar (también si se cierra la app sin internet)
    private fun close() {
        val c = cur ?: return
        cur = null
        if (curMs < MIN_LOG_MS || !::app.isInitialized) return
        val o = JSONObject().put("t", c.t).put("k", c.k).put("n", c.n).put("at", curAt).put("m", Math.round(curMs / 60_000.0).coerceAtLeast(1))
        if (c.ep.isNotEmpty()) o.put("ep", c.ep)
        Family.active(app)?.let { o.put("p", it.name) }
        synchronized(this) { val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val q = runCatching { JSONArray(p.getString("done", "[]")) }.getOrDefault(JSONArray())
        q.put(o)
        val keep = JSONArray(); for (i in maxOf(0, q.length() - 60) until q.length()) keep.put(q.get(i))
        p.edit().putString("done", keep.toString()).apply() }
    }

    // Los avisos salen de a uno y en orden (el de «desconectado» nunca se pierde detrás de otro)
    private val lock = kotlinx.coroutines.sync.Mutex()
    private fun send(on: Boolean) {
        if (!::app.isInitialized) return
        val c = cur
        val prof = Family.active(app)
        val w = c?.let {
            JSONObject().put("t", it.t).put("k", it.k).put("n", it.n).put("since", curAt).apply {
                if (it.ep.isNotEmpty()) put("ep", it.ep)
                prof?.let { p -> put("p", p.name) }
            }
        }
        sentKey = keyOf(c)
        scope.launch {
            lock.withLock {
                try {
                    val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val done = synchronized(this@Presence) { runCatching { JSONArray(p.getString("done", "[]")) }.getOrDefault(JSONArray()) }
                    val body = JSONObject().put("action", "presence").put("on", on).put("app", dev.tvchile.app.BuildConfig.VERSION_NAME)
                        .put("w", w ?: JSONObject.NULL).put("done", done)
                    prof?.let { body.put("p", it.name) }
                    val o = post(body) ?: return@withLock
                    // Lo mandado se quita (lo que llegó mientras tanto queda)
                    synchronized(this@Presence) {
                        val nowQ = runCatching { JSONArray(p.getString("done", "[]")) }.getOrDefault(JSONArray())
                        val rest = JSONArray(); for (i in done.length() until nowQ.length()) rest.put(nowQ.get(i))
                        p.edit().putString("done", rest.toString()).apply()
                    }
                    o.optJSONObject("cmd")?.let { cmd -> if (cmd.optString("t") == "update") main.post { dev.tvchile.app.Updater.askedByPanel(app) } }
                } catch (_: Exception) { }
            }
        }
    }

    private val http by lazy { dev.tvchile.app.Net.client.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build() }
    private val JSON_TYPE = okhttp3.MediaType.parse("application/json; charset=utf-8")
    private suspend fun post(body: JSONObject): JSONObject? {
        Api.ensureConfig(app)
        if (Api.base().isEmpty()) return null
        val u = "${Api.base().trimEnd('/')}/v1/fam?key=${java.net.URLEncoder.encode(Api.key(), "UTF-8")}"
        val rq = okhttp3.Request.Builder().url(u).header("X-Dev", Family.devHeader(app)).post(okhttp3.RequestBody.create(JSON_TYPE, body.toString())).build()
        http.newCall(rq).execute().use { r ->
            if (!r.isSuccessful) return null
            return runCatching { JSONObject(r.body()?.string() ?: "") }.getOrNull()
        }
    }

    /** Solo pruebas. */
    internal fun stateForTests(): Pair<Item?, Long> = cur to curMs
}
