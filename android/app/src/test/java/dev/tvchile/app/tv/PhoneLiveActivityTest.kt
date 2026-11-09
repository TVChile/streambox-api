package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.phone.PhoneLiveActivity
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// La pantalla En vivo del celular abre con el último canal guardado y se cierra sin errores.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneLiveActivityTest {
    private fun open(last: Api.Channel?) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val e = ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear()
        if (last != null) e.putInt("lastId", last.id).putString("lastCh", Api.channelJson(last))
        e.commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertFalse(c.get().isFinishing)
        c.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun sinCanalGuardado() = open(null)
    @Test fun conCanalNormal() = open(Api.Channel(7, "Prueba", "Nacionales", "https://example.com/live.m3u8", null))
    @Test fun conCanalMega() = open(Api.Channel(8, "Mega 2", "Nacionales", "mega:631a1d95d3d77c082535e614", null))

    // Enlaces de respaldo (09-11): el principal no responde → pasa solo al respaldo
    @Test fun respaldoSiFallaElPrincipal() {
        val bk = org.json.JSONArray().put(org.json.JSONObject().put("url", "http://127.0.0.1:9/respaldo.m3u8"))
        val a = Api.Channel(7, "A", "Nacionales", "http://127.0.0.1:9/principal.m3u8", null, backups = bk)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        fun field(name: String): Any? = PhoneLiveActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(act)
        val until = System.currentTimeMillis() + 20_000
        while ((field("cur") as? Api.Channel)?.url?.endsWith("respaldo.m3u8") != true && System.currentTimeMillis() < until) {
            loop.idleFor(java.time.Duration.ofMillis(200)); Thread.sleep(50)
        }
        org.junit.Assert.assertEquals("no pasó al respaldo", "http://127.0.0.1:9/respaldo.m3u8", (field("cur") as Api.Channel).url)
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }
}
