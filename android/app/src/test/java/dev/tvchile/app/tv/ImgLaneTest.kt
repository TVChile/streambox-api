package dev.tvchile.app.tv

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 16-12: el carril de las imágenes de antemano deja como mucho 2 a la vez y sigue con la próxima apenas una termina
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ImgLaneTest {
    @Test fun deADosYAvanza() {
        val loop = shadowOf(Looper.getMainLooper())
        ImgLane.resetForTests() // 29-12: las pruebas de antes (Catálogo, fugas) dejan imágenes a medias en el carril
        val started = ArrayList<Int>()
        val releases = ArrayList<ImgLane.Release>()
        repeat(6) { i -> ImgLane.run { r -> started.add(i); releases.add(r) } }
        loop.idle()
        assertEquals("partieron más de 2 a la vez", listOf(0, 1), started)
        assertEquals(4, ImgLane.waiting())
        releases[0](); releases[0]() // avisar dos veces no libera dos cupos
        loop.idle()
        assertEquals(listOf(0, 1, 2), started)
        releases[1](); releases[2](); loop.idle()
        assertEquals(listOf(0, 1, 2, 3, 4), started)
        // Una que nunca avisa: su cupo se libera solo a los 20 s
        loop.idleFor(java.time.Duration.ofSeconds(21))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), started)
        releases.forEach { it() }; loop.idle()
        assertEquals(0, ImgLane.waiting())
    }
}
