package dev.tvchile.app

import android.content.Context
import android.util.Log
import org.chromium.net.CronetEngine
import org.chromium.net.ExperimentalCronetEngine
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// GnulaHD con el motor de Chrome (1.9.198, 18-11). El proveedor de internet del usuario bloquea gnulahd.nu: cambia su
// dirección en el DNS y además corta la conexión al leer el nombre del sitio. Con el DNS privado del celular, Chrome sí
// abre GnulaHD (prueba del usuario 18-11): Chrome esconde el nombre (ECH) y usa HTTP/3. Aquí se usa ese mismo motor,
// Cronet, el que traen los servicios de Google del equipo (0 MB más en la app), SOLO para las direcciones de GnulaHD:
//   «ech»: DNS propio de Cronet con los registros HTTPS (trae la llave de ECH) + HTTP/3, como Chrome;
//   «map»: la dirección sacada por DNS cifrado (Net.kt) + HTTP/3 (por si el DNS del equipo sigue cambiado).
// Se prueba una vez cuál anda (pedido corto al buscador de GnulaHD), se recuerda 1 día y el resultado va al registro
// de la API (/v1/diag). Si ninguna anda o el equipo no tiene Cronet, todo sigue como antes (OkHttp). 0 peticiones a la API
// (salvo 1 aviso al registro por prueba).
object GnulaNet {
    private const val TAG = "GnulaNet"
    private const val MODE_MS = 24 * 3600_000L
    private var app: Context? = null
    private val engines = java.util.concurrent.ConcurrentHashMap<String, CronetEngine>()
    @Volatile private var mode: String? = null
    @Volatile private var warmed = false

    // 1.9.234 (pedido del usuario: «se pega al iniciar»): al abrir la app ya NO se arman los motores de Cronet (eran dos,
    // con sus hilos y su memoria, 4 s después de abrir: justo cuando arranca el canal en vivo, aunque no se usara GnulaHD).
    // Ahora solo se guarda el contexto; la prueba de cuál anda se hace al entrar al Catálogo o a la Búsqueda (warm) y el
    // motor se arma recién al primer pedido a GnulaHD, y solo el que se va a usar (con «okhttp» recordado, ninguno)
    fun init(ctx: Context) { app = ctx.applicationContext }

    /** Catálogo o Búsqueda abiertos: de fondo se deja listo cómo llegar a GnulaHD (una vez por apertura de la app). */
    fun warm() {
        if (warmed || android.os.Build.FINGERPRINT == "robolectric") return
        warmed = true
        BgThread({ runCatching { Thread.sleep(2500); pick()?.let { m -> if (m != "okhttp") app?.let { build(it, m) } } } }, "gnula-red").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    fun applies(url: String): Boolean = runCatching { URL(url).host.lowercase().let { it == "gnulahd.nu" || it.endsWith(".gnulahd.nu") } }.getOrDefault(false)

    /**
     * Hace un pedido a GnulaHD ([use] lo arma y lee la respuesta) por la forma que anda en esta red. 27-12 (el usuario con
     * foto: «Harry Potter» 1x1, que solo tenía GnulaHD, no se pudo reproducir): el proveedor corta a ratos la forma
     * recordada (net::ERR_ECH_FALLBACK_CERTIFICATE_INVALID) y la app se rendía aunque la otra forma anduviera. Ahora, si la
     * conexión falla, se prueba con las demás en el momento y la que anduvo queda recordada.
     */
    fun <T> run(url: String, use: (HttpURLConnection) -> T): T {
        val first = pick() ?: "okhttp"
        try { return use(opener(url, first) ?: plain(url)) } catch (e: java.io.IOException) {
            for (m in MODES) {
                if (m == first) continue
                val c = opener(url, m) ?: continue // sin Cronet en este equipo
                val r = try { use(c) } catch (x: java.io.IOException) { Log.w(TAG, "GnulaHD por $m tampoco: ${x.message}"); continue }
                mode = m
                app?.let { ctx ->
                    ctx.getSharedPreferences("net", Context.MODE_PRIVATE).edit().putString("gnulaMode", m).putLong("gnulaModeAt", System.currentTimeMillis()).apply()
                    dev.tvchile.app.tv.LiveSearch.diagPublic(ctx, "gnula-red", "cambió de $first a $m · ${e.message?.take(80)}")
                }
                return r
            }
            throw e
        }
    }
    private val MODES = listOf("ech", "map", "okhttp")
    private fun plain(url: String) = URL(url).openConnection() as HttpURLConnection
    /** Abre la conexión por esa forma; null si este equipo no la tiene (las pruebas lo cambian). */
    @Volatile internal var opener: (String, String) -> HttpURLConnection? = { url, m ->
        if (m == "okhttp") plain(url) else app?.let { build(it, m) }?.openConnection(URL(url)) as HttpURLConnection?
    }

    @Synchronized private fun pick(): String? {
        mode?.let { return it }
        val ctx = app ?: return "okhttp".also { mode = it }
        if (android.os.Build.FINGERPRINT == "robolectric") return "okhttp".also { mode = it }
        val prefs = ctx.getSharedPreferences("net", Context.MODE_PRIVATE)
        val saved = prefs.getString("gnulaMode", null)
        if (saved != null && System.currentTimeMillis() - prefs.getLong("gnulaModeAt", 0) < MODE_MS) return saved.also { mode = it }
        build(ctx, "ech"); build(ctx, "map") // la prueba necesita los dos
        val probe = (dev.tvchile.app.tv.LiveSearch.gnulaBase(ctx)) + "/wp-json/gnrd/v1/search?q=a"
        val log = StringBuilder()
        var chosen = "okhttp"
        for (m in listOf("ech", "map", "okhttp")) {
            val t0 = System.currentTimeMillis()
            val ok = runCatching {
                val c = engines[m]?.openConnection(URL(probe)) as HttpURLConnection? ?: (URL(probe).openConnection() as HttpURLConnection)
                c.connectTimeout = 7000; c.readTimeout = 7000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                val code = c.responseCode
                val body = c.inputStream.bufferedReader().use { it.readText() }
                code == 200 && body.contains("\"results\"")
            }.getOrElse { e -> log.append("$m: ${e.javaClass.simpleName} ${e.message?.take(60)}; "); false }
            if (ok) { chosen = m; log.append("$m: OK en ${System.currentTimeMillis() - t0} ms; "); break }
            if (engines[m] == null && m != "okhttp") log.append("$m: sin Cronet; ")
        }
        prefs.edit().putString("gnulaMode", chosen).putLong("gnulaModeAt", System.currentTimeMillis()).apply()
        dev.tvchile.app.tv.LiveSearch.diagPublic(ctx, "gnula-red", "elegido $chosen · $log")
        Log.i(TAG, "GnulaHD por $chosen ($log)")
        return chosen.also { mode = it }
    }

    // Arma (una vez) solo el motor pedido: «ech» o «map». null si el equipo no tiene Cronet
    private val tried = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var provider = false
    @Synchronized private fun build(ctx: Context, which: String): CronetEngine? {
        engines[which]?.let { return it }
        if (!tried.add(which)) return null
        if (!provider) { provider = true; runCatching { com.google.android.gms.net.CronetProviderInstaller.installProvider(ctx).let { com.google.android.gms.tasks.Tasks.await(it, 10, java.util.concurrent.TimeUnit.SECONDS) } } }
        val out = engines
        val hosts = listOf("ww3.gnulahd.nu", "gnulahd.nu", "www.gnulahd.nu")
        fun engine(opts: JSONObject): CronetEngine {
            val b = ExperimentalCronetEngine.Builder(ctx)
            b.setExperimentalOptions(opts.toString())
            b.enableQuic(true); b.enableHttp2(true); b.enableBrotli(true)
            hosts.forEach { b.addQuicHint(it, 443, 443) }
            return b.build()
        }
        if (which == "ech") runCatching {
            val opts = JSONObject().put("AsyncDNS", JSONObject().put("enable", true))
                .put("UseDnsHttpsSvcb", JSONObject().put("enable", true))
            out["ech"] = engine(opts)
        }.onFailure { Log.w(TAG, "sin Cronet (ech): ${it.message}") }
        if (which == "map") runCatching {
            val rules = hosts.mapNotNull { h -> runCatching { Net.dns.lookup(h).firstOrNull()?.hostAddress }.getOrNull()?.let { "MAP $h $it" } }.joinToString(", ")
            if (rules.isNotEmpty()) {
                val opts = JSONObject().put("HostResolverRules", JSONObject().put("host_resolver_rules", rules))
                out["map"] = engine(opts)
            }
        }.onFailure { Log.w(TAG, "sin Cronet (map): ${it.message}") }
        if (out[which] == null && which == "map") tried.remove(which) // sin la dirección (DNS caído un momento): se puede volver a probar
        return out[which]
    }
}
