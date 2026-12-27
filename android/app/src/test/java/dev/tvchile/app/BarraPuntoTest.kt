package dev.tvchile.app

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.widget.SeekBar
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** El centro del punto de la barra cae donde termina lo azul (27-12: al comienzo quedaba gris entre los dos). */
@RunWith(RobolectricTestRunner::class)
class BarraPuntoTest {
    @Test fun elPuntoTapaElFinalDeLoAzul() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        for (l in listOf(R.layout.player_controls_phone, R.layout.player_controls_tv)) {
            val v = LayoutInflater.from(a).inflate(l, null)
            v.measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, 1600, 900)
            val s = v.findViewById<SeekBar>(R.id.seek)
            s.max = 1000
            val line = s.width - s.paddingLeft - s.paddingRight
            for (p in listOf(0, 30, 100, 500, 1000)) {
                s.progress = p
                val center = s.thumb.bounds.exactCenterX() - s.thumbOffset
                assertEquals("avance $p", line * p / 1000f, center, 1.5f)
            }
        }
    }
}
