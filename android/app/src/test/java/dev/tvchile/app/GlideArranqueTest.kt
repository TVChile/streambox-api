package dev.tvchile.app

import com.bumptech.glide.load.engine.executor.GlideExecutor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 17-12: cierre real de la 1.9.485 («ClassCastException: prestartGlide$noop cannot be cast to DecodeJob»): para dejar
// creados los hilos de Glide se ponía un trabajo vacío en su fila, que ordena comparando los trabajos entre sí; si quedaba
// esperando y llegaba una imagen, la app se cerraba. Ahora los hilos se crean sin poner nada en la fila
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GlideArranqueTest {
    private fun set(name: String, v: Any?) = App::class.java.getDeclaredField(name).apply { isAccessible = true }.set(null, v)

    @Test fun losHilosSeCreanSinTrabajosEnLaFila() {
        val disk = GlideExecutor.newDiskCacheBuilder().setThreadCount(3).build()
        val source = GlideExecutor.newSourceBuilder().setThreadCount(8).build()
        set("diskExec", disk); set("sourceExec", source)
        App.prestartGlide()
        fun pool(e: Any) = e.javaClass.declaredFields.first { java.util.concurrent.Executor::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(e) as java.util.concurrent.ThreadPoolExecutor
        val d = pool(disk); val s = pool(source)
        assertEquals("hilos de disco", 3, d.poolSize)
        assertEquals("hilos de red", 4, s.poolSize)
        assertTrue("quedó algo en la fila", d.queue.isEmpty() && s.queue.isEmpty())
        disk.shutdownNow(); source.shutdownNow()
    }
}
