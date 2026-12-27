package dev.tvchile.app.tv

import android.content.Context
import com.bumptech.glide.Priority.LOW
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import android.graphics.drawable.Drawable
import dev.tvchile.app.phone.dp

// Logos normales e imágenes de la guía (EPG) de "En vivo" al instante (1.9.110, pedido del usuario).
// - Cada imagen se pide SIEMPRE con la misma receta (tamaño + recorte) al mostrarla y al precargarla: así la precarga
//   cae en la memoria de Glide con la misma clave y al mostrarla sale en el mismo cuadro, sin esperar.
// - DiskCacheStrategy.ALL: en el disco queda ya achicada y redondeada (no se vuelve a decodificar el original) y el
//   original, así que se baja UNA vez. El disco de Glide está en filesDir (App.kt): Android no lo borra solo.
// - Al llegar la lista de canales se precargan sus logos; al llegar la guía, la imagen del programa actual de cada
//   canal (o la de fondo del canal si no hay). Consumo: lo mismo que se mostraría al recorrer la guía, una sola vez
//   (después sale del disco); 0 peticiones a la API salvo las imágenes de fondo de /tv que se usan (1 por versión).
object LiveImages {
    private fun base(rm: RequestManager, url: String) = rm.load(url).diskCacheStrategy(DiskCacheStrategy.ALL)

    // Logo del canal: primero la copia en Pages (LogoMirror, 1.9.176) y, si no está, la dirección original, las dos
    // con la misma receta (tamaño y recorte)
    private fun logo(rm: RequestManager, ch: Api.Channel, recipe: (RequestBuilder<Drawable>) -> RequestBuilder<Drawable>): RequestBuilder<Drawable> {
        val orig = ch.logo!!
        // 22-11: el que viene dentro de la APK (recién instalada, sin bajar nada); si fallara, la copia o la original
        LogoMirror.asset(orig)?.let { a -> return recipe(base(rm, a)).error(logoNet(rm, orig, recipe)) }
        return logoNet(rm, orig, recipe)
    }

    private fun logoNet(rm: RequestManager, orig: String, recipe: (RequestBuilder<Drawable>) -> RequestBuilder<Drawable>): RequestBuilder<Drawable> {
        val copy = LogoMirror.of(orig) ?: return recipe(base(rm, orig))
        return recipe(base(rm, copy)).listener(object : com.bumptech.glide.request.RequestListener<Drawable> {
            override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?,
                target: com.bumptech.glide.request.target.Target<Drawable>, isFirstResource: Boolean): Boolean { if (!netGlitch(e)) LogoMirror.failed(orig); return false }
            override fun onResourceReady(resource: Drawable, model: Any, target: com.bumptech.glide.request.target.Target<Drawable>?,
                dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean = false
        }).error(recipe(base(rm, orig)))
    }

    // ¿Falló por la red (sin internet aún, DNS, tiempo agotado, servidor caído) y no porque la copia no exista? (1.9.234)
    // Antes cualquier falla anotaba la copia como «no existe» por 12 h y se pasaba a la dirección original, que no estaba
    // guardada en el equipo: al abrir la app justo tras instalar o encender (red todavía no lista) se volvían a bajar
    // todos los logos de sus sitios. Ahora, si fue la red, se reintenta la copia la próxima vez (sale del disco)
    private fun netGlitch(e: com.bumptech.glide.load.engine.GlideException?): Boolean {
        val causes = e?.rootCauses ?: return false
        return causes.any { c ->
            c is java.net.UnknownHostException || c is java.net.SocketTimeoutException || c is java.net.ConnectException ||
                c is javax.net.ssl.SSLException || c is java.net.SocketException || c is java.io.InterruptedIOException ||
                (c is com.bumptech.glide.load.HttpException && (c.statusCode <= 0 || c.statusCode >= 500 || c.statusCode == 429))
        }
    }

    // TV
    fun rowLogo(rm: RequestManager, c: Context, ch: Api.Channel): RequestBuilder<Drawable> =
        logo(rm, ch) { it.override(c.dp(66)).transform(*logoTx(ch, CenterCrop())) }
    fun heroLogo(rm: RequestManager, c: Context, ch: Api.Channel): RequestBuilder<Drawable> =
        logo(rm, ch) { it.override(c.dp(170), c.dp(90)).transform(*logoTx(ch)) }
    fun zapLogo(rm: RequestManager, c: Context, ch: Api.Channel): RequestBuilder<Drawable> =
        logo(rm, ch) { it.override(c.dp(92), c.dp(74)).transform(*logoTx(ch)) }
    fun recLogo(rm: RequestManager, c: Context, ch: Api.Channel, size: Int): RequestBuilder<Drawable> =
        logo(rm, ch) { it.override(c.dp(size), c.dp(size)).transform(*logoTx(ch)) }
    fun heroArt(rm: RequestManager, c: Context, url: String): RequestBuilder<Drawable> =
        base(rm, url).override(c.dp(300), c.dp(169)).centerCrop()
    fun zapArt(rm: RequestManager, c: Context, url: String): RequestBuilder<Drawable> =
        base(rm, url).override(c.dp(196), c.dp(110)).centerCrop()
    // Celular
    fun phoneLogo(rm: RequestManager, c: Context, ch: Api.Channel): RequestBuilder<Drawable> =
        logo(rm, ch) { it.override(c.dp(64), c.dp(44)).transform(*logoTx(ch)) }

    // Varias imágenes en orden (la del programa, luego la de fondo del canal): si una no carga, se prueba la
    // siguiente; si no carga ninguna, onFail (para mostrar el logo). Misma receta que la precarga (misma clave).
    fun artChain(rm: RequestManager, urls: List<String>, make: (String) -> RequestBuilder<Drawable>, onFail: () -> Unit): RequestBuilder<Drawable> {
        var req = make(urls.last()).listener(object : com.bumptech.glide.request.RequestListener<Drawable> {
            override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?,
                target: com.bumptech.glide.request.target.Target<Drawable>, isFirstResource: Boolean): Boolean { onFail(); return false }
            override fun onResourceReady(resource: Drawable, model: Any, target: com.bumptech.glide.request.target.Target<Drawable>?,
                dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean = false
        })
        for (u in urls.dropLast(1).asReversed()) req = make(u).error(req)
        return req
    }

    // Imagen de arriba (y de la franja) del canal: la del programa en curso o, si no, la de fondo del canal
    fun artOf(ch: Api.Channel): String? = Epg.slotFor(ch)?.now?.image ?: ch.image

    // Pantalla de carga y canal caído (27-12, pedido del usuario): la imagen del programa; sin ella, lo elegido en /tv para
    // ese canal: gris (de fábrica), un degradado de dos colores o la imagen de fondo del canal (loadBg "img")
    fun loadUrls(ch: Api.Channel): List<String> = listOfNotNull(Epg.slotFor(ch)?.now?.image, ch.image.takeIf { ch.loadBg == "img" })
    fun loadBack(ch: Api.Channel): Drawable {
        val c = runCatching { ch.loadBg?.split(",")?.map { android.graphics.Color.parseColor(it.trim()) } }.getOrNull()
        return if (c?.size == 2) android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, c.map { shade(it) }.toIntArray())
        else android.graphics.drawable.ColorDrawable(LOAD_GRAY)
    }
    // 27-12 (el usuario eligió la demo «A»): negro suave encima del degradado, así resaltan el logo y el texto. Ya mezclado
    // en los colores: ninguna capa más que dibujar. El gris no cambia
    private const val LOAD_SHADE = 0.25f
    private fun shade(c: Int): Int {
        fun k(v: Int) = Math.round(v * (1 - LOAD_SHADE))
        return android.graphics.Color.rgb(k(android.graphics.Color.red(c)), k(android.graphics.Color.green(c)), k(android.graphics.Color.blue(c)))
    }
    const val LOAD_GRAY = 0xFF2B2B2F.toInt()
    // Celular: la imagen va oscura (transparente sobre `box` negro); sin imagen, el color a pleno en `box`
    fun loadInto(art: android.widget.ImageView, box: android.view.View, ch: Api.Channel) {
        val g = com.bumptech.glide.Glide.with(art)
        val urls = loadUrls(ch)
        if (urls.isEmpty()) { g.clear(art); box.background = loadBack(ch); return }
        box.setBackgroundColor(0xFF000000.toInt()); art.tag = ch.id
        artChain(g, urls, { u -> g.load(u).override(960, 540).centerCrop().format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565) }) {
            box.post { if (art.tag == ch.id) box.background = loadBack(ch) } // ninguna cargó
        }.into(art)
    }

    // 1.9.235 (TV box lentos): lo que se precarga SOLO al disco (logo de la franja, imagen de la franja) se anota en el
    // equipo una vez que quedó guardado. Antes, en cada apertura, Glide volvía a leer y decodificar esas ~170 imágenes
    // del disco (para tirarlas: no van a la memoria) justo cuando el canal recién arranca. Ahora solo las que faltan.
    // Si Glide llegara a borrar alguna de su disco, al mostrarla se baja de nuevo como siempre
    private var marks: android.content.SharedPreferences? = null
    private val marked = java.util.Collections.synchronizedSet(HashSet<String>())
    private val pendingMarks = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private fun marksOf(c: Context): android.content.SharedPreferences =
        marks ?: c.applicationContext.getSharedPreferences("imgdisk", Context.MODE_PRIVATE).also { p ->
            marks = p
            // Las de más de 3 días se olvidan (las imágenes de la guía cambian; los logos se vuelven a anotar)
            val now = System.currentTimeMillis(); val e = p.edit(); var drop = false
            for ((k, v) in p.all) { if ((v as? Long)?.let { now - it < 3L * 24 * 3600_000 } == true) marked.add(k) else { e.remove(k); drop = true } }
            if (drop) e.apply()
        }
    private val saveMarks = Runnable {
        val list = synchronized(pendingMarks) { pendingMarks.toList().also { pendingMarks.clear() } }
        if (list.isNotEmpty()) marks?.edit()?.apply { val now = System.currentTimeMillis(); list.forEach { putLong(it, now) } }?.apply()
    }
    private val mainH = android.os.Handler(android.os.Looper.getMainLooper())
    private fun markWhenSaved(key: String) = object : com.bumptech.glide.request.RequestListener<Drawable> {
        override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?, target: com.bumptech.glide.request.target.Target<Drawable>, isFirstResource: Boolean) = false
        override fun onResourceReady(resource: Drawable, model: Any, target: com.bumptech.glide.request.target.Target<Drawable>?, dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean {
            if (marked.add(key)) { pendingMarks.add(key); mainH.removeCallbacks(saveMarks); mainH.postDelayed(saveMarks, 3000) }
            return false
        }
    }

    // Logos de todos los canales, con las recetas de la TV o del celular
    // 05-12 (reporte de trabas del Xiaomi TV: 0,6 s congelado al abrir En vivo armando los pedidos de los ~86 logos de
    // una): de a 6 canales por vuelta del hilo de la pantalla, como las imágenes de la franja. Mismos logos y receta
    private val logoQueue = ArrayDeque<Api.Channel>()
    private var logoCtx: Context? = null
    private var logoTv = true
    private val logoStep = object : Runnable {
        override fun run() {
            val c = logoCtx ?: return
            val rm = Glide.with(c.applicationContext)
            var n = 0
            while (n < 6) {
                val ch = logoQueue.removeFirstOrNull() ?: break
                if (ch.logo == null) continue
                n++
                // Los de la lista van a la memoria (se ven todos al recorrer la guía); los demás tamaños, listos en el
                // disco ya achicados (sin ocupar memoria: se leen del equipo en milisegundos, sin red)
                // 16-12: por el carril de lo de antemano (de a 2): tras instalar son ~140 logos que preparar y antes partían
                // todos juntos, ocupando el procesador y los cupos de Glide justo cuando arranca la app
                if (logoTv) {
                    // prioridad baja (1.9.152): lo que se está mostrando se carga primero. 1.9.180 («extremadamente lite»):
                    // solo el de la lista y el de la franja; los demás tamaños se sacan del disco de Glide al usarlos
                    ImgLane.run { r -> rowLogo(rm, c, ch).priority(LOW).addListener(ImgLane.listener(r)).preload() }
                    val k = "z" + c.dp(92) + ":" + LogoMirror.model(ch.logo!!) + (if (ch.logoFlat) "|f" else "")
                    if (k !in marked) ImgLane.run { r -> zapLogo(rm, c, ch).skipMemoryCache(true).priority(LOW).addListener(markWhenSaved(k)).addListener(ImgLane.listener(r)).preload() }
                } else ImgLane.run { r -> phoneLogo(rm, c, ch).priority(LOW).addListener(ImgLane.listener(r)).preload() }
            }
            if (logoQueue.isEmpty()) logoCtx = null else artHandler.post(this)
        }
    }

    fun preloadLogos(c: Context, channels: List<Api.Channel>, tv: Boolean, recSize: Int = 0) {
        marksOf(c)
        logoCtx = c; logoTv = tv
        logoQueue.clear(); logoQueue.addAll(channels)
        artHandler.removeCallbacks(logoStep); artHandler.post(logoStep)
    }

    // Imágenes de la guía de la franja (TV; las del recuadro de arriba, EpgArt). Se llama al llegar la guía y cada minuto (cuando cambia
    // el programa); las ya pedidas no se repiten (Glide las tiene en disco).
    private val done = java.util.Collections.synchronizedSet(HashSet<String>())
    // 05-12 (reportes de trabas al volver a En vivo: 0,6 s en el TV box): de a 6 canales por vuelta del hilo de la
    // pantalla, no los ~86 de una. Mismas imágenes y misma receta; entre medio la pantalla sigue respondiendo
    private val artQueue = ArrayDeque<Api.Channel>()
    private var artCtx: Context? = null
    private val artHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val artStep = object : Runnable {
        override fun run() {
            val c = artCtx ?: return
            val rm = Glide.with(c.applicationContext)
            var n = 0
            while (n < 6) {
                val ch = artQueue.removeFirstOrNull() ?: break
                n++
                val u = artOf(ch) ?: continue
                if (!done.add(u)) continue
                val k = "a" + c.dp(196) + ":" + u
                if (k in marked) continue // ya está en el disco (1.9.235)
                // Solo al disco (son grandes: en memoria desplazarían a los logos); al mostrarlas salen del equipo, sin red
                // 16-12: por el carril de lo de antemano (de a 2): antes las ~70 se encolaban de una y ocupaban los cupos de Glide
                ImgLane.run { r -> zapArt(rm, c, u).skipMemoryCache(true).priority(LOW).addListener(markWhenSaved(k)).addListener(ImgLane.listener(r)).preload() } // la del recuadro de arriba la tiene EpgArt (1.9.131)
            }
            if (artQueue.isEmpty()) artCtx = null else artHandler.post(this)
        }
    }

    fun preloadArt(c: Context, channels: List<Api.Channel>) {
        marksOf(c)
        artCtx = c
        artQueue.clear(); artQueue.addAll(channels)
        artHandler.removeCallbacks(artStep); artHandler.post(artStep)
    }
}
