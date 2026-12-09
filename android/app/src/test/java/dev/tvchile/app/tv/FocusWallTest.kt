package dev.tvchile.app.tv

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

// 04-12 (el usuario: «en la guía y en la búsqueda, si voy a la derecha no llego a un tope sino que se va para arriba a
// las píldoras de grupos / géneros»): dentro de una lista, derecha solo pasa a algo a la MISMA altura
@RunWith(RobolectricTestRunner::class)
class FocusWallTest {
    private fun screen(pillTop: Int, pillH: Int): Triple<Activity, View, View> {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(a)
        // Píldora arriba a la derecha (como los grupos de la guía o los géneros de la búsqueda)
        val pill = View(a).apply { isFocusable = true; layoutParams = FrameLayout.LayoutParams(250, pillH).apply { leftMargin = 900; topMargin = pillTop } }
        // Lista vertical con una fila ancha (como un canal de la guía)
        lateinit var row: View
        val list = RecyclerView(a).apply {
            layoutManager = LinearLayoutManager(a)
            layoutParams = FrameLayout.LayoutParams(1000, 400).apply { topMargin = 200 }
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 1
                override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(View(a).apply {
                    isFocusable = true; layoutParams = RecyclerView.LayoutParams(1000, 90); row = this }) {}
                override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {}
            }
        }
        root.addView(pill); root.addView(list)
        a.setContentView(root, ViewGroup.LayoutParams(1200, 700))
        shadowOf(Looper.getMainLooper()).idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1200, 700)
        shadowOf(Looper.getMainLooper()).idle()
        row.requestFocus()
        return Triple(a, row, pill)
    }

    private fun right(a: Activity) = FocusWall.blocks(a, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))

    @Test fun derechaNoSubeALasPildoras() {
        val (a, row, _) = screen(pillTop = 40, pillH = 50)
        assertTrue("la fila no tomó el foco", row.hasFocus())
        assertTrue("derecha desde la fila debía quedar en el tope", right(a))
    }

    @Test fun derechaSiPasaAAlgoALaMismaAltura() {
        val (a, row, _) = screen(pillTop = 210, pillH = 60) // a la misma altura que la fila: sí se puede ir
        assertTrue("la fila no tomó el foco", row.hasFocus())
        assertFalse("derecha a algo en la misma altura no debía bloquearse", right(a))
    }

    // 09-12 (el usuario: «Dexter tiene 8 temporadas pero en la TV solo se puede llegar hasta la 7»): la temporada que
    // está fuera de la pantalla (a la derecha de la barra que se desliza) tiene que poder enfocarse con la derecha
    @Test fun derechaLlegaALaTemporadaEscondida() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val scroll = android.widget.HorizontalScrollView(a)
        val bar = android.widget.LinearLayout(a)
        val chips = (1..8).map { View(a).apply { isFocusable = true } }
        chips.forEach { bar.addView(it, android.widget.LinearLayout.LayoutParams(200, 40)) }
        scroll.addView(bar)
        val root = FrameLayout(a); root.addView(scroll, FrameLayout.LayoutParams(1000, 40))
        a.setContentView(root, ViewGroup.LayoutParams(1200, 700))
        root.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1200, 700)
        shadowOf(Looper.getMainLooper()).idle()
        chips[6].requestFocus() // «Temporada 7»: en parte a la vista; la 8 queda fuera
        assertTrue(chips[6].hasFocus())
        assertFalse("derecha desde la temporada 7 no debía bloquearse", right(a))
    }
}
