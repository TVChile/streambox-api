package dev.tvchile.app.tv

import android.content.Context

// Logos de los canales desde la copia en Cloudflare Pages (1.9.176, pedido del usuario 17-11: «que en lugar de depender
// de un servidor tercero, Cloudflare lo guarde y entregue lo más rápido posible»). Cada vuelta de la guía en GitHub
// copia los logos por dirección de /tv a https://tvchile.pages.dev/epg/logo/<huella>.webp (epg/mirror.js); la huella
// es el SHA-1 de la dirección original (16 letras), así que la app arma la dirección de la copia sin pedir nada.
// Si la copia aún no existe (canal recién agregado) o falla, se usa la original y esa copia no se vuelve a probar en
// 12 h (así no se pierde un pedido cada vez). Los logos subidos en /tv (ya en Cloudflare) no cambian.
// Consumo: 0 Worker/D1; el logo sale de Pages (gratis) en vez del sitio de cada logo.
object LogoMirror {
    private const val BASE = "https://tvchile.pages.dev/epg/logo/"
    private const val RETRY_MS = 12L * 3600 * 1000
    @Volatile private var prefs: android.content.SharedPreferences? = null
    private val missing = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // Logos que vienen DENTRO de la APK (22-11, scripts/logos-apk.mjs: assets/logos/l/<huella>): la primera vez, recién
    // instalada la app, salen del equipo sin bajar nada. Un logo cambiado en /tv tiene otra dirección (otra huella) y se
    // baja como siempre. La lista de los que vienen se lee una vez al abrir (los nombres, sin abrir ninguno)
    // 1.9.287: la lista de logos que vienen dentro de la APK se lee de fondo al abrir (antes en el hilo de la pantalla);
    // si se pide antes de que esté (raro), se lee ahí mismo
    @Volatile private var bundled: Set<String>? = null
    private val warming = java.util.concurrent.atomic.AtomicBoolean(false)
    @androidx.annotation.VisibleForTesting internal var readOnMain = false
    @Volatile private var assets: android.content.res.AssetManager? = null
    private fun bundledSet(): Set<String> = bundled ?: synchronized(this) {
        bundled ?: (runCatching { assets?.list("logos/l")?.toHashSet() }.getOrNull() ?: emptySet<String>()).also { if (assets != null) bundled = it }
    }

    /** El logo de adentro de la APK para esta dirección (para Glide), o null si no viene. */
    fun asset(url: String): String? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        // 26-12 (reporte «traba» de un Xiaomi TV: 20 s con la pantalla quieta al abrir, leyendo esta lista con el disco
        // ocupado): el hilo de la pantalla nunca la espera; si aún no está, ese logo sale de la copia como cualquier otro
        val set = bundled ?: if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() && !readOnMain) {
            if (warming.compareAndSet(false, true)) dev.tvchile.app.BgThread { bundledSet() }.start()
            return null
        } else bundledSet()
        val h = hash(url)
        return if (h in set) "file:///android_asset/logos/l/$h" else null
    }

    /** Lo que se usa para este logo (para las marcas de «ya guardado»): el de adentro, la copia o la original. */
    fun model(url: String): String = asset(url) ?: of(url) ?: url

    /** Lo llama App.onCreate: solo deja a mano los archivos de la APK (instantáneo); lo demás, [init] desde el arranque de fondo. */
    fun attach(c: Context) { if (assets == null) assets = c.applicationContext.assets }
    /** La lista de logos de adentro de la APK, leída ya (lo llama el arranque de fondo, Boot). */
    fun warmBundled() { bundledSet() }

    fun init(c: Context) {
        attach(c)
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("logomirror", Context.MODE_PRIVATE)
        // 1.9.234: hasta la 1.9.233 un corte de red al abrir anotaba copias que SÍ existen (revisadas: están las 83);
        // se olvida lo anotado una vez, así todos los logos vuelven a salir de la copia ya guardada en el equipo
        if (p.getInt("_v", 0) < 1) p.edit().clear().putInt("_v", 1).apply()
        val now = System.currentTimeMillis()
        for ((k, v) in p.all) if (!k.startsWith("_")) (v as? Long)?.takeIf { now - it < RETRY_MS }?.let { missing[k] = it }
        prefs = p
    }

    private val hashes = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun hash(url: String): String = hashes.getOrPut(url) { sha1Hex(url).take(16) }

    /** Dirección de la copia en Pages, o null si no corresponde (logo subido, sin http) o si falló hace poco. */
    fun of(url: String): String? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        if (url.contains("/v1/live/") || url.startsWith("https://tvchile.pages.dev/")) return null
        val h = hash(url)
        val at = missing[h]
        if (at != null && System.currentTimeMillis() - at < RETRY_MS) return null
        return "$BASE$h.webp"
    }

    /** La copia no cargó: se usa la original por 12 h. */
    fun failed(url: String) {
        val h = hash(url); val now = System.currentTimeMillis()
        missing[h] = now
        prefs?.edit()?.putLong(h, now)?.apply()
    }
}
