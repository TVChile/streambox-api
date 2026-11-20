package dev.tvchile.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import java.util.WeakHashMap

/**
 * Tamaño de letra de toda la app (1.9.231, pedido del usuario: la usa gente mayor). Configuración → «Tamaño de letra»:
 * Normal / Grande / Muy grande. Agranda todos los textos que van en sp (la escala de letra de Android), en la TV y en el
 * celular, encima de lo que ya tenga elegido el equipo. Al cambiarlo, cada pantalla abierta se vuelve a armar sola al
 * volver a ella. Se guarda en el equipo (prefs `player`/`textSize`). 0 peticiones.
 */
object TextSize {
    val NAMES = listOf("Normal", "Grande", "Muy grande")
    private val FACTORS = floatArrayOf(1f, 1.12f, 1.25f)
    private val built = WeakHashMap<Activity, Float>() // con qué tamaño se armó cada pantalla

    fun get(ctx: Context): Int = ctx.getSharedPreferences("player", Context.MODE_PRIVATE).getInt("textSize", 0).coerceIn(0, FACTORS.size - 1)
    fun set(ctx: Context, i: Int) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putInt("textSize", i).apply()
    fun factor(ctx: Context): Float = FACTORS[get(ctx)]

    /** La configuración con la letra agrandada (se llama desde attachBaseContext de cada pantalla). */
    fun apply(base: Context, config: Configuration = Configuration(base.resources.configuration)): Configuration {
        config.fontScale = base.resources.configuration.fontScale * factor(base)
        return config
    }

    fun wrap(base: Context): Context = if (factor(base) == 1f) base else base.createConfigurationContext(apply(base))

    /** Pantallas que ya estaban abiertas al cambiar el tamaño: se rearman al volver a ellas. */
    fun install(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(a: Activity, b: Bundle?) { built[a] = factor(a) }
        override fun onActivityResumed(a: Activity) { val f = built[a]; if (f != null && f != factor(a)) { built[a] = factor(a); a.recreate() } }
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) { built.remove(a) }
    })
}
