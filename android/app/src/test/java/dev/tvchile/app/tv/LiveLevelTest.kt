package dev.tvchile.app.tv

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Volumen parejo (11-11): la app mide el volumen percibido de cada canal mientras suena y lo lleva a −18 LUFS
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveLevelTest {
    private val enviados = java.util.concurrent.CopyOnWriteArrayList<Triple<Int, String, Double>>()
    @Before fun limpiar() {
        LiveLevel.enabled = true; LiveLevel.clear(); enviados.clear()
        LiveLevel.reporter = { id, hex, l -> enviados.add(Triple(id, hex, l)); l }
    }
    private fun esperarEnvios(n: Int) { val t = System.currentTimeMillis() + 3000; while (enviados.size < n && System.currentTimeMillis() < t) Thread.sleep(20) }

    // Tono de 1 kHz en estéreo a `dbfs` (pico), `secs` segundos, en trozos de 20 ms como el reproductor.
    // Devuelve el nivel (RMS, dBFS) de lo que sale en el último segundo
    private fun tocar(g: LiveGain, dbfs: Double, secs: Double, freq: Double = 1000.0): Double {
        val rate = 48000; val amp = 32767 * 10.0.pow(dbfs / 20)
        val total = (secs * rate).toInt(); val chunk = rate / 50
        var i = 0; var sum = 0.0; var cnt = 0
        while (i < total) {
            val n = minOf(chunk, total - i)
            val inp = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
            for (k in 0 until n) { val v = (amp * sin(2 * PI * freq * (i + k) / rate)).toInt().toShort(); inp.putShort(v); inp.putShort(v) }
            inp.flip(); g.queueInput(inp)
            val out = g.getOutput().order(ByteOrder.nativeOrder())
            while (out.remaining() >= 2) { val s = out.short; if (i >= total - rate) { sum += s.toDouble() * s; cnt++ } }
            i += n
        }
        return 20 * log10(sqrt(sum / cnt) / 32767)
    }

    private fun nuevo(key: String, pct: Int = 100) = LiveGain().apply {
        setChannel(key, pct)
        configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT)); flush()
    }

    @Test fun mideComoLaNorma() {
        // Tono de 1 kHz a −20 dBFS en los dos canales: la norma da ≈ −20 LUFS (ffmpeg da −20,0)
        val g = nuevo("1:a")
        tocar(g, -20.0, 12.0)
        val f = LiveLevel.factor("1:a")!!
        val medido = LiveLevel.TARGET - 20 * log10(f.toDouble())
        assertEquals(-20.0, medido, 0.3)
    }

    @Test fun losPrimeros10sUsaElVolumenDeTv() {
        val g = nuevo("2:a", 50)
        val out = tocar(g, -10.0, 5.0)
        assertNull(LiveLevel.factor("2:a"))
        assertEquals(-10.0 - 3.01 - 6.02, out, 0.3) // RMS de un seno = pico − 3 dB; al 50 % = −6 dB
    }

    @Test fun unoFuerteYUnoBajoQuedanParejos() {
        // Uno a −8 dBFS (≈ −8 LUFS, muy fuerte) y otro a −22 (≈ −22, como Sony Cine): tras 30 s, iguales
        val fuerte = tocar(nuevo("3:a"), -8.0, 30.0)
        val bajo = tocar(nuevo("4:a"), -22.0, 30.0)
        assertEquals(fuerte, bajo, 0.5)
        assertEquals(LiveLevel.TARGET, fuerte + 3.0, 0.5) // a la salida ≈ −18 LUFS (RMS del seno + 3 dB por ser estéreo)
    }

    @Test fun recuerdaElCanalYEmpiezaParejo() {
        tocar(nuevo("5:a"), -8.0, 15.0)
        // Al volver al canal (otro reproductor) ya suena parejo desde el primer trozo
        val g = nuevo("5:a", 100)
        val out = tocar(g, -8.0, 1.0)
        assertTrue("salió a $out", out < -15.0)
    }

    @Test fun elSilencioNoCuenta() {
        tocar(nuevo("6:a"), -90.0, 20.0)
        assertEquals(0, LiveLevel.blocks("6:a"))
    }

    @Test fun apagadoUsaElDeTv() {
        LiveLevel.enabled = false
        val out = tocar(nuevo("7:a", 100), -8.0, 15.0)
        assertEquals(-8.0 - 3.01, out, 0.3)
        assertEquals(0, LiveLevel.blocks("7:a"))
    }

    @Test fun topes() {
        assertEquals(3.0f, LiveLevel.gainFor(-60.0), 0.01f) // muy bajo: hasta 300 %
        assertEquals(0.251f, LiveLevel.gainFor(10.0), 0.01f) // muy fuerte: hasta 25 %
    }

    // Compartido (11-11, «no debe solo guardarse en el equipo»): lo que midió otro equipo se usa desde el primer trozo
    @Test fun usaLaMedidaCompartidaDesdeElInicio() {
        LiveLevel.seed(8, org.json.JSONObject().put("abc", -8.0))
        val out = tocar(nuevo("8:abc", 100), -8.0, 1.0)
        assertTrue("salió a $out", out < -15.0)
        assertEquals(-8.0, LiveLevel.shared("8:abc")!!, 0.01)
    }

    @Test fun mandaSuMedidaTras60s() {
        tocar(nuevo("9:def"), -12.0, 59.0)
        assertEquals(0, enviados.size)
        tocar(nuevo("9:def"), -12.0, 3.0)
        esperarEnvios(1)
        assertEquals(1, enviados.size)
        assertEquals(9, enviados[0].first); assertEquals("def", enviados[0].second)
        assertEquals(-12.0, enviados[0].third, 0.5)
        // No vuelve a mandar en las próximas 6 h aunque siga sonando
        tocar(nuevo("9:def"), -12.0, 65.0)
        Thread.sleep(200)
        assertEquals(1, enviados.size)
    }

    @Test fun noMandaSiCoincideConLaCompartida() {
        LiveLevel.seed(10, org.json.JSONObject().put("aaa", -12.2))
        tocar(nuevo("10:aaa"), -12.0, 62.0)
        Thread.sleep(200)
        assertEquals(0, enviados.size)
    }

    @Test fun laListaQuitaMedidasViejas() {
        LiveLevel.seed(11, org.json.JSONObject().put("x1", -20.0).put("x2", -22.0))
        LiveLevel.seed(11, org.json.JSONObject().put("x2", -21.0))
        assertNull(LiveLevel.shared("11:x1")); assertEquals(-21.0, LiveLevel.shared("11:x2")!!, 0.01)
    }
}
