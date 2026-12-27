package dev.tvchile.app

import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Velocidad (1.9.513): − y + (celular) o las flechas (TV) cambian al momento. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpeedPanelTest {
    private val got = ArrayList<Float>(); private var closed = 0
    private fun panel(tv: Boolean, start: Float) =
        SpeedPanel(ApplicationProvider.getApplicationContext(), tv, 1920, 1080, start, { got.add(it) }, { closed++ })
    private fun SpeedPanel.press(c: Int) = key(KeyEvent(KeyEvent.ACTION_DOWN, c))
    private fun View.find(d: String): View = ArrayList<View>().also { findViewsWithText(it, d, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }.first()

    @Test fun celularCambiaAlMomentoYLlegaA2x() {
        val p = panel(false, 1.25f)
        repeat(4) { p.find("Más rápido").performClick() }
        assertEquals(listOf(1.5f, 2f), got) // no pasa de 2x
        p.find("Más lento").performClick(); assertEquals(1.5f, got.last())
        assertEquals(0, closed)
        p.find("Cerrar").performClick(); assertEquals(1, closed)
    }

    @Test fun tvCambiaConLasFlechasYOkCierra() {
        val p = panel(true, 1f)
        repeat(4) { p.press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals(listOf(1.25f, 1.5f, 2f), got) // no pasa de 2x
        assertEquals("1,5x", (p.find("Más lento") as android.widget.TextView).text.toString())
        assertEquals("", (p.find("Más rápido") as android.widget.TextView).text.toString())
        assertEquals(0, closed)
        p.press(KeyEvent.KEYCODE_DPAD_CENTER); assertEquals(1, closed)
        assertEquals(false, p.press(KeyEvent.KEYCODE_BACK))
    }
}
