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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Logos blancos de los canales (1.9.110, pedido del usuario): se bajan UNA vez y quedan guardados en el equipo para
// siempre (filesDir/wlogo/<id>_<versión>.png, ya sin el borde transparente). Solo se vuelven a bajar si se sube otro en
// /tv (cambia la versión ?v= de la dirección); el viejo se borra. Al abrir En vivo se cargan en memoria los guardados
// (y se bajan los que falten, de a uno), así el logo del hero sale al instante, sin esperar a Glide ni a la red.
// Consumo: 1 petición por logo y por versión, una sola vez en la vida de la app (antes, cada vez que Glide lo perdía).
object WhiteLogos {
    private val mem = ConcurrentHashMap<String, Bitmap>()
    private val io = LowPriority.idle1(LowPriority.factory("wlogo")) // prioridad baja (1.9.173); se apaga solo sin trabajo (1.9.183)
    private val main = Handler(Looper.getMainLooper())

    private fun dir(ctx: Context) = File(ctx.filesDir, "wlogo").apply { mkdirs() }
    private fun ver(url: String) = Regex("[?&]v=([^&]+)").find(url)?.groupValues?.get(1)?.filter { it.isLetterOrDigit() } ?: "0"
    private fun name(ch: Api.Channel) = "${ch.id}_${ver(ch.whiteLogo ?: "")}.png"

    // En memoria o, si no, del archivo guardado (es chico: ≤ 160 px de alto). null si todavía no se bajó.
    fun cached(ctx: Context, ch: Api.Channel): Bitmap? {
        if (ch.whiteLogo == null) return null
        val n = name(ch)
        mem[n]?.let { return it }
        val f = File(dir(ctx), n)
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.path)?.also { mem[n] = it }
    }

    // Lo baja (una vez), lo recorta y lo guarda; borra versiones viejas del mismo canal. Corre en el hilo de fondo.
    private fun fetch(ctx: Context, ch: Api.Channel): Bitmap? {
        cached(ctx, ch)?.let { return it }
        val url = ch.whiteLogo ?: return null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000
            val bytes = try { if (c.responseCode != 200) return null; c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val t = trimTransparent(bmp)
            val d = dir(ctx); val n = name(ch)
            val tmp = File(d, "$n.tmp")
            tmp.outputStream().use { t.compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(File(d, n))
            d.listFiles()?.forEach { if (it.name.startsWith("${ch.id}_") && it.name != n) { forget(it.name); it.delete() } }
            mem[n] = t; t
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
            channels.filter { it.whiteLogo != null }.forEach { fetch(app, it) }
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
    fun prepare(ctx: Context, ch: Api.Channel, maxW: Int, maxH: Int) { cached(ctx, ch)?.let { sized(ch, it, maxW, maxH) } }

    // Achicado una sola vez por tamaño (queda en memoria junto al original)
    private fun sized(ch: Api.Channel, b: Bitmap, maxW: Int, maxH: Int): Bitmap {
        if (maxH <= 0) return b
        val key = "${name(ch)}@${maxW}x$maxH"
        return mem[key] ?: AreaScale.fit(b, if (maxW in 1 until Int.MAX_VALUE) maxW else Int.MAX_VALUE, maxH).also { mem[key] = it }
    }

    // Quita de la memoria el logo y sus versiones achicadas
    private fun forget(n: String) { mem.keys.removeAll { it == n || it.startsWith("$n@") } }

    fun clear(iv: ImageView) { iv.tag = null; iv.setImageDrawable(null) }

    // Android pide memoria o la app quedó atrás (1.9.174): se sueltan todos (se vuelven a leer del equipo al mostrarlos)
    fun trim() { mem.clear() }
}
