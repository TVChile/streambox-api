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

    private fun tv(ver: (TvActivity, RecyclerView) -> Unit) {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)).setup()
        val a = c.get(); val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        hasta("no llegó el inicio") { rows.adapter!!.itemCount > 4 && a.window.decorView.findFocus()?.id == R.id.tvBanner }
        ver(a, rows)
        c.pause().stop().destroy()
    }

    @Test fun datosDelTituloEnfocadoBajoSuFila() = tv { a, rows ->
        val info = a.findViewById<View>(R.id.tvInfo); val nombre = a.findViewById<TextView>(R.id.tvInfoTitle)
        fun fila(p: Int) = rows.findViewHolderForAdapterPosition(p) as TvRowsAdapter.VH
        assertFalse("con el banner a la vista no van", info.visibility == View.VISIBLE && info.alpha > 0f)
        // «Continuar viendo» ya lleva todo escrito en la tarjeta: sin datos debajo y la fila siguiente en su lugar
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN); esperar(700)
        assertEquals(0f, fila(1).itemView.translationY, 0.5f)
        assertFalse("sale en Continuar viendo", info.visibility == View.VISIBLE && info.alpha > 0f)
        tecla(a, KeyEvent.KEYCODE_DPAD_DOWN)
        hasta("no salieron los datos") { info.visibility == View.VISIBLE && info.alpha == 1f }
        val c = (a.window.decorView.findFocus().getTag(R.id.poster) as dev.tvchile.app.phone.Card)
        hasta("no llegó la ficha") { a.findViewById<TextView>(R.id.tvInfoText).text.isNotEmpty() }
        assertEquals("el nombre latino de la ficha", Api.detailsCached(c.type, c.id)!!.title, nombre.text.toString())
        assertFalse("nunca con puntos suspensivos", a.findViewById<TextView>(R.id.tvInfoText).text.contains("…"))
        // La fila de abajo se corrió lo justo: los datos no la tapan; la enfocada no se movió
        esperar(500)
        assertEquals(0f, fila(1).itemView.translationY, 0.5f)
        val abajo = fila(2).itemView
        assertTrue("tapa la fila de abajo: ${info.bottom} ${abajo.top + abajo.translationY + rows.top}", info.bottom <= abajo.top + abajo.translationY + fila(2).title.top)
        assertTrue("el título de la otra fila va más tenue", fila(2).title.alpha < fila(1).title.alpha)
        // Arriba del todo vuelve el banner: sin datos y las filas en su lugar
        tecla(a, KeyEvent.KEYCODE_DPAD_UP); tecla(a, KeyEvent.KEYCODE_DPAD_UP); esperar(900)
        assertEquals(R.id.tvBanner, a.window.decorView.findFocus().id)
        assertFalse(info.visibility == View.VISIBLE && info.alpha > 0f)
        for (i in 0 until rows.childCount) assertEquals(0f, rows.getChildAt(i).translationY, 0.5f)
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
        val abajo = rows.findViewHolderForAdapterPosition(rows.getChildAdapterPosition(fila) + 1)!!.itemView
        assertTrue("la de abajo sigue corrida", abajo.translationY > 0f)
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
