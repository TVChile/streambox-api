package dev.tvchile.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import dev.tvchile.app.tv.TvActivity

// "¿En qué dispositivo estás?" como en Nuvio (device.js): el usuario elige TV o celular y la app abre la
// interfaz que corresponde. Se guarda en el equipo (SharedPreferences "tv", clave "uiMode": "tv" | "phone").
// Sin elegir nada, manda el lanzador (en TV abre TvActivity, en celular MainActivity).
object Device {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)
    // 03-12 (pedido del usuario: «en Samsung, el celular normal en modo celular y en DeX en modo TV; que DeX mande siempre
    // por defecto, pero si lo cambio en Configuración, que lo recuerde»): en DeX vale otra elección aparte («uiModeDex»,
    // TV si nunca se cambió); fuera de DeX, la de siempre («uiMode»)
    fun mode(ctx: Context): String? =
        if (isDex(ctx)) prefs(ctx).getString("uiModeDex", "tv") else prefs(ctx).getString("uiMode", null)

    /** Samsung DeX encendido (la forma que documenta Samsung: el campo «semDesktopModeEnabled» de la configuración).
     *  En otros equipos el campo no existe → false. */
    fun isDex(ctx: Context): Boolean = dexOverride ?: runCatching {
        val cfg = ctx.resources.configuration
        val c = cfg.javaClass
        c.getField("SEM_DESKTOP_MODE_ENABLED").getInt(c) == c.getField("semDesktopModeEnabled").getInt(cfg)
    }.getOrDefault(false)
    @Volatile var dexOverride: Boolean? = null // solo pruebas

    // 27-12 (pedido del usuario: «en versión celular la ficha, catálogo, búsqueda no permita rotar la pantalla a horizontal;
    // en el reproductor de tv y vod claro que sí»): las pantallas del celular van siempre verticales. En vivo
    // (PhoneLiveActivity) y PlayerActivity siguen girando. Solo celulares: una tablet, DeX o una TV box con la interfaz
    // del celular siguen como estaban
    fun lockPortrait(a: Activity) {
        val mine = a is MainActivity || a.javaClass == dev.tvchile.app.family.FamilyActivity::class.java ||
            (a.javaClass.name.startsWith("dev.tvchile.app.phone.") && a !is dev.tvchile.app.phone.PhoneLiveActivity)
        if (!mine) return
        val want = if (isHandset(a)) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (a.requestedOrientation != want) runCatching { a.requestedOrientation = want }
    }
    private fun isHandset(ctx: Context): Boolean {
        val pm = ctx.packageManager
        return !isDex(ctx) && ctx.resources.configuration.smallestScreenWidthDp < 600 &&
            pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_SENSOR_ACCELEROMETER) && // una TV box no lo trae
            !pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    }

    // Al volver a una pantalla o al entrar/salir de DeX con la app abierta: si la interfaz que corresponde es la otra, se
    // cambia (las pantallas reciben el cambio de DeX sin rearmarse: «uiMode» en configChanges). El reproductor y lo que no
    // es de una interfaz no se tocan
    fun enforce(a: Activity) {
        if (a.isFinishing || a.isDestroyed) return
        val n = a.javaClass.name
        val tvSide = n.startsWith("dev.tvchile.app.tv.")
        val phoneSide = a is MainActivity || n.startsWith("dev.tvchile.app.phone.")
        when (mode(a)) {
            "tv" -> if (phoneSide) go(a, TvActivity::class.java)
            "phone" -> if (tvSide) go(a, MainActivity::class.java)
        }
    }

    // Al abrir cada interfaz: si el usuario eligió la otra, se cambia a esa (sin bucles: cada una revisa lo contrario)
    fun redirectIfNeeded(a: Activity): Boolean {
        val m = mode(a)
        if (m == "tv" && a !is TvActivity) { go(a, TvActivity::class.java); return true }
        if (m == "phone" && a !is MainActivity) { go(a, MainActivity::class.java); return true }
        return false
    }

    // Configuración (menú lateral de la TV y barra inferior del celular): el dispositivo y la prueba de VidRift
    fun showSettings(a: Activity) {
        val player = a.getSharedPreferences("player", Context.MODE_PRIVATE)
        val vr = player.getBoolean("vrFirst", false)
        // «Probar VidRift primero» solo en modo prueba (1.9.182, pedido del usuario: las fuentes no se muestran salvo en
        // modo prueba; se activa en la Configuración de la TV, OK 7 veces sobre «Versión instalada»)
        val test = player.getBoolean("testMode", false)
        val items = listOfNotNull("device", if (test) "vidrift" else null, "light", "update")
        val labels = items.map { when (it) {
            "device" -> "¿En qué dispositivo estás?"
            "vidrift" -> "Probar VidRift primero: " + if (vr) "Sí" else "No"
            "light" -> "Modo liviano para TV lenta: " + lightLabel(a)
            else -> "Buscar actualizaciones (versión ${BuildConfig.VERSION_NAME})"
        } }
        NvDialog.build(a, "Configuración")
            .options(labels) { which ->
                val it = items[which]
                if (it == "device") showPicker(a)
                else if (it == "update") Updater.checkNow(a) // 1.9.172: revisar a mano si hay una versión nueva
                else if (it == "light") showLight(a)
                else {
                    // Solo en este equipo: las películas y series se piden primero a VidRift (audio latino + inglés);
                    // si no lo tiene en latino, sigue con Nuve+ como siempre
                    player.edit().putBoolean("vrFirst", !vr).apply()
                    android.widget.Toast.makeText(a, if (!vr) "Listo: VidRift va primero en este equipo" else "Listo: VidRift vuelve a su lugar", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .button("Cerrar")
            .show()
    }

    // Modo liviano para TV lentas (1.9.170): Automático (lo normal), Siempre o Nunca
    private fun lightLabel(a: Activity): String {
        val on = dev.tvchile.app.tv.LiveLight.isOn(a)
        return when (dev.tvchile.app.tv.LiveLight.mode(a)) {
            "on" -> "Siempre"
            "off" -> "Nunca"
            else -> if (on) "Automático (encendido en esta TV)" else "Automático (apagado en esta TV)"
        }
    }
    private fun showLight(a: Activity) {
        val opciones = listOf("Automático (recomendado): se enciende solo si esta TV no da abasto",
            "Siempre: los canales en vivo hasta 720p, más livianos", "Nunca: siempre la mejor calidad")
        val modes = arrayOf("auto", "on", "off")
        NvDialog.build(a, "Modo liviano para TV lenta")
            .options(opciones, modes.indexOf(dev.tvchile.app.tv.LiveLight.mode(a)).coerceAtLeast(0)) { which ->
                dev.tvchile.app.tv.LiveLight.setMode(a, modes[which])
                // Elegir «Automático» de nuevo vuelve a medir desde cero en esta TV
                if (which == 0) a.getSharedPreferences("player", Context.MODE_PRIVATE).edit().remove("lightAuto").apply()
                android.widget.Toast.makeText(a, "Listo: se aplica al volver a abrir En vivo", android.widget.Toast.LENGTH_LONG).show()
            }
            .button("Cerrar")
            .show()
    }

    fun showPicker(a: Activity) {
        val opciones = listOf("TV", "Celular o tablet") // 02-12: sin «Computador» (pedido del usuario)
        val cur = when (mode(a)) { "tv" -> 0; "phone" -> 1; else -> -1 }
        val dex = isDex(a)
        NvDialog.build(a, if (dex) "¿Qué interfaz usar en DeX?" else "¿En qué dispositivo estás?")
            .options(opciones, cur, listOf(R.drawable.ic_dev_tv, R.drawable.ic_dev_phone)) { which ->
                val m = if (which == 0) "tv" else "phone"
                prefs(a).edit().putString(if (dex) "uiModeDex" else "uiMode", m).apply() // en DeX se recuerda aparte
                val target = if (m == "tv") TvActivity::class.java else MainActivity::class.java
                if (a.javaClass == target) a.recreate() else go(a, target)
            }
            .button("Cancelar")
            .show()
    }

    private fun go(a: Activity, target: Class<out Activity>) {
        a.startActivity(Intent(a, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        a.finish()
    }
}
