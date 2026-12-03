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

    // 02-12 (el usuario: «al poner en pantalla completa un canal en vivo como que abre de nuevo el canal»): la pantalla
    // completa es el mismo video agrandado: no abre otra pantalla, el reproductor es el mismo y la guía se esconde;
    // Atrás vuelve a la vista normal sin cerrar En vivo
    @Test fun pantallaCompletaSigueElMismoCanal() {
        val a = Api.Channel(7, "Prueba", "Nacionales", "https://example.com/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        fun player(): Any? = PhoneLiveActivity::class.java.getDeclaredField("player").apply { isAccessible = true }.get(act)
        val before = player()
        org.junit.Assert.assertNotNull(before)
        act.findViewById<android.view.View>(dev.tvchile.app.R.id.full).performClick()
        loop.idle()
        org.junit.Assert.assertNull("abrió otra pantalla", shadowOf(act).nextStartedActivity)
        org.junit.Assert.assertSame("cambió el reproductor", before, player())
        org.junit.Assert.assertEquals(android.view.View.GONE, act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveList).visibility)
        org.junit.Assert.assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, act.requestedOrientation)
        act.onBackPressedDispatcher.onBackPressed()
        loop.idle()
        assertFalse("Atrás cerró En vivo", act.isFinishing)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveList).visibility)
        org.junit.Assert.assertSame(before, player())
        c.pause().stop().destroy(); loop.idle()
    }

    // 03-12 (pedido del usuario): En vivo con la barra de abajo, y girar el celular entra y sale de pantalla completa
    @Test fun girarElCelularEsPantallaCompleta() {
        val a = Api.Channel(7, "Prueba", "Nacionales", "https://example.com/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        val nav = act.findViewById<android.view.View>(dev.tvchile.app.R.id.bottomNav)
        org.junit.Assert.assertNotNull("sin barra de abajo", nav)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, nav.visibility)
        fun girar(land: Boolean) {
            val cfg = android.content.res.Configuration(act.resources.configuration)
            cfg.orientation = if (land) android.content.res.Configuration.ORIENTATION_LANDSCAPE else android.content.res.Configuration.ORIENTATION_PORTRAIT
            act.onConfigurationChanged(cfg); loop.idle()
        }
        girar(true)
        org.junit.Assert.assertEquals(android.view.View.GONE, act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveList).visibility)
        org.junit.Assert.assertEquals(android.view.View.GONE, nav.visibility)
        girar(false)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveList).visibility)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, nav.visibility)
        c.pause().stop().destroy(); loop.idle()
    }
}
