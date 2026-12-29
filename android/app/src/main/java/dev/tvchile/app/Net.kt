package dev.tvchile.app

import android.content.Context
import android.util.Log
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.OkUrlFactory
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

// Sitios bloqueados por el proveedor de internet (1.9.196). Descubierto el 17-11 con los avisos de la app: en la casa
// del usuario «ww3.gnulahd.nu» respondía con el certificado de www.mundopacifico.cl (el proveedor cambia la dirección de
// los sitios bloqueados en su DNS): GnulaHD nunca funcionaba ahí, ni al buscar ni al reproducir. Arreglo: todas las
// conexiones de la app pasan por OkHttp (OkUrlFactory: también ExoPlayer y Glide, sin tocar cada pedido) con un DNS
// que, para los sitios bloqueados, pregunta la dirección CIFRADA a Cloudflare / Google (DNS sobre HTTPS: el proveedor
// no la puede cambiar). Los demás siguen con el DNS de siempre (así los canales y CDN eligen el servidor más cercano).
// Un sitio pasa a «bloqueado» solo: si su certificado no corresponde, no se encuentra o la conexión segura falla, se
// anota (en el equipo, 7 días) y se reintenta al instante por DNS cifrado. Consumo: 0 API; 1 consulta DNS cifrada por
// sitio bloqueado cada 30 min.
object Net {
    private const val TAG = "Net"
    private const val BLOCK_MS = 365L * 24 * 3600_000L // 1.9.271: un sitio bloqueado por el proveedor sigue yendo por DNS cifrado (antes 7 días)
    private const val CACHE_MS = 30 * 60_000L
    // Ya se sabe que están bloqueados en Chile (sitios de películas): se van directo por DNS cifrado
    private val SEED = listOf("gnulahd.nu")
    private val blocked = ConcurrentHashMap<String, Long>()
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    private var prefs: android.content.SharedPreferences? = null
    @Volatile var installed = false

    // 1.9.287 (optimización extrema): sale del cliente de la app (comparte su conexión segura ya armada) y recién cuando
    // hace falta una consulta cifrada. Antes se armaba al abrir la app con su PROPIA conexión segura (leer los
    // certificados del sistema: decenas de ms en una TV box), aunque casi nunca se use
    private val bootstrap by lazy {
        client.newBuilder().dns(Dns.SYSTEM).apply { interceptors().clear() }
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    }
    private fun doh(url: String, vararg ips: String) = DnsOverHttps.Builder().client(bootstrap).url(HttpUrl.get(url))
        .bootstrapDnsHosts(ips.map { InetAddress.getByName(it) }).includeIPv6(false).build()
    private val cloudflare by lazy { doh("https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1") }
    private val google by lazy { doh("https://dns.google/dns-query", "8.8.8.8", "8.8.4.4") }

    fun isBlocked(host: String): Boolean {
        val h = host.lowercase()
        if (SEED.any { h == it || h.endsWith(".$it") }) return true
        val at = blocked[h] ?: return false
        return System.currentTimeMillis() - at < BLOCK_MS
    }

    /**
     * 20-12 (ventana escondida de Filemoon, WebTunnel): ¿el proveedor bloquea este sitio? Además de lo ya anotado, mira
     * el DNS del equipo (servidor de bloqueo aprendido o dirección vacía: `dns` lo anota). Toca la red: nunca en la pantalla.
     */
    fun blockedNow(host: String): Boolean {
        if (isIp(host)) return false
        if (isBlocked(host)) return true
        runCatching { dns.lookup(host) }
        return isBlocked(host)
    }

    /** El navegador del equipo vio en este sitio el certificado de otro (el servidor de bloqueo del proveedor). */
    fun noteBlocked(host: String) { if (!isIp(host)) markBlocked(host) }

    private fun markBlocked(host: String) {
        val h = host.lowercase()
        if (isBlocked(h)) return
        blocked[h] = System.currentTimeMillis()
        Log.i(TAG, "bloqueado por el proveedor: $h (se usa DNS cifrado)")
        prefs?.edit()?.putString("blocked", blocked.entries.joinToString(",") { "${it.key}|${it.value}" })?.apply()
    }

    /** DNS: el de siempre, salvo los sitios bloqueados (DNS cifrado; si eso falla, el de siempre). */
    // 1.9.199: el servidor de bloqueo del proveedor. Todos los sitios bloqueados apuntan ahí en su DNS (en la casa del
    // usuario, el de www.mundopacifico.cl). Se aprende con un sitio que se sabe bloqueado (lo que el DNS de siempre
    // da y el cifrado no) y desde ahí CUALQUIER sitio que apunte ahí se trata como bloqueado, también los «http»
    // (sin certificado que delate el cambio: así fallaba el video de DeepFlix en la casa del usuario)
    private val blockIps = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var learned = false

    private fun learnBlockIps() {
        if (learned) return
        learned = true
        runCatching {
            val sys = Dns.SYSTEM.lookup("ww3.gnulahd.nu").mapNotNull { it.hostAddress }.toSet()
            val real = (runCatching { cloudflare.lookup("ww3.gnulahd.nu") }.getOrNull() ?: emptyList()).mapNotNull { it.hostAddress }.toSet()
            if (real.isNotEmpty() && sys.isNotEmpty() && sys.none { it in real }) {
                blockIps.addAll(sys)
                prefs?.edit()?.putString("blockIps", blockIps.joinToString(","))?.apply()
                Log.i(TAG, "servidor de bloqueo del proveedor: $sys")
            }
        }
    }

    /** Dirección que pone un proveedor para bloquear un sitio por DNS (no un servidor de verdad). */
    internal fun sinkhole(host: String, a: InetAddress): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".localhost") || isIp(h)) return false
        return a.isAnyLocalAddress || a.isLoopbackAddress
    }

    private fun secureLookup(host: String): List<InetAddress>? =
        runCatching { cloudflare.lookup(host) }.recoverCatching { google.lookup(host) }.getOrNull()?.takeIf { it.isNotEmpty() }

    val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (!isBlocked(hostname)) {
                val sys = Dns.SYSTEM.lookup(hostname)
                // 14-12 (títulos de NetMirror que «no tenían servidores» en la casa del usuario: «Failed to connect to
                // s22.makhi23.top/[::]:443»): el proveedor bloquea algunos sitios respondiendo una dirección vacía
                // (0.0.0.0 o ::) o la propia del equipo (127.x). Eso nunca es un servidor de verdad: se trata como
                // bloqueado y se usa la dirección del DNS cifrado
                val sink = sys.any { sinkhole(hostname, it) }
                // ¿Apunta al servidor de bloqueo del proveedor? Entonces está bloqueado: se usa la dirección de verdad
                if (!sink && (blockIps.isEmpty() || sys.none { it.hostAddress in blockIps })) return sys
                markBlocked(hostname)
            }
            cache[hostname]?.let { (at, ips) -> if (System.currentTimeMillis() - at < CACHE_MS) return ips }
            val ips = secureLookup(hostname) ?: return Dns.SYSTEM.lookup(hostname)
            cache[hostname] = System.currentTimeMillis() to ips
            return ips
        }
    }

    // Si el sitio parece bloqueado (certificado de otro sitio, no existe, o la conexión segura se corta), se anota y se
    // reintenta una vez por DNS cifrado
    private val unblock = Interceptor { chain ->
        val host = chain.request().url().host()
        try {
            chain.proceed(chain.request()).also { dev.tvchile.app.tv.OfflineBadge.gotResponse() } // hay internet (aviso «Sin internet»)
        } catch (e: IOException) {
            // 1.9.401: un certificado que el equipo no reconoce (CertPathValidatorException, «Trust anchor…») NO es un
            // bloqueo del proveedor (ese muestra el certificado válido de otro sitio): lo dio el filtro de Radware de GTD
            // al rechazar transmisiones de más, y la app mandaba a GTD por DNS cifrado para siempre
            val looksBlocked = (e is SSLPeerUnverifiedException || e is UnknownHostException || e is SSLHandshakeException) && !untrusted(e)
            if (!looksBlocked || isBlocked(host) || isIp(host)) throw e
            // 29-12 (registro de la TV box: un servidor de Claro quedó «bloqueado por el proveedor» para siempre): un nombre
            // que no se encontró puede ser un corte de un momento. Solo es bloqueo si el DNS cifrado lo encuentra y el de
            // siempre sigue sin encontrarlo
            if (e is UnknownHostException) {
                if (secureLookup(host) == null) throw e // sin internet, o el sitio no existe
                if (runCatching { Dns.SYSTEM.lookup(host) }.getOrNull()?.isNotEmpty() == true) return@Interceptor chain.proceed(chain.request())
            }
            markBlocked(host)
            chain.proceed(chain.request())
        }
    }

    // 06-12: el video de Vimeos (videoapi.la, LaMovie, «Vimeos guardado») exige la cabecera X-XVS-Playback en cada pedido
    // de su lista y sus trozos (Videoapi.credentialFor). Aquí la reciben todos: reproductor, adelanto, descargas
    private val vimeosGuard = Interceptor { chain ->
        val r = chain.request()
        val c = Videoapi.credentialFor(r.url().toString())
        if (c == null || r.header(Videoapi.GUARD_HEADER) != null) chain.proceed(r)
        else chain.proceed(r.newBuilder().header(Videoapi.GUARD_HEADER, c).build())
    }

    private fun untrusted(e: Throwable): Boolean {
        var t: Throwable? = e; var n = 0
        while (t != null && n++ < 8) { if (t is java.security.cert.CertPathValidatorException) return true; t = t.cause }
        return false
    }

    private val IPV4 = Regex("[0-9.]+")
    private fun isIp(h: String) = h.matches(IPV4) || h.contains(':')

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder().dns(dns).addInterceptor(vimeosGuard).addInterceptor(unblock)
            // 1.9.272 (optimización extrema): hasta 16 conexiones abiertas listas para reusar, 5 min (antes 5: entre el
            // video —varias partes a la vez—, el adelanto, las imágenes y la API se cerraban y se volvían a abrir, y
            // cada apertura segura cuesta 1–3 viajes de ida y vuelta; con servidores lejanos, 0,3–1 s)
            .connectionPool(okhttp3.ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // 1.9.406: la raíz nueva de Sectigo que Android 13 y las TV box no traen (GTD: ver ExtraTrust). Solo entra si
            // Android rechaza el certificado; si algo falla al armarla, queda la conexión segura de siempre
            .apply { ExtraTrust.socketFactory()?.let { (f, tm) -> sslSocketFactory(f, tm) } }
            // 12-12: en qué se va el tiempo de cada pedido mientras parte un video (solo mide; reporte «reproducir»)
            .eventListenerFactory(NetTrace.factory)
            .build()
    }

    // 08-12 (causa de fondo de «el canal se queda cargando y al cambiar y volver parte al instante»): con HTTP/2 OkHttp
    // manda TODO lo de un servidor (el canal que suena, el estacionado, la reserva y la precarga: en GTD son decenas de
    // canales en tv-mgmt.gtd.cl) por UNA sola conexión, y si esa conexión se traba en silencio (el filtro del servidor o
    // el módem la cortan sin avisar) OkHttp 3.12 la sigue usando: un «tiempo agotado» en HTTP/2 no la descarta
    // (StreamAllocation.streamFailed solo la descarta si no es multiplexada) y, como siempre tiene pedidos abiertos, nunca
    // queda libre para que el guardado la suelte. Cada pedido nuevo del canal esperaba ahí hasta rendirse. En vivo va
    // ahora en HTTP/1.1 con su propio guardado de conexiones: cada pedido usa su conexión y una que se traba se cierra
    // al agotarse el tiempo (no se vuelve a usar). Mismo DNS e interceptores; ~1 apertura segura más por pedido paralelo.
    val liveClient: OkHttpClient by lazy {
        client.newBuilder().protocols(listOf(okhttp3.Protocol.HTTP_1_1)).eventListener(okhttp3.EventListener.NONE)
            .connectionPool(okhttp3.ConnectionPool(12, 2, TimeUnit.MINUTES))
            // 11-12: colchón de GTD medido desde el final de la lista (LiveCushion) y, si un servidor de video de GTD no
            // contesta, el mismo pedido va a otro servidor hermano (LiveEdges)
            .addInterceptor(dev.tvchile.app.tv.LiveCushion.interceptor)
            .addInterceptor(dev.tvchile.app.tv.LiveEdges.interceptor).build()
    }
    // ---------- Video lento: conexiones separadas DE VERDAD (26-12) ----------
    // El usuario: «El lobo de Wall Street se pegaba harto… haz que la fuente no se pegue, así de simple» (GnulaHD, servidor
    // de Vidara: 2–5 Mb/s con la casa a 35). La app abría «2 conexiones» a ese servidor, pero Vidara habla HTTP/2 y ahí
    // OkHttp manda todo por UNA sola: con la distancia a Chile, lo que rinde una conexión es el tope, y si esa se atrasa se
    // atrasa todo junto (lo mismo que en En vivo, liveClient). Con estos servidores el video va en HTTP/1.1: cada pedido
    // tiene su propia conexión. Vidara siempre; los demás, solo si en esta casa vienen entregando poco (HostSpeed) o si el
    // video se acaba de quedar sin datos por lento. Los servidores que alcanzan no cambian. Nunca Nuve+ (no se mide ni se marca)
    private val splitClient0 = lazy {
        client.newBuilder().protocols(listOf(okhttp3.Protocol.HTTP_1_1)).connectionPool(okhttp3.ConnectionPool(12, 2, TimeUnit.MINUTES)).build()
    }
    val splitClient: OkHttpClient by splitClient0
    @Suppress("DEPRECATION") private val splitFactory by lazy { OkUrlFactory(splitClient) }
    private val splitHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private const val SPLIT_BELOW_BPS = 4_000_000L // menos que esto no alcanza holgado para un 1080p
    /** Este servidor no alcanza: desde ahora, conexiones separadas (mientras la app siga abierta; después lo dice HostSpeed). */
    fun split(host: String?) { host?.lowercase()?.takeIf { it.isNotEmpty() }?.let { splitHosts.add(it) } }
    fun splits(host: String?, headers: Map<String, String>): Boolean {
        val h = host?.lowercase() ?: return false
        return ParallelHttpDataSource.isCrowdShy(headers) || h in splitHosts || (HostSpeed.known("https://$h/") ?: Long.MAX_VALUE) < SPLIT_BELOW_BPS
    }
    /** Una conexión para un trozo de video (la separada si a ese servidor le toca). */
    fun openVideo(url: URL, headers: Map<String, String>): java.net.HttpURLConnection =
        (if (installed && splits(url.host, headers)) splitFactory.open(url) else url.openConnection()) as java.net.HttpURLConnection

    /** Suelta las conexiones guardadas de En vivo (rescate de un canal que no parte: como abrir la app de nuevo). */
    fun liveFresh() { runCatching { liveClient.connectionPool().evictAll() } }
    /**
     * 17-12: un video que se cortó por la red se vuelve a pedir por una conexión NUEVA (las libres del cliente de siempre
     * se cierran; las que están en uso no se tocan). Con HTTP/2 OkHttp 3.12 seguía usando una conexión muerta (ver
     * liveClient) y cada reintento esperaba ahí. De fondo (cerrar un socket toca la red).
     */
    fun videoFresh() { dev.tvchile.app.Bg.thread("conexiones", android.os.Process.THREAD_PRIORITY_BACKGROUND) { runCatching { client.connectionPool().evictAll() }; if (splitClient0.isInitialized()) runCatching { splitClient.connectionPool().evictAll() } } }

    /**
     * 16-12 (el usuario: «al abrir después de una suspensión anda extremadamente pegada… y demora demasiado en cargar
     * logos, pósters y el carrusel»): al volver a la app después de un rato fuera (la TV box se suspendió), las conexiones
     * guardadas (API, imágenes, canales) murieron con el wifi dormido, pero la app las seguía usando: cada pedido esperaba
     * ahí hasta que el ping o el tiempo tope las daba por muertas (6–25 s) y recién se abría otra. Ahora se cierran al
     * volver (solo las que no se están usando) y lo siguiente abre una nueva al tiro. De fondo (cerrar un socket toca la red).
     */
    fun wakeFresh() {
        dev.tvchile.app.Bg.thread("conexiones", android.os.Process.THREAD_PRIORITY_BACKGROUND) {
            for (c in listOf(client, imageClient, apiClient, liveClient, splitClient)) runCatching { c.connectionPool().evictAll() }
        }
    }

    // 16-12 (el usuario: «las imágenes del carrusel, logos y pósters se demoran en cargar»): las imágenes iban por el
    // cliente de toda la app, en HTTP/2: todo lo de image.tmdb.org (o de images.metahub.space) por UNA conexión, guardada
    // 5 min. Si esa conexión muere en silencio (el wifi de la TV box se duerme, el módem o la compañía la cortan sin
    // avisar), OkHttp 3.12 la sigue usando: cada carátula, fondo y logo esperaba ahí hasta rendirse (8 s) y un «tiempo
    // agotado» en HTTP/2 no la descarta (lo mismo que trababa los canales de GTD, 1.9.400). Ahora las imágenes tienen su
    // propio guardado de conexiones y cada conexión manda un ping cada 6 s: si el servidor no contesta antes del siguiente,
    // se cierra y lo pendiente se repite en una nueva (en ≤ 12 s, no nunca). Mientras hay pings, el módem no olvida la
    // conexión. Además anota en qué se va el tiempo de cada imagen (ImgStat, para los reportes). Consumo: ~100 bytes por
    // conexión cada 6 s, solo mientras está abierta (hasta 5 min después de la última imagen); 0 peticiones a la API
    val imageClient: OkHttpClient by lazy {
        client.newBuilder().connectionPool(okhttp3.ConnectionPool(10, 5, TimeUnit.MINUTES))
            .pingInterval(6, TimeUnit.SECONDS).eventListenerFactory(ImgStat.factory).build()
    }

    // Lo mismo para la API (inicio, fichas, búsqueda): su conexión quedaba guardada 5 min sin vigilancia y, si moría en
    // silencio, cada pedido esperaba hasta 25 s. Ping cada 10 s (más holgado: un pedido a la API nunca debe caerse por
    // una respuesta lenta del wifi). Los reportes del Catálogo de la TV box decían 3,6–7,4 s para traer el inicio por
    // internet cuando la API lo entrega en 0,2–1,3 s. Mismo DNS, interceptores y medición (NetTrace)
    val apiClient: OkHttpClient by lazy {
        client.newBuilder().connectionPool(okhttp3.ConnectionPool(6, 5, TimeUnit.MINUTES)).pingInterval(10, TimeUnit.SECONDS).build()
    }

    /**
     * 14-12 (el usuario: «hay imágenes que tardan mucho»): abre de antemano la conexión segura con los servidores de
     * imágenes (DNS + cifrado: 1–3 viajes, 0,3–1 s cada uno desde Chile), así la 1.ª carátula, fondo o logo no la paga.
     * Una vez por apertura de la app, de fondo: 1 pedido chico (HEAD) por servidor; queda en el guardado de conexiones.
     */
    // 16-12: con el cliente de imágenes (sus conexiones) y no solo una vez por apertura: también al volver al Catálogo, a
    // una ficha o a la búsqueda después de un rato sin imágenes (sus conexiones se sueltan a los 5 min sin uso). Si hace
    // menos de 4 min que llegó una imagen, las conexiones siguen abiertas y no se pide nada
    @Volatile private var imagesWarmAt = 0L
    fun warmImageHosts() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - imagesWarmAt < 4 * 60_000L || (ImgStat.lastNetAt > 0 && now - ImgStat.lastNetAt < 4 * 60_000L)) return
        imagesWarmAt = now
        if (android.os.Build.FINGERPRINT == "robolectric") return // las pruebas no salen a internet
        BgThread({
            for (h in IMAGE_HOSTS) runCatching {
                imageClient.newCall(okhttp3.Request.Builder().url("https://$h/").head().build()).execute().close()
            }
        }, "imagenes-conexion").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
    private val IMAGE_HOSTS = listOf("image.tmdb.org", "images.metahub.space", "live.metahub.space", "episodes.metahub.space", "tvchile.pages.dev")

    /** Lo llama App.onCreate: todas las conexiones (URL.openConnection) pasan por OkHttp con este DNS. */
    fun install(ctx: Context) {
        prefs = ctx.getSharedPreferences("net", Context.MODE_PRIVATE)
        runCatching { SideSubs.init(ctx) } // subtítulos aparte de los enlaces guardados (28-12)
        runCatching { Videoapi.init(ctx) } // credenciales de Vimeos guardadas (antes de que se pida cualquier video)
        prefs?.getString("blockIps", null)?.split(',')?.filter { it.isNotBlank() }?.let { blockIps.addAll(it) }
        // Se aprende de fondo cuál es el servidor de bloqueo (1 consulta DNS normal y 1 cifrada, una vez por apertura)
        if (android.os.Build.FINGERPRINT != "robolectric") BgThread({ runCatching { learnBlockIps() } }, "net-bloqueo").apply { isDaemon = true }.start()
        prefs?.getString("blocked", null)?.split(',')?.forEach { e ->
            val (h, t) = e.split('|').let { it.getOrNull(0) to it.getOrNull(1)?.toLongOrNull() }
            if (h != null && t != null && System.currentTimeMillis() - t < BLOCK_MS) blocked[h] = t
        }
        // 1.9.401: GTD pudo quedar marcado por el certificado de su filtro (ver `unblock`): se olvida, una vez
        if (blocked.keys.removeAll { it == "gtd.cl" || it.endsWith(".gtd.cl") || it.endsWith(".clarovideo.com") }) // 29-12: Claro, por un corte de un momento
            prefs?.edit()?.putString("blocked", blocked.entries.joinToString(",") { "${it.key}|${it.value}" })?.apply()
        if (android.os.Build.FINGERPRINT == "robolectric") return // en las pruebas, sin tocar las conexiones de la JVM
        // Protección: primero se arma todo y se abre una conexión de prueba (sin conectarse). Si algo falla (una pieza
        // de OkHttp que no está), la app sigue con las conexiones de siempre en vez de cerrarse
        try {
            @Suppress("DEPRECATION")
            val factory = OkUrlFactory(client)
            factory.open(URL("https://127.0.0.1/")).disconnect()
            URL.setURLStreamHandlerFactory(factory)
            installed = true
        } catch (e: Throwable) { Log.w(TAG, "no se pudo instalar (sigue el DNS de siempre): ${e.message}") }
    }
}
