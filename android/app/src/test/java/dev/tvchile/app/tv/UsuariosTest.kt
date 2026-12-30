package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.R
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 08-12 (pedido del usuario: «usa la app como lo haría un usuario: rápido, enojado, calmado… y busca fallas, errores,
// cuellos de botella»): varios «usuarios» manejan la TV con el control (Catálogo, ficha, búsqueda, En vivo y
// Configuración). Cada uno anota lo que encuentra: cierres (también en otros hilos), foco perdido, foco en una fila que
// no corresponde y teclas que dejan la pantalla trabada mucho rato. Al final se imprime todo y la prueba falla si hubo algo.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class UsuariosTest {
    private lateinit var api: ApiDeMentira
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val loop get() = shadowOf(Looper.getMainLooper())
    private val fallas = java.util.Collections.synchronizedList(ArrayList<String>())
    private val lentas = ArrayList<String>()
    private var quien = ""
    private val rnd = java.util.Random(808)

    @Before fun preparar() {
        api = ApiDeMentira(true).also { it.start() }
        java.io.File(ctx.filesDir, "home_cache.json").delete(); java.io.File(ctx.filesDir, "home3_cache.bin").delete()
        val cw = JSONArray().put(JSONObject().put("id", "pp0903747").put("type", "series").put("title", "Breaking Bad").put("pos", 1260.0).put("dur", 2820.0).put("season", 2).put("episode", 5))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().clear().putString("continue", cw.toString()).commit()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> fallas.add("[$quien] cierre en el hilo ${t.name}: ${e.stackTraceToString().take(900)}") }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After fun cerrar() {
        api.stop()
        LiveLight.forgetWeak() // la próxima prueba vuelve a ser un equipo normal
        println("==== INFORME DE USUARIOS ====")
        if (lentas.isNotEmpty()) { println("Teclas lentas (pantalla trabada):"); lentas.forEach { println("  $it") } }
        if (fallas.isEmpty()) println("Sin fallas") else fallas.forEach { println("FALLA: $it") }
    }

    private fun esperar(ms: Long) {
        val until = System.currentTimeMillis() + ms
        do { loop.idleFor(java.time.Duration.ofMillis(minOf(ms, 120))); Thread.sleep(15) } while (System.currentTimeMillis() < until)
    }

    private fun <T : Activity> abrir(cls: Class<T>, intent: Intent? = null, seg: Long = 5): ActivityController<T> {
        val c = if (intent != null) Robolectric.buildActivity(cls, intent) else Robolectric.buildActivity(cls)
        try { c.setup() } catch (e: Throwable) { fallas.add("[$quien] no abrió ${cls.simpleName}: ${e.stackTraceToString().take(900)}") }
        esperar(seg * 1000)
        return c
    }

    private fun cerrarPantalla(c: ActivityController<*>) {
        runCatching { c.pause().stop().destroy(); loop.idle() }.onFailure { fallas.add("[$quien] al cerrar ${c.get().javaClass.simpleName}: ${it.stackTraceToString().take(600)}") }
    }

    private val DIRS = mapOf(KeyEvent.KEYCODE_DPAD_UP to View.FOCUS_UP, KeyEvent.KEYCODE_DPAD_DOWN to View.FOCUS_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT to View.FOCUS_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to View.FOCUS_RIGHT)

    /** Una tecla como la manda el control: abajo (con repetición si se mantiene) y arriba. Lo que Android haría con las
     *  flechas que la pantalla no usó (mover el foco) se hace aquí, porque Robolectric no lo hace solo. */
    private fun tecla(a: Activity, code: Int, rep: Int = 0, soltar: Boolean = true, pausa: Long = 0, dibujar: Boolean = true) {
        val t0 = System.nanoTime()
        try {
            val now = SystemClock.uptimeMillis()
            // Cada repetición con su hora (30-12: el Catálogo toma los pasos por la hora de la tecla, ~10 filas por segundo)
            val down = KeyEvent(now, now + rep * 110L, KeyEvent.ACTION_DOWN, code, rep)
            if (!a.dispatchKeyEvent(down)) DIRS[code]?.let { d -> a.window.decorView.findFocus()?.focusSearch(d)?.requestFocus(d) }
            if (soltar) a.dispatchKeyEvent(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
            if (dibujar) loop.idle()
        } catch (e: Throwable) {
            fallas.add("[$quien] cierre con la tecla ${KeyEvent.keyCodeToString(code)} en ${a.javaClass.simpleName}: ${e.stackTraceToString().take(900)}")
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        if (ms > 250) lentas.add("[$quien] ${KeyEvent.keyCodeToString(code)} en ${a.javaClass.simpleName}: $ms ms")
        if (pausa > 0) esperar(pausa)
    }

    /** Mantener una flecha: la 1.ª sin repetir y después repeticiones cada ~40 ms (como un control de verdad). */
    private fun mantener(a: Activity, code: Int, veces: Int) {
        for (i in 0 until veces) { tecla(a, code, rep = i, soltar = i == veces - 1); esperar(40) }
    }

    private fun foco(a: Activity) = a.window.decorView.findFocus()

    private val BANNER = -1
    private fun filaDelFoco(a: Activity): Int {
        val rows = a.findViewById<RecyclerView>(R.id.tvRows) ?: return -2
        val f = foco(a) ?: return -2
        if (f.parent == null) return -3
        if (f.id == R.id.tvBanner) return BANNER // 11-12: el banner de destacados, arriba de la 1.ª fila
        return rows.findContainingViewHolder(f)?.bindingAdapterPosition ?: -4
    }

    private fun tarjetaDelFoco(a: Activity): dev.tvchile.app.phone.Card? = foco(a)?.getTag(R.id.poster) as? dev.tvchile.app.phone.Card

    private fun revisarFoco(a: Activity, donde: String) {
        if (a.isFinishing) return
        // En vivo a pantalla completa no enfoca nada a propósito (las flechas cambian de canal igual): solo con la guía
        if (a is LiveActivity && a.findViewById<View>(R.id.guide).visibility != View.VISIBLE) return
        if (foco(a) == null) fallas.add("[$quien] $donde: no hay nada enfocado (el control no responde hasta tocar otra tecla)")
    }

    private fun catalogo() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), 6)

    // ---------- Catálogo ----------

    // Rápido: mantiene abajo hasta el final, avanza harto a la derecha y vuelve arriba manteniendo
    @Test fun rapidoEnElCatalogo() {
        quien = "rápido · catálogo"
        val c = catalogo(); val a = c.get()
        val n = a.findViewById<RecyclerView>(R.id.tvRows).adapter!!.itemCount
        mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 30); esperar(1500)
        revisarFoco(a, "tras bajar manteniendo")
        if (filaDelFoco(a) != n - 1) fallas.add("[$quien] tras mantener abajo 30 veces el foco quedó en la fila ${filaDelFoco(a)} (hay $n; debía ser la última)")
        val fila = filaDelFoco(a)
        mantener(a, KeyEvent.KEYCODE_DPAD_RIGHT, 25); esperar(1200)
        revisarFoco(a, "tras mantener derecha")
        if (filaDelFoco(a) != fila) fallas.add("[$quien] mantener derecha cambió de fila: ${fila} → ${filaDelFoco(a)}")
        mantener(a, KeyEvent.KEYCODE_DPAD_UP, 40); esperar(1500)
        revisarFoco(a, "tras subir manteniendo")
        if (filaDelFoco(a) != BANNER) fallas.add("[$quien] tras mantener arriba el foco quedó en la fila ${filaDelFoco(a)} (debía ser el banner)")
        // La portada tiene que estar a la vista otra vez arriba
        if (a.findViewById<View>(R.id.tvHero).alpha < 0.99f) fallas.add("[$quien] arriba del todo la portada quedó escondida (alpha ${a.findViewById<View>(R.id.tvHero).alpha})")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // TV lenta: las teclas llegan de a ráfagas antes de que la pantalla alcance a dibujarse (lo que pasa en una TV box
    // con la flecha mantenida). Cada ráfaga de 4 abajo debe dejar el foco 4 filas más abajo, en la tarjeta de esa fila.
    @Test fun rafagasEnTvLenta() {
        quien = "tv lenta · catálogo"
        val c = catalogo(); val a = c.get()
        val n = a.findViewById<RecyclerView>(R.id.tvRows).adapter!!.itemCount
        // Cada fila con su tarjeta: avanza 2 en la 1.ª (así se sabe si «vuelve a su tarjeta»)
        var fila = BANNER // 11-12: el Catálogo parte en el banner, arriba de la 1.ª fila
        while (fila + 4 < n) {
            repeat(4) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, rep = it, soltar = false, dibujar = false) }
            esperar(900); fila += 4
            revisarFoco(a, "tras una ráfaga de 4 abajo")
            if (filaDelFoco(a) != fila) fallas.add("[$quien] una ráfaga de 4 abajo dejó el foco en la fila ${filaDelFoco(a)} (debía ser la $fila)")
            val antes = tarjetaDelFoco(a)?.id
            val lm = (a.findViewById<RecyclerView>(R.id.tvRows).findViewHolderForAdapterPosition(fila) as? TvRowsAdapter.VH)?.list?.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
            val primera = lm?.findFirstCompletelyVisibleItemPosition()
            val enFoco = lm?.let { m -> foco(a)?.let { m.getPosition((a.findViewById<RecyclerView>(R.id.tvRows).findViewHolderForAdapterPosition(fila) as TvRowsAdapter.VH).list.findContainingItemView(it) ?: it) } }
            if (primera != null && enFoco != null && enFoco != primera) fallas.add("[$quien] en la fila $fila el foco quedó en la tarjeta $enFoco y la fila empieza en la $primera («cualquier portada»)")
            repeat(6) { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, rep = it, soltar = false, dibujar = false) }
            esperar(900)
            if (filaDelFoco(a) != fila) fallas.add("[$quien] una ráfaga de derecha cambió de fila: $fila → ${filaDelFoco(a)} (${antes})")
        }
        repeat(n) { tecla(a, KeyEvent.KEYCODE_DPAD_UP, rep = it, soltar = false, dibujar = false) }
        esperar(1500)
        if (filaDelFoco(a) != BANNER) fallas.add("[$quien] una ráfaga de arriba hasta el principio dejó el foco en la fila ${filaDelFoco(a)} (debía ser el banner)")
        revisarFoco(a, "final")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Indeciso: abajo-arriba muy seguido; cada fila debe volver a la tarjeta en que quedó
    @Test fun indecisoEnElCatalogo() {
        quien = "indeciso · catálogo"
        val c = catalogo(); val a = c.get()
        repeat(2) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 400) } // del banner a la 2.ª fila
        repeat(3) { tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 200) }
        val recordada = tarjetaDelFoco(a)?.id
        repeat(20) { tecla(a, if (it % 2 == 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP); esperar(30) }
        esperar(1200)
        if (filaDelFoco(a) != 1) fallas.add("[$quien] tras 20 abajo/arriba seguidos quedó en la fila ${filaDelFoco(a)} (debía ser la 2.ª)")
        if (tarjetaDelFoco(a)?.id != recordada) fallas.add("[$quien] la fila no volvió a su tarjeta: ${tarjetaDelFoco(a)?.title} (antes ${recordada})")
        revisarFoco(a, "final")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Tranquilo: baja, mira, abre la ficha del que tiene enfocado y vuelve
    @Test fun tranquiloAbreLaFicha() {
        quien = "tranquilo · catálogo"
        val c = catalogo(); val a = c.get()
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 1200)
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 1200)
        tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 1200)
        val card = tarjetaDelFoco(a)
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 800)
        val next = shadowOf(a).nextStartedActivity
        if (next == null) fallas.add("[$quien] OK sobre «${card?.title}» no abrió nada")
        else if (next.getStringExtra("id") != card?.id) fallas.add("[$quien] OK sobre «${card?.title}» abrió otra ficha (${next.getStringExtra("id")})")
        // Vuelve de la ficha: el foco sigue en la misma tarjeta
        c.pause().stop(); esperar(300); c.restart().start().resume(); esperar(1500)
        if (tarjetaDelFoco(a)?.id != card?.id) fallas.add("[$quien] al volver de la ficha el foco quedó en «${tarjetaDelFoco(a)?.title}» (estaba en «${card?.title}»)")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Enojado: aprieta de todo sin parar (OK, Atrás, menú, números, flechas)
    @Test fun enojadoEnElCatalogo() {
        quien = "enojado · catálogo"
        var c = catalogo(); var a = c.get()
        val teclas = intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_PASTE)
        repeat(400) { i ->
            tecla(a, teclas[rnd.nextInt(teclas.size)], rep = if (rnd.nextInt(5) == 0) rnd.nextInt(6) else 0)
            if (rnd.nextInt(4) == 0) esperar(rnd.nextInt(80).toLong())
            if (a.isFinishing) { cerrarPantalla(c); c = catalogo(); a = c.get() }
            if (i % 50 == 49) { esperar(800); revisarFoco(a, "tras ${i + 1} teclas") }
        }
        esperar(1000); revisarFoco(a, "final")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Menú lateral: izquierda desde varias filas, sube y baja por el menú y vuelve a la derecha
    @Test fun menuDesdeCualquierFila() {
        quien = "explorador · menú"
        val c = catalogo(); val a = c.get()
        for (fila in 0 until 4) {
            val antes = tarjetaDelFoco(a)?.id
            tecla(a, KeyEvent.KEYCODE_DPAD_LEFT, pausa = 500)
            if (tarjetaDelFoco(a) != null) { fallas.add("[$quien] izquierda en la fila $fila no fue al menú (sigue en «${tarjetaDelFoco(a)?.title}»)"); continue }
            mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 6); mantener(a, KeyEvent.KEYCODE_DPAD_UP, 6); esperar(300)
            tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 600)
            if (tarjetaDelFoco(a)?.id != antes) fallas.add("[$quien] derecha desde el menú (fila $fila) no volvió a la misma tarjeta: «${tarjetaDelFoco(a)?.title}»")
            tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 500)
        }
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // ---------- Ficha ----------

    @Test fun enojadoEnLaFicha() {
        quien = "enojado · ficha"
        for ((type, id) in listOf("series" to "tt0903747", "movie" to "tt22084616")) {
            var c = abrir(DetailActivity::class.java, Intent().putExtra("type", type).putExtra("id", id), 4); var a = c.get()
            val teclas = intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU)
            repeat(300) { i ->
                tecla(a, teclas[rnd.nextInt(teclas.size)], rep = if (rnd.nextInt(4) == 0) rnd.nextInt(8) else 0)
                if (rnd.nextInt(3) == 0) esperar(rnd.nextInt(60).toLong())
                if (a.isFinishing) { cerrarPantalla(c); c = abrir(DetailActivity::class.java, Intent().putExtra("type", type).putExtra("id", id), 3); a = c.get() }
                if (i % 60 == 59) { esperar(600); revisarFoco(a, "$type tras ${i + 1} teclas") }
            }
            cerrarPantalla(c)
        }
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // ---------- Búsqueda ----------

    @Test fun apuradoEnLaBusqueda() {
        quien = "apurado · búsqueda"
        val c = abrir(SearchActivity::class.java, seg = 3); val a = c.get()
        val q = a.findViewById<android.widget.EditText>(R.id.query)
        // Escribe rápido con un teclado, borra manteniendo, vuelve a escribir y pega
        for (ch in "the walking") tecla(a, if (ch == ' ') KeyEvent.KEYCODE_SPACE else KeyEvent.keyCodeFromString("KEYCODE_" + ch.uppercaseChar()))
        if (q.text.toString() != "the walking") fallas.add("[$quien] escribió «the walking» y quedó «${q.text}»")
        mantener(a, KeyEvent.KEYCODE_DEL, 30); esperar(300)
        if (q.text.isNotEmpty()) fallas.add("[$quien] borrar manteniendo dejó «${q.text}»")
        repeat(80) { tecla(a, intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)[rnd.nextInt(5)]) }
        esperar(2500); revisarFoco(a, "tras escribir con el teclado de la pantalla")
        // Se va a los resultados y vuelve
        mantener(a, KeyEvent.KEYCODE_DPAD_RIGHT, 12); esperar(500); revisarFoco(a, "tras ir a los resultados")
        mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 10); esperar(500); revisarFoco(a, "tras bajar por los resultados")
        mantener(a, KeyEvent.KEYCODE_DPAD_LEFT, 20); esperar(500); revisarFoco(a, "tras volver a la izquierda")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // ---------- En vivo ----------

    @Test fun zappingEnVivo() {
        quien = "zapping · en vivo"
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val c = abrir(LiveActivity::class.java, seg = 6); val a = c.get()
        if (a.isFinishing) { fallas.add("[$quien] En vivo se cerró al abrir"); return }
        // Guía abierta al no haber canal guardado: elige el 1.º y lo pone
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500)
        // Zapping rápido, uno de a uno con pausa corta, números y OK (recientes)
        mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 15); esperar(600)
        repeat(10) { tecla(a, KeyEvent.KEYCODE_CHANNEL_UP); esperar(120) }
        tecla(a, KeyEvent.KEYCODE_2); tecla(a, KeyEvent.KEYCODE_3); esperar(2500)
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 400)
        mantener(a, KeyEvent.KEYCODE_DPAD_RIGHT, 8); tecla(a, KeyEvent.KEYCODE_BACK, pausa = 400)
        // La guía: abre, baja manteniendo, cambia de grupo, cierra
        tecla(a, KeyEvent.KEYCODE_MENU, pausa = 600)
        mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 25); mantener(a, KeyEvent.KEYCODE_DPAD_UP, 40); esperar(500)
        revisarFoco(a, "guía tras subir y bajar manteniendo")
        tecla(a, KeyEvent.KEYCODE_GUIDE, pausa = 300); tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 300); tecla(a, KeyEvent.KEYCODE_GUIDE, pausa = 300)
        revisarFoco(a, "guía tras el botón GUÍA")
        tecla(a, KeyEvent.KEYCODE_BACK, pausa = 400)
        // Enojado: 300 teclas al azar sin salir de la app
        val teclas = intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_1,
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_INFO)
        repeat(300) { i ->
            tecla(a, teclas[rnd.nextInt(teclas.size)], rep = if (rnd.nextInt(5) == 0) rnd.nextInt(6) else 0)
            if (rnd.nextInt(3) == 0) esperar(rnd.nextInt(100).toLong())
            if (i % 60 == 59) { esperar(800); if (a.isFinishing) { fallas.add("[$quien] En vivo se cerró solo tras ${i + 1} teclas"); return@repeat } }
        }
        esperar(1500)
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Zapping que se puede comprobar: 14 canales de ejemplo. Abajo = siguiente, CH+ = siguiente, números = ese canal
    @Test fun zappingLlegaAlCanalCorrecto() {
        quien = "zapping exacto · en vivo"
        val p = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)
        p.edit().clear().commit()
        val c = abrir(LiveActivity::class.java, seg = 6); val a = c.get()
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500) // desde la guía: el canal 1
        fun ahora() = p.getInt("lastId", -1)
        if (ahora() != 1) fallas.add("[$quien] OK en la guía al abrir dejó el canal ${ahora()} (esperado 1)")
        // 5 abajo uno por uno con pausa normal
        repeat(5) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 700) }
        if (ahora() != 6) fallas.add("[$quien] 5 veces abajo desde el 1 dejó el canal ${ahora()} (esperado 6)")
        // mantener abajo 6 (repeticiones rápidas): debe avanzar 6
        mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 6); esperar(2500)
        if (ahora() != 12) fallas.add("[$quien] mantener abajo 6 veces desde el 6 dejó el canal ${ahora()} (esperado 12)")
        // ráfaga sin dibujar (TV lenta): 4 CH+ → da la vuelta: 12+4 = 16 → canal 2
        repeat(4) { tecla(a, KeyEvent.KEYCODE_CHANNEL_UP, dibujar = false) }; esperar(2500)
        if (ahora() != 2) fallas.add("[$quien] 4 CH+ en ráfaga desde el 12 dejó el canal ${ahora()} (esperado 2, da la vuelta)")
        // arriba desde el 2 dos veces: 1 y después el último (14)
        tecla(a, KeyEvent.KEYCODE_DPAD_UP, pausa = 700); tecla(a, KeyEvent.KEYCODE_DPAD_UP, pausa = 700)
        if (ahora() != 14) fallas.add("[$quien] 2 veces arriba desde el 2 dejó el canal ${ahora()} (esperado 14)")
        // números
        tecla(a, KeyEvent.KEYCODE_7); esperar(3500)
        if (ahora() != 7) fallas.add("[$quien] marcar 7 dejó el canal ${ahora()}")
        tecla(a, KeyEvent.KEYCODE_1); tecla(a, KeyEvent.KEYCODE_1); esperar(3500)
        if (ahora() != 11) fallas.add("[$quien] marcar 11 dejó el canal ${ahora()}")
        tecla(a, KeyEvent.KEYCODE_9); tecla(a, KeyEvent.KEYCODE_9); esperar(3500)
        if (ahora() != 14) fallas.add("[$quien] marcar 99 (más que los canales) dejó el canal ${ahora()} (esperado el último, 14)")
        tecla(a, KeyEvent.KEYCODE_0); esperar(3500)
        if (ahora() != 1) fallas.add("[$quien] marcar 0 dejó el canal ${ahora()} (esperado el 1)")
        // la guía: abrir, bajar 3, OK → canal 4; Atrás con la guía la cierra sin cambiar de canal
        tecla(a, KeyEvent.KEYCODE_MENU, pausa = 800)
        val guia = a.findViewById<View>(R.id.guide)
        if (guia.visibility != View.VISIBLE) fallas.add("[$quien] MENÚ no abrió la guía")
        repeat(3) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 300) }
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500)
        if (ahora() != 4) fallas.add("[$quien] guía: 3 abajo desde el 1 y OK dejó el canal ${ahora()} (esperado 4)")
        if (guia.visibility == View.VISIBLE) fallas.add("[$quien] OK en un canal de la guía no la cerró")
        tecla(a, KeyEvent.KEYCODE_MENU, pausa = 800); repeat(2) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 200) }
        tecla(a, KeyEvent.KEYCODE_BACK, pausa = 800)
        if (guia.visibility == View.VISIBLE) fallas.add("[$quien] Atrás no cerró la guía")
        if (ahora() != 4) fallas.add("[$quien] cerrar la guía con Atrás cambió el canal a ${ahora()}")
        if (a.isFinishing) fallas.add("[$quien] Atrás con la guía abierta cerró la app")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Atrás: en el Catálogo desde una fila de abajo vuelve a la 1.ª con la portada; en la ficha, del 2.º nivel al 1.º
    @Test fun atrasHaceLoEsperado() {
        quien = "atrás"
        val c = catalogo(); val a = c.get()
        repeat(5) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 300) }
        tecla(a, KeyEvent.KEYCODE_BACK, pausa = 1200)
        if (a.isFinishing) fallas.add("[$quien] Atrás desde la fila 6 cerró el Catálogo (debía subir a la 1.ª)")
        if (filaDelFoco(a) != BANNER) fallas.add("[$quien] Atrás desde la fila 5 dejó el foco en la fila ${filaDelFoco(a)} (debía volver al banner)")
        if (a.findViewById<View>(R.id.tvHero).alpha < 0.99f) fallas.add("[$quien] Atrás arriba: la portada quedó escondida")
        cerrarPantalla(c)
        val d = abrir(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747"), 4); val b = d.get()
        val acts = b.findViewById<View>(R.id.actions)
        tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 500); tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 800)
        tecla(b, KeyEvent.KEYCODE_BACK, pausa = 800)
        if (b.isFinishing) fallas.add("[$quien] ficha: Atrás desde los episodios cerró la ficha (debía volver a la portada)")
        if (!acts.isShown) fallas.add("[$quien] ficha: Atrás desde los episodios no volvió a la portada")
        revisarFoco(b, "ficha tras Atrás")
        tecla(b, KeyEvent.KEYCODE_BACK, pausa = 500)
        if (!b.isFinishing) fallas.add("[$quien] ficha: el 2.º Atrás no la cerró")
        cerrarPantalla(d)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Impaciente con internet lento: la API tarda 4 s y aprieta de todo mientras carga (Catálogo, ficha y búsqueda);
    // sale de la ficha antes de que llegue
    @Test fun impacienteConInternetLento() {
        quien = "impaciente · internet lento"
        api.demoraMs = 4000
        val c = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), 0); val a = c.get()
        repeat(30) { tecla(a, intArrayOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_UP)[it % 4]); esperar(100) }
        esperar(6000)
        revisarFoco(a, "Catálogo cuando por fin cargó")
        if (filaDelFoco(a) < BANNER) fallas.add("[$quien] el Catálogo cargó pero el foco no está en ninguna fila ni en el banner (${foco(a)})")
        cerrarPantalla(c)
        val d = abrir(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747"), 0); val b = d.get()
        repeat(12) { tecla(b, intArrayOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_RIGHT)[it % 3]); esperar(80) }
        tecla(b, KeyEvent.KEYCODE_BACK); esperar(200)
        cerrarPantalla(d); esperar(5000) // la ficha llega con la pantalla ya cerrada
        val d2 = abrir(DetailActivity::class.java, Intent().putExtra("type", "movie").putExtra("id", "tt22084616"), 0); val b2 = d2.get()
        esperar(6000); revisarFoco(b2, "ficha cuando por fin cargó")
        cerrarPantalla(d2)
        api.demoraMs = 0
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Sin internet de golpe: la API se cae mientras navega
    @Test fun seCortaInternet() {
        quien = "sin internet"
        val c = catalogo(); val a = c.get()
        api.stop()
        repeat(60) { tecla(a, intArrayOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP)[it % 4]); esperar(150) }
        esperar(3000); revisarFoco(a, "Catálogo sin internet")
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 500)
        cerrarPantalla(c)
        val d = abrir(DetailActivity::class.java, Intent().putExtra("type", "movie").putExtra("id", "tt99999990"), 6); val b = d.get()
        repeat(20) { tecla(b, intArrayOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_CENTER)[it % 3]); esperar(100) }
        if (!b.isFinishing) revisarFoco(b, "ficha que no cargó (sin internet)")
        cerrarPantalla(d)
        val s2 = abrir(SearchActivity::class.java, seg = 2); val s = s2.get()
        for (ch in "breaking") tecla(s, KeyEvent.keyCodeFromString("KEYCODE_" + ch.uppercaseChar()))
        esperar(5000); revisarFoco(s, "búsqueda sin internet")
        cerrarPantalla(s2)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Sale y entra (Home, volver) muchas veces, y la pantalla se rearma (cambio de tamaño de letra / Android la recrea)
    @Test fun saleYEntra() {
        quien = "sale y entra"
        for (cls in listOf(TvActivity::class.java, LiveActivity::class.java, SearchActivity::class.java, DetailActivity::class.java)) {
            val intent = when (cls) {
                TvActivity::class.java -> Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)
                DetailActivity::class.java -> Intent().putExtra("type", "series").putExtra("id", "tt0903747")
                else -> Intent()
            }
            var c: ActivityController<out Activity> = abrir(cls, intent, 4)
            repeat(8) { i ->
                try {
                    tecla(c.get(), KeyEvent.KEYCODE_DPAD_DOWN)
                    c.pause(); if (i % 2 == 0) esperar(30)
                    c.stop(); esperar((i * 150).toLong())
                    c.restart().start().resume(); esperar(300)
                } catch (e: Throwable) { fallas.add("[$quien] ${cls.simpleName} al salir y volver (vez ${i + 1}): ${e.stackTraceToString().take(900)}") }
            }
            esperar(1500)
            if (!c.get().isFinishing) revisarFoco(c.get(), "${cls.simpleName} tras salir y volver 8 veces")
            // Se rearma (como al cambiar el tamaño de letra o cuando Android la recrea)
            try { tecla(c.get(), KeyEvent.KEYCODE_DPAD_DOWN, pausa = 300); c = c.recreate(); esperar(3000) }
            catch (e: Throwable) { fallas.add("[$quien] ${cls.simpleName} al rearmarse: ${e.stackTraceToString().take(900)}") }
            if (!c.get().isFinishing) revisarFoco(c.get(), "${cls.simpleName} rearmada")
            repeat(20) { tecla(c.get(), intArrayOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP)[it % 3]) }
            cerrarPantalla(c)
        }
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Detalle de la falla de «sale y entra» en En vivo: ¿con qué queda la pantalla y responde la 1.ª tecla?
    @Test fun enVivoAlVolver() {
        quien = "en vivo al volver"
        val p = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)
        for (conGuia in listOf(true, false)) {
            p.edit().clear().commit()
            val c = abrir(LiveActivity::class.java, seg = 6); val a = c.get()
            tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500) // pone el canal 1 a pantalla completa
            if (conGuia) tecla(a, KeyEvent.KEYCODE_MENU, pausa = 800)
            val guia = a.findViewById<View>(R.id.guide)
            println("ANTES conGuia=$conGuia guía=${guia.visibility == View.VISIBLE} foco=${foco(a)?.javaClass?.simpleName}")
            c.pause(); c.stop(); esperar(500); c.restart().start().resume(); esperar(1500)
            println("VUELTA guía=${guia.visibility == View.VISIBLE} foco=${foco(a)?.javaClass?.simpleName} canal=${p.getInt("lastId", -1)}")
            tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 1500)
            println("1.ª TECLA abajo: guía=${guia.visibility == View.VISIBLE} foco=${foco(a)?.javaClass?.simpleName} canal=${p.getInt("lastId", -1)}")
            if (!conGuia && p.getInt("lastId", -1) != 2) fallas.add("[$quien] sin guía, la 1.ª flecha abajo al volver no cambió al canal 2 (quedó ${p.getInt("lastId", -1)})")
            if (conGuia && guia.visibility == View.VISIBLE && foco(a) == null) fallas.add("[$quien] con la guía abierta, al volver la 1.ª flecha no enfocó nada")
            cerrarPantalla(c)
        }
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Cuellos de botella: cuánto trabaja la pantalla por cada tecla (la 2.ª vez, ya en caliente). En una TV box todo es
    // ~10–30 veces más lento que aquí: lo que pase de ~25 ms aquí se nota allá.
    @Test fun medirTeclas() {
        quien = "medición"
        fun medir(a: Activity, nombre: String, code: Int, veces: Int = 6, pausa: Long = 400): String {
            val t = ArrayList<Long>()
            repeat(veces) { val t0 = System.nanoTime(); tecla(a, code); t.add((System.nanoTime() - t0) / 1_000_000); esperar(pausa) }
            return "$nombre: ${t.joinToString(" ")} ms (máx ${t.max()})"
        }
        val out = ArrayList<String>()
        repeat(2) { vuelta ->
            out.clear()
            val c = catalogo(); val a = c.get()
            out += medir(a, "catálogo abajo", KeyEvent.KEYCODE_DPAD_DOWN, 8)
            out += medir(a, "catálogo derecha", KeyEvent.KEYCODE_DPAD_RIGHT, 8, 250)
            out += medir(a, "catálogo arriba", KeyEvent.KEYCODE_DPAD_UP, 8)
            var t0 = System.nanoTime(); tecla(a, KeyEvent.KEYCODE_DPAD_CENTER); out += "catálogo OK (abrir ficha): ${(System.nanoTime() - t0) / 1_000_000} ms"
            cerrarPantalla(c)
            t0 = System.nanoTime()
            val d = abrir(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747"), 0); out += "ficha: crear ${(System.nanoTime() - t0) / 1_000_000} ms"
            esperar(3000); val b = d.get()
            out += medir(b, "ficha abajo", KeyEvent.KEYCODE_DPAD_DOWN, 3, 600)
            out += medir(b, "ficha derecha (episodios)", KeyEvent.KEYCODE_DPAD_RIGHT, 6, 250)
            cerrarPantalla(d)
            val s2 = abrir(SearchActivity::class.java, seg = 2); val s = s2.get()
            val tt = ArrayList<Long>(); for (ch in "breaking") { val x = System.nanoTime(); tecla(s, KeyEvent.keyCodeFromString("KEYCODE_" + ch.uppercaseChar())); tt.add((System.nanoTime() - x) / 1_000_000) }
            out += "búsqueda letra: ${tt.joinToString(" ")} ms"
            esperar(2500)
            cerrarPantalla(s2)
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            t0 = System.nanoTime(); val l = abrir(LiveActivity::class.java, seg = 0); out += "en vivo: crear ${(System.nanoTime() - t0) / 1_000_000} ms"
            esperar(5000); val la = l.get()
            out += medir(la, "guía abajo", KeyEvent.KEYCODE_DPAD_DOWN, 8, 250)
            t0 = System.nanoTime(); tecla(la, KeyEvent.KEYCODE_DPAD_CENTER); out += "guía OK (poner canal): ${(System.nanoTime() - t0) / 1_000_000} ms"
            esperar(2000)
            out += medir(la, "zapping abajo", KeyEvent.KEYCODE_DPAD_DOWN, 8, 900)
            out += medir(la, "abrir guía (MENÚ)", KeyEvent.KEYCODE_MENU, 1, 800)
            out += medir(la, "OK recientes", KeyEvent.KEYCODE_BACK, 1, 500)
            out += medir(la, "OK recientes", KeyEvent.KEYCODE_DPAD_CENTER, 1, 500)
            out += medir(la, "recientes derecha", KeyEvent.KEYCODE_DPAD_RIGHT, 6, 200)
            cerrarPantalla(l)
            println("MEDICIÓN vuelta ${vuelta + 1}"); out.forEach { println("MEDIDA $it") }
        }
        lentas.clear(); fallas.clear()
    }

    // ---------- Configuración ----------

    @Test fun curiosoEnConfiguracion() {
        quien = "curioso · configuración"
        val c = abrir(SettingsActivity::class.java, seg = 2); val a = c.get()
        val teclas = intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        repeat(250) { i ->
            tecla(a, teclas[rnd.nextInt(teclas.size)])
            if (i % 50 == 49) { esperar(400); revisarFoco(a, "tras ${i + 1} teclas") }
        }
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // ======== 10-12: usuarios nuevos (pedido del usuario: «testing a full… como usuarios reales con mando, en
    // dispositivos con poca memoria, rápidos, enojados, normales, muy lentos; busca cuellos de botella, fallos y cómo
    // mejorar la UI/UX») ========

    /** Lo que hace Android cuando falta memoria: avisos de «suelta lo que puedas» y la limpieza propia de la app. */
    private fun apretarMemoria(a: Activity) {
        try {
            for (lv in intArrayOf(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                    android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)) {
                a.application.onTrimMemory(lv); a.onTrimMemory(lv)
            }
            a.application.onLowMemory(); a.onLowMemory()
            val mw = dev.tvchile.app.MemWatch
            mw.javaClass.getDeclaredMethod("relief", Context::class.java).apply { isAccessible = true }.invoke(mw, a.applicationContext)
            loop.idle()
        } catch (e: Throwable) { fallas.add("[$quien] cierre al soltar memoria en ${a.javaClass.simpleName}: ${(e.cause ?: e).stackTraceToString().take(900)}") }
    }

    private fun equipoDePocaMemoria() {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        shadowOf(am).setIsLowRamDevice(true)
        shadowOf(am).setMemoryClass(96)
        LiveLight.forgetWeak() // 29-12: el «equipo débil» se recuerda; aquí se simula otro equipo
    }

    // Poca memoria: TV box de 1 GB. Android pide soltar memoria una y otra vez mientras navega Catálogo, ficha, guía y
    // búsqueda; la app debe seguir respondiendo, con el foco donde estaba y sin cerrarse.
    @Test fun pocaMemoria() {
        quien = "poca memoria"
        equipoDePocaMemoria()
        val c = catalogo(); val a = c.get()
        repeat(6) { i ->
            tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 200); tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 200)
            val antes = tarjetaDelFoco(a)?.id
            apretarMemoria(a); esperar(500)
            revisarFoco(a, "Catálogo tras soltar memoria (vez ${i + 1})")
            if (tarjetaDelFoco(a)?.id != antes) fallas.add("[$quien] soltar memoria movió el foco del Catálogo: «$antes» → «${tarjetaDelFoco(a)?.id}»")
        }
        mantener(a, KeyEvent.KEYCODE_DPAD_UP, 12); esperar(800)
        if (filaDelFoco(a) != BANNER) fallas.add("[$quien] tras soltar memoria, subir no llegó al banner (${filaDelFoco(a)})")
        cerrarPantalla(c)
        val d = abrir(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747"), 4); val b = d.get()
        tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 400); tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 600)
        apretarMemoria(b); esperar(500)
        mantener(b, KeyEvent.KEYCODE_DPAD_RIGHT, 10); esperar(600); revisarFoco(b, "ficha (episodios) tras soltar memoria")
        // Sale a otra app con la ficha abierta (memoria crítica) y vuelve
        d.pause().stop(); apretarMemoria(b); esperar(300); d.restart().start().resume(); esperar(1200)
        revisarFoco(b, "ficha al volver tras soltar memoria")
        cerrarPantalla(d)
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val l = abrir(LiveActivity::class.java, seg = 6); val la = l.get()
        tecla(la, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500)
        tecla(la, KeyEvent.KEYCODE_MENU, pausa = 800)
        repeat(4) { mantener(la, KeyEvent.KEYCODE_DPAD_DOWN, 5); apretarMemoria(la); esperar(300) }
        revisarFoco(la, "guía tras soltar memoria")
        // En vivo tapado por una película (onStop) cuando falta memoria: suelta el canal; al volver tiene que seguir sonando
        l.pause().stop(); apretarMemoria(la); esperar(800); l.restart().start().resume(); esperar(2500)
        if (la.isFinishing) fallas.add("[$quien] En vivo se cerró al volver tras soltar memoria")
        tecla(la, KeyEvent.KEYCODE_BACK, pausa = 500)
        tecla(la, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 1500)
        cerrarPantalla(l)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // La guía a tope: categorías con el botón GUÍA y con arriba, elegir categoría con OK, ráfagas de TV lenta,
    // números con la guía abierta, mantener hasta dar la vuelta varias veces. Siempre UN solo canal marcado y el foco visible.
    @Test fun guiaATope() {
        quien = "guía a tope"
        val p = ctx.getSharedPreferences("live", Context.MODE_PRIVATE); p.edit().clear().commit()
        val c = abrir(LiveActivity::class.java, seg = 6); val a = c.get()
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500)
        tecla(a, KeyEvent.KEYCODE_MENU, pausa = 800)
        val chips = a.findViewById<android.widget.LinearLayout>(R.id.chips)
        fun enChips() = foco(a)?.let { f -> var v: Any? = f; while (v is View) { if (v === chips) return@let true; v = v.parent }; false } == true
        // GUÍA → categorías; derecha; OK elige la categoría
        tecla(a, KeyEvent.KEYCODE_GUIDE, pausa = 400)
        if (!enChips()) fallas.add("[$quien] GUÍA con la guía abierta no llevó a las categorías (foco: ${foco(a)?.javaClass?.simpleName})")
        tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 300)
        val elegida = (foco(a) as? android.widget.TextView)?.text?.toString()
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 600)
        revisarFoco(a, "tras elegir la categoría «$elegida» con OK")
        val lista = a.findViewById<RecyclerView>(R.id.list)
        fun canalDelFoco(): String? = foco(a)?.let { f -> lista.findContainingViewHolder(f)?.bindingAdapterPosition }?.let { pos ->
            @Suppress("UNCHECKED_CAST") (LiveActivity::class.java.getDeclaredField("shown").apply { isAccessible = true }.get(a) as List<Api.Channel>).getOrNull(pos)?.category }
        if (canalDelFoco() != elegida) fallas.add("[$quien] tras elegir «$elegida» el foco no quedó en un canal de esa categoría (${canalDelFoco()})")
        // Recorre todas las categorías: GUÍA (a la elegida), derecha, OK
        repeat(6) {
            tecla(a, KeyEvent.KEYCODE_GUIDE, pausa = 300)
            if (!enChips()) fallas.add("[$quien] GUÍA no llevó a las categorías (vuelta ${it + 1})")
            tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 150)
            val cat = (foco(a) as? android.widget.TextView)?.text?.toString()
            tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 400); revisarFoco(a, "tras elegir «$cat»")
            if (cat != null && cat != "Todos" && canalDelFoco() != cat) fallas.add("[$quien] tras elegir «$cat» el foco no quedó en un canal de esa categoría (${canalDelFoco()})")
        }
        tecla(a, KeyEvent.KEYCODE_GUIDE, pausa = 300)
        mantener(a, KeyEvent.KEYCODE_DPAD_LEFT, 10); tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 500) // «Todos»
        tecla(a, KeyEvent.KEYCODE_GUIDE, pausa = 300)
        // Abajo desde las categorías: al canal
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 500)
        if (enChips() || foco(a) == null) fallas.add("[$quien] abajo desde las categorías no bajó a los canales")
        // Ráfagas de TV lenta en la guía: 7 abajo sin dibujar, varias veces (da la vuelta)
        val list = a.findViewById<RecyclerView>(R.id.list)
        repeat(5) { repeat(7) { k -> tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, rep = k, soltar = false, dibujar = false) }; esperar(700); revisarFoco(a, "guía tras una ráfaga de 7 abajo") }
        repeat(3) { repeat(9) { k -> tecla(a, KeyEvent.KEYCODE_DPAD_UP, rep = k, soltar = false, dibujar = false) }; esperar(700); revisarFoco(a, "guía tras una ráfaga de 9 arriba") }
        // Foco centrado: la fila enfocada tiene que estar entera en pantalla
        foco(a)?.let { f ->
            val r = android.graphics.Rect(); val ok = f.getGlobalVisibleRect(r)
            if (!ok || r.height() < f.height) fallas.add("[$quien] el canal enfocado quedó cortado o fuera de la pantalla ($r, alto ${f.height})")
        }
        // Números con la guía abierta: lleva el foco a ese canal sin cambiar lo que suena
        val sonando = p.getInt("lastId", -1)
        tecla(a, KeyEvent.KEYCODE_9); esperar(3500)
        if (p.getInt("lastId", -1) != sonando) fallas.add("[$quien] marcar 9 con la guía abierta cambió el canal que suena (${sonando} → ${p.getInt("lastId", -1)})")
        revisarFoco(a, "tras marcar 9 con la guía abierta")
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500)
        if (p.getInt("lastId", -1) != 9) fallas.add("[$quien] marcar 9 en la guía y OK dejó el canal ${p.getInt("lastId", -1)}")
        // Mantener abajo 60 (varias vueltas) sin soltar
        tecla(a, KeyEvent.KEYCODE_MENU, pausa = 800)
        mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 60); esperar(800); revisarFoco(a, "guía tras mantener abajo 60")
        // Siempre un solo canal marcado (pintado como elegido) entre las filas a la vista
        val marcadas = (0 until list.childCount).count { i -> list.getChildAt(i).isSelected || list.getChildAt(i).isActivated }
        if (marcadas > 1) fallas.add("[$quien] $marcadas canales marcados a la vez en la guía")
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // TV muy lenta en la ficha y el teclado de la búsqueda: teclas en ráfaga sin dejar dibujar
    @Test fun muyLentaEnFichaYTeclado() {
        quien = "tv muy lenta · ficha y teclado"
        val d = abrir(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747"), 4); val b = d.get()
        repeat(3) { k -> tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, rep = k, soltar = false, dibujar = false) }; esperar(900)
        revisarFoco(b, "ficha tras una ráfaga de 3 abajo")
        repeat(4) { repeat(12) { k -> tecla(b, KeyEvent.KEYCODE_DPAD_RIGHT, rep = k, soltar = false, dibujar = false) }; esperar(600); revisarFoco(b, "ficha tras 12 derecha en ráfaga") }
        repeat(2) { repeat(6) { k -> tecla(b, KeyEvent.KEYCODE_DPAD_UP, rep = k, soltar = false, dibujar = false) }; esperar(600); revisarFoco(b, "ficha tras 6 arriba en ráfaga") }
        repeat(2) { repeat(6) { k -> tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, rep = k, soltar = false, dibujar = false) }; esperar(600); revisarFoco(b, "ficha tras 6 abajo en ráfaga") }
        cerrarPantalla(d)
        val s2 = abrir(SearchActivity::class.java, seg = 3); val s = s2.get()
        val q = s.findViewById<android.widget.EditText>(R.id.query)
        // Con el teclado de la pantalla: derecha 2 y OK (una letra), muchas veces en ráfaga
        repeat(6) {
            // De la A a la G (7 columnas), una a la derecha y OK: sin salir del teclado (derecha en la G va a la derecha)
            if (it > 0) tecla(s, KeyEvent.KEYCODE_DPAD_RIGHT, dibujar = false)
            tecla(s, KeyEvent.KEYCODE_DPAD_CENTER, dibujar = false)
        }
        esperar(1500)
        if (q.text.toString() != "abcdef") fallas.add("[$quien] 6 letras (A a F) con el teclado de la pantalla en ráfaga dejaron «${q.text}» (${q.text.length} letras)")
        revisarFoco(s, "búsqueda tras escribir en ráfaga")
        repeat(10) { k -> tecla(s, KeyEvent.KEYCODE_DPAD_DOWN, rep = k, soltar = false, dibujar = false) }; esperar(600)
        repeat(20) { k -> tecla(s, KeyEvent.KEYCODE_DPAD_RIGHT, rep = k, soltar = false, dibujar = false) }; esperar(1500)
        revisarFoco(s, "búsqueda tras ráfagas hacia los resultados")
        cerrarPantalla(s2)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Teclas de video en En vivo: pausa, retroceder, adelantar y «En vivo» seguidas y mantenidas
    @Test fun teclasDeVideoEnVivo() {
        quien = "teclas de video · en vivo"
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val c = abrir(LiveActivity::class.java, seg = 6); val a = c.get()
        tecla(a, KeyEvent.KEYCODE_DPAD_CENTER, pausa = 1500)
        val ks = intArrayOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_TV, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_INFO) // sin Atrás: dos seguidos = salir (es así)
        repeat(200) { i ->
            tecla(a, ks[rnd.nextInt(ks.size)], rep = if (rnd.nextInt(4) == 0) rnd.nextInt(10) else 0)
            if (rnd.nextInt(3) == 0) esperar(rnd.nextInt(120).toLong())
            if (a.isFinishing) { fallas.add("[$quien] En vivo se cerró tras ${i + 1} teclas"); return@repeat }
        }
        esperar(1500)
        cerrarPantalla(c)
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Android mata la app con la pantalla atrás (TV box con poca memoria) y la vuelve a armar desde lo guardado
    @Test fun androidMataLaApp() {
        quien = "android mata la app"
        equipoDePocaMemoria()
        for ((cls, intent) in listOf(TvActivity::class.java to Intent().putExtra(TvSidebar.EXTRA_CATALOG, true),
                DetailActivity::class.java to Intent().putExtra("type", "series").putExtra("id", "tt0903747"),
                LiveActivity::class.java to Intent(), SearchActivity::class.java to Intent(), SettingsActivity::class.java to Intent())) {
            val c = abrir(cls, intent, 4); val a = c.get()
            repeat(3) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 200) }; tecla(a, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 300)
            val estado = android.os.Bundle()
            try { c.pause().stop().saveInstanceState(estado).destroy(); loop.idle() } catch (e: Throwable) { fallas.add("[$quien] ${cls.simpleName} al guardar su estado: ${e.stackTraceToString().take(700)}") }
            // Proceso nuevo: lo de memoria se pierde (las fichas guardadas en memoria, el inicio)
            (Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
            val c2 = Robolectric.buildActivity(cls, intent)
            try { c2.create(estado).start().restoreInstanceState(estado).postCreate(estado).resume().visible(); esperar(4000) }
            catch (e: Throwable) { fallas.add("[$quien] ${cls.simpleName} no se pudo rearmar desde lo guardado: ${e.stackTraceToString().take(900)}"); continue }
            val b = c2.get()
            if (!b.isFinishing) {
                tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 600)
                revisarFoco(b, "${cls.simpleName} rearmada tras matar la app")
            }
            cerrarPantalla(c2)
        }
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    // Adulto mayor con letra «Muy grande», tranquilo: lo enfocado tiene que verse entero (no cortado ni fuera de la pantalla)
    @Test fun mayorConLetraMuyGrande() {
        quien = "letra muy grande"
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putInt("textSize", 2).commit()
        fun entero(a: Activity, donde: String) {
            val f = foco(a) ?: return
            val r = android.graphics.Rect()
            val dm = a.resources.displayMetrics
            if (!f.getGlobalVisibleRect(r)) { fallas.add("[$quien] $donde: lo enfocado (${f.javaClass.simpleName}) no se ve"); return }
            val corte = f.width - r.width() > f.width / 4 || f.height - r.height() > f.height / 4
            if (corte || r.right > dm.widthPixels || r.bottom > dm.heightPixels)
                fallas.add("[$quien] $donde: lo enfocado (${f.javaClass.simpleName} ${(f as? android.widget.TextView)?.text ?: ""}) queda cortado: ve $r de ${f.width}x${f.height}")
            // Textos de una línea cortados con «…» en lo enfocado
            (f as? android.widget.TextView)?.layout?.let { l -> if (l.lineCount > 0 && l.getEllipsisCount(l.lineCount - 1) > 0) fallas.add("[$quien] $donde: «${f.text}» queda cortado con «…»") }
        }
        try {
            val c = catalogo(); val a = c.get()
            entero(a, "Catálogo al abrir")
            repeat(4) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 700); entero(a, "Catálogo fila ${it + 2}") }
            tecla(a, KeyEvent.KEYCODE_DPAD_LEFT, pausa = 700); entero(a, "menú lateral")
            cerrarPantalla(c)
            val d = abrir(DetailActivity::class.java, Intent().putExtra("type", "series").putExtra("id", "tt0903747"), 4); val b = d.get()
            entero(b, "ficha al abrir")
            tecla(b, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 500); entero(b, "ficha 2.º botón")
            tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 600); entero(b, "ficha pestañas")
            tecla(b, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 800); entero(b, "ficha episodios")
            repeat(5) { tecla(b, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 300); entero(b, "ficha episodio ${it + 2}") }
            cerrarPantalla(d)
            val s2 = abrir(SettingsActivity::class.java, seg = 2); val s = s2.get()
            repeat(4) { tecla(s, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 300); entero(s, "Configuración categoría ${it + 2}") }
            tecla(s, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 400)
            repeat(8) { tecla(s, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 300); entero(s, "Configuración opción ${it + 2}") }
            cerrarPantalla(s2)
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            val l = abrir(LiveActivity::class.java, seg = 6); val la = l.get()
            entero(la, "guía al abrir")
            repeat(5) { tecla(la, KeyEvent.KEYCODE_DPAD_DOWN, pausa = 400); entero(la, "guía canal ${it + 2}") }
            tecla(la, KeyEvent.KEYCODE_GUIDE, pausa = 400); entero(la, "guía categorías")
            repeat(5) { tecla(la, KeyEvent.KEYCODE_DPAD_RIGHT, pausa = 300); entero(la, "guía categoría ${it + 2}") }
            cerrarPantalla(l)
        } finally { ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putInt("textSize", 0).commit() }
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }
}
