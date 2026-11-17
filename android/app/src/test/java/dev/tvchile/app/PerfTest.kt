package dev.tvchile.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// El informe de rendimiento (1.9.178) se arma sin errores y trae lo necesario
@RunWith(RobolectricTestRunner::class)
class PerfTest {
    @Test fun informe() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Perf.mark("prueba")
        val r = Perf.report(ctx)
        for (k in listOf("version", "equipo", "marcasMs", "cuadros", "memoria", "gc", "hilosMs")) assertTrue("falta $k", r.has(k))
        assertTrue(r.getJSONObject("marcasMs").has("prueba"))
        assertTrue(r.toString().length < 20000)
    }
}
