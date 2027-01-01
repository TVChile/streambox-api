package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.MainActivity
import dev.tvchile.app.R
import dev.tvchile.app.phone.CardsAdapter
import dev.tvchile.app.phone.RowModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// Catálogo «como Netflix» (30-12): Top 10 con sus puestos, datos del título enfocado debajo de su fila (y las filas de
// abajo corridas), panel al mantener OK y hoja rápida en el celular. Sin internet (ApiDeMentira(true)).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogoNetflixTest {
    private lateinit var api: ApiDeMentira
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val loop get() = shadowOf(Looper.getMainLooper())

    @Before fun preparar() {
        api = ApiDeMentira(true).also { it.start() }
        val cw = JSONArray().put(JSONObject().put("id", "pp0903747").put("type", "series").put("title", "Breaking Bad").put("pos", 1260.0).put("dur", 2820.0).put("season", 2).put("episode", 5))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().clear().putString("continue", cw.toString()).commit()
        ctx.getSharedPreferences("mylist", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun cerrar() { api.stop() }

    private fun esperar(ms: Long) {
        val until = System.currentTimeMillis() + ms
        do { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(15) } while (System.currentTimeMillis() < until)
    }
    private fun hasta(que: String, seg: Int = 12, f: () -> Boolean) {
        val until = System.currentTimeMillis() + seg * 1000L
        while (!f()) { assertTrue(que, System.currentTimeMillis() < until); esperar(60) }
    }
    private fun tecla(a: Activity, code: Int) {
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)); esperar(120)
    }
    private fun textos(v: View): List<String> = when (v) {
        is TextView -> if (v.visibility == View.VISIBLE) listOf(v.text.toString()) else emptyList()
        is ViewGroup -> if (v.visibility == View.VISIBLE) (0 until v.childCount).flatMap { textos(v.getChildAt(it)) } else emptyList()
        else -> emptyList()
    }
    private fun tocar(raiz: View, texto: String) {
        fun find(v: View): View? { if (v is TextView && v.text.toString() == texto && v.isShown) return v; if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i))?.let { return it }; return null }
        var v: View? = find(raiz); assertNotNull("no está «$texto»: ${textos(raiz)}", v)
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        v!!.performClick(); esperar(500)
    }

    // [real]: un inicio de verdad (home-real.json), que trae la fila «Top 10»
    private fun tv(real: Boolean = false, ver: (TvActivity, RecyclerView) -> Unit) {
        if (real) { api.stop(); api = ApiDeMentira(true, real = true).also { it.start() } }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup()
        val a = c.get(); val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        hasta("no llegó el inicio") { rows.adapter!!.itemCount > 4 && a.window.decorView.findFocus()?.id == R.id.tvBanner }
        ver(a, rows)
        c.pause().stop().destroy()
    }

    private fun fila(rows: RecyclerView, p: Int) = rows.findViewHolderForAdapterPosition(p) as TvRowsAdapter.VH
    private fun top(rows: RecyclerView) = (0 until rows.adapter!!.itemCount).first { (rows.adapter as TvRowsAdapter).ranked(it) }

    // 01-01-2027 (pedido del usuario: «quiero que el top no muestre esa metadata abajo»)
    @Test fun top10SinDatosAbajo() = tv(real = true) { a, rows ->
        val t = top(rows); assertTrue("la fila Top 10 de prueba", t in 1 until rows.adapter!!.itemCount - 1)
        repeat(t + 1) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(900) }
        val c = a.window.decorView.findFocus().getTag(R.id.poster) as dev.tvchile.app.phone.Card
        hasta("no llegó la ficha") { Api.detailsCached(c.type, c.id) != null }; esperar(600)
        val sinopsis = Api.detailsCached(c.type, c.id)!!.overview!!.take(20)
        fun textos(v: View): List<String> = if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { textos(v.getChildAt(it)) }
            else if (v is TextView && v.isShown) listOf(v.text.toString()) else emptyList()
        assertFalse("sinopsis debajo del Top 10", textos(rows).any { it.startsWith(sinopsis) } || textos(a.findViewById(R.id.tvRoot)).any { it.startsWith(sinopsis) && a.findViewById<View>(R.id.tvHero).visibility != View.VISIBLE })
        for (i in 0 until rows.childCount) assertEquals("fila corrida", 0f, rows.getChildAt(i).translationY, 0.5f)
        assertTrue("el título de la otra fila va más tenue", fila(rows, t + 1).title.alpha < fila(rows, t).title.alpha)
        a.onBackPressedDispatcher.onBackPressed(); esperar(900)
        assertEquals(R.id.tvBanner, a.window.decorView.findFocus().id)
        assertEquals("arriba del todo", 0, (rows.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition())
    }

    /** Cuadro a cuadro (16 ms) con la flecha mantenida como un control de verdad (cada 50 ms desde los 400): cuánto se movió en cada uno. */
    private fun mantener(a: Activity, code: Int, ms: Int, mirar: () -> Unit) {
        // Un cuadro cada 16 ms del reloj (de fábrica Robolectric adelanta el reloj en cada cuadro que dibuja)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true); org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        val t0 = android.os.SystemClock.uptimeMillis(); var rep = 0
        // Lo que la pantalla no toma lo mueve Android, como en la TV (en la dirección de la flecha)
        val dir = when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT; KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP; KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN; else -> View.FOCUS_RIGHT }
        a.dispatchKeyEvent(KeyEvent(t0, t0, KeyEvent.ACTION_DOWN, code, 0)).let { if (!it) a.window.decorView.findFocus()?.focusSearch(dir)?.requestFocus() }
        while (true) {
            val at = (android.os.SystemClock.uptimeMillis() - t0).toInt()
            if (at > ms) break
            while (400 + rep * 50 <= at) { rep++; if (!a.dispatchKeyEvent(KeyEvent(t0, t0 + 350 + rep * 50, KeyEvent.ACTION_DOWN, code, rep))) a.window.decorView.findFocus()?.focusSearch(dir)?.requestFocus() }
            loop.idleFor(java.time.Duration.ofMillis(16)); mirar()
        }
        a.dispatchKeyEvent(KeyEvent(t0, t0 + ms, KeyEvent.ACTION_UP, code, 0))
        repeat(60) { loop.idleFor(java.time.Duration.ofMillis(16)) }
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
    }

    // 30-12 (el usuario: «imagina intentar navegar hacia abajo superrápido, seguro se pegaría o se vería feo»): las filas
    // corren parejo (ni saltos de una fila ni frenadas), bajo un marco fijo, y al soltar el foco queda en su lugar
    @Test fun flechaMantenidaCorreParejo() = tv(real = true) { a, rows ->
        repeat(2) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(500) }
        val alto = fila(rows, 1).itemView.height; val pasos = ArrayList<Int>(); var y = 0; var t = 0
        val l = object : RecyclerView.OnScrollListener() { override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) { y += dy } }
        rows.addOnScrollListener(l); var antes = 0; var marcos = 0
        mantener(a, KeyEvent.KEYCODE_DPAD_DOWN, 1300) { t += 16; if (t > 750) pasos += y - antes; antes = y; if (TvCardsAdapter.holding) marcos++ }
        assertTrue("sin marco fijo ($marcos): $pasos", marcos > 20)
        val max = pasos.max(); val min = pasos.min()
        assertTrue("salta: $max px en un cuadro (fila de $alto): $pasos", max < alto / 2)
        assertTrue("se detiene entre un paso y otro: $pasos", min > max / 4)
        esperar(1200)
        val f = a.window.decorView.findFocus()!!; val vh = rows.findContainingItemView(f)!!
        assertEquals("la fila quedó fuera de su lugar", rows.paddingTop, vh.top)
        assertTrue("bajó poco: ${rows.getChildAdapterPosition(vh)}", rows.getChildAdapterPosition(vh) >= 6 || rows.getChildAdapterPosition(vh) == rows.adapter!!.itemCount - 1)
        assertFalse(TvCardsAdapter.holding); assertEquals("la tarjeta enfocada no creció", 1.1f, f.scaleX, 0.02f); assertNotNull(f.foreground)
        rows.removeOnScrollListener(l)
        // Una tecla al lado mientras aún se desliza vale en la fila a la que se iba
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)); loop.idleFor(java.time.Duration.ofMillis(16))
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)); loop.idleFor(java.time.Duration.ofMillis(16))
        val aqui = rows.getChildAdapterPosition(vh) - 2
        if (!a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))) a.window.decorView.findFocus()?.focusSearch(View.FOCUS_RIGHT)?.requestFocus()
        esperar(900)
        assertEquals(aqui, rows.findContainingViewHolder(a.window.decorView.findFocus()!!)!!.bindingAdapterPosition)
        assertFalse(TvCardsAdapter.holding)
    }

    @Test fun derechaMantenidaBajoUnMarcoFijo() = tv(real = true) { a, rows ->
        repeat(2) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(500) }
        var marcos = 0; var crecidas = 0
        mantener(a, KeyEvent.KEYCODE_DPAD_RIGHT, 800) { if (TvCardsAdapter.holding) { marcos++; val f = a.window.decorView.findFocus(); if (f?.foreground != null) crecidas++ } }
        esperar(1000)
        val f = a.window.decorView.findFocus()!!
        assertEquals("cambió de fila", 1, rows.findContainingViewHolder(f)!!.bindingAdapterPosition)
        if (fila(rows, 1).list.adapter!!.itemCount > 12) assertTrue("sin marco fijo", marcos > 5)
        assertEquals("anillos sueltos bajo el marco", 0, crecidas)
        assertFalse(TvCardsAdapter.holding); assertNotNull(f.foreground); assertEquals(1.1f, f.scaleX, 0.02f)
    }

    // 01-01-2027 (el usuario: «al mantener la flecha izquierda para volver enfoca todo el tiempo la navbar»): vuelve por la fila
    // hasta la primera tarjeta y ahí se queda; recién una pulsación nueva abre el menú
    @Test fun izquierdaMantenidaVuelveSinAbrirElMenu() = tv(real = true) { a, rows ->
        repeat(2) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(500) }
        fun enFila() = a.window.decorView.findFocus()?.let { rows.findContainingItemView(it) } != null || rows.isFocused
        fun tarjeta() = fila(rows, 1).list.let { l -> l.getChildAdapterPosition(l.findContainingItemView(a.window.decorView.findFocus()!!)!!) }
        mantener(a, KeyEvent.KEYCODE_DPAD_RIGHT, 1100) {}
        esperar(900)
        assertTrue("avanzó poco: ${tarjeta()}", tarjeta() >= 5)
        var fuera = 0; var marcos = 0
        mantener(a, KeyEvent.KEYCODE_DPAD_LEFT, 2600) { if (!enFila()) fuera++; if (TvCardsAdapter.holding) marcos++ }
        esperar(900)
        assertEquals("el foco se fue al menú", 0, fuera)
        assertTrue("sin marco fijo", marcos > 5)
        assertEquals(0, tarjeta()); assertEquals(1, rows.findContainingViewHolder(a.window.decorView.findFocus()!!)!!.bindingAdapterPosition)
        assertFalse(TvCardsAdapter.holding); assertEquals(1.1f, a.window.decorView.findFocus()!!.scaleX, 0.02f)
        // A mitad de la corrida, abajo: el foco entra a esa fila y baja a la siguiente
        mantener(a, KeyEvent.KEYCODE_DPAD_RIGHT, 700) {}
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)); esperar(900)
        assertEquals(2, rows.findContainingViewHolder(a.window.decorView.findFocus()!!)!!.bindingAdapterPosition)
        tecla(a, KeyEvent.KEYCODE_DPAD_UP); esperar(700)
        while (tarjeta() > 0) { tecla(a, KeyEvent.KEYCODE_DPAD_LEFT); esperar(250) }
        tecla(a, KeyEvent.KEYCODE_DPAD_LEFT); esperar(300)
        assertFalse("una pulsación nueva en la primera tarjeta abre el menú", enFila())
    }

    // 01-01-2027 (el usuario: «al mantener la flecha derecha se va para la fila de arriba, y si mantengo la izquierda igual»):
    // en TODAS las filas, la flecha mantenida a los dos lados nunca saca el foco de su fila
    @Test fun flechaMantenidaNoCambiaDeFila() = tv(real = true) { a, rows ->
        val n = minOf(rows.adapter!!.itemCount, 7)
        val fuera = mutableSetOf<String>()
        fun filaFoco(): Int { val f = a.window.decorView.findFocus() ?: return -9; if (f === rows) return -2
            return rows.findContainingViewHolder(f)?.bindingAdapterPosition ?: run { fuera += (runCatching { a.resources.getResourceEntryName(f.id) }.getOrNull() ?: f.javaClass.simpleName); -3 } }
        val malas = mutableListOf<String>()
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(700)
        for (r in 0 until n) {
            if (r > 0) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(700) }
            val fr = filaFoco(); if (fr != r) { malas += "fila $r: al llegar el foco quedó en $fr"; continue }
            fun tarjeta() = fila(rows, r).list.let { l -> a.window.decorView.findFocus()?.let { l.findContainingItemView(it) }?.let { l.getChildAdapterPosition(it) } ?: -1 }
            for ((code, nom) in listOf(KeyEvent.KEYCODE_DPAD_RIGHT to "derecha", KeyEvent.KEYCODE_DPAD_LEFT to "izquierda")) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT && tarjeta() <= 0) continue // en la primera, una pulsación nueva abre el menú (así debe ser)
                val vistas = mutableSetOf<Int>()
                mantener(a, code, if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1600 else 2400) { filaFoco().let { if (it != -2) vistas += it } }
                esperar(700)
                val fin = filaFoco()
                if (fin != r || vistas.any { it != r }) malas += "fila $r «${(rows.adapter as TvRowsAdapter).titleAt(r)}» ($nom): pasó por $vistas y terminó en $fin"
            }
        }
        assertTrue(malas.joinToString("\n") + "\nfuera de las filas: $fuera", malas.isEmpty())
    }

    // 30-12 (el usuario con Frozen 2: «la info al principio carga mal: sin descripción y otra imagen; luego al abrir la
    // ficha carga bien»): con la ficha sin pedir todavía, el panel la espera y sale con los datos y la sinopsis
    @Test fun panelDelTituloConLaFichaSinPedir() = tv(real = true) { a, rows ->
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(900)
        val foco = a.window.decorView.findFocus()
        val c = foco.getTag(R.id.poster) as dev.tvchile.app.phone.Card
        // Se olvida la ficha en memoria (la fila la pudo dejar pedida)
        Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api).let { m -> synchronized(m) { (m as MutableMap<*, *>).clear() } }
        assertNull(Api.detailsCached(c.type, c.id))
        foco.performLongClick()
        hasta("no se abrió el panel") { CwPanel.isOpen }
        hasta("no llegó la ficha") { Api.detailsCached(c.type, c.id) != null }
        val ov = Api.detailsCached(c.type, c.id)!!.overview.orEmpty().take(18)
        assertTrue("la ficha de prueba trae sinopsis", ov.isNotEmpty())
        hasta("el panel sin la sinopsis") { textos(a.window.decorView).any { it.startsWith(ov) } }
        tecla(a, KeyEvent.KEYCODE_BACK); esperar(700)
        assertFalse(CwPanel.isOpen)
    }

    @Test fun mantenerOkAbreElPanelDelTitulo() = tv { a, rows ->
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(900)
        val foco = a.window.decorView.findFocus()
        val c = foco.getTag(R.id.poster) as dev.tvchile.app.phone.Card
        foco.performLongClick(); esperar(500)
        assertTrue(CwPanel.isOpen)
        assertTrue(textos(a.window.decorView).containsAll(listOf("Reproducir", "Agregar a Mi lista")))
        // OK sobre «Agregar a Mi lista»: queda guardado, el panel sigue abierto y ahora ofrece quitarlo
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); tecla(a, KeyEvent.KEYCODE_DPAD_CENTER); esperar(300)
        assertTrue(MyList.has(a, c.id)); assertTrue(CwPanel.isOpen)
        assertTrue(textos(a.window.decorView).contains("Quitar de Mi lista"))
        tecla(a, KeyEvent.KEYCODE_BACK); esperar(700)
        assertFalse(CwPanel.isOpen)
        assertEquals("el foco vuelve a la misma tarjeta", c.id, (a.window.decorView.findFocus()?.getTag(R.id.poster) as? dev.tvchile.app.phone.Card)?.id)
        assertNull("no se abrió nada", shadowOf(a).nextStartedActivity)
        // «Mi lista» aparece arriba sin mover lo que se está viendo, y los datos siguen debajo de la fila enfocada
        assertEquals(1, (rows.adapter as TvRowsAdapter).indexOf("Mi lista"))
        val fila = rows.findContainingItemView(a.window.decorView.findFocus())!!
        assertEquals("la fila enfocada no se movió", rows.paddingTop, fila.top); assertEquals(0f, fila.translationY, 0.5f)
    }

    @Test fun ultimaFilaTambienQuedaArriba() = tv { a, rows ->
        repeat(rows.adapter!!.itemCount + 3) { tecla(a, KeyEvent.KEYCODE_DPAD_DOWN) }
        esperar(800)
        val f = rows.findContainingItemView(a.window.decorView.findFocus())!!
        assertEquals("es la última", rows.adapter!!.itemCount - 1, rows.getChildAdapterPosition(f))
        assertEquals("la fila enfocada siempre en el mismo lugar", rows.paddingTop, f.top)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // la letra de verdad (para medir los números)
    @Test fun top10ConSusPuestos() {
        val items = (1..14).map { Api.Item("tt$it", "movie", "T$it", 2020, "http://127.0.0.1:9/$it.jpg") }
        val m = RowModel.of(Api.Row("Top 10 de la semana en Chile", items, "", "top10~hoy"))
        assertTrue(m.ranked); assertEquals(10, m.cards.size)
        assertFalse(RowModel.of(Api.Row("Otra", items, "", "tema~x")).ranked)
        for (tv in listOf(true, false)) {
            val list = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false) }
            list.adapter = if (tv) TvCardsAdapter(m.cards, {}, {}, tall = 200, ranked = true) else CardsAdapter(m.cards, ranked = true) { }
            list.measure(View.MeasureSpec.makeMeasureSpec(6000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 6000, 600)
            assertEquals(10, list.childCount)
            for (i in 0 until 10) {
                val cell = list.getChildAt(i); val num = cell.findViewById<View>(R.id.topRank); val art = cell.findViewById<View>(R.id.topPoster)
                assertTrue("el número se ve a la izquierda de la carátula", num.left < art.left && num.right > art.left)
                assertEquals("la carátula termina con la celda", cell.width, art.right)
            }
            // «10» es más ancho que «1»
            assertTrue(list.getChildAt(9).width > list.getChildAt(0).width)
        }
    }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celMantenerElDedoAbreLaHoja() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get()
        val rows = a.findViewById<RecyclerView>(R.id.rows)
        hasta("no llegó el inicio") { rows.adapter!!.itemCount > 5 }
        esperar(8000) // los destacados de prueba no traen carátula vertical: el inicio queda sin portada
        // «Para ti» no se monta sobre la primera fila
        val top = a.findViewById<View>(R.id.homeTopBar)
        val primera = (rows.layoutManager as LinearLayoutManager).findViewByPosition(0)!!
        assertTrue("montado: ${primera.top} < ${top.bottom}", primera.top >= top.bottom)
        rows.scrollBy(0, 900); esperar(500)
        val lista = (0 until rows.childCount).map { rows.getChildAt(it) }.first { it.findViewById<TextView>(R.id.rowTitle)?.text != "Continuar viendo" }.findViewById<RecyclerView>(R.id.rowList)
        val id = (lista.adapter as CardsAdapter).idAt(lista.getChildAdapterPosition(lista.getChildAt(0)))!!
        lista.getChildAt(0).performLongClick(); esperar(900)
        tocar(a.window.decorView, "Mi lista")
        assertTrue(MyList.has(a, id))
        a.onBackPressedDispatcher.onBackPressed(); esperar(700)
        assertFalse("la hoja se cerró y no la pantalla", a.isFinishing)
        assertFalse(textos(a.window.decorView).contains("Episodios e info") )
        c.pause().stop().destroy()
    }
}
