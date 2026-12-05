package dev.tvchile.app.tv

import android.content.Context

// Proxies de respaldo para canales geo-bloqueados (05-12, pedido del usuario: «arma un sistema de proxies de respaldo»).
// Algunos canales (DGO en dish.akamaized.net) están bloqueados por región: solo se ven a través de un proxy (un Worker
// ajeno que reenvía el video). Para NO depender de un solo proxy, la app guarda una LISTA y, usando el sistema de
// respaldos que ya existe (Channel.variants() + LiveFallback), prueba el 1.º y, si falla antes de verse, sigue con el
// siguiente; el que funcionó se recuerda 3 h. La lista vive en Cloudflare Pages (tvchile.pages.dev/proxies.json), así se
// puede cambiar o agregar proxies SIN reimportar los canales ni sacar una APK nueva.
//
// Un canal se guarda en /tv con su URL REAL (https://dish.akamaized.net/...); la app le antepone el proxy al reproducir.
// También entiende un canal ya guardado con un proxy pegado delante (…workers.dev/https://dish…): le saca ese proxy y le
// pone los de la lista, así los que ya se importaron con el proxy adentro también cambian solos.
//
// Consumo: 0 Worker/D1; 1 lectura chica de proxies.json a Pages como mucho cada 12 h por equipo (guardada en el equipo).
// En las pruebas no sale a internet (usa la lista por defecto / la guardada).
object LiveProxy {
    private const val REFRESH_MS = 12L * 3600 * 1000
    private val PROXY_RE = Regex("^https?://[^/]+/(https?://.+)$")

    // Por defecto (si Pages no responde todavía): el proxy que funciona hoy y los hosts geo-bloqueados a proxificar.
    @Volatile var proxies: List<String> = listOf("https://broad-pond-27fe.kartinadaren.workers.dev/")
        private set
    @Volatile var hosts: List<String> = listOf("dish.akamaized.net")
        private set
    private var prefs: android.content.SharedPreferences? = null

    fun init(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("liveproxy", Context.MODE_PRIVATE)
        prefs = p
        load(p.getString("json", null)) // lo guardado, al instante
        if (System.currentTimeMillis() - p.getLong("at", 0) > REFRESH_MS)
            Thread({ refresh(p) }, "liveproxy").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    private fun refresh(p: android.content.SharedPreferences) {
        runCatching {
            val txt = kotlinx.coroutines.runBlocking { Api.getRaw(Api.webUrl().trimEnd('/') + "/proxies.json") }
            if (load(txt)) p.edit().putString("json", txt).putLong("at", System.currentTimeMillis()).apply()
        }
    }

    // Carga una lista desde el JSON de Pages/guardado. Devuelve true si traía al menos un proxy válido.
    internal fun load(txt: String?): Boolean = runCatching {
        val o = org.json.JSONObject(txt ?: return false)
        val px = o.optJSONArray("proxies") ?: return false
        val list = (0 until px.length()).mapNotNull { px.optString(it).trim().takeIf { s -> s.startsWith("http") } }
        if (list.isEmpty()) return false
        proxies = list
        o.optJSONArray("hosts")?.let { h ->
            (0 until h.length()).mapNotNull { h.optString(it).trim().takeIf(String::isNotEmpty) }
                .takeIf { it.isNotEmpty() }?.let { hosts = it }
        }
        true
    }.getOrDefault(false)

    // La URL real, sin un proxy pegado delante (…/https://dish… → https://dish…). Si no tiene, la misma.
    fun strip(url: String): String = PROXY_RE.find(url)?.groupValues?.get(1) ?: url

    // ¿Esta URL real hay que pasarla por proxy? (host geo-bloqueado)
    fun needs(real: String): Boolean = hosts.any { it.isNotEmpty() && real.contains(it, ignoreCase = true) }

    // Variantes de una URL: una por proxy si hace falta; si no, la misma tal cual (lista de 1).
    fun expand(url: String): List<String> {
        val real = strip(url)
        if (!needs(real)) return listOf(url)
        return proxies.map { it.trimEnd('/') + "/" + real }
    }
}
