package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// La pantalla En vivo de la TV abre, arranca el último canal guardado (sin esperar la lista) y se cierra sin errores.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class LiveActivityTest {
    private fun open(last: Api.Channel?) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val e = ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear()
        if (last != null) e.putInt("lastId", last.id).putString("lastCh", Api.channelJson(last))
        e.commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertFalse(c.get().isFinishing)
        c.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // Reserva: se carga un canal en silencio y luego pasa a la pantalla (como al hacer zapping), y de nuevo otro
    @Test fun reservaPasaAPrincipal() {
        val a = Api.Channel(1, "A", "Nacionales", "https://example.com/a.m3u8", null)
        val b = Api.Channel(2, "B", "Nacionales", "https://example.com/b.m3u8", null)
        val d = Api.Channel(3, "C", "Nacionales", "https://example.com/c.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        fun call(name: String, vararg args: Any) {
            val m = LiveActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            m.isAccessible = true; m.invoke(act, *args)
        }
        fun field(name: String): Any? = LiveActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(act)
        for (next in listOf(b, d)) {
            LiveActivity::class.java.getDeclaredField("preloadPending").apply { isAccessible = true }.set(act, next)
            call("startStandby", next, true)
            loop.idleFor(java.time.Duration.ofSeconds(2))
            org.junit.Assert.assertNotNull("la reserva no se armó", field("standby"))
            call("play", next, false)
            loop.idleFor(java.time.Duration.ofSeconds(2))
            org.junit.Assert.assertNull("la reserva no pasó a principal", field("standby"))
        }
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // Vista previa (09-11): la reserva se muestra en el recuadro de arriba y, con OK, pasa a principal; mover el foco la quita
    @Test fun vistaPreviaEnElRecuadro() {
        val a = Api.Channel(1, "A", "Nacionales", "https://example.com/a.m3u8", null)
        val b = Api.Channel(2, "B", "Nacionales", "https://example.com/b.m3u8", null)
        val d = Api.Channel(3, "C", "Nacionales", "https://example.com/c.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        fun call(name: String, vararg args: Any?) {
            val m = LiveActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            m.isAccessible = true; m.invoke(act, *args)
        }
        fun field(name: String): Any? = LiveActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(act)
        fun setField(name: String, v: Any?) = LiveActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(act, v)
        val preview = act.findViewById<android.view.View>(dev.tvchile.app.R.id.heroPreview)
        // 1) vista previa de B y mover el foco a C: se quita y la reserva queda sin imagen
        setField("preloadPending", b); call("startStandby", b, true); loop.idleFor(java.time.Duration.ofSeconds(2))
        call("startPreview", field("standby")); loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertNotNull("no quedó en vista previa", field("previewing"))
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, preview.visibility)
        call("previewLater", d)
        org.junit.Assert.assertNull("la vista previa no se quitó", field("previewing"))
        org.junit.Assert.assertEquals(android.view.View.GONE, preview.visibility)
        // 2) vista previa de B y OK sobre B: pasa a principal y el recuadro queda limpio
        call("startPreview", field("standby")); loop.idleFor(java.time.Duration.ofSeconds(1))
        call("play", b, false); loop.idleFor(java.time.Duration.ofSeconds(2))
        org.junit.Assert.assertNull(field("standby")); org.junit.Assert.assertNull(field("previewing"))
        org.junit.Assert.assertEquals(android.view.View.GONE, preview.visibility)
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // Canal con ClearKey (claves en el canal) en reserva + vista previa + OK: no se cierra nada (09-11)
    @Test fun reservaConClearKey() {
        val a = Api.Channel(1, "A", "Nacionales", "https://example.com/a.m3u8", null)
        val ck = Api.Channel(2, "Chilevisión", "Nacionales", "https://example.com/chv.mpd", null,
            drm = org.json.JSONObject("""{"type":"clearkey","keys":[{"kid":"nrQFDeRLSAKTLifXUIPiZg","k":"FmY0xnWCPCNaSpRG-tUuTQ"}]}"""))
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        fun call(name: String, vararg args: Any?) {
            val m = LiveActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            m.isAccessible = true; m.invoke(act, *args)
        }
        fun field(name: String): Any? = LiveActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(act)
        LiveActivity::class.java.getDeclaredField("preloadPending").apply { isAccessible = true }.set(act, ck)
        call("startStandby", ck, true); loop.idleFor(java.time.Duration.ofSeconds(2))
        org.junit.Assert.assertNotNull("la reserva no se armó con ClearKey", field("standby"))
        call("startPreview", field("standby")); loop.idleFor(java.time.Duration.ofSeconds(1))
        call("play", ck, false); loop.idleFor(java.time.Duration.ofSeconds(2))
        org.junit.Assert.assertNull(field("standby"))
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    @Test fun sinCanalGuardado() = open(null)
    @Test fun conCanalNormal() = open(Api.Channel(7, "Prueba", "Nacionales", "https://example.com/live.m3u8", null))
    @Test fun conCanalMega() = open(Api.Channel(8, "Mega 2", "Nacionales", "mega:631a1d95d3d77c082535e614", null))
}
