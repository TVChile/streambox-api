package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

// Imágenes del recuadro de arriba de la guía de la TV (EPG) AL INSTANTE y siempre listas (1.9.131, pedido del usuario:
// «que carguen al instante y estén siempre cargadas»). Antes las ponía Glide: aunque estuvieran precargadas en el
// disco, al mostrarlas las leía en otro hilo (1–3 cuadros con el recuadro vacío) y solo se precargaba la del programa
// en curso (la del siguiente se bajaba recién al empezar). Ahora:
// - Se bajan por adelantado, para TODOS los canales: la del programa actual, la del siguiente y la de fondo del canal.
// - Se guardan en el equipo ya recortadas al tamaño del recuadro (JPEG chico, ~30 KB: filesDir/epgart/), para siempre
//   mientras se usen (las que nadie usa en 3 días se borran), así al abrir la app ya están sin red.
// - En memoria quedan los JPEG de todas (~30 KB c/u) y las últimas imágenes ya listas para dibujar (RGB_565: la mitad de
//   RAM; sin transparencia, no la necesitan). Al mostrar una se pone en el mismo cuadro, sin hilos ni esperas.
// Consumo: cada imagen se baja UNA vez (las mismas que ya se veían; la del siguiente programa se baja antes en vez de
// al empezar). 0 peticiones a la API salvo las imágenes de fondo de /tv (1 por versión, como antes).
object EpgArt {
    private const val KEEP_MS = 3L * 24 * 3600 * 1000  // sin usarse 3 días: se borra del equipo
    private const val RETRY_MS = 30L * 60 * 1000       // una que falló no se vuelve a pedir en 30 min
    private val main = Handler(Looper.getMainLooper())
    // 2 descargas a la vez como máximo; las pedidas para mostrar ya van primero (cola LIFO para las de adelanto)
    private val queue = LinkedBlockingDeque<Runnable>()
    private val io = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, queue, LowPriority.factory("epgart")).apply { allowCoreThreadTimeOut(true) } // prioridad baja (1.9.173)
    private val disk = LowPriority.idle1(LowPriority.factory("epgart-disco")) // se apaga solo sin trabajo (1.9.183)

    // 1.9.174 (menos RAM): 12 MB de JPEG (antes 32; alcanza para las de todos los canales al aire y sus fondos) y 8 MB
    // de imágenes listas (antes 14); lo demás se lee del equipo (~30 KB, milisegundos)
    // 1.9.180 («extremadamente lite»): 4 + 4 MB (antes 12 + 8); las demás se leen del equipo al pedirlas (~30 KB, milisegundos)
    private val bytes = object : LruCache<String, ByteArray>(4 * 1024 * 1024) { override fun sizeOf(k: String, v: ByteArray) = v.size }
    private val bmps = object : LruCache<String, Bitmap>(4 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap<String, Long>()
    private val waiters = ConcurrentHashMap<String, MutableList<() -> Unit>>()
    @Volatile private var w = 0; @Volatile private var h = 0
    @Volatile private var dir: File? = null
    @Volatile private var loaded = false

    fun init(c: Context) {
        if (dir != null) return
        val d = File(c.applicationContext.filesDir, "epgart").apply { mkdirs() }
        // Tamaño del recuadro (300x169 dp en la TV)
        w = c.resources.displayMetrics.density.let { (300 * it).toInt() }; h = c.resources.displayMetrics.density.let { (169 * it).toInt() }
        dir = d
        // 17-12 (el usuario: «la app se pega harto al inicio… luego anda mejor»): en equipos lentos, de a UNA imagen (bajar,
        // leer, achicar y guardar en JPEG es trabajo de procesador: al abrir tras unas horas faltan las de los programas
        // nuevos de todos los canales y dos a la vez le quitaban procesador al canal). La que se necesita en pantalla sigue
        // pasando primera (fetchNow); las de adelanto tardan un poco más en quedar listas. 0 peticiones nuevas
        if (LiveLight.weakDevice(c)) runCatching { io.corePoolSize = 1; io.maximumPoolSize = 1 }
        // 1.9.152: ya no pasan TODAS las guardadas a memoria al abrir (hasta 32 MB, con las de programas siguientes y de
        // días anteriores): solo las que están al aire y los fondos de cada canal (prefetch, `warm`). Las demás se leen
        // del equipo al pedirlas (get, ~30 KB: milisegundos, en el mismo cuadro)
        loaded = true
    }

    // Recordada (1.9.177): se pide la misma varias veces por minuto (recuadro, franja, pantallas de carga)
    private val keys = object : LruCache<String, String>(1024) {}
    private fun key(url: String): String = keys.get(url) ?: sha1Hex(url).also { keys.put(url, it) }

    // La imagen ya lista para ponerla (al instante), o null si todavía no está en el equipo
    fun get(url: String): Bitmap? {
        val k = key(url)
        bmps.get(k)?.let { return it }
        val b = bytes.get(k) ?: dir?.let { d -> File(d, "$k.jpg").takeIf { it.exists() }?.let { f -> try { f.readBytes().also { bytes.put(k, it) } } catch (_: Exception) { null } } }
            ?: return null
        val bmp = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return null
        bmps.put(k, bmp)
        return bmp
    }

    fun has(url: String) = get(url) != null

    // 29-12 (rendimiento): deja ya leídas y decodificadas, en un hilo de fondo, las imágenes que vienen (los canales
    // vecinos del marcado en la guía y del que suena). Antes, la 1.ª vez que se mostraba cada una se leía del equipo y se
    // decodificaba en el hilo de la pantalla justo al moverse por la guía o cambiar de canal. Mismas imágenes, 0 red
    fun warm(urls: Collection<String>) {
        val list = urls.filter { !failed(it) && bmps.get(key(it)) == null }
        if (list.isEmpty() || dir == null) return
        disk.execute { for (u in list) runCatching { get(u) } }
    }

    // Android pide memoria (1.9.152): se suelta lo que se puede volver a leer del disco al instante
    fun trim(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            bmps.evictAll(); bytes.trimToSize(bytes.maxSize() / 4)
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            bmps.trimToSize(bmps.maxSize() / 2); bytes.trimToSize(bytes.maxSize() / 2)
        }
    }
    @Volatile private var lastClean = 0L

    // Versión chica (1/4 del tamaño, ~150x84) leída directo del JPEG guardado, SIN pasar por la memoria de las imágenes
    // grandes (así preparar el fondo de la pantalla de carga de todos los canales no desplaza a las del recuadro)
    fun tiny(url: String): Bitmap? {
        val k = key(url)
        val b = bytes.get(k) ?: dir?.let { d -> File(d, "$k.jpg").takeIf { it.exists() }?.let { f -> try { f.readBytes() } catch (_: Exception) { null } } } ?: return null
        // ARGB_8888 (1.9.155): en RGB_565 quedaban pocos tonos y, al oscurecerla para la pantalla de carga, se veían escalones
        return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = 4; inPreferredConfig = Bitmap.Config.ARGB_8888 })
    }
    // Falló hace poco (404, no es imagen…): se salta y se usa la siguiente (o el logo)
    fun failed(url: String) = (failed[url] ?: 0L) > System.currentTimeMillis() - RETRY_MS

    // Pide que se baje ya (para mostrarla); al terminar (bien o mal) llama a done en el hilo principal
    fun fetchNow(url: String, done: () -> Unit) {
        waiters.getOrPut(url) { java.util.Collections.synchronizedList(ArrayList()) }.add(done)
        if (has(url) || failed(url)) { flush(url); return }
        if (pending.add(url)) { queue.offerFirst(Job(url) { work(url) }); io.prestartCoreThread() }
        else { // ya estaba en cola: se adelanta
            val r = queue.firstOrNull { (it as? Job)?.url == url }
            if (r != null && queue.remove(r)) queue.offerFirst(r)
        }
    }

    private class Job(val url: String, val run: () -> Unit) : Runnable { override fun run() = run.invoke() }

    // Adelanto: todas las de la lista que falten (las ya guardadas solo se marcan como usadas)
    // `warm`: las que se ven ya (programa al aire y fondo de cada canal): las guardadas pasan a memoria
    fun prefetch(c: Context, urls: Collection<String>, warm: Set<String> = emptySet()) {
        init(c)
        val list = urls.toList()
        disk.execute {
            val d = dir ?: return@execute
            val now = System.currentTimeMillis()
            for (u in list) {
                val f = File(d, key(u) + ".jpg")
                if (f.exists()) {
                    if (now - f.lastModified() > 3600_000) f.setLastModified(now)
                    if (u in warm) { val k = key(u); if (bytes.get(k) == null) try { bytes.put(k, f.readBytes()) } catch (_: Exception) {} }
                    continue
                }
                if (failed(u) || !pending.add(u)) continue
                io.execute(Job(u) { work(u) })
            }
            // Limpieza: las que nadie usó en 3 días (1 vez por hora: antes se recorría la carpeta cada minuto)
            if (now - lastClean < 3600_000) return@execute
            lastClean = now
            d.listFiles()?.forEach { f -> if (now - f.lastModified() > KEEP_MS) { bytes.remove(f.name.removeSuffix(".jpg")); bmps.remove(f.name.removeSuffix(".jpg")); f.delete() } }
        }
    }

    private fun work(url: String) {
        try {
            val k = key(url); val d = dir ?: return
            if (!File(d, "$k.jpg").exists()) {
                val raw = download(url)
                val out = raw?.let { shrink(it) }
                if (out == null) failed[url] = System.currentTimeMillis()
                else {
                    val tmp = File(d, "$k.tmp"); tmp.writeBytes(out); tmp.renameTo(File(d, "$k.jpg"))
                    bytes.put(k, out); failed.remove(url)
                }
            }
        } catch (_: Exception) { failed[url] = System.currentTimeMillis() }
        finally { pending.remove(url); flush(url) }
    }

    private fun flush(url: String) {
        val l = waiters.remove(url) ?: return
        main.post { synchronized(l) { l.toList() }.forEach { it() } }
    }

    // Bajada con redirecciones a mano (también de http a https, que HttpURLConnection no sigue sola)
    private fun download(start: String): ByteArray? {
        var u = start
        repeat(5) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000; c.instanceFollowRedirects = false
            try {
                val code = c.responseCode
                if (code in 300..399) { u = URL(URL(u), c.getHeaderField("Location") ?: return null).toString(); return@repeat }
                if (code != 200) return null
                return c.inputStream.use { it.readBytes() }
            } finally { c.disconnect() }
        }
        return null
    }

    // Recortada al centro y achicada al tamaño del recuadro (como centerCrop), en JPEG
    private fun shrink(raw: ByteArray): ByteArray? {
        val tw = w.takeIf { it > 0 } ?: 600; val th = h.takeIf { it > 0 } ?: 338
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= tw && o.outHeight / (s * 2) >= th) s *= 2
        val src = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val k = maxOf(tw.toFloat() / src.width, th.toFloat() / src.height)
        val cw = (tw / k).toInt().coerceIn(1, src.width); val ch = (th / k).toInt().coerceIn(1, src.height)
        val sx = (src.width - cw) / 2; val sy = (src.height - ch) / 2
        val dst = Bitmap.createBitmap(minOf(tw, cw), minOf(th, ch), Bitmap.Config.ARGB_8888)
        Canvas(dst).apply { drawColor(0xFF000000.toInt()) }
            .drawBitmap(src, Rect(sx, sy, sx + cw, sy + ch), Rect(0, 0, dst.width, dst.height), Paint(Paint.FILTER_BITMAP_FLAG))
        val bo = java.io.ByteArrayOutputStream()
        dst.compress(Bitmap.CompressFormat.JPEG, 88, bo)
        src.recycle(); dst.recycle()
        return bo.toByteArray()
    }
}

// Huella en hexadecimal sin String.format (1.9.177: "%02x".format por cada byte era lo más lento al pedir imágenes)
internal fun sha1Hex(s: String): String {
    val d = java.security.MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
    val hex = "0123456789abcdef"
    val out = CharArray(d.size * 2)
    for (i in d.indices) { val b = d[i].toInt() and 0xff; out[i * 2] = hex[b ushr 4]; out[i * 2 + 1] = hex[b and 15] }
    return String(out)
}
