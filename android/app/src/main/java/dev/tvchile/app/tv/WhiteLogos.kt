package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// Logos blancos de los canales (1.9.110, pedido del usuario): se bajan UNA vez y quedan guardados en el equipo para
// siempre (filesDir/wlogo/<id>_<versión>.png, ya sin el borde transparente). Solo se vuelven a bajar si se sube otro en
// /tv (cambia la versión ?v= de la dirección); el viejo se borra. Al abrir En vivo se cargan en memoria los guardados
// (y se bajan los que falten, de a uno), así el logo del hero sale al instante, sin esperar a Glide ni a la red.
// Consumo: 1 petición por logo y por versión, una sola vez en la vida de la app (antes, cada vez que Glide lo perdía).
object WhiteLogos {
    // 1.9.234 (pedido del usuario: «se pega al iniciar»): antes al abrir En vivo se leían y quedaban en memoria los logos
    // de TODOS los canales (86 PNG ≈ 16 MB, leídos justo mientras arranca el canal). Ahora en memoria solo los últimos
    // usados (tope 6 MB: el que suena, sus vecinos de zapping y los recientes); los demás se leen del equipo al
    // mostrarlos (un PNG chico: milisegundos). Al abrir solo se bajan los que faltan, sin leer los ya guardados
    private val mem = object : android.util.LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val io = LowPriority.idle1(LowPriority.factory("wlogo")) // prioridad baja (1.9.173); se apaga solo sin trabajo (1.9.183)
    private val main = Handler(Looper.getMainLooper())

    private fun dir(ctx: Context) = File(ctx.filesDir, "wlogo").apply { mkdirs() }
    private val VER = Regex("[?&]v=([^&]+)") // armada una vez (1.9.277): se usa cada vez que se muestra un logo
    private fun ver(url: String) = VER.find(url)?.groupValues?.get(1)?.filter { it.isLetterOrDigit() } ?: "0"
    private fun name(ch: Api.Channel) = "${ch.id}_${ver(ch.whiteLogo ?: "")}.png"

    // En memoria o, si no, del archivo guardado (es chico: ≤ 160 px de alto). null si todavía no se bajó.
    fun cached(ctx: Context, ch: Api.Channel): Bitmap? {
        if (ch.whiteLogo == null) return null
        val n = name(ch)
        mem.get(n)?.let { return it }
        val f = File(dir(ctx), n)
        if (!f.exists()) return fromApk(ctx, ch) // 22-11: el que viene dentro de la APK (recién instalada)
        return BitmapFactory.decodeFile(f.path)?.also { mem.put(n, it) }
    }

    // El logo blanco que viene DENTRO de la APK (22-11, scripts/logos-apk.mjs: assets/logos/w/<id>_<versión>.png, con el
    // mismo nombre que el guardado): se lee, se recorta y queda guardado en el equipo como si se hubiera bajado. Si en /tv
    // se sube otro, cambia la versión, no está adentro y se baja como siempre. null si no viene
    private fun fromApk(ctx: Context, ch: Api.Channel): Bitmap? {
        val n = name(ch)
        val bytes = runCatching { ctx.assets.open("logos/w/$n").use { it.readBytes() } }.getOrNull() ?: return null
        return save(ctx, ch, bytes)
    }

    private fun save(ctx: Context, ch: Api.Channel, bytes: ByteArray): Bitmap? {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val t = trimTransparent(bmp)
        val d = dir(ctx); val n = name(ch)
        mem.put(n, t)
        // Guardarlo en el disco (comprimir el PNG) nunca en el hilo de la pantalla
        val write = Runnable {
            val tmp = File(d, "$n.tmp")
            runCatching { tmp.outputStream().use { t.compress(Bitmap.CompressFormat.PNG, 100, it) }; tmp.renameTo(File(d, n)) }
            d.listFiles()?.forEach { if (it.name.startsWith("${ch.id}_") && it.name != n) { forget(it.name); it.delete() } }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) io.execute(write) else write.run()
        return t
    }

    // Lo baja (una vez), lo recorta y lo guarda; borra versiones viejas del mismo canal. Corre en el hilo de fondo.
    private fun fetch(ctx: Context, ch: Api.Channel): Bitmap? {
        cached(ctx, ch)?.let { return it }
        val url = ch.whiteLogo ?: return null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000
            val bytes = try { if (c.responseCode != 200) return null; c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
            save(ctx, ch, bytes)
        } catch (e: Exception) { null }
    }

    // Al llegar la lista de canales: deja en memoria los guardados, baja los que falten y borra los de canales que ya
    // no tienen logo blanco (solo de canales que vinieron en la lista: si la lista no llegó, no se toca nada).
    fun preload(ctx: Context, channels: List<Api.Channel>, done: (() -> Unit)? = null) {
        if (channels.isEmpty()) return
        val app = ctx.applicationContext
        io.execute {
            val d = dir(app)
            val without = channels.filter { it.whiteLogo == null }.map { "${it.id}_" }
            d.listFiles()?.forEach { f -> if (without.any { f.name.startsWith(it) }) { forget(f.name); f.delete() } }
            // Solo se bajan los que faltan; los ya guardados no se leen (se leen al mostrarlos)
            channels.filter { it.whiteLogo != null && !File(d, name(it)).exists() }.forEach { fetch(app, it) }
            done?.let { main.post(it) }
        }
    }

    // Pone el logo en la vista: al instante si ya está guardado; si no, cuando termine de bajarse (si la vista sigue
    // mostrando ese canal).
    // Se pone ya achicado al tamaño en que se ve (alto de la vista y su ancho máximo) con AreaScale: si lo achica
    // Android al dibujar, el marco fino de algunos logos se pierde a la derecha y abajo (11-11, Sony Cine).
    fun show(iv: ImageView, ch: Api.Channel) {
        iv.tag = ch.whiteLogo
        val maxH = iv.layoutParams?.height ?: 0; val maxW = iv.maxWidth
        val b = cached(iv.context, ch)
        if (b != null) { iv.setImageBitmap(sized(ch, b, maxW, maxH)); return }
        iv.setImageDrawable(null)
        val app = iv.context.applicationContext
        io.execute {
            val got = fetch(app, ch) ?: return@execute
            val fit = sized(ch, got, maxW, maxH)
            main.post { if (iv.tag == ch.whiteLogo) iv.setImageBitmap(fit) }
        }
    }

    // Deja listo (en segundo plano) el logo ya guardado al tamaño de una vista que aún no existe: al mostrarlo sale sin
    // calcular nada (pantalla de carga al hacer zapping)
    fun prepare(ctx: Context, ch: Api.Channel, maxW: Int, maxH: Int) { if (mem.get("${name(ch)}@${maxW}x$maxH") == null) cached(ctx, ch)?.let { sized(ch, it, maxW, maxH) } }

    // Lo mismo de fondo (vecinos del canal que suena: a donde se hace zapping)
    fun prepareAsync(ctx: Context, jobs: List<Triple<Api.Channel, Int, Int>>) {
        if (jobs.isEmpty()) return
        val app = ctx.applicationContext
        io.execute { jobs.forEach { (ch, w, h) -> if (ch.whiteLogo != null) runCatching { prepare(app, ch, w, h) } } }
    }

    // Achicado una sola vez por tamaño (queda en memoria junto al original)
    private fun sized(ch: Api.Channel, b: Bitmap, maxW: Int, maxH: Int): Bitmap {
        if (maxH <= 0) return b
        val key = "${name(ch)}@${maxW}x$maxH"
        return mem.get(key) ?: AreaScale.fit(b, if (maxW in 1 until Int.MAX_VALUE) maxW else Int.MAX_VALUE, maxH).also { mem.put(key, it) }
    }

    // Quita de la memoria el logo y sus versiones achicadas
    private fun forget(n: String) { mem.snapshot().keys.filter { it == n || it.startsWith("$n@") }.forEach { mem.remove(it) } }

    fun clear(iv: ImageView) { iv.tag = null; iv.setImageDrawable(null) }

    // Android pide memoria o la app quedó atrás (1.9.174): se sueltan todos (se vuelven a leer del equipo al mostrarlos)
    fun trim() { mem.evictAll() }
}
