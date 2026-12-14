package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.lang.ref.WeakReference

// 10-12 (pedido del usuario: «testing a full… usuarios con dispositivos con poca memoria»). Los reportes de la TV box
// SDMC (1.9.419) traían la memoria en 93 % a los 10 min y SIN bajar al soltar las imágenes: algo queda retenido. Esta
// prueba abre y cierra cada pantalla varias veces (como alguien que entra y sale de fichas, búsqueda y En vivo),
// la navega un poco, la cierra, fuerza la limpieza de memoria y cuenta cuántas pantallas cerradas siguen vivas.
// Una pantalla cerrada que sigue viva arrastra todas sus vistas e imágenes: en un equipo de 256 MB eso es el cierre.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class FugasTest {
    private lateinit var api: ApiDeMentira
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val loop get() = shadowOf(Looper.getMainLooper())

    @Before fun preparar() {
        api = ApiDeMentira(true).also { it.start() }
        java.io.File(ctx.filesDir, "home_cache.json").delete(); java.io.File(ctx.filesDir, "home3_cache.bin").delete()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After fun cerrar() { api.stop() }

    private fun esperar(ms: Long) {
        val until = System.currentTimeMillis() + ms
        do { loop.idleFor(java.time.Duration.ofMillis(minOf(ms, 120))); Thread.sleep(10) } while (System.currentTimeMillis() < until)
    }

    private fun teclas(a: Activity, vararg codes: Int) {
        for (code in codes) {
            val now = SystemClock.uptimeMillis()
            runCatching {
                a.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
                a.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
            }
            loop.idle()
        }
    }

    /** Abre la pantalla, la usa, la cierra y devuelve una referencia débil a ella. */
    private fun <T : Activity> usarYCerrar(cls: Class<T>, intent: Intent?, uso: (Activity) -> Unit): WeakReference<Activity> {
        val c = if (intent != null) Robolectric.buildActivity(cls, intent) else Robolectric.buildActivity(cls)
        c.setup(); esperar(2500)
        val ref = WeakReference<Activity>(c.get())
        uso(c.get()); esperar(800)
        c.pause().stop().destroy(); loop.idle(); esperar(400)
        return ref
    }

    private fun limpiar() {
        org.robolectric.shadows.ShadowToast.reset() // Robolectric guarda los avisos mostrados (y con ellos su pantalla)
        repeat(4) { System.gc(); System.runFinalization(); esperar(150) }
    }

    /** Volcado de memoria (por reflexión: las clases de administración de Java no están en el classpath de Android). */
    private fun volcar(file: String) {
        val mf = Class.forName("java.lang.management.ManagementFactory", true, ClassLoader.getSystemClassLoader())
        val ifc = Class.forName("com.sun.management.HotSpotDiagnosticMXBean", true, ClassLoader.getSystemClassLoader())
        val bean = mf.getMethod("getPlatformMXBean", Class::class.java).invoke(null, ifc)
        ifc.getMethod("dumpHeap", String::class.java, Boolean::class.javaPrimitiveType).invoke(bean, file, true)
    }

    /** Busca desde los campos estáticos de las clases de la app un camino hasta la pantalla (qué la retiene). */
    private fun camino(target: Any): String {
        val cl = target.javaClass.classLoader!!
        val dir = java.io.File("build/tmp/kotlin-classes/release")
        val names = dir.walkTopDown().filter { it.name.endsWith(".class") }.map { it.relativeTo(dir).path.removeSuffix(".class").replace('/', '.') }.toList()
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        data class N(val o: Any, val path: String, val d: Int)
        val q = ArrayDeque<N>()
        for (n in names) {
            val c = runCatching { Class.forName(n, false, cl) }.getOrNull() ?: continue
            for (f in runCatching { c.declaredFields }.getOrDefault(emptyArray())) {
                if (!java.lang.reflect.Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val v = runCatching { f.isAccessible = true; f.get(null) }.getOrNull() ?: continue
                q.add(N(v, "${c.simpleName}.${f.name}", 0))
            }
        }
        for (t in Thread.getAllStackTraces().keys) q.add(N(t, "hilo «${t.name}»", 0))
        q.add(N(Looper.getMainLooper().queue, "cola del hilo principal", 0))
        q.add(N(ctx, "app", 0))
        for (svc in listOf(Context.CONNECTIVITY_SERVICE, Context.AUDIO_SERVICE, Context.DISPLAY_SERVICE, Context.INPUT_METHOD_SERVICE, Context.ACTIVITY_SERVICE))
            runCatching { ctx.getSystemService(svc) }.getOrNull()?.let { q.add(N(it, "servicio $svc", 0)) }
        val found = ArrayList<String>()
        while (q.isNotEmpty() && found.size < 4) {
            val (o, path, d) = q.removeFirst()
            if (o === target) { found += path; continue }
            if (seen.put(o, true) != null || d > 12) continue
            val k = o.javaClass
            if (k.isArray) { if (!k.componentType.isPrimitive) (o as Array<*>).forEachIndexed { i, v -> if (v != null && i < 5000) q.add(N(v, "$path[$i]", d + 1)) }; continue }
            if (k.name.startsWith("java.lang.String") || k.name.startsWith("java.lang.Class")) continue
            var cc: Class<*>? = k
            while (cc != null && cc != Any::class.java) {
                for (f in runCatching { cc.declaredFields }.getOrDefault(emptyArray())) {
                    if (java.lang.reflect.Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    if (java.lang.ref.Reference::class.java.isAssignableFrom(cc) && f.name == "referent") continue
                    val v = runCatching { f.isAccessible = true; f.get(o) }.getOrNull() ?: continue
                    q.add(N(v, "$path.${f.name}", d + 1))
                }
                cc = cc.superclass
            }
        }
        return if (found.isEmpty()) "(no se encontró desde los estáticos de la app)" else found.joinToString("  ||  ")
    }

    @Test fun pantallasCerradasSeLiberan() {
        val down = KeyEvent.KEYCODE_DPAD_DOWN; val right = KeyEvent.KEYCODE_DPAD_RIGHT
        val casos = listOf<Pair<String, () -> WeakReference<Activity>>>(
            "Catálogo" to { usarYCerrar(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)) { teclas(it, down, down, right, right, down) } },
            "Ficha serie" to { usarYCerrar(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747")) { teclas(it, down, down, right, right) } },
            "Ficha película" to { usarYCerrar(DetailActivity::class.java, Intent().putExtra("type", "movie").putExtra("id", "tt22084616")) { teclas(it, down, right) } },
            "Búsqueda" to { usarYCerrar(SearchActivity::class.java, null) { teclas(it, KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_H, KeyEvent.KEYCODE_E); esperar(1500); teclas(it, right, right, down) } },
            "Configuración" to { usarYCerrar(SettingsActivity::class.java, null) { teclas(it, down, right, down) } },
            "Reproductor" to { usarYCerrar(dev.tvchile.app.PlayerActivity::class.java, Intent(ctx, dev.tvchile.app.PlayerActivity::class.java)
                .putExtra(dev.tvchile.app.PlayerActivity.EXTRA_REQUEST, org.json.JSONObject().put("api", "http://127.0.0.1:9").put("path", "/movies/tt1").put("title", "Prueba").toString())) { teclas(it, KeyEvent.KEYCODE_DPAD_CENTER, down, right) } },
            "Juegos" to { ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putBoolean("testMode", true).putBoolean("showGames", true).commit()
                usarYCerrar(GamesActivity::class.java, null) { teclas(it, right, down, right) } },
            "Trivia" to { usarYCerrar(TriviaActivity::class.java, null) { teclas(it, KeyEvent.KEYCODE_DPAD_CENTER, down, KeyEvent.KEYCODE_DPAD_CENTER) } },
            "En vivo" to { ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit(); usarYCerrar(LiveActivity::class.java, null) { teclas(it, KeyEvent.KEYCODE_DPAD_CENTER); esperar(1200); teclas(it, down, down, KeyEvent.KEYCODE_MENU, down) } },
        )
        revisar(casos)
    }

    // Las del celular (otra interfaz, mismas reglas)
    @Test @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi") fun pantallasDelCelularSeLiberan() {
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("uiMode", "phone").commit()
        val down = KeyEvent.KEYCODE_DPAD_DOWN
        revisar(listOf<Pair<String, () -> WeakReference<Activity>>>(
            "Inicio celular" to { usarYCerrar(dev.tvchile.app.MainActivity::class.java, null) { teclas(it, down, down) } },
            "Ficha celular" to { usarYCerrar(dev.tvchile.app.phone.PhoneDetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747")) { teclas(it, down) } },
            "Búsqueda celular" to { usarYCerrar(dev.tvchile.app.phone.PhoneSearchActivity::class.java, null) { teclas(it, KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_H); esperar(1500) } },
            "Configuración celular" to { usarYCerrar(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, null) { teclas(it, down) } },
            "En vivo celular" to { ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit(); usarYCerrar(dev.tvchile.app.phone.PhoneLiveActivity::class.java, null) { esperar(1000); teclas(it, down) } },
        ))
    }

    private fun revisar(casos: List<Pair<String, () -> WeakReference<Activity>>>) {
        val vivas = ArrayList<String>()
        for ((nombre, abrir) in casos) {
            val refs = (1..3).map { abrir() }
            limpiar()
            val n = refs.count { it.get() != null }
            println("FUGA $nombre: $n de 3 siguen en memoria tras cerrarse")
            if (n > 0) { vivas += "$nombre: $n de 3 cerradas siguen en memoria"; refs.firstNotNullOfOrNull { it.get() }?.let { println("FUGA camino de $nombre: " + camino(it)) }
                System.getProperty("fugasDump")?.let { d -> volcar("$d/${nombre.replace(' ', '_')}.hprof"); println("FUGA volcado $d") } }
        }
        val rt = Runtime.getRuntime()
        println("FUGA memoria usada al final: ${(rt.totalMemory() - rt.freeMemory()) shr 20} MB")
        assertTrue(vivas.joinToString("\n"), vivas.isEmpty())
    }
}
