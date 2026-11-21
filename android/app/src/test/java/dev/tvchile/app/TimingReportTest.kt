package dev.tvchile.app

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.253 (pedido del usuario: «que envíe reportes de todo»): los tiempos se juntan y se mandan en paquetes
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TimingReportTest {
    @Test fun seJuntanYSeMandanEnPaquetes() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        TimingReport.flush(ctx); TimingReport.sentForTests.clear()
        TimingReport.add(ctx, "ficha", JSONObject().put("datos", 12)) // el primero sale (nunca se había mandado)
        TimingReport.sentForTests.clear()
        repeat(24) { TimingReport.add(ctx, "canal", JSONObject().put("ms", it)) }
        assertTrue("todavía junta", TimingReport.sentForTests.isEmpty())
        TimingReport.add(ctx, "canal", JSONObject().put("ms", 99))
        assertEquals(1, TimingReport.sentForTests.size)
        val batch = TimingReport.sentForTests[0]
        assertEquals(25, batch.length())
        assertEquals("canal", batch.getJSONObject(0).getString("k"))
        assertTrue(batch.getJSONObject(0).has("red"))
    }
}
