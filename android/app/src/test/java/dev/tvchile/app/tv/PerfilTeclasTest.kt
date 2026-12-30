package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 10-12 (el usuario: «sigue faltando fluidez en TV box lentas»): perfil del hilo de la pantalla mientras se navega con
// el control. Un hilo aparte toma la pila del hilo principal cada ~1 ms y se suma qué métodos de la app aparecen
// (inclusivo: cualquier parte de la pila; propio: el más profundo de la app). Solo corre con -Pperfil=1.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PerfilTeclasTest {
    private lateinit var api: ApiDeMentira
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val loop get() = shadowOf(Looper.getMainLooper())

    @Before fun preparar() {
        assumeTrue(System.getProperty("perfil") != null)
        api = ApiDeMentira(true).also { it.start() }
        val cw = JSONArray().put(JSONObject().put("id", "pp0903747").put("type", "series").put("title", "Breaking Bad").put("pos", 1260.0).put("dur", 2820.0).put("season", 2).put("episode", 5))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().clear().putString("continue", cw.toString()).commit()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }
    @After fun cerrar() { if (::api.isInitialized) api.stop() }

    private fun esperar(ms: Long) {
        val until = System.currentTimeMillis() + ms
        do { loop.idleFor(java.time.Duration.ofMillis(minOf(ms, 120))); Thread.sleep(15) } while (System.currentTimeMillis() < until)
    }
    private val DIRS = mapOf(KeyEvent.KEYCODE_DPAD_UP to View.FOCUS_UP, KeyEvent.KEYCODE_DPAD_DOWN to View.FOCUS_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT to View.FOCUS_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to View.FOCUS_RIGHT)
    private fun tecla(a: Activity, code: Int, rep: Int = 0) {
        val now = SystemClock.uptimeMillis()
        if (!a.dispatchKeyEvent(KeyEvent(now, now + rep * 110L, KeyEvent.ACTION_DOWN, code, rep))) DIRS[code]?.let { d -> a.window.decorView.findFocus()?.focusSearch(d)?.requestFocus(d) }
        a.dispatchKeyEvent(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        loop.idle()
    }

    class Muestras(val hilo: Thread) {
        val incl = HashMap<String, Int>(); val propio = HashMap<String, Int>(); val hoja = HashMap<String, Int>()
        @Volatile var activo = false; var total = 0
        private val t = Thread {
            while (true) {
                if (activo) {
                    val st = hilo.stackTrace
                    synchronized(this) {
                        total++
                        val vistos = HashSet<String>(); var deepest: String? = null
                        for (f in st) {
                            if (!f.className.startsWith("dev.tvchile")) continue
                            val k = f.className.substringAfterLast('.') + "." + f.methodName
                            if (deepest == null) deepest = k
                            if (vistos.add(k)) incl[k] = (incl[k] ?: 0) + 1
                        }
                        propio[deepest ?: "(fuera de la app)"] = (propio[deepest ?: "(fuera de la app)"] ?: 0) + 1
                        st.firstOrNull { !it.className.startsWith("java.lang.Thread") }?.let { f -> val k = f.className + "." + f.methodName; hoja[k] = (hoja[k] ?: 0) + 1 }
                    }
                }
                try { Thread.sleep(1) } catch (_: InterruptedException) { return@Thread }
            }
        }.also { it.isDaemon = true; it.start() }
        fun informe(nombre: String) = synchronized(this) {
            fun top(m: Map<String, Int>, n: Int) = m.entries.sortedByDescending { it.value }.take(n).joinToString("\n") { "   ${it.value * 100 / maxOf(1, total)}%  ${it.key}" }
            "==== PERFIL $nombre ($total muestras)\n-- inclusivo:\n${top(incl, 40)}\n-- propio (app más profunda):\n${top(propio, 25)}\n-- hoja:\n${top(hoja, 15)}"
        }.also { t.interrupt() }
    }

    private fun perfil(nombre: String, accion: () -> Unit) {
        val m = Muestras(Thread.currentThread())
        val t0 = System.nanoTime(); m.activo = true
        accion()
        m.activo = false
        println(m.informe(nombre) + "\n   tiempo total ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    @Test fun catalogo() {
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup(); esperar(6000)
        val a = c.get()
        perfil("catálogo abajo/arriba/derecha") {
            repeat(3) {
                repeat(8) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, it) }
                repeat(10) { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, it) }
                repeat(8) { tecla(a, KeyEvent.KEYCODE_DPAD_UP, it) }
                repeat(10) { tecla(a, KeyEvent.KEYCODE_DPAD_LEFT, it) }
            }
        }
        c.pause().stop().destroy()
    }

    // 30-12: flecha mantenida cuadro a cuadro (16 ms, repeticiones cada 50 ms): cuánto trabaja el hilo de la pantalla en cada
    // cuadro y cuánto se movió la lista (0 seguido de un salto = se ve a tirones). Sirve para comparar dos versiones
    @Test fun cuadros() {
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup(); esperar(6000)
        val a = c.get(); val rows = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.tvRows)
        var y = 0; rows.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() { override fun onScrolled(r: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) { y += dy } })
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(600)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true); org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        val us = ArrayList<Long>(); val px = ArrayList<Int>()
        for (code in listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP)) {
            val t0 = SystemClock.uptimeMillis(); var rep = -1
            for (f in 0 until 100) {
                val t = System.nanoTime(); val y0 = y
                while (rep < 0 || (400 + rep * 50 <= f * 16 && f * 16 < 1000)) { rep++; a.dispatchKeyEvent(KeyEvent(t0, t0 + (if (rep == 0) 0 else 350 + rep * 50), KeyEvent.ACTION_DOWN, code, rep)) }
                loop.idleFor(java.time.Duration.ofMillis(16))
                us += (System.nanoTime() - t) / 1000; if (f * 16 in 500..1000) px += kotlin.math.abs(y - y0)
            }
        }
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        us.sort(); println("CUADROS tiempo total: mediana ${us[us.size / 2]} µs, 90 % ${us[us.size * 9 / 10]} µs, 99 % ${us[us.size * 99 / 100]} µs, máx ${us.last()} µs")
        println("CUADROS tiempo total movimiento por cuadro (px): quietos ${px.count { it == 0 }} de ${px.size}, máx ${px.max()}, ${px.take(32)}")
        c.pause().stop().destroy()
    }

    // 30-12: deslizar el inicio del celular de arriba a abajo y de vuelta (filas que entran y salen)
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celDeslizar() {
        api.paginas = 2
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        val c = Robolectric.buildActivity(dev.tvchile.app.MainActivity::class.java).setup(); esperar(7000)
        val rows = c.get().findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.rows)
        val pasos = ArrayList<Long>()
        fun paso(dy: Int) { val t = System.nanoTime(); rows.scrollBy(0, dy); c.get().window.decorView.viewTreeObserver.dispatchOnPreDraw(); loop.idle(); pasos.add(System.nanoTime() - t) }
        perfil("celular deslizar") { repeat(3) { repeat(45) { paso(160) }; repeat(45) { paso(-160) } } }
        pasos.sort()
        println("CEL tiempo total por paso: mediana ${pasos[pasos.size / 2] / 1000} µs, 90 % ${pasos[pasos.size * 9 / 10] / 1000} µs, máx ${pasos.last() / 1000} µs, filas ${rows.adapter!!.itemCount}")
        c.pause().stop().destroy()
    }

    @Test fun guia() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup(); esperar(5000)
        val a = c.get()
        tecla(a, KeyEvent.KEYCODE_MENU); esperar(1500)
        perfil("guía abajo/arriba") { repeat(4) { repeat(12) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, it) }; repeat(12) { tecla(a, KeyEvent.KEYCODE_DPAD_UP, it) } } }
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER); esperar(2000)
        perfil("zapping") { repeat(10) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(300) } }
        perfil("abrir/cerrar guía") { repeat(6) { tecla(a, KeyEvent.KEYCODE_MENU); esperar(300); tecla(a, KeyEvent.KEYCODE_BACK); esperar(300) } }
        c.pause().stop().destroy()
    }

    // 16-12 (el usuario: «optimiza al máximo la navbar, al ampliarse y cerrar anda lento a veces, igual al navegar por
    // ella»): abrir el menú lateral, recorrerlo y cerrarlo, en el Catálogo y en la guía. Además del perfil, cuánto tarda
    // cada tecla (despachar + lo que queda en la fila del hilo) en promedio
    private fun recorrerMenu(a: Activity, nombre: String, abrir: () -> Unit) {
        val partes = linkedMapOf("abrir" to ArrayList<Long>(), "animar" to ArrayList(), "mover" to ArrayList(), "cerrar" to ArrayList())
        val solo = linkedMapOf("abrir" to Muestras(Thread.currentThread()), "cerrar" to Muestras(Thread.currentThread()))
        fun medir(parte: String, accion: () -> Unit) {
            val m = solo[parte]; m?.activo = true
            val t = System.nanoTime(); accion(); partes[parte]!!.add(System.nanoTime() - t)
            m?.activo = false
        }
        perfil(nombre) {
            repeat(8) {
                medir("abrir", abrir)
                medir("animar") { repeat(20) { loop.idleFor(java.time.Duration.ofMillis(20)) } } // la animación de abrir
                repeat(3) { medir("mover") { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN) } }; repeat(3) { medir("mover") { tecla(a, KeyEvent.KEYCODE_DPAD_UP) } }
                medir("cerrar") { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT) }
                medir("animar") { repeat(25) { loop.idleFor(java.time.Duration.ofMillis(20)) } } // la animación de cerrar
            }
        }
        for ((k, m) in solo) println(m.informe("$nombre · solo $k"))
        for ((k, v) in partes) { v.sort(); println("MENU $nombre · $k: ${v.size}, mediana ${v[v.size / 2] / 1000} µs, máx ${v.last() / 1000} µs, total ${v.sum() / 1_000_000} ms") }
    }

    @Test fun menu() {
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup(); esperar(6000)
        val a = c.get()
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(800) // a la 1.ª fila (la primera tarjeta)
        recorrerMenu(a, "menú en el catálogo") { tecla(a, KeyEvent.KEYCODE_DPAD_LEFT) }
        c.pause().stop().destroy()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val l = Robolectric.buildActivity(LiveActivity::class.java).setup(); esperar(5000)
        val b = l.get()
        tecla(b, KeyEvent.KEYCODE_MENU); esperar(1500)
        recorrerMenu(b, "menú en la guía") { tecla(b, KeyEvent.KEYCODE_DPAD_LEFT) }
        l.pause().stop().destroy()
    }

    @Test fun busqueda() {
        val c = Robolectric.buildActivity(SearchActivity::class.java).setup(); esperar(3000)
        val a = c.get()
        perfil("búsqueda: moverse por el teclado") {
            repeat(3) { repeat(6) { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, it) }; repeat(3) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, it) }; repeat(6) { tecla(a, KeyEvent.KEYCODE_DPAD_LEFT, it) }; repeat(3) { tecla(a, KeyEvent.KEYCODE_DPAD_UP, it) } }
        }
        perfil("búsqueda: escribir con OK") { repeat(6) { tecla(a, KeyEvent.KEYCODE_DPAD_CENTER); esperar(120) }; esperar(1500) }
        perfil("búsqueda: resultados") { repeat(8) { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, it) }; repeat(10) { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, it) }; repeat(10) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, it) } }
        c.pause().stop().destroy()
    }

    @Test fun ficha() {
        perfil("abrir ficha") {
            repeat(3) {
                val d = Robolectric.buildActivity(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747")).setup(); esperar(1500)
                d.pause().stop().destroy()
            }
        }
        val d = Robolectric.buildActivity(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747")).setup(); esperar(3000)
        val b = d.get()
        perfil("ficha episodios") { tecla(b, KeyEvent.KEYCODE_DPAD_DOWN); tecla(b, KeyEvent.KEYCODE_DPAD_DOWN); repeat(3) { repeat(8) { tecla(b, KeyEvent.KEYCODE_DPAD_RIGHT, it) }; repeat(8) { tecla(b, KeyEvent.KEYCODE_DPAD_LEFT, it) } } }
        d.pause().stop().destroy()
    }

    /** Cuadros dibujados en 3 s sin tocar nada (pantalla quieta): cada uno es trabajo de la tarjeta gráfica que le
     *  quita tiempo a la tecla siguiente. Se anotan además las vistas que piden redibujo (invalidate). */
    private fun quieta(a: Activity, nombre: String) {
        esperar(1500)
        var n = 0
        val obs = a.window.decorView.viewTreeObserver
        val l = android.view.ViewTreeObserver.OnDrawListener { n++ }
        obs.addOnDrawListener(l)
        val m = Muestras(Thread.currentThread())
        m.activo = true
        repeat(30) { loop.idleFor(java.time.Duration.ofMillis(100)) }
        m.activo = false
        runCatching { a.window.decorView.viewTreeObserver.removeOnDrawListener(l) }
        println("QUIETA $nombre: $n cuadros en 3 s")
        println(m.informe("quieta $nombre"))
    }

    @Test fun pantallasQuietas() {
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup(); esperar(6000)
        quieta(c.get(), "catálogo")
        tecla(c.get(), KeyEvent.KEYCODE_DPAD_DOWN); quieta(c.get(), "catálogo fila 2")
        c.pause().stop().destroy()
        val d = Robolectric.buildActivity(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747")).setup(); esperar(3000)
        quieta(d.get(), "ficha")
        d.pause().stop().destroy()
        val s = Robolectric.buildActivity(SearchActivity::class.java).setup(); esperar(2000)
        quieta(s.get(), "búsqueda")
        s.pause().stop().destroy()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val l = Robolectric.buildActivity(LiveActivity::class.java).setup(); esperar(5000)
        quieta(l.get(), "en vivo")
        tecla(l.get(), KeyEvent.KEYCODE_MENU); quieta(l.get(), "en vivo con guía")
        l.pause().stop().destroy()
    }

    @Test fun abrirCatalogo() {
        // 1.ª vez baja el inicio y lo guarda; después se mide abrir con lo guardado (como en la TV)
        Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup().also { esperar(5000) }.pause().stop().destroy()
        repeat(3) {
            Api::class.java.getDeclaredField("homeMem").apply { isAccessible = true }.set(Api, null)
            perfil("abrir catálogo con lo guardado") {
                val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup()
                repeat(20) { loop.idleFor(java.time.Duration.ofMillis(50)) }
                c.pause().stop().destroy()
            }
        }
    }
}
