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
        dev.tvchile.app.tv.LiveLevel.init(this) // volumen parejo de En vivo: lo ya medido en este equipo (11-11)
        Updater.init(this) // la app se actualiza sola (1.9.146)
        val mem = MemorySizeCalculator.Builder(this).setMemoryCacheScreens(4f).build()
        Glide.init(this, GlideBuilder()
            .setDiskCache(DiskLruCacheFactory({ File(filesDir, "glide") }, 500L * 1024 * 1024))
            .setMemoryCache(LruResourceCache(mem.memoryCacheSize.toLong()))
            // Imágenes con la mitad de memoria (1.9.152): RGB_565 en las que no tienen transparencia; Glide pasa solo a
            // ARGB_8888 en los logos con fondo transparente. Los fondos a pantalla completa piden ARGB (sin bandas)
            .setDefaultRequestOptions(com.bumptech.glide.request.RequestOptions().format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565)))
    }
}
