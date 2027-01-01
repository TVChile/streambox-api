package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.MainActivity
import dev.tvchile.app.R
import dev.tvchile.app.phone.PhoneDetailActivity
import dev.tvchile.app.phone.PhoneSearchActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

// Catálogo (1.9.142): el inicio, la ficha y la búsqueda de la TV y del celular abren, se llenan y se cierran sin
// errores, con una API local de mentira (no salen a internet); y el inicio queda ordenado por temas, sin fuentes.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogoTest {
    private lateinit var api: ApiDeMentira
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val loop get() = shadowOf(Looper.getMainLooper())

    @Before fun preparar() {
        api = ApiDeMentira(true).also { it.start() }
        java.io.File(ctx.filesDir, "home_cache.json").delete(); java.io.File(ctx.filesDir, "home3_cache.bin").delete()
        // Una serie a medias, para que haya "Continuar viendo" y un episodio con avance
        val cw = JSONArray().put(JSONObject().put("id", "pp0903747").put("type", "series").put("title", "Breaking Bad").put("pos", 1260.0).put("dur", 2820.0).put("season", 2).put("episode", 5))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().clear().putString("continue", cw.toString()).commit()
    }

    @After fun cerrar() { api.stop() }

    // control = true: como en la TV, con control remoto (hay foco); si no, como con el dedo
    private fun <T : Activity> abrir(cls: Class<T>, intent: Intent? = null, control: Boolean = false, ver: (T) -> Unit = {}) {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(!control)
        val c: ActivityController<T> = if (intent != null) Robolectric.buildActivity(cls, intent) else Robolectric.buildActivity(cls)
        val a = c.setup().get()
        val until = System.currentTimeMillis() + 6000
        while (System.currentTimeMillis() < until) { loop.idleFor(java.time.Duration.ofMillis(150)); Thread.sleep(40) }
        assertFalse("la pantalla se cerró sola", a.isFinishing)
        ver(a)
        c.pause().stop().destroy(); loop.idle()
    }

    // 12-12: el banner es una tira de tarjetas que se desliza: los datos de la tarjeta del lugar fijo (la que está en el
    // borde izquierdo de la lista)
    private fun bannerMeta(a: android.app.Activity): String {
        val l = a.findViewById<RecyclerView>(R.id.tvBannerList)
        val all = (0 until l.childCount).map { l.getChildAt(it) }
        val slot = all.minByOrNull { kotlin.math.abs(it.left - l.paddingLeft) }
        val t = slot?.findViewById<TextView>(R.id.tvMeta)?.text?.toString() ?: ""
        if (!t.contains("IMDb")) println("banner: hijos=${all.size} ancho=${l.width} lugar=${l.paddingLeft} " + all.joinToString { "[${it.left},${it.width}x${it.height}: ${it.findViewById<TextView>(R.id.tvMeta)?.text}]" })
        return t
    }

    private fun ficha(type: String, id: String) = Intent().putExtra("type", type).putExtra("id", id)
    private fun titulos(rows: RecyclerView): List<String> = (0 until rows.childCount).mapNotNull { rows.getChildAt(it).findViewById<TextView>(R.id.rowTitle)?.text?.toString() }

    @Test fun tvInicio() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        assertTrue("no hay filas", rows.adapter!!.itemCount >= 8)
        assertEquals("Continuar viendo", titulos(rows).first())
        // La portada muestra el primer título, con su nota de IMDb
        assertTrue(bannerMeta(a).contains("IMDb"))
        // 14-12: la tira del banner arma pocas tarjetas (antes, sin medida, podía armar miles y agotar la memoria)
        assertTrue(a.findViewById<RecyclerView>(R.id.tvBannerList).childCount in 1..6)
    }


    // 1.9.237 (pedido del usuario: «no me gusta que el hero sea pegajoso»): al bajar a la 2.ª fila la portada se va y las
    // filas usan toda la pantalla; al volver a la 1.ª fila (o con Atrás) vuelve
    @Test fun tvPortadaSeVaAlBajar() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        val hero = a.findViewById<View>(R.id.tvHero)
        assertEquals(View.VISIBLE, hero.visibility)
        assertTrue("las filas no quedaron abajo", rows.translationY > 0f)
        // 13-12 («Continuar viendo queda cortado abajo»): en la 1.ª fila el banner también se va y la tarjeta se ve entera
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        loop.idleFor(java.time.Duration.ofMillis(800))
        val f0 = a.window.decorView.findFocus()!!
        assertEquals(0, rows.findContainingViewHolder(f0)?.bindingAdapterPosition)
        assertEquals("en la 1.ª fila la portada sigue a la vista", View.INVISIBLE, hero.visibility)
        val r = android.graphics.Rect(); f0.getGlobalVisibleRect(r)
        assertTrue("la tarjeta enfocada se ve cortada (${r.height()} de ${f0.height})", r.height() >= f0.height)
        // Arriba: vuelve al banner y la portada vuelve
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_UP))
        loop.idleFor(java.time.Duration.ofMillis(800))
        assertEquals(View.VISIBLE, hero.visibility)
        assertTrue(rows.translationY > 0f)
        (rows.findViewHolderForAdapterPosition(1) as TvRowsAdapter.VH).list.getChildAt(0).requestFocus()
        loop.idleFor(java.time.Duration.ofMillis(800))
        assertEquals("la portada sigue a la vista", View.INVISIBLE, hero.visibility)
        assertEquals(0f, rows.translationY, 0.5f)
        // Atrás: vuelve a la 1.ª fila y la portada vuelve
        a.onBackPressedDispatcher.onBackPressed()
        loop.idleFor(java.time.Duration.ofMillis(800))
        assertEquals(View.VISIBLE, hero.visibility)
        assertEquals(1f, hero.alpha, 0.01f)
        assertTrue(rows.translationY > 0f)
        assertTrue(bannerMeta(a).contains("IMDb"))
    }

    // 01-01-2027 (el usuario: «la app está ultrapegada en el catálogo»): desde la 2.ª fila la carátula ya trae sus esquinas
    // (BlackCorners) y no se recorta en cada cuadro; la 1.ª, que asoma sobre el banner, sí se recorta. Sin capas por fila
    @Test fun tvCaratulasConSusEsquinas() {
        abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
            assertFalse("de fábrica debe ser suave", CatalogMotion.instant(a))
            val rows = a.findViewById<RecyclerView>(R.id.tvRows)
            fun baja() { for (k in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) a.dispatchKeyEvent(android.view.KeyEvent(k, android.view.KeyEvent.KEYCODE_DPAD_DOWN)); loop.idleFor(java.time.Duration.ofMillis(900)) }
            var vistas = 0
            repeat(4) {
                baja()
                assertTrue("el foco no está en una fila", (0 until rows.childCount).any { rows.getChildAt(it).hasFocus() })
                for (i in 0 until rows.childCount) {
                    val c = rows.getChildAt(i); val p = rows.getChildAdapterPosition(c)
                    assertEquals("fila $p con capa", View.LAYER_TYPE_NONE, c.layerType)
                    val list = (rows.getChildViewHolder(c) as TvRowsAdapter.VH).list
                    for (k in 0 until list.childCount) if (list.findContainingViewHolder(list.getChildAt(k))?.itemViewType == 0) { assertEquals("recorte en la fila $p", p == 0, list.getChildAt(k).clipToOutline); vistas++ }
                }
            }
            assertTrue("no se vio ninguna carátula", vistas > 10)
        }
    }

    @Test fun tamanoDeLasCaratulas() {
        fun fit(u: String?, h: Int) = dev.tvchile.app.phone.posterFit(u, h)
        val t = "https://image.tmdb.org/t/p/"
        assertEquals(t + "w185/a.jpg", fit(t + "w500/a.jpg", 267)) // TV de 720p
        assertEquals(t + "w342/a.jpg", fit(t + "w500/a.jpg", 401)) // 1080p
        assertEquals(t + "w342/a.jpg", fit(t + "w342/a.jpg", 401))
        assertEquals(t + "w780/a.jpg", fit(t + "original/a.jpg", 820))
        assertEquals("https://images.metahub.space/poster/small/tt1/img", fit("https://images.metahub.space/poster/medium/tt1/img", 401))
        assertEquals("https://images.metahub.space/poster/medium/tt1/img", fit("https://images.metahub.space/poster/medium/tt1/img", 600))
        assertEquals("http://x/y.jpg", fit("http://x/y.jpg", 200)); assertEquals(null, fit(null, 200))
        assertTrue(dev.tvchile.app.phone.isImdbId("tt0903747")); assertFalse(dev.tvchile.app.phone.isImdbId("va-novel-1")); assertFalse(dev.tvchile.app.phone.isImdbId("tt")); assertFalse(dev.tvchile.app.phone.isImdbId("tt12x"))
    }

    // 30-12 (el usuario: el Catálogo «sigue lento» en la TV box): en una TV que dibuja lento cada paso es directo: sin
    // deslizar (un cuadro por tecla), el foco entra al tiro a la fila siguiente y la tarjeta crece de una vez
    @Test fun tvAlInstanteEnTvLenta() {
        ctx.getSharedPreferences("player", 0).edit().putString("catMotion", CatalogMotion.INSTANT).commit(); CatalogMotion.forget()
        try {
            abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
                val rows = a.findViewById<RecyclerView>(R.id.tvRows)
                val hero = a.findViewById<View>(R.id.tvHero)
                for (row in 0..2) {
                    a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
                    a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
                    loop.idle() // sin dejar pasar el tiempo: lo que se anima no alcanzaría a moverse
                    assertEquals("la lista se desliza en vez de moverse de una vez", RecyclerView.SCROLL_STATE_IDLE, rows.scrollState)
                    val f = a.window.decorView.findFocus()!!
                    assertEquals("el foco no entró a la fila $row al tiro", row, rows.findContainingViewHolder(f)?.bindingAdapterPosition)
                    assertEquals("la portada no se fue de una vez", View.INVISIBLE, hero.visibility)
                    val card = (f.parent as? View)?.takeIf { it.scaleX > 1f } ?: f
                    assertTrue("la tarjeta no creció de una vez (${card.scaleX})", f.scaleX > 1.01f || card.scaleX > 1.01f || (f as? android.view.ViewGroup)?.getChildAt(0)?.scaleX ?: 1f > 1.01f)
                    loop.idleFor(java.time.Duration.ofMillis(300))
                }
                // A la derecha, igual: la fila no se desliza, la tarjeta queda al tiro en el lugar fijo
                val vh = rows.findContainingViewHolder(a.window.decorView.findFocus()!!) as TvRowsAdapter.VH
                assertTrue("la fila de prueba tiene una sola tarjeta", vh.list.childCount > 1)
                vh.list.getChildAt(1).requestFocus()
                loop.idle()
                assertEquals("la fila se desliza en vez de moverse de una vez", RecyclerView.SCROLL_STATE_IDLE, vh.list.scrollState)
                val off = (vh.list.layoutManager as AnchorLayoutManager).offsetOf(1)
                assertTrue("la tarjeta no quedó en el lugar fijo ($off)", off == 0 || !vh.list.canScrollHorizontally(1))
            }
        } finally { ctx.getSharedPreferences("player", 0).edit().remove("catMotion").commit(); CatalogMotion.forget() }
    }

    // 22-11 (el usuario: «al salir de una ficha vuelve al inicio del catálogo, no donde estaba»): si el catálogo se
    // redibuja al volver (p. ej. cambió «Continuar viendo») o se perdió el foco, sigue en la misma tarjeta
    @Test fun tvAlVolverDeUnaFichaSigueDondeEstaba() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        (rows.findViewHolderForAdapterPosition(1) as TvRowsAdapter.VH).list.getChildAt(0).requestFocus()
        loop.idleFor(java.time.Duration.ofMillis(600))
        val vh = rows.findViewHolderForAdapterPosition(1) as TvRowsAdapter.VH
        vh.list.getChildAt(minOf(2, vh.list.childCount - 1)).requestFocus()
        assertTrue("la fila de prueba tiene una sola tarjeta", vh.list.childCount > 1)
        loop.idleFor(java.time.Duration.ofMillis(600))
        fun donde(): Pair<Int, Int> {
            val f = a.window.decorView.findFocus() ?: return -1 to -1
            val r = rows.findContainingViewHolder(f)?.bindingAdapterPosition ?: -1
            val inner = (rows.findViewHolderForAdapterPosition(r) as? TvRowsAdapter.VH)?.list
            return r to (inner?.findContainingViewHolder(f)?.bindingAdapterPosition ?: -1)
        }
        val antes = donde()
        assertEquals(1, antes.first)
        // Se redibuja como al volver de una ficha con algo cambiado
        TvActivity::class.java.getDeclaredField("shownKey").apply { isAccessible = true }.set(a, "")
        TvActivity::class.java.getDeclaredMethod("render", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, false)
        loop.idleFor(java.time.Duration.ofMillis(800))
        val tras = donde(); val hero = a.findViewById<View>(R.id.tvHero)
        assertEquals("al redibujar volvió al inicio (antes=$antes tras=$tras hero=${hero.visibility} first=${(rows.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition()})", antes, tras)
        // Sin foco (como al volver de otra pantalla): la primera tecla vuelve a la misma tarjeta
        a.window.decorView.findFocus()?.clearFocus()
        rows.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        loop.idleFor(java.time.Duration.ofMillis(100))
        rows.descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (a.window.decorView.findFocus() == null) {
            a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
            loop.idleFor(java.time.Duration.ofMillis(800))
            assertEquals("sin foco volvió al inicio", antes, donde())
        }
    }

    // 21-11 (el usuario: «en el menú no puedo acceder a la búsqueda; solo desde el catálogo estando arriba, si bajo no»)
    @Test fun tvMenuLlegaABusquedaAunqueSeHayaBajado() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        // Se baja a la 3.ª fila (la portada se va y las filas pasan por detrás del menú)
        (rows.findViewHolderForAdapterPosition(1) as TvRowsAdapter.VH).list.getChildAt(0).requestFocus()
        loop.idleFor(java.time.Duration.ofMillis(600))
        (rows.findViewHolderForAdapterPosition(2) as? TvRowsAdapter.VH)?.list?.getChildAt(0)?.requestFocus()
        loop.idleFor(java.time.Duration.ofMillis(600))
        // Al menú y arriba dos veces: Catálogo → En vivo → Búsqueda
        // Como lo hace Android con el control: la búsqueda de foco en esa dirección (el FocusWall se respeta)
        fun mover(dir: Int, code: Int) {
            val ev = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code)
            if (a.dispatchKeyEvent(ev)) return
            a.window.decorView.findFocus()?.focusSearch(dir)?.requestFocus(dir)
            loop.idleFor(java.time.Duration.ofMillis(300))
        }
        mover(View.FOCUS_LEFT, android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("no entró al menú", "Catálogo", a.window.decorView.findFocus()?.contentDescription?.toString())
        repeat(3) { mover(View.FOCUS_UP, android.view.KeyEvent.KEYCODE_DPAD_UP) }
        val f = a.window.decorView.findFocus()
        assertEquals("el foco no llegó a Búsqueda", "Búsqueda", f?.contentDescription?.toString())
    }

    // 1.9.276 (el usuario: «en el primer título de una fila voy a la izquierda para ir al menú y pasa a la fila de abajo»)
    @Test fun tvIzquierdaEnLaPrimeraTarjetaVaAlMenu() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        fun fila(i: Int) = (rows.findViewHolderForAdapterPosition(i) as TvRowsAdapter.VH).list
        // La fila de abajo queda corrida a la derecha (sus tarjetas pasan por detrás del menú)
        fila(1).getChildAt(0).requestFocus(); loop.idleFor(java.time.Duration.ofMillis(400))
        val abajo = fila(2)
        repeat(4) { i -> abajo.layoutManager!!.findViewByPosition(i)?.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(300)) }
        // Primera tarjeta de la fila de arriba e izquierda, como el control
        fila(1).layoutManager!!.findViewByPosition(0)!!.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(400))
        val ev = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        if (!a.dispatchKeyEvent(ev)) a.window.decorView.findFocus()?.focusSearch(View.FOCUS_LEFT)?.requestFocus(View.FOCUS_LEFT)
        loop.idleFor(java.time.Duration.ofMillis(300))
        assertEquals("no fue al menú", "Catálogo", a.window.decorView.findFocus()?.contentDescription?.toString())
    }

    // 13-12 (pedido del usuario): manteniendo OK sobre «Continuar viendo» se puede quitar o cambiar de lugar
    @Test fun tvContinuarViendoMantenerOk() {
        val cw = JSONArray()
            .put(JSONObject().put("id", "pp0903747").put("type", "series").put("title", "Breaking Bad").put("pos", 1260.0).put("dur", 2820.0).put("season", 2).put("episode", 5))
            .put(JSONObject().put("id", "pp22084616").put("type", "movie").put("title", "Otra").put("pos", 600.0).put("dur", 6000.0))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("continue", cw.toString()).commit()
        abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
            val rows = a.findViewById<RecyclerView>(R.id.tvRows)
            fun fila() = (rows.findViewHolderForAdapterPosition(0) as TvRowsAdapter.VH).list
            fun elegir(texto: String) {
                fun all(v: View): List<View> = if (v is android.view.ViewGroup) listOf(v) + (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf(v)
                (all(a.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == texto }.parent as View).performClick()
                loop.idleFor(java.time.Duration.ofMillis(600))
            }
            fila().getChildAt(0).performLongClick(); loop.idle()
            assertTrue("no se abrió el panel", CwPanel.isOpen)
            elegir("Mover al final")
            assertEquals(listOf("pp22084616", "pp0903747"), ContinueWatching.load(ctx).map { it.optString("id") })
            assertTrue("el panel se cerró al mover", CwPanel.isOpen)
            // «Reordenar»: se cierra el panel y la tarjeta se mueve con las flechas; OK termina
            fila().getChildAt(0).performLongClick(); loop.idle()
            elegir("Reordenar")
            assertFalse(CwPanel.isOpen); assertTrue("no entró a reordenar", CwReorder.isActive)
            fun tecla(code: Int, up: Boolean = false) { a.dispatchKeyEvent(android.view.KeyEvent(if (up) android.view.KeyEvent.ACTION_UP else android.view.KeyEvent.ACTION_DOWN, code)); loop.idleFor(java.time.Duration.ofMillis(300)) }
            tecla(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals(listOf("pp0903747", "pp22084616"), ContinueWatching.load(ctx).map { it.optString("id") })
            tecla(android.view.KeyEvent.KEYCODE_DPAD_CENTER); tecla(android.view.KeyEvent.KEYCODE_DPAD_CENTER, up = true)
            assertFalse("OK no terminó", CwReorder.isActive)
            // Anclar y quitar
            fila().getChildAt(0).performLongClick(); loop.idle()
            elegir("Anclar en este lugar")
            assertTrue(ContinueWatching.isPinned(ctx, "pp0903747"))
            elegir("Quitar de Continuar viendo")
            assertFalse(CwPanel.isOpen)
            assertEquals(listOf("pp22084616"), ContinueWatching.load(ctx).map { it.optString("id") })
            assertEquals(1, fila().adapter!!.itemCount)
        }
    }

    // 13-12 (pedido del usuario): en el banner, izquierda desliza al anterior (también en el primero) y dos toques
    // seguidos o la tecla mantenida abren el menú lateral
    /** 30-12: el banner enfocado pintaba de negro el ▶ que comparten todas las pantallas («Continuar viendo» quedaba con el triángulo negro). */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun tvBannerNoOscureceElPlayDeLosDemas() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        a.findViewById<View>(R.id.tvBanner).requestFocus(); loop.idleFor(java.time.Duration.ofMillis(900))
        val b = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
        a.getDrawable(R.drawable.ic_play)!!.apply { setBounds(0, 0, 48, 48) }.draw(android.graphics.Canvas(b))
        assertEquals("▶ oscuro", 0xFFFFFFFF.toInt(), b.getPixel(24, 24))
    }

    @Test fun tvBannerIzquierdaDeslizaYDosVecesAbreElMenu() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        val banner = a.findViewById<View>(R.id.tvBanner)
        banner.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(300))
        assertTrue(banner.hasFocus())
        fun izq(rep: Int = 0) { a.dispatchKeyEvent(android.view.KeyEvent(0, 0, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_LEFT, rep)) }
        val antes = bannerMeta(a)
        izq(); loop.idleFor(java.time.Duration.ofMillis(900))
        assertTrue("izquierda en el primero abrió el menú", banner.hasFocus())
        assertTrue("no deslizó al anterior", bannerMeta(a) != antes)
        // 1.9.515: → 30-12: un solo botón, derecha desliza al siguiente e izquierda vuelve
        fun der() { a.dispatchKeyEvent(android.view.KeyEvent(0, 0, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, 0)); loop.idleFor(java.time.Duration.ofMillis(900)) }
        val aqui = bannerMeta(a)
        der(); assertTrue("derecha no deslizó", bannerMeta(a) != aqui)
        izq(); loop.idleFor(java.time.Duration.ofMillis(900)); assertEquals(aqui, bannerMeta(a))
        der()
        // Dos toques seguidos: al menú, sin mover el banner (14-12: antes deslizaba y volvía)
        val quieto = bannerMeta(a)
        izq(); loop.idleFor(java.time.Duration.ofMillis(100)); izq(); loop.idleFor(java.time.Duration.ofMillis(600))
        assertEquals("dos toques no abrieron el menú", "Catálogo", a.window.decorView.findFocus()?.contentDescription?.toString())
        assertEquals("con dos toques el banner se movió", quieto, bannerMeta(a))
        // Mantenida: al menú
        banner.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(900))
        izq(); izq(1); loop.idleFor(java.time.Duration.ofMillis(600))
        assertEquals("mantenida no abrió el menú", "Catálogo", a.window.decorView.findFocus()?.contentDescription?.toString())
    }

    // 04-12 (el usuario: «en Catálogo, izquierda abre el menú y derecha lo cierra pero baja una fila»): derecha desde el
    // menú vuelve a la MISMA tarjeta
    @Test fun tvDerechaDesdeElMenuVuelveALaMismaTarjeta() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        fun fila(i: Int) = (rows.findViewHolderForAdapterPosition(i) as TvRowsAdapter.VH).list
        fun tecla(code: Int) {
            val ev = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code)
            val dir = if (code == android.view.KeyEvent.KEYCODE_DPAD_LEFT) View.FOCUS_LEFT else View.FOCUS_RIGHT
            if (!a.dispatchKeyEvent(ev)) a.window.decorView.findFocus()?.focusSearch(dir)?.requestFocus(dir)
            loop.idleFor(java.time.Duration.ofMillis(400))
        }
        fila(1).getChildAt(0).requestFocus(); loop.idleFor(java.time.Duration.ofMillis(400))
        val tarjeta = fila(1).layoutManager!!.findViewByPosition(0)!!
        tarjeta.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(400))
        tecla(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("no fue al menú", "Catálogo", a.window.decorView.findFocus()?.contentDescription?.toString())
        tecla(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("no volvió a la misma tarjeta", a.window.decorView.findFocus() === tarjeta)
    }

    // 16-12 (el usuario: «optimiza al máximo la navbar»): con el menú abierto lo de atrás va como UNA imagen de la tarjeta
    // gráfica (capa) y se suelta al terminar de cerrarse (nunca queda ocupando memoria con el menú cerrado)
    @Test fun tvMenuGuardaLoDeAtrasComoImagen() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        val content = a.findViewById<android.view.ViewGroup>(android.R.id.content)
        val back = content.getChildAt(0)
        fun tecla(code: Int) {
            val ev = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code)
            val dir = when (code) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT; android.view.KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN; else -> View.FOCUS_RIGHT
            }
            if (!a.dispatchKeyEvent(ev)) a.window.decorView.findFocus()?.focusSearch(dir)?.requestFocus(dir)
            loop.idleFor(java.time.Duration.ofMillis(600))
        }
        val fila = (rows.findViewHolderForAdapterPosition(1) as TvRowsAdapter.VH).list
        fila.layoutManager!!.findViewByPosition(0)!!.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(400))
        assertEquals("con el menú cerrado no hay imagen", View.LAYER_TYPE_NONE, back.layerType)
        tecla(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("no fue al menú", "Catálogo", a.window.decorView.findFocus()?.contentDescription?.toString())
        assertEquals("con el menú abierto, lo de atrás va como imagen", View.LAYER_TYPE_HARDWARE, back.layerType)
        tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN); tecla(android.view.KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("moviéndose en el menú, sigue la imagen", View.LAYER_TYPE_HARDWARE, back.layerType)
        tecla(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        loop.idleFor(java.time.Duration.ofMillis(800))
        assertEquals("al cerrarse el menú, la imagen se suelta", View.LAYER_TYPE_NONE, back.layerType)
    }

    // 04-12 (el usuario: «el cierre de la navbar al acceder a una sección es muy rápido y poco premium»): al llegar desde
    // el menú, la sección abre con el menú abierto y lo cierra con animación
    @Test fun tvLlegarDesdeElMenuCierraSuave() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true).putExtra(TvSidebar.EXTRA_MENU, true))
        // Se mira antes de dibujar: al dibujar, Robolectric adelanta su reloj un cuadro por cada cuadro pedido (~0,5 s en el
        // catálogo) y el cierre (que parte cuando la pantalla queda libre) ya habría corrido
        val a = c.create().start().postCreate(null).resume().get()
        val content = a.findViewById<android.view.ViewGroup>(android.R.id.content)
        val bar = (0 until content.childCount).map { content.getChildAt(it) }.last { it.tag == FocusWall.TAG }
        val cerrado = (72 * a.resources.displayMetrics.density).toInt()
        assertTrue("no llegó abierto", bar.layoutParams.width > cerrado)
        c.visible()
        loop.idleFor(java.time.Duration.ofMillis(1600))
        assertEquals("no se cerró", cerrado, bar.layoutParams.width)
        c.pause().stop().destroy(); loop.idle()
    }

    // 05-12 (el usuario: «la navbar se cierra siempre al cambiar de sección aunque no esté abierta»): tocando un ícono con
    // el dedo (menú cerrado) la pantalla nueva no llega con el menú abierto; con el control (foco en el menú) sí
    @Test fun tvMenuCerradoNoAnimaAlCambiarDeSeccion() {
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true))
        val a = c.setup().get(); loop.idle()
        val content = a.findViewById<android.view.ViewGroup>(android.R.id.content)
        val bar = (0 until content.childCount).map { content.getChildAt(it) }.last { it.tag == FocusWall.TAG } as android.view.ViewGroup
        val busqueda = (0 until bar.childCount).map { bar.getChildAt(it) }.first { it.contentDescription == "Búsqueda" }
        fun llegadas(): List<Intent> { val l = ArrayList<Intent>(); while (true) l.add(org.robolectric.Shadows.shadowOf(a).nextStartedActivity ?: break); return l }
        llegadas()
        assertTrue(!bar.hasFocus())
        busqueda.performClick()
        val sinMenu = llegadas().firstOrNull { it.component?.className?.endsWith("SearchActivity") == true }
        assertTrue("no abrió la búsqueda", sinMenu != null)
        assertTrue("llegó con el menú abierto sin estar abierto", sinMenu!!.getBooleanExtra(TvSidebar.EXTRA_MENU, false).not())
        c.pause().stop().destroy(); loop.idle()
    }

    // 13-12 (el usuario: «la app en TV es muy invasiva» y «por defecto debe ser donde se dejó»): de fábrica la app abre en
    // la última sección principal (Catálogo o En vivo) y esa es la base; con «Catálogo» o «En vivo» en Configuración, fija
    @Test fun tvAbreDondeSeDejo() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = ctx.getSharedPreferences("player", android.content.Context.MODE_PRIVATE)
        fun abrir(): Pair<org.robolectric.android.controller.ActivityController<TvActivity>, TvActivity> {
            val c = Robolectric.buildActivity(TvActivity::class.java, Intent()); return c to c.setup().get().also { loop.idle() }
        }
        fun menu(a: TvActivity, n: String) {
            val content = a.findViewById<android.view.ViewGroup>(android.R.id.content)
            val bar = (0 until content.childCount).map { content.getChildAt(it) }.last { it.tag == FocusWall.TAG } as android.view.ViewGroup
            (0 until bar.childCount).map { bar.getChildAt(it) }.first { it.contentDescription == n }.performClick()
        }
        // Catálogo fijo: abre ahí y En vivo y la Búsqueda quedan encima (no lo cierran)
        TvSidebar.setStartAt(ctx, TvSidebar.START_CATALOG); p.edit().putString("lastSection", "live").apply()
        var (c, a) = abrir()
        assertTrue("se cerró el Catálogo al abrir", !a.isFinishing)
        val sh = org.robolectric.Shadows.shadowOf(a)
        while (sh.nextStartedActivity != null) {}
        menu(a, "En vivo")
        assertEquals(LiveActivity::class.java.name, sh.nextStartedActivity?.component?.className)
        assertTrue("ir a En vivo cerró el Catálogo", !a.isFinishing)
        menu(a, "Búsqueda")
        assertEquals(SearchActivity::class.java.name, sh.nextStartedActivity?.component?.className)
        assertTrue("ir a la Búsqueda cerró el Catálogo", !a.isFinishing)
        c.pause().stop().destroy(); loop.idle()

        // En vivo fijo: abre En vivo
        TvSidebar.setStartAt(ctx, TvSidebar.START_LIVE); p.edit().putString("lastSection", "catalog").apply()
        val c2 = Robolectric.buildActivity(TvActivity::class.java, Intent()); val a2 = c2.create().get(); loop.idle()
        assertEquals(LiveActivity::class.java.name, org.robolectric.Shadows.shadowOf(a2).nextStartedActivity?.component?.className)
        assertTrue(a2.isFinishing)

        // Donde lo dejé (de fábrica): si se dejó en En vivo, abre En vivo
        p.edit().remove("startAt").remove("liveHome").putString("lastSection", "live").apply()
        assertEquals(TvSidebar.START_LAST, TvSidebar.startAt(ctx))
        val c3 = Robolectric.buildActivity(TvActivity::class.java, Intent()); val a3 = c3.create().get(); loop.idle()
        assertEquals(LiveActivity::class.java.name, org.robolectric.Shadows.shadowOf(a3).nextStartedActivity?.component?.className)
        assertTrue(a3.isFinishing)
        // …y si se dejó en el Catálogo, abre el Catálogo (y lo anota); ir a En vivo lo hace la base (el Catálogo se cierra)
        p.edit().putString("lastSection", "catalog").apply()
        val (c4, a4) = abrir()
        assertTrue("se cerró el Catálogo al abrir", !a4.isFinishing)
        assertEquals("catalog", p.getString("lastSection", null))
        val sh4 = org.robolectric.Shadows.shadowOf(a4)
        while (sh4.nextStartedActivity != null) {}
        menu(a4, "En vivo")
        val live = sh4.nextStartedActivity
        assertEquals(LiveActivity::class.java.name, live?.component?.className)
        assertTrue("En vivo no quedó de base", live!!.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertTrue(a4.isFinishing)
        c4.pause().stop().destroy(); loop.idle()
        p.edit().remove("startAt").remove("lastSection").apply()
    }

    @Test fun tvFichaSerie() = abrir(DetailActivity::class.java, ficha("series", "pp0903747"), control = true) { a ->
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.page2).visibility)
        // Abre en la temporada del episodio en que se quedó (T2, 13 episodios)
        val strip = a.findViewById<RecyclerView>(R.id.strip)
        assertEquals(13, strip.adapter!!.itemCount)
        // Con el control: abajo desde los botones pasa a los episodios (la portada se va) y Atrás vuelve a la portada
        fun tecla(code: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code)); loop.idleFor(java.time.Duration.ofMillis(600)) }
        fun nivel() = DetailActivity::class.java.getDeclaredField("level").apply { isAccessible = true }.getInt(a)
        a.findViewById<android.view.ViewGroup>(R.id.actions).getChildAt(0).requestFocus()
        // 1.9.213: abajo desde los botones va a las pestañas (EPISODIOS · SUGERENCIAS · DETALLES); abajo otra vez la abre
        tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(0, nivel())
        assertTrue("el foco no bajó a las pestañas", a.window.decorView.findFocus()?.parent === a.findViewById<View>(R.id.tabs))
        // 13-12 (el usuario: «el botón Continuar sigue blanco como enfocado»): con el foco en las pestañas ningún botón va blanco
        val b0 = a.findViewById<android.view.ViewGroup>(R.id.actions).getChildAt(0) as android.view.ViewGroup
        val txt = (0 until b0.childCount).map { b0.getChildAt(it) }.filterIsInstance<TextView>().first()
        assertEquals("el botón principal sigue blanco", 0xFFFFFFFF.toInt(), txt.currentTextColor)
        tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(1, nivel())
        assertEquals(0f, a.findViewById<View>(R.id.page1).alpha, 0.01f)
        assertTrue("el foco no bajó a los episodios", a.window.decorView.findFocus()?.let { f -> generateSequence(f as View?) { it.parent as? View }.any { it === strip } } == true)
        a.onBackPressedDispatcher.onBackPressed(); loop.idleFor(java.time.Duration.ofMillis(600))
        assertEquals(0, nivel())
        assertFalse(a.isFinishing)
    }

    // 01-01-2027 (el usuario: «optimiza a full las fichas, episodios, sugerencias»; «al mantener la flecha izquierda para volver…»)
    @Test fun tvFichaEpisodiosSinTrabajoDeMas() = abrir(DetailActivity::class.java, ficha("series", "pp0903747"), control = true) { a ->
        val strip = a.findViewById<RecyclerView>(R.id.strip)
        fun tecla(code: Int, rep: Int = 0, ms: Long = 600) { a.dispatchKeyEvent(android.view.KeyEvent(0L, android.os.SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_DOWN, code, rep)).let { if (!it) a.window.decorView.findFocus()?.focusSearch(if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) View.FOCUS_RIGHT else View.FOCUS_LEFT)?.requestFocus() }; loop.idleFor(java.time.Duration.ofMillis(ms)) }
        fun pos() = a.window.decorView.findFocus()?.let { strip.findContainingItemView(it) }?.let { strip.getChildAdapterPosition(it) } ?: -1
        a.findViewById<android.view.ViewGroup>(R.id.actions).getChildAt(0).requestFocus()
        var puestas = 0 // veces que se cambian los episodios de la tira
        strip.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() { override fun onChanged() { puestas++ } })
        tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN); tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("los episodios ya puestos se rearmaron al abrirlos", 0, puestas)
        assertTrue(pos() >= 0)
        // Derecha mantenida y después izquierda mantenida: vuelve al primero, sin salirse nunca de la tira
        repeat(40) { tecla(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, it, 50) }
        loop.idleFor(java.time.Duration.ofMillis(600)); assertTrue("avanzó poco: ${pos()}", pos() >= 10)
        repeat(40) { tecla(android.view.KeyEvent.KEYCODE_DPAD_LEFT, it, 50); assertTrue("el foco salió de los episodios en el paso $it", pos() >= 0) }
        loop.idleFor(java.time.Duration.ofMillis(600)); assertEquals(0, pos())
        // Pasando rápido por las temporadas se arma solo la última
        val barra = a.findViewById<android.view.ViewGroup>(R.id.seasonBar)
        tecla(android.view.KeyEvent.KEYCODE_DPAD_UP); puestas = 0
        for (i in 0 until barra.childCount) { barra.getChildAt(i).requestFocus(); loop.idleFor(java.time.Duration.ofMillis(40)) }
        loop.idleFor(java.time.Duration.ofMillis(400)); assertTrue("se armaron $puestas temporadas", puestas <= 1)
        assertTrue(barra.getChildAt(barra.childCount - 1).isSelected)
        // Abajo antes de que se arme: se arma en el momento y el foco entra a un episodio
        barra.getChildAt(0).requestFocus(); tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("el foco no entró a los episodios", pos() >= 0); assertTrue(barra.getChildAt(0).isSelected)
    }

    @Test fun tvFichaPelicula() = abrir(DetailActivity::class.java, ficha("movie", "pp22084616")) { a ->
        assertTrue(a.findViewById<TextView>(R.id.meta).text.contains("2 h 25 min"))
        assertTrue(a.findViewById<TextView>(R.id.meta).text.contains("IMDb"))
    }

    @Test fun tvBusqueda() = abrir(SearchActivity::class.java)

    // 1.9.242 (pedido del usuario: «mejora a full el buscador, mejor que Netflix»): teclado propio en pantalla (nunca el
    // del sistema), categorías sin escribir, resultados al instante, búsquedas recientes y un teclado físico que escribe
    @Test fun tvBusquedaConTecladoPropio() = abrir(SearchActivity::class.java, control = true) { a ->
        val q = a.findViewById<android.widget.EditText>(R.id.query)
        val keys = a.findViewById<android.view.ViewGroup>(R.id.keys)
        val results = a.findViewById<RecyclerView>(R.id.results)
        fun espera(ms: Long) { val u = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < u) { loop.idleFor(java.time.Duration.ofMillis(150)); Thread.sleep(30) } }
        assertFalse("lo escrito no debe tomar el foco (abriría el teclado del sistema)", q.isFocusable)
        // Al abrir, el foco está en la «A» y hay categorías arriba de las sugerencias
        assertEquals("A", (a.window.decorView.findFocus() as? TextView)?.text?.toString())
        assertTrue("sin categorías", results.adapter is androidx.recyclerview.widget.ConcatAdapter)
        // Escribir «THE» con el teclado propio: fila 1 = Espacio/Borrar/Voz; letras desde la fila 2
        fun tecla(letra: String) {
            for (r in 1 until keys.childCount) { val row = keys.getChildAt(r) as android.view.ViewGroup
                for (k in 0 until row.childCount) { val v = row.getChildAt(k); if ((v as? TextView)?.text == letra) { v.performClick(); return } } }
            error("no está la tecla $letra")
        }
        tecla("T"); tecla("H"); tecla("E")
        assertEquals("the", q.text.toString())
        espera(2500)
        assertTrue("sin resultados", results.adapter!!.itemCount > 0)
        assertFalse(results.adapter is androidx.recyclerview.widget.ConcatAdapter)
        assertEquals("Resultados para «the»", a.findViewById<TextView>(R.id.hint).text.toString())
        // Borrar quita la última letra; mantenido borra todo
        val actions = keys.getChildAt(0) as android.view.ViewGroup
        actions.getChildAt(1).performClick()
        assertEquals("th", q.text.toString())
        actions.getChildAt(1).performLongClick()
        assertEquals("", q.text.toString())
        // Un teclado físico también escribe
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_B))
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_R))
        assertEquals("br", q.text.toString())
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL))
        assertEquals("b", q.text.toString())
        // 08-12: pegar desde el portapapeles (tecla PEGAR, p. ej. desde atvTools) y un texto que llega de una vez
        (a.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(android.content.ClipData.newPlainText("t", "reY León\n 2019"))
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_PASTE))
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_PASTE))
        assertEquals("brey león 2019", q.text.toString())
        q.setText("")
        a.dispatchKeyEvent(android.view.KeyEvent(0L, "Shrek 2", 0, 0))
        assertEquals("shrek 2", q.text.toString())
        q.setText("b")
        // 123 cambia a números y ABC vuelve
        val last = keys.getChildAt(keys.childCount - 1) as android.view.ViewGroup
        last.getChildAt(last.childCount - 1).performClick()
        assertEquals("1", ((keys.getChildAt(1) as android.view.ViewGroup).getChildAt(0) as TextView).text.toString())
        // Abrir un resultado deja la búsqueda en «Búsquedas recientes»
        SearchKit.clearRecent(ctx)
        q.setText("the"); espera(2500)
        results.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        assertEquals(listOf("the"), SearchKit.recent(ctx))
    }

    @Test fun celInicio() = abrir(MainActivity::class.java) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.rows)
        assertTrue("no hay filas", rows.adapter!!.itemCount >= 9) // portada + continuar viendo + filas
    }

    @Test fun celFichaSerie() = abrir(PhoneDetailActivity::class.java, ficha("series", "pp0903747")) { a ->
        assertEquals(1 + 13, a.findViewById<RecyclerView>(R.id.list).adapter!!.itemCount) // cabecera + episodios de la T2
    }

    @Test fun celFichaPelicula() = abrir(PhoneDetailActivity::class.java, ficha("movie", "pp22084616"))

    @Test fun celBusqueda() = abrir(PhoneSearchActivity::class.java)

    // ---------- 17-12 (el usuario: «el catálogo se recarga y se pierde el foco, o estoy haciendo scroll y me manda para
    // arriba de nuevo, es pésima experiencia de usuario»): lo que llega de fondo no cambia el inicio mientras se usa, y
    // cuando se pone solo cambia lo que cambió (el foco, la fila y el lugar de la lista se quedan) ----------

    // Llega de fondo un inicio distinto (una fila nueva arriba y otra con una tarjeta menos), como el de internet
    private fun <A : Activity> llegaOtroInicio(a: A) {
        val f = a.javaClass.getDeclaredField("home").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val home = f.get(a) as List<Api.Row>
        val todos = home.flatMap { it.items }.distinctBy { it.id }
        val nueva = Api.Row("Fila nueva de fondo", todos.take(12), "movie", "tema~nueva")
        val otra = home.map { r -> if (!Api.isBillboard(r) && r.items.size > 3) r.copy(items = r.items.drop(1)) else r }
        f.set(a, listOf(nueva) + otra)
        a.javaClass.getDeclaredMethod("render", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, true)
        loop.idleFor(java.time.Duration.ofMillis(800))
    }

    @Test fun tvNoSeRearmaMientrasSeNavega() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val c = Robolectric.buildActivity(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true))
        val a = c.setup().get()
        val until = System.currentTimeMillis() + 6000
        while (System.currentTimeMillis() < until) { loop.idleFor(java.time.Duration.ofMillis(150)); Thread.sleep(40) }
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        (rows.findViewHolderForAdapterPosition(1) as TvRowsAdapter.VH).list.getChildAt(0).requestFocus()
        loop.idleFor(java.time.Duration.ofMillis(600))
        // Con el control a la derecha, a la 3.ª tarjeta (como alguien navegando)
        repeat(2) {
            val ev = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            if (!a.dispatchKeyEvent(ev)) a.window.decorView.findFocus()?.focusSearch(View.FOCUS_RIGHT)?.requestFocus(View.FOCUS_RIGHT)
            loop.idleFor(java.time.Duration.ofMillis(400))
        }
        val antes = a.window.decorView.findFocus()
        val filaAntes = rows.findContainingViewHolder(antes!!)!!.bindingAdapterPosition
        val n = rows.adapter!!.itemCount
        llegaOtroInicio(a)
        loop.idleFor(java.time.Duration.ofMillis(3000)) // antes, a los 2,5 s quieto se rearmaba todo
        assertEquals("se rearmó mientras se navegaba", n, rows.adapter!!.itemCount)
        assertTrue("se perdió el foco", a.window.decorView.findFocus() === antes)
        // 31-12 («abro un título, me devuelvo atrás y ya no está»): al ir a una ficha y volver, las mismas filas
        c.pause().stop(); loop.idle()
        assertEquals("cambió al abrir una ficha", n, rows.adapter!!.itemCount)
        c.restart().resume(); loop.idleFor(java.time.Duration.ofMillis(800))
        assertEquals("cambió al volver de la ficha", n, rows.adapter!!.itemCount)
        assertTrue("se perdió el foco al volver", a.window.decorView.findFocus()?.getTag(R.id.poster) == antes.getTag(R.id.poster))
        // Tras mucho rato fuera de la app sí se pone lo nuevo; el foco sigue en la misma tarjeta
        c.pause().stop(); loop.idleFor(java.time.Duration.ofMillis(50))
        HomeHold.longBackAt = android.os.SystemClock.elapsedRealtime() + 1
        c.restart().resume()
        assertEquals("no se puso tras mucho rato fuera", n + 1, rows.adapter!!.itemCount)
        HomeHold.longBackAt = 0
        c.pause().stop().destroy(); loop.idle()
    }

    // Con el dedo (celular en modo TV): al llegar algo nuevo la lista no vuelve arriba del todo
    @Test fun tvConElDedoNoVuelveArriba() = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.tvRows)
        val lm = rows.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        rows.scrollBy(0, a.resources.displayMetrics.heightPixels * 2); loop.idleFor(java.time.Duration.ofMillis(400))
        val primera = lm.findFirstVisibleItemPosition()
        assertTrue("no se pudo bajar", primera > 1)
        val titulo = titulos(rows).firstOrNull()
        // Antes de tocar nada: se pone al instante, pero sin mover la lista
        llegaOtroInicio(a)
        assertTrue("volvió arriba (${lm.findFirstVisibleItemPosition()})", lm.findFirstVisibleItemPosition() > 1)
        assertEquals("se movió la lista", titulo, titulos(rows).firstOrNull())
        // Ya deslizando con el dedo: lo que llega espera
        val n = rows.adapter!!.itemCount
        a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_CANCEL, 10f, 10f, 0))
        llegaOtroInicio(a)
        assertEquals("se rearmó mientras se deslizaba", n, rows.adapter!!.itemCount)
    }

    @Test fun celNoVuelveArribaNiSeRearma() = abrir(MainActivity::class.java) { a ->
        val rows = a.findViewById<RecyclerView>(R.id.rows)
        val lm = rows.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        rows.scrollBy(0, a.resources.displayMetrics.heightPixels); loop.idleFor(java.time.Duration.ofMillis(400))
        val primera = lm.findFirstVisibleItemPosition()
        assertTrue("no se pudo bajar", primera > 0)
        // Una fila deslizada a la derecha
        val fila = (0 until rows.childCount).map { rows.getChildAt(it) }.first { it.findViewById<RecyclerView>(R.id.rowList) != null && it.top >= 0 }
        val titulo = fila.findViewById<TextView>(R.id.rowTitle).text.toString()
        val lista = fila.findViewById<RecyclerView>(R.id.rowList)
        lista.scrollBy(a.resources.displayMetrics.widthPixels, 0); loop.idleFor(java.time.Duration.ofMillis(300))
        val dentro = (lista.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition()
        assertTrue("no se pudo deslizar la fila", dentro > 0)
        val tarjeta = (lista.adapter as dev.tvchile.app.phone.CardsAdapter).idAt(dentro)
        val top = fila.top
        // Antes de tocar nada: se pone al instante sin mover lo que se ve
        llegaOtroInicio(a)
        val misma = (0 until rows.childCount).map { rows.getChildAt(it) }.first { it.findViewById<TextView>(R.id.rowTitle)?.text?.toString() == titulo }
        assertEquals("la lista se movió", top, misma.top)
        val l2 = misma.findViewById<RecyclerView>(R.id.rowList)
        // La misma tarjeta a la vista (la fila perdió una al comienzo: queda una posición antes, en el mismo lugar)
        val ahora = (l2.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition()
        assertEquals("la fila volvió al inicio", tarjeta, (l2.adapter as dev.tvchile.app.phone.CardsAdapter).idAt(ahora))
        // Ya tocando: lo que llega espera a dejar la pantalla
        val n = rows.adapter!!.itemCount
        a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 300f, 0))
        a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_CANCEL, 10f, 300f, 0))
        llegaOtroInicio(a)
        assertEquals("se rearmó mientras se usaba", n, rows.adapter!!.itemCount)
    }

    // 27-12 («30 filas más»): al ir llegando al final se agregan solas; el foco y la fila enfocada no se mueven, y sigue
    // página a página hasta que no hay más, sin pedir de más
    @Test fun tvTreintaFilasMas() {
        api.paginas = 2
        abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), control = true) { a ->
            val rows = a.findViewById<RecyclerView>(R.id.tvRows)
            fun tecla() { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN)); repeat(3) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(15) } }
            fun fila() = a.window.decorView.findFocus()?.let { rows.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1
            assertEquals("pidió más sin bajar", null, api.pedidos["/v1/home/more"])
            val base = rows.adapter!!.itemCount
            for (i in 0 until base) { tecla(); assertEquals("el foco saltó", i, fila()) }
            assertTrue("no llegaron las filas", rows.adapter!!.itemCount >= base + 30)
            for (i in base until base + 60) { tecla(); assertEquals("el foco saltó", i, fila()) }
            assertEquals(base + 60, rows.adapter!!.itemCount)
            assertEquals("pidió de más", 2, api.pedidos["/v1/home/more"]!!.get())
            // Al redibujar (p. ej. al volver de una ficha con «Continuar viendo» cambiado) siguen ahí y el foco también
            TvActivity::class.java.getDeclaredField("shownKey").apply { isAccessible = true }.set(a, "x")
            TvActivity::class.java.getDeclaredMethod("render", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, false)
            loop.idleFor(java.time.Duration.ofMillis(500))
            assertEquals(base + 60, rows.adapter!!.itemCount); assertEquals(base + 59, fila())
        }
    }

    @Test fun celTreintaFilasMas() {
        api.paginas = 2
        abrir(MainActivity::class.java) { a ->
            val rows = a.findViewById<RecyclerView>(R.id.rows)
            repeat(120) { rows.scrollBy(0, a.resources.displayMetrics.heightPixels / 2); loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10) }
            assertTrue("no llegaron las filas (${rows.adapter!!.itemCount})", rows.adapter!!.itemCount >= 60)
            assertEquals(2, api.pedidos["/v1/home/more"]!!.get())
            assertEquals("Más 2-30", titulos(rows).last())
        }
    }

    // Sin internet: el inicio no se cierra ni falla (queda vacío con su aviso)
    @Test fun inicioSinRed() {
        api.stop(); SinRed.aplicar()
        abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true))
        abrir(MainActivity::class.java)
    }

    // 1.9.449: el inicio llega armado de la API (v=3) con sus nombres finales; la app no los cambia, no muestra las filas
    // de Mi fuente (solo lee qué títulos son suyos) y deja la portada (sin nombre) para el banner, no como fila
    @Test fun inicioConNombresDeLaApi() {
        fun item(id: String) = Api.Item(id, "series", id, 2020, "p")
        val rows = Api.arrange(listOf(
            Api.Row("", listOf(item("a"), item("c")), "", "destacados~hoy"),
            Api.Row("Top 10 de la semana en Chile", listOf(item("c")), "", "top10~hoy"),
            Api.Row("Aclamadas por la crítica", listOf(item("c")), "movie", "cinemeta~movie.imdbRating"),
            Api.Row("Series para maratonear", listOf(item("d"), item("e")), "series", "plataformas~series"),
            Api.Row("", listOf(item("x")), "series", "algo~sinnombre"),
            Api.Row("Mi fuente: películas", listOf(item("a")), "movie", "mifuente~movie"),
        ))
        assertEquals(listOf("", "Top 10 de la semana en Chile", "Aclamadas por la crítica", "Series para maratonear"), rows.map { it.title })
        assertTrue(Api.isBillboard(rows[0]))
        assertTrue(Api.isMine(null, "/series/a")) // de Mi fuente (aunque su fila no se muestre)
        assertTrue(rows.none { it.title.contains("Destacados") || it.title.contains("Películas nuevas") })
    }

    @Test fun textos() {
        assertEquals("2 h 25 min", CatalogUi.runtime(145))
        assertEquals("2 h", CatalogUi.runtime(120))
        assertEquals("49 min", CatalogUi.runtime(49))
        assertEquals("Quedan 26 min", CatalogUi.remaining(1260.0, 2820.0))
        assertEquals(null, CatalogUi.remaining(0.0, 0.0))
        // 1.9.269: las sugerencias vienen de la API (`related` en la ficha)
        val rel = Api.items(org.json.JSONArray("""[{"id":"tt2","type":"movie","title":"Secuela","year":2004,"poster":"https://image.tmdb.org/t/p/w185/a.jpg"},{"type":"movie"}]"""))
        assertEquals(listOf("tt2"), rel.map { it.id })
        assertEquals("https://image.tmdb.org/t/p/w342/a.jpg", rel[0].poster)
    }
}
