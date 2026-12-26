package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Logos dentro de la APK (22-11, scripts/logos-apk.mjs): recién instalada, el logo blanco de un canal sale del equipo sin
// bajar nada (la dirección no existe: si intentara bajarlo, fallaría) y queda guardado como si se hubiera bajado; uno que
// no viene adentro (otra versión, subido después en /tv) no sale de ahí. El normal: la app arma la misma huella del script
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogosApkTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun logoBlancoDeAdentroSinInternet() {
        val name = ctx.assets.list("logos/w")!!.first() // «<id>_<versión>.png»
        val id = name.substringBefore('_').toInt(); val ver = name.substringAfter('_').substringBefore('.')
        java.io.File(ctx.filesDir, "wlogo").deleteRecursively()
        val ch = Api.Channel(id, "Canal", "General", "https://x.test/1.m3u8", null, whiteLogo = "http://127.0.0.1:9/v1/live/wlogo/$id?v=$ver")
        assertNotNull("no salió el logo de adentro", WhiteLogos.cached(ctx, ch))
        val otro = ch.copy(whiteLogo = "http://127.0.0.1:9/v1/live/wlogo/$id?v=otra")
        assertNull("uno que no viene adentro no debe salir de ahí", WhiteLogos.cached(ctx, otro))
    }

    @Test fun logoNormalConLaMismaHuella() {
        LogoMirror.init(ctx)
        val any = ctx.assets.list("logos/l")!!
        assertTrue("la APK no trae logos", any.isNotEmpty())
        LogoMirror.warmBundled()
        // Una dirección que no viene: null (se baja como siempre)
        assertNull(LogoMirror.asset("https://no-viene.test/logo.png"))
        // Misma huella que el script (SHA-1 de la dirección, 16 letras en minúsculas)
        assertEquals("da39a3ee5e6b4b0d", LogoMirror.hash(""))
    }

    // 26-12 (un Xiaomi TV: 20 s con la pantalla quieta al abrir): el hilo de la pantalla no lee la lista de logos de la APK
    @Test fun laPantallaNoEsperaLaListaDeLogos() {
        val f = LogoMirror::class.java.getDeclaredField("bundled").apply { isAccessible = true }
        f.set(null, null)
        LogoMirror.attach(ctx)
        val monitor = Thread { synchronized(LogoMirror) { Thread.sleep(3000) } }.apply { start() } // el disco ocupado
        Thread.sleep(200)
        val t0 = System.nanoTime()
        assertNull(LogoMirror.asset("https://algo.test/logo.png"))
        assertTrue("la pantalla se quedó esperando", (System.nanoTime() - t0) / 1_000_000 < 1000)
        monitor.join()
        LogoMirror.warmBundled()
        assertNotNull(f.get(null))
    }
}
