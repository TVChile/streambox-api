package dev.tvchile.app

import android.app.Activity
import android.widget.FrameLayout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

// «Omitir intro» (02-12): la huella reconoce el mismo sonido en dos capítulos aunque esté en otro segundo
@RunWith(RobolectricTestRunner::class)
class SkipPrintTest {
    private val fs = 5512

    // «Música»: notas al azar (semilla fija) de 0,25 s, con armónicos; «ruido»: otra semilla
    private fun music(seed: Int, secs: Double): FloatArray {
        val r = Random(seed); val n = (fs * secs).toInt(); val out = FloatArray(n)
        val noteLen = fs / 4; var f = 440.0
        for (i in 0 until n) {
            if (i % noteLen == 0) f = 300.0 * Math.pow(2.0, r.nextInt(30) / 12.0)
            val t = i.toDouble() / fs
            out[i] = (0.5 * sin(2 * PI * f * t) + 0.25 * sin(4 * PI * f * t) + 0.12 * sin(6 * PI * f * t)).toFloat()
        }
        return out
    }

    private fun prints(vararg parts: FloatArray): IntArray {
        val h = SkipPrint.Hasher(fs); val list = ArrayList<Int>()
        for (p in parts) for ((k, x) in p.withIndex()) { val v = h.add(x * (0.9f + 0.1f * ((k / 997) % 2))); if (v != 0) list.add(v) }
        return list.toIntArray()
    }

    @Test fun laIntroSeEncuentraEnDosCapitulos() {
        val intro = music(7, 40.0)
        val a = prints(music(1, 20.0), intro, music(2, 60.0))
        val b = prints(music(3, 35.0), intro, music(4, 60.0))
        val run = SkipPrint.commonRun(a, b, maxShift = 1000)
        assertNotNull(run)
        // en A la intro empieza en ~200 (20 s), en B en ~350: el corrimiento es ~150 huellas
        assertTrue("corrimiento ${run!!.shift}", kotlin.math.abs(kotlin.math.abs(run.shift) - 150) <= 3)
        assertTrue("largo ${run.length}", run.length in 330..420)
        assertTrue("comienzo ${run.start}", run.start in 190..215 || run.start in 340..365)
    }

    // 30-12 (Heidi: la intro dura 80 s y aprendió 26): un hueco sin datos (pausa, carga) o 2,5 s que suenan distinto
    // en medio de la intro no la cortan; 5 s distintos sí (no se junta la intro con lo que viene después)
    @Test fun unHuecoNoCortaLaIntro() {
        val intro = music(7, 80.0)
        val a = prints(music(1, 20.0), intro, music(2, 60.0))
        val sinDatos = prints(music(3, 35.0), intro, music(4, 60.0)).also { it.fill(0, 350 + 260, 350 + 300) }
        val r1 = SkipPrint.commonRun(a, sinDatos, maxShift = 1000)!!
        assertTrue("con hueco: largo ${r1.length}", r1.length >= 760)
        val ruido = prints(music(3, 35.0), intro, music(4, 60.0)).also { p ->
            val n = prints(music(33, 6.0)); for (k in 0 until 25) p[350 + 260 + k] = n[k + 2]
        }
        val r2 = SkipPrint.commonRun(a, ruido, maxShift = 1000)!!
        assertTrue("con ruido: largo ${r2.length}", r2.length >= 760)
        val otra = prints(music(3, 35.0), music(7, 30.0), music(34, 5.0), music(4, 60.0))
        val r3 = SkipPrint.commonRun(a, otra, maxShift = 1000)!!
        assertTrue("dos tramos separados por 5 s: largo ${r3.length}", r3.length in 280..320)
    }

    @Test fun reconoceLaIntroEnElMomento() {
        val introPrint = prints(music(7, 40.0))
        // 4 s del medio de la intro, en otra copia (otro volumen)
        val live = prints(music(9, 2.0), music(7, 40.0)).let { it.copyOfRange(20 + 150, 20 + 190) }
        val k = SkipPrint.locate(live, introPrint)
        assertNotNull(k)
        assertTrue("posición $k", kotlin.math.abs(k!! - 150) <= 3)
        // Algo que no es la intro no se reconoce
        assertNull(SkipPrint.locate(prints(music(11, 6.0)).copyOfRange(10, 50), introPrint))
    }

    @Test fun nadaEnComunNoDaIntro() {
        assertNull(SkipPrint.commonRun(prints(music(21, 60.0)), prints(music(22, 60.0)), maxShift = 400))
    }

    @Test fun codificarYLeer() {
        val a = intArrayOf(0, 1, -5, Int.MAX_VALUE, Int.MIN_VALUE)
        assertTrue(a.contentEquals(SkipPrint.decode(SkipPrint.encode(a))))
    }

    @Test fun botonOmitirIntroYResumen() {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(act); act.setContentView(root)
        var saltoA = -1L
        val s = SkipIntro(act, root, SkipPrint.Tap(), "http://127.0.0.1:9", "k", "tt0903747", 1, 2) { saltoA = it }
        s.post = { _, _ -> }
        s.apply(JSONObject("""{"v":1,"fp":1,"recap":{"s":0,"e":30000},"intro":{"s":40000,"e":95000},"credits":{"s":2500000},"want":false}"""))
        s.tick(5_000, 2_700_000, true)
        assertTrue(s.shown); assertEquals("Omitir resumen", s.button.text.toString())
        s.tick(35_000, 2_700_000, true)
        assertFalse(s.shown)
        s.tick(41_000, 2_700_000, true)
        assertTrue(s.shown); assertEquals("Omitir intro", s.button.text.toString())
        s.press()
        assertEquals(95_000L, saltoA); assertFalse(s.shown)
        assertEquals(2_500_000L, s.creditsStart())
        s.detach(); assertNull(s.button.parent)
    }

    // 02-01-2027: «Siguiente episodio» no se adelanta a pleno capítulo por unos créditos que no calzan (solo los últimos 6 min)
    @Test fun creditosAMitadDeCapituloNoAdelantanLaTarjeta() {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(act); act.setContentView(root)
                val s = SkipIntro(act, root, SkipPrint.Tap(), "http://127.0.0.1:9", "k", "tt0903747", 1, 3) { }
        s.post = { _, _ -> }
        s.apply(JSONObject("""{"v":1,"fp":1,"credits":{"s":1500000},"want":false}"""))
        s.tick(5_000, 2_700_000, true)
        assertNull(s.creditsStart())
        s.apply(JSONObject("""{"v":1,"fp":1,"credits":{"s":2400000},"want":false}"""))
        assertEquals(2_400_000L, s.creditsStart())
        s.detach()
    }

    // 30-12: «Omitir créditos» con una escena después de los créditos (película y serie)
    @Test fun omitirCreditosSaltaALaEscena() {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(act); act.setContentView(root)
        var saltoA = -1L
        assertEquals("tt0371746", SkipIntro.movieId("/movies/tt0371746"))
        val m = SkipIntro(act, root, SkipPrint.Tap(), "http://127.0.0.1:9", "k", "tt0371746", 0, 0, movie = true) { saltoA = it }
        m.apply(JSONObject("""{"v":1,"movie":1,"intro":null,"credits":{"s":7039000,"e":7512000},"scenes":[{"s":7039000,"e":7512000}]}"""))
        m.tick(7_000_000, 7_562_000, true); assertFalse(m.shown)
        m.tick(7_100_000, 7_562_000, true)
        assertTrue(m.shown); assertEquals("Omitir créditos", m.button.text.toString())
        m.press(); assertEquals(7_512_000L, saltoA)
        m.tick(7_520_000, 7_562_000, true); assertFalse(m.shown)
        m.detach()
        // Serie: con escena después de los créditos, la tarjeta del siguiente no se adelanta ni sale antes de la escena
        val s = SkipIntro(act, root, SkipPrint.Tap(), "http://127.0.0.1:9", "k", "tt0903747", 1, 2) { }
        s.post = { _, _ -> }
        s.apply(JSONObject("""{"v":1,"fp":1,"credits":{"s":2500000,"e":2640000},"scenes":[{"s":2500000,"e":2640000}],"want":false}"""))
        s.tick(2_600_000, 2_700_000, true)
        assertTrue(s.shown); assertEquals("Omitir créditos", s.button.text.toString())
        assertNull(s.creditsStart()); assertTrue(s.sceneAhead(2_600_000)); assertFalse(s.sceneAhead(2_650_000))
        s.detach()
    }

    // 1.9.333: la semilla (el tramo que una base marcó como intro en otro capítulo) se reconoce en un capítulo sin datos
    @Test fun semillaDeOtroCapituloDaLaIntro() {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(act); act.setContentView(root)
        val s = SkipIntro(act, root, SkipPrint.Tap(), "http://127.0.0.1:9", "k", "tt0108778", 3, 4) { }
        s.post = { _, _ -> }
        val seed = prints(music(7, 30.0)) // el centro de la intro en el capítulo que sí estaba en la base
        val mine = prints(music(3, 35.0), music(7, 40.0), music(4, 60.0)) // aquí empieza a los 35 s
        val head = IntArray(SkipPrint.HEAD_SLOTS); mine.copyInto(head)
        s.compareSeedsNow(head, listOf(seed))
        val p = s.printIntro
        assertNotNull(p)
        assertTrue("comienzo ${p!!.s}", p.s in 34_000L..37_000L)
        // Y nada en común: no inventa
        val s2 = SkipIntro(act, root, SkipPrint.Tap(), "http://127.0.0.1:9", "k", "tt0108778", 3, 5) { }
        val other = IntArray(SkipPrint.HEAD_SLOTS); prints(music(11, 120.0)).copyInto(other)
        s2.compareSeedsNow(other, listOf(seed))
        assertNull(s2.printIntro)
    }
}
