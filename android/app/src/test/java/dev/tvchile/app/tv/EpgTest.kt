package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Calendar
import java.util.TimeZone

// AHORA / A CONTINUACIÓN de la guía (1.9.169: la semana se ordena una sola vez, búsqueda binaria y lo calculado se
// recuerda por minuto). Usa la guía guardada en el equipo (sin red).
@RunWith(RobolectricTestRunner::class)
class EpgTest {
    // La guía vive en memoria entre pruebas: si otra prueba (p. ej. En vivo) la dejó cargada o bajando, esta no leería
    // la guía guardada de ejemplo. Se parte de cero.
    private fun limpiarGuia() {
        for ((n, v) in listOf("chans" to emptyList<Any>(), "loadedAt" to 0L, "refreshing" to false, "forced" to false, "matchOf" to null))
            runCatching { Epg::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Epg, v) }
    }

    @Test fun ahoraYSiguiente() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        limpiarGuia()
        // Cada día: programas a las 00, 06, 12 y 18 h, con el día y la hora en el título
        val grid = JSONObject()
        for (d in 1..7) grid.put(d.toString(), JSONArray().apply {
            for (h in listOf(18, 0, 12, 6)) put(JSONObject().put("start", "%02d:00".format(h)).put("stop", "%02d:00".format((h + 6) % 24)).put("title", "d$d-h$h"))
        })
        val saved = JSONObject()
            .put("index", JSONObject().put("channels", JSONArray().put(JSONObject().put("id", "uno").put("tvgId", JSONArray().put("uno")).put("urlHas", JSONArray().put("canal-uno")))))
            .put("files", JSONObject().put("uno", JSONObject().put("grid", grid)))
        java.io.File(ctx.filesDir, "epg_cache.json").writeText(saved.toString())
        // ensure() vuelve al hilo principal al terminar: se corre en otro hilo mientras el principal sigue atendiendo
        val t = Thread { kotlinx.coroutines.runBlocking { Epg.ensure(ctx) } }.apply { start() }
        val loop = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val until = System.currentTimeMillis() + 10_000
        while (t.isAlive && System.currentTimeMillis() < until) { loop.idle(); Thread.sleep(10) }

        val cal = Calendar.getInstance(TimeZone.getTimeZone("America/Santiago"))
        val iso = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        val h = cal.get(Calendar.HOUR_OF_DAY) / 6 * 6
        val nextH = (h + 6) % 24
        val nextD = if (nextH == 0) iso % 7 + 1 else iso

        // Por tvg-id
        val porTvg = Api.Channel(1, "Uno", "General", "https://x.example/otro.m3u8", null, tvgId = "UNO")
        val s = Epg.slotFor(porTvg)!!
        assertEquals("d$iso-h$h", s.now!!.title)
        assertEquals("d$nextD-h$nextH", s.next!!.title)
        val el = (cal.get(Calendar.HOUR_OF_DAY) - h) * 60 + cal.get(Calendar.MINUTE)
        assertEquals(el / 360f, s.progress, 0.01f)
        // Lo mismo, recordado en el mismo minuto
        assertSame(s, Epg.slotFor(porTvg))
        // Por un trozo de la dirección
        assertEquals("d$iso-h$h", Epg.slotFor(Api.Channel(2, "Uno bis", "General", "https://x.example/canal-uno/live.m3u8", null))!!.now!!.title)
        // Sin guía
        assertNull(Epg.slotFor(Api.Channel(3, "Otro", "General", "https://x.example/otro.m3u8", null)))

        // 1.9.177: la guía guardada pasa al formato binario (el JSON viejo se borra) y se lee igual
        org.junit.Assert.assertTrue(java.io.File(ctx.filesDir, "epg_cache.bin").exists())
        org.junit.Assert.assertFalse(java.io.File(ctx.filesDir, "epg_cache.json").exists())
        val read = Epg::class.java.getDeclaredMethod("readCache", Context::class.java).apply { isAccessible = true }.invoke(Epg, ctx) as List<*>
        assertEquals(1, read.size)
        val progs = read[0]!!.javaClass.getDeclaredField("progs").apply { isAccessible = true }.get(read[0]) as Array<*>
        assertEquals(28, progs.size)
        assertEquals("d1-h0", (progs[0] as Epg.Prog).title)
    }
}
