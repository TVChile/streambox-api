package dev.tvchile.app

import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.HttpException
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.load.model.stream.HttpGlideUrlLoader
import com.bumptech.glide.util.ContentLengthInputStream
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// 22-11 (optimización): Glide baja las imágenes (logos, pósters, fondos, guía) DIRECTO con OkHttp, sin pasar por
// HttpURLConnection + OkUrlFactory (la capa intermedia de Android). Mismo cliente de la app (Net.client: DNS para sitios
// bloqueados y conexiones guardadas), mismo tiempo de espera que Glide usaba (2,5 s por defecto) y los mismos errores
// (HttpException con el código), así LiveImages.netGlitch sigue funcionando igual. Se pide cancelar de verdad: si la
// imagen ya no hace falta (se movió el foco), se corta la conexión. 0 peticiones nuevas.
object OkGlide {
    // 1.9.333 (el usuario con foto de «Gambito de dama» en el celular: sin fondo ni logo; «las imágenes tardan un exceso»):
    // con 2,5 s para conectar y entre bytes, con wifi débil el fondo (~700 KB) y el logo fallaban y no volvían a pedirse:
    // la ficha quedaba vacía para siempre. Ahora se espera hasta 8 s: tarde, pero llegan. 0 peticiones nuevas.
    const val MIN_TIMEOUT_MS = 8000
    private val clients = ConcurrentHashMap<Int, OkHttpClient>()
    // 16-12: por el cliente de imágenes (Net.imageClient: conexiones propias vigiladas con ping y la medición ImgStat)
    private fun clientFor(ms: Int): OkHttpClient = clients.getOrPut(ms) {
        Net.imageClient.newBuilder().connectTimeout(ms.toLong(), TimeUnit.MILLISECONDS).readTimeout(ms.toLong(), TimeUnit.MILLISECONDS).build()
    }

    /** Lo llama App.onCreate, después de Glide.init */
    fun install(glide: com.bumptech.glide.Glide) {
        glide.registry.replace(GlideUrl::class.java, InputStream::class.java, Factory())
        runCatching { SvgDecoder.install(glide, glide.context.resources) } // 07-12: logos en SVG
    }

    class Factory : ModelLoaderFactory<GlideUrl, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> = Loader()
        override fun teardown() {}
    }

    private class Loader : ModelLoader<GlideUrl, InputStream> {
        override fun buildLoadData(model: GlideUrl, width: Int, height: Int, options: Options) =
            ModelLoader.LoadData(model, Fetcher(model, (options.get(HttpGlideUrlLoader.TIMEOUT) ?: 2500).coerceAtLeast(MIN_TIMEOUT_MS)))
        override fun handles(model: GlideUrl) = true
    }

    private class Fetcher(private val url: GlideUrl, private val timeoutMs: Int) : DataFetcher<InputStream> {
        @Volatile private var call: Call? = null
        private var resp: Response? = null
        private var stream: InputStream? = null

        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            val b = Request.Builder().url(url.toStringUrl())
            for ((k, v) in url.headers) b.header(k, v)
            try {
                val c = clientFor(timeoutMs).newCall(b.build())
                call = c
                val r = c.execute()
                resp = r
                val body = r.body()
                if (!r.isSuccessful || body == null) {
                    callback.onLoadFailed(HttpException(r.message(), r.code()))
                    return
                }
                // 16-12 (el usuario: «los pósters demoran demasiado»): una página (HTML) en vez de imagen falla al tiro, sin
                // bajarla entera ni intentar abrirla como imagen; así parte enseguida la imagen de respaldo. Pasaba con las
                // copias livianas de pósters de Pages que ya no estaban (Pages responde su página de inicio con 200)
                val type = r.header("Content-Type").orEmpty()
                if (type.startsWith("text/html")) {
                    if (url.toStringUrl().contains("/home/p/")) dev.tvchile.app.tv.PosterMirror.broken()
                    callback.onLoadFailed(HttpException("No es una imagen ($type)", 415))
                    return
                }
                val s = ContentLengthInputStream.obtain(body.byteStream(), body.contentLength())
                stream = s
                callback.onDataReady(s)
            } catch (e: IOException) {
                callback.onLoadFailed(HttpException("Failed to connect or obtain data", -1, e))
            }
        }

        override fun cleanup() {
            runCatching { stream?.close() }
            runCatching { resp?.body()?.close() }
        }
        override fun cancel() { call?.cancel() }
        override fun getDataClass(): Class<InputStream> = InputStream::class.java
        override fun getDataSource(): DataSource = DataSource.REMOTE
    }
}
