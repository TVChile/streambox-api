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
}
