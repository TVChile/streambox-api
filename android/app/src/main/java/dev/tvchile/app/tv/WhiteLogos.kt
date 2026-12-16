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
// 07-12 (pedido del usuario: «se ven borrosos»): si el canal trae el mismo logo en vector (whiteLogoSvg, calcado del PNG
// por scripts/wlogo-svg-sync.py o subido como SVG en /tv), se usa ese: se baja una vez (filesDir/wlogo/<id>_<v>.svg)
// y se dibuja al tamaño exacto en que se ve (la pantalla de carga lo muestra a ~290 px o más y el PNG mide 160).
// Mientras el SVG no está, el PNG de siempre. 1 petición más por logo, una sola vez en la vida de la app.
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
    private fun svgName(ch: Api.Channel) = "${ch.id}_${ver(ch.whiteLogoSvg ?: "")}.svg"

    // ---------- Vector (07-12) ----------
    // Los SVG ya leídos (son chicos: unos KB de caminos). Se dibujan de a uno (AndroidSVG no se usa en dos hilos a la vez)
    private val svgMem = object : android.util.LruCache<String, com.caverock.androidsvg.SVG>(32) {}
    private val svgMissing = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    private fun parseSvg(text: String): com.caverock.androidsvg.SVG? = runCatching {
        val svg = com.caverock.androidsvg.SVG.getFromString(text)
        val vb = svg.documentViewBox
        val w = vb?.width() ?: svg.documentWidth; val h = vb?.height() ?: svg.documentHeight
        if (w <= 0f || h <= 0f) return null
        if (vb == null) svg.setDocumentViewBox(0f, 0f, w, h)
        svg.setDocumentWidth("100%"); svg.setDocumentHeight("100%")
        svg
    }.getOrNull()

    // En memoria, del equipo o de la APK (assets/logos/w/<id>_<v>.svg). null si aún no se bajó (o el canal no tiene)
    private fun svgCached(ctx: Context, ch: Api.Channel): com.caverock.androidsvg.SVG? {
        if (ch.whiteLogoSvg == null) return null
        val n = svgName(ch)
        svgMem.get(n)?.let { return it }
        val f = File(dir(ctx), n)
        val text = (if (f.exists()) runCatching { f.readText() }.getOrNull()
            else runCatching { ctx.assets.open("logos/w/$n").use { it.readBytes() }.toString(Charsets.UTF_8) }.getOrNull()?.also { t ->
                io.execute { runCatching { File(dir(ctx), "$n.tmp").apply { writeText(t) }.renameTo(f) } } }) ?: return null
        return parseSvg(text)?.also { svgMem.put(n, it) }
    }

    // Lo baja (una vez) y lo guarda; borra versiones viejas del mismo canal. En el hilo de fondo
    private fun fetchSvg(ctx: Context, ch: Api.Channel): com.caverock.androidsvg.SVG? {
        svgCached(ctx, ch)?.let { return it }
        val url = ch.whiteLogoSvg ?: return null
        val n = svgName(ch)
        if (n in svgMissing) return null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000
            val text = try { if (c.responseCode != 200) { if (c.responseCode == 404) svgMissing += n; return null }; c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8) } finally { c.disconnect() }
            val svg = parseSvg(text) ?: run { svgMissing += n; return null }
            val d = dir(ctx)
            File(d, "$n.tmp").apply { writeText(text) }.renameTo(File(d, n))
            d.listFiles()?.forEach { if (it.name.startsWith("${ch.id}_") && it.name.endsWith(".svg") && it.name != n) { forget(it.name); it.delete() } }
            svgMem.put(n, svg)
            svg
        } catch (e: Exception) { null }
    }

    // Dibujado a la medida: lo más grande que quepa en maxW x maxH con la forma del dibujo
    private fun renderSvg(ch: Api.Channel, svg: com.caverock.androidsvg.SVG, maxW: Int, maxH: Int): Bitmap? {
        val key = "${svgName(ch)}@${maxW}x$maxH"
        mem.get(key)?.let { return it }
        val h0 = if (maxH > 0) maxH else 160
        return runCatching {
            synchronized(svg) {
                val vb = svg.documentViewBox
                val k = minOf(h0 / vb.height(), if (maxW in 1 until Int.MAX_VALUE) maxW / vb.width() else Float.MAX_VALUE)
                val bw = (vb.width() * k).toInt().coerceIn(1, 4096); val bh = (vb.height() * k).toInt().coerceIn(1, 4096)
                val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                svg.renderToCanvas(android.graphics.Canvas(b), android.graphics.RectF(0f, 0f, bw.toFloat(), bh.toFloat()))
                b
            }
        }.getOrNull()?.also { mem.put(key, it) }
    }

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
            // Y su vector (07-12), los que falten; el PNG queda de respaldo
            channels.filter { it.whiteLogoSvg != null && !File(d, svgName(it)).exists() }.forEach { fetchSvg(app, it) }
            done?.let { main.post(it) }
        }
    }

    // Pone el logo en la vista: al instante si ya está guardado; si no, cuando termine de bajarse (si la vista sigue
    // mostrando ese canal).
    // Se pone ya achicado al tamaño en que se ve (alto de la vista y su ancho máximo) con AreaScale: si lo achica
    // Android al dibujar, el marco fino de algunos logos se pierde a la derecha y abajo (11-11, Sony Cine).
    // 16-12 (reporte de trabas de la TV box de Entel: 0,4–0,6 s del hilo de la pantalla leyendo y dibujando el SVG del logo
    // del recuadro de arriba de la guía al moverse por los canales): con [now] = false (la guía), en la pantalla solo se pone
    // lo que ya está dibujado a esa medida en memoria; leerlo del equipo y dibujarlo va de fondo y se pone al terminar (si
    // la vista sigue en ese canal). La pantalla de carga sigue al instante ([now] = true)
    fun show(iv: ImageView, ch: Api.Channel, now: Boolean = true) {
        iv.tag = ch.whiteLogo
        val maxH = iv.layoutParams?.height ?: 0; val maxW = iv.maxWidth
        val app = iv.context.applicationContext
        if (!now) {
            val hit = (if (ch.whiteLogoSvg != null) mem.get("${svgName(ch)}@${maxW}x$maxH") else null)
                ?: (if (maxH > 0) mem.get("${name(ch)}@${maxW}x$maxH") else mem.get(name(ch)))
            if (hit != null && (ch.whiteLogoSvg == null || mem.get("${svgName(ch)}@${maxW}x$maxH") != null)) { iv.setImageBitmap(hit); return }
            if (hit != null) iv.setImageBitmap(hit) else iv.setImageDrawable(null)
            io.execute {
                val fit = runCatching {
                    (if (ch.whiteLogoSvg != null) (svgCached(app, ch) ?: fetchSvg(app, ch))?.let { renderSvg(ch, it, maxW, maxH) } else null)
                        ?: (cached(app, ch) ?: fetch(app, ch))?.let { sized(ch, it, maxW, maxH) }
                }.getOrNull()
                if (fit != null) main.post { if (iv.tag == ch.whiteLogo) iv.setImageBitmap(fit) }
            }
            return
        }
        // El vector, si ya está dibujado a la medida; si no, el PNG (el mismo logo) mientras el vector se lee y se dibuja
        // de fondo. 16-12 (reporte de trabas de la TV box de Entel al abrir: 0,6 s del hilo de la pantalla leyendo el SVG
        // del logo de la pantalla de carga): leer y dibujar el vector nunca va en el hilo de la pantalla
        val wantSvg = ch.whiteLogoSvg != null
        if (wantSvg) mem.get("${svgName(ch)}@${maxW}x$maxH")?.let { iv.setImageBitmap(it); return }
        val b = cached(iv.context, ch)
        if (b != null) iv.setImageBitmap(sized(ch, b, maxW, maxH)) else iv.setImageDrawable(null)
        if (b != null && !wantSvg) return
        io.execute {
            val fit = runCatching {
                (if (wantSvg) (svgCached(app, ch) ?: fetchSvg(app, ch))?.let { renderSvg(ch, it, maxW, maxH) } else null)
                    ?: if (b == null) fetch(app, ch)?.let { sized(ch, it, maxW, maxH) } else null
            }.getOrNull()
            if (fit != null) main.post { if (iv.tag == ch.whiteLogo) iv.setImageBitmap(fit) }
        }
    }

    // Deja listo (en segundo plano) el logo ya guardado al tamaño de una vista que aún no existe: al mostrarlo sale sin
    // calcular nada (pantalla de carga al hacer zapping)
    fun prepare(ctx: Context, ch: Api.Channel, maxW: Int, maxH: Int) {
        svgCached(ctx, ch)?.let { renderSvg(ch, it, maxW, maxH); return }
        if (mem.get("${name(ch)}@${maxW}x$maxH") == null) cached(ctx, ch)?.let { sized(ch, it, maxW, maxH) }
    }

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
    private fun forget(n: String) { svgMem.remove(n); mem.snapshot().keys.filter { it == n || it.startsWith("$n@") }.forEach { mem.remove(it) } }

    fun clear(iv: ImageView) { iv.tag = null; iv.setImageDrawable(null) }

    // Android pide memoria o la app quedó atrás (1.9.174): se sueltan todos (se vuelven a leer del equipo al mostrarlos)
    fun trim() { mem.evictAll(); svgMem.evictAll() }
}
