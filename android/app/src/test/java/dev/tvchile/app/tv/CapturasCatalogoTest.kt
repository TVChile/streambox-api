package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.MainActivity
import dev.tvchile.app.R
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

// Capturas del Catálogo «como Netflix» (30-12) con un inicio de verdad de la API (home-real.json): Top 10 con números,
// datos del título enfocado, panel al mantener OK, y lo mismo en el celular. Solo con -Pcapturas=<carpeta>.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CapturasCatalogoTest {
    private var server: ApiDeMentira? = null
    private var actual: Activity? = null
    private val out by lazy { File(System.getProperty("capturas")!!).apply { mkdirs() } }
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun apiLocal() {
        assumeTrue(System.getProperty("capturas") != null)
        server = ApiDeMentira(false, real = true).also { it.start() }
        fun cw(id: String, type: String, title: String, pos: Double, dur: Double, s: Int, e: Int) = JSONObject().put("id", id).put("type", type).put("title", title)
            .put("backdrop", CatalogUi.backdropOf(id)).put("pos", pos).put("dur", dur).put("season", s).put("episode", e)
        val l = JSONArray().put(cw("tt7587890", "series", "The Rookie", 1260.0, 2580.0, 3, 4)).put(cw("tt22084616", "movie", "Spider-Man: Un nuevo día", 3100.0, 8700.0, 0, 0))
            .put(cw("tt0388629", "series", "One Piece", 300.0, 1420.0, 23, 6))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("continue", l.toString()).commit()
    }
    @After fun cerrar() { server?.stop() }

    private fun esperar(seg: Double) {
        val loop = shadowOf(Looper.getMainLooper())
        val until = System.currentTimeMillis() + (seg * 1000).toLong()
        while (System.currentTimeMillis() < until) {
            loop.idleFor(java.time.Duration.ofMillis(120)); Thread.sleep(60)
            actual?.window?.decorView?.viewTreeObserver?.dispatchOnPreDraw()
        }
    }
    private fun guardar(a: Activity, name: String) {
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        repeat(2) {
            var done = false
            PixelCopy.request(a.window, bmp, { done = true }, Handler(Looper.getMainLooper()))
            val until = System.currentTimeMillis() + 10_000
            while (!done && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun <T : Activity> abrir(cls: Class<T>, intent: Intent = Intent(), dedo: Boolean, seg: Double = 5.0): T {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(dedo)
        val a = Robolectric.buildActivity(cls, intent).setup().get()
        actual = a; esperar(seg)
        return a
    }
    private fun tecla(a: Activity, k: Int, seg: Double = 0.8) {
        if (!a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)) && k == KeyEvent.KEYCODE_DPAD_RIGHT)
            a.window.decorView.findFocus()?.focusSearch(View.FOCUS_RIGHT)?.requestFocus(View.FOCUS_RIGHT) // Robolectric no mueve el foco solo
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)); esperar(seg)
    }
    private fun tv(bajar: Int, derecha: Int, seg: Double = 4.0): TvActivity {
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), dedo = false)
        repeat(bajar) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN) }
        repeat(derecha) { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, 0.5) }
        esperar(seg)
        return a
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvPortada() = guardar(tv(0, 0), "tv-1-portada")
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvContinuar() = guardar(tv(1, 0), "tv-2-continuar")
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvTop10() = guardar(tv(3, 0), "tv-3-top10")
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvTop10Avanzado() = guardar(tv(3, 6), "tv-4-top10-avanzado")
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvDatos() = guardar(tv(4, 1), "tv-5-datos-del-titulo")
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvPanel() {
        val a = tv(4, 1, 2.0)
        a.window.decorView.findFocus().performLongClick(); esperar(2.5)
        guardar(a, "tv-6-mantener-ok")
    }
    @Config(sdk = [35], qualifiers = "w889dp-h400dp-land-xxhdpi")
    @Test fun celTvDatos() = guardar(tv(4, 1), "celtv-datos-del-titulo")

    private fun cel(px: Int, seg: Double = 5.0): MainActivity {
        val a = abrir(MainActivity::class.java, dedo = true, seg = seg)
        if (px > 0) { a.findViewById<RecyclerView>(R.id.rows).scrollBy(0, (px * a.resources.displayMetrics.density).toInt()); esperar(4.0) }
        return a
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celPortada() {
        val a = cel(0, 6.0); guardar(a, "cel-1-portada")
        // Al pasar sola a los siguientes, la imagen nueva ya está (nunca un hueco gris)
        for (i in 1..2) { esperar(5.0); guardar(a, "cel-1-portada-siguiente-$i") }
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celBajando() = guardar(cel(260), "cel-2-bajando")
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celTop10() = guardar(cel(760), "cel-3-top10")
    // La hoja rápida: manteniendo el dedo en una carátula del Top 10
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celHoja() {
        val a = cel(760)
        val rows = a.findViewById<RecyclerView>(R.id.rows)
        val fila = (0 until rows.childCount).map { rows.getChildAt(it) }.first { it.findViewById<android.widget.TextView>(R.id.rowTitle)?.text?.startsWith("Top 10") == true }.findViewById<RecyclerView>(R.id.rowList)
        fila.getChildAt(1).performLongClick(); esperar(3.0)
        guardar(a, "cel-4-hoja-rapida")
    }
    // La 1.ª vez, mientras llega el inicio
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celCargando() {
        server!!.demoraMs = 60_000
        listOf("home_cache.bin", "home3_cache.bin").forEach { File(ctx.filesDir, it).delete() }
        guardar(cel(0, 1.2), "cel-5-cargando")
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celFicha() { guardar(abrir(dev.tvchile.app.phone.PhoneDetailActivity::class.java, Intent().putExtra("type", "movie").putExtra("id", "tt0170016"), dedo = true, seg = 7.0), "cel-6-ficha") }

    // Video del Catálogo de la TV cuadro a cuadro (60 por segundo del reloj de la app, no del computador): muestra cómo es
    // el movimiento. NO mide la velocidad en un equipo. Teclas como un control de verdad (mantenida: cada 50 ms desde los 400)
    private fun video(name: String, segundos: Double, bajar: Int, teclas: List<Triple<Int, Int, Int>>) { // (cuándo ms, tecla, cuánto se mantiene ms)
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), dedo = false, seg = 7.0)
        repeat(bajar) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, 1.2) }
        val loop = shadowOf(Looper.getMainLooper()); val v = a.window.decorView
        org.robolectric.shadows.ShadowChoreographer.setPaused(true); org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        val dir = File(out, name).apply { mkdirs() }; val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        fun manda(k: Int, rep: Int, at: Long) { if (!a.dispatchKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, k, rep)))
            (when (k) { KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT; KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT; else -> 0 }).takeIf { it != 0 }?.let { d -> v.findFocus()?.focusSearch(d)?.requestFocus(d) } }
        val t0 = android.os.SystemClock.uptimeMillis(); val cola = teclas.flatMap { (t, k, m) -> listOf(Triple(t, k, 0)) + (0..((m - 400) / 50)).filter { m >= 400 }.map { Triple(t + 400 + it * 50, k, it + 1) } }.sortedBy { it.first }.toMutableList()
        for (i in 0 until (segundos * 60).toInt()) {
            val t = i * 1000 / 60
            while (cola.isNotEmpty() && cola[0].first <= t) cola.removeAt(0).let { manda(it.second, it.third, t0 + it.first) }
            loop.idleFor(java.time.Duration.ofMillis((t0 + (i + 1) * 1000L / 60 - android.os.SystemClock.uptimeMillis()).coerceAtLeast(1)))
            v.viewTreeObserver.dispatchOnPreDraw()
            var done = false
            PixelCopy.request(a.window, bmp, { done = true }, Handler(Looper.getMainLooper().let { android.os.HandlerThread("pc").apply { start() }.looper }))
            val until = System.currentTimeMillis() + 4000
            while (!done && System.currentTimeMillis() < until) Thread.sleep(2)
            File(dir, "%05d.jpg".format(i)).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        }
    }
    private val abajo = KeyEvent.KEYCODE_DPAD_DOWN; private val arriba = KeyEvent.KEYCODE_DPAD_UP
    private val der = KeyEvent.KEYCODE_DPAD_RIGHT; private val izq = KeyEvent.KEYCODE_DPAD_LEFT
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-tvdpi")
    @Test fun videoCarrusel() = video("v1", 6.5, 0, listOf(Triple(500, der, 0), Triple(1700, der, 0), Triple(2900, der, 1500), Triple(5400, abajo, 0)))
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-tvdpi")
    @Test fun videoAbajo() = video("v2", 6.5, 1, listOf(Triple(300, abajo, 0), Triple(1000, abajo, 0), Triple(1900, abajo, 1700), Triple(4600, arriba, 1300)))
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-tvdpi")
    @Test fun videoDerecha() = video("v3", 6.0, 2, listOf(Triple(300, der, 0), Triple(800, der, 0), Triple(1300, der, 1500), Triple(3700, abajo, 0), Triple(4700, der, 0), Triple(5200, der, 0)))
}
