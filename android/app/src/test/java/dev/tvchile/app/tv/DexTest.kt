package dev.tvchile.app.tv

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.Device
import dev.tvchile.app.phone.PhoneLiveActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// 03-12 (pedido del usuario): en Samsung DeX la app usa la interfaz de TV por defecto, aunque fuera de DeX esté elegido
// «Celular»; si en DeX se elige otra cosa en Configuración, se recuerda aparte («uiModeDex»)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class DexTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun prefs() = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)
    @After fun fin() { Device.dexOverride = null }

    @Test fun modoSegunDex() {
        prefs().edit().clear().putString("uiMode", "phone").commit()
        Device.dexOverride = false
        assertEquals("phone", Device.mode(ctx))
        Device.dexOverride = true
        assertEquals("DeX manda TV por defecto", "tv", Device.mode(ctx))
        prefs().edit().putString("uiModeDex", "phone").commit()
        assertEquals("lo elegido en DeX se recuerda", "phone", Device.mode(ctx))
        Device.dexOverride = false
        prefs().edit().putString("uiMode", "tv").commit()
        assertEquals("fuera de DeX, lo de siempre", "tv", Device.mode(ctx))
    }

    @Test fun enDexPasaALaInterfazDeTv() {
        prefs().edit().clear().putString("uiMode", "phone").commit()
        SinRed.aplicar()
        Device.dexOverride = false
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        assertNull("sin DeX no debe cambiar", shadowOf(act).nextStartedActivity)
        // Se conecta DeX con la app abierta: llega como cambio de configuración, sin rearmar la pantalla
        Device.dexOverride = true
        (ctx as android.app.Application).onConfigurationChanged(act.resources.configuration)
        loop.idle()
        assertEquals(TvActivity::class.java.name, shadowOf(act).nextStartedActivity?.component?.className)
        c.pause().stop().destroy(); loop.idle()
    }
}
