package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 1.9.182: Configuración de la TV como sección. Con el control: bajar a «Imagen y reproductor», entrar con →, bajar al
// modo túnel (encendido de fábrica) y cambiarlo con →; Atrás vuelve a las categorías.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsActivityTest {
    @Test fun encenderModoTunelConElControl() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().clear().commit()
        val c = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val a = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun key(code: Int) {
            val f = a.window.decorView.findFocus()!!
            if (!f.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))) {
                // Lo que la pantalla no maneja (bajar entre opciones) lo hace la búsqueda de foco de Android
                val dir = when (code) { KeyEvent.KEYCODE_DPAD_DOWN -> android.view.View.FOCUS_DOWN; KeyEvent.KEYCODE_DPAD_UP -> android.view.View.FOCUS_UP; else -> android.view.View.FOCUS_RIGHT }
                f.focusSearch(dir)?.requestFocus()
            }
            loop.idle()
        }
        loop.idle()
        assertEquals("Dispositivo", (a.window.decorView.findFocus() as android.widget.TextView).text)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Familia y perfiles", (a.window.decorView.findFocus() as android.widget.TextView).text) // 14-12
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Imagen y reproductor", (a.window.decorView.findFocus() as android.widget.TextView).text)
        key(KeyEvent.KEYCODE_DPAD_RIGHT) // a la primera opción (modo liviano)
        key(KeyEvent.KEYCODE_DPAD_DOWN)  // modo túnel
        assertTrue("el modo túnel viene encendido de fábrica (1.9.185)", Tunnel.isOn(a))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFalse("no se apagó el modo túnel", Tunnel.isOn(a))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("no se volvió a encender", Tunnel.isOn(a))
        key(KeyEvent.KEYCODE_BACK) // vuelve a las categorías
        assertEquals("Imagen y reproductor", (a.window.decorView.findFocus() as android.widget.TextView).text)
        c.pause().stop().destroy(); loop.idle()
    }

    // 08-12 (pedido del usuario): la sección Juegos solo aparece en el menú con el modo prueba y «Mostrar «Juegos»»
    @Test fun juegosSoloEnModoPrueba() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
        fun menu(): List<String> {
            val c = Robolectric.buildActivity(SettingsActivity::class.java).setup()
            val loop = shadowOf(Looper.getMainLooper()); loop.idle()
            val out = mutableListOf<String>()
            fun walk(v: android.view.View) {
                if (v is android.widget.TextView) out += v.text.toString()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(c.get().window.decorView)
            c.pause().stop().destroy(); loop.idle()
            return out
        }
        prefs.edit().clear().commit()
        assertFalse("Juegos no debe verse de fábrica", "Juegos" in menu())
        prefs.edit().putBoolean("showGames", true).commit()
        assertFalse("sin modo prueba no debe verse", "Juegos" in menu())
        prefs.edit().putBoolean("testMode", true).commit()
        assertTrue("con modo prueba y la opción encendida debe verse", "Juegos" in menu())
        // Abrir Juegos sin el permiso la cierra
        prefs.edit().clear().commit()
        val g = Robolectric.buildActivity(GamesActivity::class.java).setup()
        assertTrue(g.get().isFinishing)
        prefs.edit().clear().commit()
    }

    // «Fuentes» solo en modo prueba: escondido; OK 7 veces sobre «Versión instalada» lo activa (y otras 7 lo apagan)
    @Test fun fuentesSoloEnModoPrueba() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().clear().commit()
        val c = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val a = c.get(); val loop = shadowOf(Looper.getMainLooper()); loop.idle()
        val cats = SettingsActivity::class.java.getDeclaredField("catList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        fun names() = (0 until cats.childCount).map { (cats.getChildAt(it) as android.widget.TextView).text.toString() }
        assertEquals(listOf("Dispositivo", "Familia y perfiles", "Imagen y reproductor", "Películas y series", "Reloj", "Actualizaciones"), names())
        cats.getChildAt(5).requestFocus(); loop.idle()
        val opts = SettingsActivity::class.java.getDeclaredField("optList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        repeat(7) { opts.getChildAt(0).performClick(); loop.idle() }
        assertEquals(listOf("Dispositivo", "Familia y perfiles", "Imagen y reproductor", "Películas y series", "Reloj", "Modo prueba", "Actualizaciones"), names())
        cats.getChildAt(5).requestFocus(); loop.idle()
        assertTrue("falta «Mostrar fuentes y servidores»", (0 until opts.childCount).any { i ->
            fun has(v: android.view.View): Boolean = (v is android.widget.TextView && v.text == "Mostrar fuentes y servidores") ||
                (v is android.view.ViewGroup && (0 until v.childCount).any { has(v.getChildAt(it)) })
            has(opts.getChildAt(i)) })
        cats.getChildAt(6).requestFocus(); loop.idle()
        repeat(7) { opts.getChildAt(0).performClick(); loop.idle() }
        assertEquals(listOf("Dispositivo", "Familia y perfiles", "Imagen y reproductor", "Películas y series", "Reloj", "Actualizaciones"), names())
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.185: la Configuración del celular es una pantalla propia; el modo prueba aparece con 7 toques en la versión
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celularConModoPrueba() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().clear().commit()
        val c = Robolectric.buildActivity(dev.tvchile.app.phone.PhoneSettingsActivity::class.java).setup()
        val a = c.get(); val loop = shadowOf(Looper.getMainLooper()); loop.idle()
        fun texts(v: android.view.View, out: MutableList<android.widget.TextView> = mutableListOf()): List<android.widget.TextView> {
            if (v is android.widget.TextView) out.add(v)
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
            return out
        }
        fun all() = texts(a.window.decorView).map { it.text.toString() }
        // 15-12 (Mi perfil como Netflix): la versión va abajo, en una línea chica
        val ver = "Versión " + dev.tvchile.app.BuildConfig.VERSION_NAME
        assertTrue(all().contains(ver)); assertFalse(all().contains("Modo prueba"))
        repeat(7) { texts(a.window.decorView).last { it.text == ver }.performClick(); loop.idle() }
        assertTrue("no apareció el modo prueba: " + all(), all().contains("Modo prueba"))
        // 1.9.209: la opción para ver la fuente y los servidores al reproducir, solo en modo prueba (apagada de fábrica)
        assertTrue(all().contains("Mostrar fuentes y servidores"))
        assertTrue(all().contains("Mostrar «Descargar»")) // 1.9.210: «Descargar» solo en modo prueba
        assertFalse(ctx.getSharedPreferences("player", Context.MODE_PRIVATE).getBoolean("showSources", false))
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.186: con el dedo (celular en modo TV): tocar una categoría muestra sus opciones y tocar «‹» va hacia atrás
    @Test fun conElDedo() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().clear().commit()
        val c = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val a = c.get(); val loop = shadowOf(Looper.getMainLooper()); loop.idle()
        val cats = SettingsActivity::class.java.getDeclaredField("catList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        val opts = SettingsActivity::class.java.getDeclaredField("optList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        a.window.decorView.findFocus()?.clearFocus(); loop.idle()
        cats.getChildAt(4).performClick(); loop.idle() // «Reloj», tocado
        val first = (opts.getChildAt(0) as android.view.ViewGroup).getChildAt(0) as android.widget.TextView
        assertEquals("Mostrar el reloj", first.text.toString())
        // Tamaño: tocar a la derecha sube, tocar «‹» (izquierda del valor) baja
        val row = opts.getChildAt(2) as android.view.ViewGroup // 1.9.354: «Estilo» va antes
        val value = row.getChildAt(1)
        row.layout(0, 0, 1000, 100); value.layout(700, 0, 1000, 100)
        fun tap(x: Float) {
            row.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, x, 50f, 0))
            row.performClick(); loop.idle()
        }
        val before = LiveClock.size(a)
        tap(950f); assertEquals(before + 1, LiveClock.size(a))
        tap(720f); assertEquals(before, LiveClock.size(a))
        LiveClock.setSize(a, 1)
        c.pause().stop().destroy(); loop.idle()
    }
}
