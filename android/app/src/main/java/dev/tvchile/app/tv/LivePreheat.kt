package dev.tvchile.app.tv

import android.content.Context
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

// Precarga liviana del zapping (1.9.183, pedido del usuario 17-11: «la precarga optimizarla al máximo, que use cosas
// más lite pero que hagan la pega»). Desde la 1.9.185 ENCENDIDA de fábrica (pedido del usuario); la alternativa es la reserva (un 2.º reproductor que deja el canal siguiente preparado). Con la precarga liviana no hay
// 2.º reproductor: hilos de prioridad baja mantienen «calientes» los canales que probablemente se abran (DNS, conexión
// segura abierta y sus listas al día, cada 20 s); al cambiar, el reproductor principal lo abre con todo eso listo.
// Solo canales normales (m3u8 sin DRM); Mega y page: siguen con su precarga de siempre. 0 peticiones a la API.
//
// 1.9.349 (04-12, el usuario: «hay canales que abren lentos»): los reportes mostraron 37 de 47 aperturas SIN precarga
// (con precarga: 0,7–1,3 s; sin ella hasta 9 s), porque solo se calentaba UN canal: el siguiente en la dirección en que
// se venía cambiando. Ahora se calientan varios a la vez (los dos vecinos y el que se está marcando con números) y la
// lista principal que se bajó se le entrega al reproductor al instante (LiveMaster.fresh): ya no la vuelve a pedir.
object LivePreheat {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
    // 1.9.185: encendida de fábrica (pedido del usuario 17-11) y fuera del modo prueba (Configuración → Imagen y reproductor)
    fun on(ctx: Context) = prefs(ctx).getBoolean("lightPreload", true)
    fun set(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("lightPreload", v).apply() }

    /**
     * Un canal a calentar: dirección del video, agente y cabeceras. Con [link] (canales mega: y page:, 02-01-2027) la dirección
     * del video se pregunta en cada vuelta (el permiso se renueva solo; null = todavía no está) y queda listo su comienzo
     * (LiveHead); [seg]: también el comienzo del trozo, durante el primer minuto.
     */
    class Spec(val url: String, val ua: String, val headers: Map<String, String>, val link: (() -> String?)? = null, val seg: Boolean = false)

    private const val MAX = 3 // como mucho 3 canales calientes a la vez (vecinos + el marcado con números)
    private val targets = ConcurrentHashMap<String, Spec>()

    // 25-12 (el usuario: «marca Canales temporalmente sin señal siendo que se estaba reproduciendo bien»): CAUSA de la
    // memoria llena en En vivo. Los Simpson, Futurama y El Chavo del 8 no tienen lista: su dirección ES el video (.flv), que
    // no termina nunca. Al ser vecinos del canal que suena, aquí se leía «la lista» entera: el video se bajaba a la memoria
    // sin parar (~8–15 MB por minuto), también después de cambiar de canal o abrir una película (la lectura no miraba si ya
    // no hacía falta), hasta llenar la memoria: el canal que se veía bien fallaba («señal caída») o la app se cerraba.
    // Ahora un video directo no se calienta, lo que no empieza como una lista se corta en el momento y una lista se lee
    // como mucho hasta LIST_MAX
    private const val LIST_MAX = 1024 * 1024
    private val VIDEO = Regex("\\.(flv|ts|mp4|m4s|mkv|webm|mp3|aac|ogg)$", RegexOption.IGNORE_CASE)
    /** ¿La dirección es un video directo (no una lista)? */
    fun isVideo(url: String) = VIDEO.containsMatchIn(url.substringBefore('?').substringBefore('#'))
    private class NotList : java.io.IOException("no es una lista")

    /** Mantiene calientes [specs] (los anteriores que no estén aquí dejan de calentarse). */
    fun warm(specs: List<Spec>) {
        val want = specs.distinctBy { it.url }.filter { !isVideo(it.url) }.take(MAX)
        val keep = want.map { it.url }.toSet()
        targets.keys.retainAll(keep)
        for (s in want) put(s)
    }

    /** Agrega [s] a los calientes sin soltar los demás (al marcar un número). */
    fun add(s: Spec) {
        if (isVideo(s.url)) return
        if (!targets.containsKey(s.url) && targets.size >= MAX) targets.keys.firstOrNull()?.let { targets.remove(it) }
        put(s)
    }
    // El que ya está caliente sigue, salvo que ahora haga falta también el comienzo de su trozo
    private fun put(s: Spec) {
        val cur = targets[s.url]
        if (cur != null && (cur.seg || !s.seg)) return
        targets[s.url] = s; start(s)
    }

    /** Compatibilidad: calienta solo [url]. */
    fun warm(url: String, ua: String, headers: Map<String, String>) = warm(listOf(Spec(url, ua, headers)))

    fun stop() { targets.clear() }
    fun isWarm(url: String) = targets.containsKey(url)
    /** 1.9.401: ¿hay algo calentándose en el servidor de [url]? (LiveHosts) */
    fun onHost(url: String?) = targets.keys.any { LiveHosts.sameHost(it, url) }
    /** 1.9.401: deja de calentar lo del servidor de [url] (va a sonar un canal de un servidor de una transmisión a la vez) */
    fun dropHost(url: String?) { targets.keys.removeAll { LiveHosts.sameHost(it, url) } }

    private fun start(s: Spec) {
        dev.tvchile.app.BgThread({ if (s.link != null) headLoop(s) else loop(s) }, "precarga")
            .apply { priority = if (s.seg) Thread.NORM_PRIORITY - 1 else Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    // Canales mega: y page:: lista principal (recordada), lista de la calidad de partida y comienzo de su trozo, cada 20 s
    private fun headLoop(s: Spec) {
        var turns = 0
        while (targets[s.url] === s) {
            val u = runCatching { s.link!!() }.getOrNull()
            if (u != null) { val t = turns++; runCatching { head(u, s, s.seg && t < SEG_TURNS) } }
            // Sin enlace todavía (se está sacando): se mira cada 0,2 s
            for (i in 0 until (if (u == null) 1 else 100)) { if (targets[s.url] !== s) return; Thread.sleep(200) }
        }
    }
    private const val SEG_TURNS = 3 // el trozo, solo el primer minuto (después, las listas)
    private fun head(u: String, s: Spec, seg: Boolean) {
        var first: LiveHead.Got? = null
        val master = LiveMaster.text(u) ?: run {
            val g = fetch(u, s.ua, s.headers); first = g
            String(g.bytes).also { if (it.contains("#EXT-X-STREAM-INF")) LiveMaster.store(u, it, g.final) }
        }
        val get = { x: String, max: Int -> first?.takeIf { x == u && max == 0 } ?: fetch(x, s.ua, s.headers, max) }
        if (!master.contains("#EXT-X-STREAM-INF")) { LiveHead.prepare(u, 3_000_000L, seg, get); return } // sin calidades: la lista es esta
        // Una sola calidad con sesión propia que vence sola (TeleClásica): de eso se encarga LiveWarm
        if (u.contains("mdstrm.com").not() && LiveHead.variants(master).size == 1) { LiveMaster.forget(u); return }
        val abs = LiveMaster.text(u) ?: return
        val v = LiveHead.startVariant(abs, LiveMaster.bps(), LiveMaster.light()) ?: return
        LiveHead.prepare(v.uri, v.bw, seg, get)
    }

    /** Baja [u] por las conexiones de En vivo; con [max] > 0, solo los primeros [max] bytes (un trozo de video). */
    internal fun fetch(u: String, ua: String, headers: Map<String, String>, max: Int = 0): LiveHead.Got {
        val rb = okhttp3.Request.Builder().url(u).header("User-Agent", ua)
        for ((k, v) in headers) rb.header(k, v)
        if (max > 0) rb.header("Range", "bytes=0-${max - 1}").header("Accept-Encoding", "identity")
        val call = quick.newCall(rb.build())
        call.execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code()}")
            val ins = r.body()?.byteStream() ?: throw java.io.IOException("vacío")
            val limit = if (max > 0) max else LIST_MAX
            val out = java.io.ByteArrayOutputStream(if (max > 0) max else 8 * 1024)
            val buf = ByteArray(16 * 1024)
            var ended = false
            while (out.size() < limit) {
                val n = ins.read(buf, 0, minOf(buf.size, limit - out.size()))
                if (n < 0) { ended = true; break }
                out.write(buf, 0, n)
                if (max == 0 && out.size() >= 16 && out.size() == n && !looksList(out.toByteArray())) { call.cancel(); throw NotList() }
            }
            val range = r.header("Content-Range")
            // Solo vale si es de verdad el comienzo (hay cachés que entregan otro pedazo que el pedido)
            if (r.code() == 206 && range?.startsWith("bytes 0-") != true) { call.cancel(); throw java.io.IOException("otro pedazo") }
            val total = when {
                r.code() == 206 -> range?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1L
                ended -> out.size().toLong()
                else -> r.header("Content-Length")?.toLongOrNull() ?: -1L
            }
            if (!ended && (total < 0 || total > out.size()) && r.code() != 206) call.cancel() // entregó el trozo entero: no se baja el resto
            return LiveHead.Got(out.toByteArray(), r.request().url().toString(), total)
        }
    }

    private fun loop(s: Spec) {
        while (targets[s.url] === s) {
            val r = runCatching {
                val (master, final) = get(s.url, s.ua, s.headers)
                // Lista principal lista para el reproductor (si es maestra): al abrir este canal no la vuelve a pedir.
                // Solo si el servidor no redirigió (las direcciones de adentro pueden ser relativas a la dirección final)
                if (final == s.url) runCatching { LiveMaster.fresh(s.url, master) }
                // Lista de la mejor calidad (la que elige el reproductor en vivo); si no es lista maestra, ya está
                variant(final, master)?.let { get(it, s.ua, s.headers) }
            }
            if (r.exceptionOrNull() is NotList) { targets.remove(s.url, s); return } // es un video: no se vuelve a pedir
            // Cada 20 s (la conexión sigue abierta y el servidor no la cierra), mirando cada 0,5 s si dejó de hacer falta
            for (i in 0 until 40) { if (targets[s.url] !== s) return; Thread.sleep(500) }
        }
    }

    /** Texto de [u] y la dirección final (tras redirecciones). */
    private fun get(u: String, ua: String, headers: Map<String, String>): Pair<String, String> {
        // 08-12: por las mismas conexiones de En vivo (HTTP/1.1, Net.liveClient) que después usa el reproductor
        val rb = okhttp3.Request.Builder().url(u).header("User-Agent", ua)
        for ((k, v) in headers) rb.header(k, v)
        val call = quick.newCall(rb.build())
        call.execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code()}")
            val ins = r.body()?.byteStream() ?: return "" to u
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            var known = false
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                // Una lista es texto: empieza con «#EXTM3U» (HLS) o «<» (DASH). Lo demás es video: se corta la conexión
                if (!known && out.size() >= 16) { if (!looksList(out.toByteArray())) { call.cancel(); throw NotList() }; known = true }
                if (out.size() > LIST_MAX) { call.cancel(); throw NotList() }
            }
            return String(out.toByteArray(), Charsets.UTF_8) to r.request().url().toString()
        }
    }
    private fun looksList(b: ByteArray): Boolean {
        val t = String(b, 0, minOf(b.size, 64), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        return t.startsWith("#") || t.startsWith("<")
    }
    private val quick by lazy {
        dev.tvchile.app.Net.liveClient.newBuilder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /** La variante de más BANDWIDTH de una lista maestra, como dirección completa (o null si no es maestra). */
    fun variant(base: String, master: String): String? {
        if (!master.contains("#EXT-X-STREAM-INF")) return null
        var best: String? = null; var bw = -1L
        val lines = master.lines()
        for (i in lines.indices) {
            val l = lines[i]
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val b = BANDWIDTH.find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue
            if (b > bw) { bw = b; best = uri }
        }
        return best?.let { URL(URL(base), it).toString() }
    }
    private val BANDWIDTH = Regex("BANDWIDTH=(\\d+)")
}
