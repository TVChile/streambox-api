package dev.tvchile.app

import android.app.Application
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.load.engine.cache.DiskLruCacheFactory
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator
import java.io.File

// Ajustes de Glide para que logos e imágenes salgan al instante (1.9.110, pedido del usuario):
// - Disco en filesDir/glide (500 MB): no está en la caché del sistema, así que Android no lo borra cuando falta
//   espacio; lo bajado una vez queda (Glide solo descarta lo más viejo si se llena).
// - Memoria: el doble de pantallas que el valor por defecto, para que entren los logos de toda la guía.
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Perf.mark("app")
        dev.tvchile.app.tv.LogoMirror.init(this) // copias de los logos en Pages: las que fallaron hace poco
        dev.tvchile.app.tv.LiveLevel.init(this) // volumen parejo de En vivo: lo ya medido en este equipo (11-11)
        Updater.init(this) // la app se actualiza sola (1.9.146)
        val mem = MemorySizeCalculator.Builder(this).setMemoryCacheScreens(4f).build()
        // 1.9.174 (pedido del usuario: «optimizar el uso de RAM»): con topes fijos. «4 pantallas» en una TV que dice ser
        // 4K eran ~130 MB; los logos de toda la guía caben de sobra en 24 MB (12 en equipos de poca RAM). Las imágenes
        // reusables (bitmap pool), como mucho 8 MB (4)
        val weak = dev.tvchile.app.tv.LiveLight.weakDevice(this)
        val memCap = (if (weak) 12L else 24L) * 1024 * 1024
        val poolCap = (if (weak) 4L else 8L) * 1024 * 1024
        Glide.init(this, GlideBuilder()
            .setDiskCache(DiskLruCacheFactory({ File(filesDir, "glide") }, 500L * 1024 * 1024))
            .setMemoryCache(LruResourceCache(minOf(mem.memoryCacheSize.toLong(), memCap)))
            .setBitmapPool(com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool(minOf(mem.bitmapPoolSize.toLong(), poolCap)))
            // Imágenes con la mitad de memoria (1.9.152): RGB_565 en las que no tienen transparencia; Glide pasa solo a
            // ARGB_8888 en los logos con fondo transparente. Los fondos a pantalla completa piden ARGB (sin bandas)
            .setDefaultRequestOptions(com.bumptech.glide.request.RequestOptions().format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565)))
        Perf.mark("appLista")
    }

    // Con la app atrás, se sueltan las imágenes guardadas en memoria (se vuelven a leer del equipo al volver) (1.9.174).
    // Glide suelta las suyas solo
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            dev.tvchile.app.tv.EpgArt.trim(level)
            dev.tvchile.app.tv.WhiteLogos.trim()
        }
    }
}
