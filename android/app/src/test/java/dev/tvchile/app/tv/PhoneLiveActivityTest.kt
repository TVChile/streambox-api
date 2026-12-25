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

    // 15-12 (el usuario: «quedó la app en negro» con sonido y sin imagen): la primera imagen de un canal que llega en medio
    // de la entrada del siguiente (al deslizar dos seguidos) cortaba esa animación y el video quedaba fuera de la pantalla
    @Test fun deslizarDosCanalesSeguidosNoDejaNegro() {
        val a = Api.Channel(7, "Prueba", "Nacionales", "https://example.com/live.m3u8", null)
        val b = Api.Channel(9, "Otro", "Nacionales", "https://example.com/otro.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(a)).putInt("fsHint", 2).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        act.findViewById<android.view.View>(dev.tvchile.app.R.id.full).performClick(); loop.idle()
        val k = PhoneLiveActivity::class.java
        fun field(n: String) = k.getDeclaredField(n).apply { isAccessible = true }
        k.getDeclaredMethod("fsCommit", Api.Channel::class.java, Float::class.javaPrimitiveType).apply { isAccessible = true }.invoke(act, b, -500f)
        // el canal anterior muestra su primera imagen justo ahora
        field("peekHold").setLong(act, android.os.SystemClock.elapsedRealtime())
        k.getDeclaredMethod("fsPeekDone").apply { isAccessible = true }.invoke(act)
        loop.idleFor(java.time.Duration.ofMillis(600))
        assertFalse("quedó a medio cambiar (no se puede volver a deslizar)", field("fsBusy").getBoolean(act))
        org.junit.Assert.assertEquals("el video quedó fuera de la pantalla", 0f, act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveVideo).translationX, 0.5f)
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

    // 12-12 (el usuario: «a veces cuando aprieto el botón de ampliar, se gira horizontalmente y luego vuelve a vertical»):
    // con el botón la pantalla queda acostada; el giro solo vuelve a Android si el celular quedó de lado 0,7 s seguidos Y
    // la rotación automática está encendida (con la rotación apagada, Android lo ponía vertical al tiro)
    @Test fun botonAmpliarNoVuelveAVertical() {
        val a = Api.Channel(7, "Prueba", "Nacionales", "https://example.com/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        val tilt = (PhoneLiveActivity::class.java.getDeclaredField("tilt\$delegate").apply { isAccessible = true }.get(act) as Lazy<*>).value as android.view.OrientationEventListener
        val land = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val list = act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveList)
        fun rot(on: Boolean) = android.provider.Settings.System.putInt(ctx.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
        // Rotación automática apagada: el celular de lado no suelta la pantalla acostada
        rot(false)
        act.findViewById<android.view.View>(dev.tvchile.app.R.id.full).performClick(); loop.idle()
        org.junit.Assert.assertEquals("el botón no dejó la pantalla acostada", land, act.requestedOrientation)
        org.junit.Assert.assertEquals(android.view.View.GONE, list.visibility)
        tilt.onOrientationChanged(90); loop.idleFor(java.time.Duration.ofSeconds(2))
        org.junit.Assert.assertEquals("con la rotación apagada volvió a vertical", land, act.requestedOrientation)
        org.junit.Assert.assertEquals(android.view.View.GONE, list.visibility)
        // Rotación encendida: un movimiento breve (de lado y vuelta antes de 0,7 s) tampoco la suelta
        rot(true)
        tilt.onOrientationChanged(10); loop.idleFor(java.time.Duration.ofMillis(100))
        tilt.onOrientationChanged(88); loop.idleFor(java.time.Duration.ofMillis(300))
        tilt.onOrientationChanged(5); loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertEquals("un movimiento breve soltó la pantalla acostada", land, act.requestedOrientation)
        // De lado y quieto 0,7 s con la rotación encendida: ahora sí sigue el giro (como YouTube)
        tilt.onOrientationChanged(92); loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, act.requestedOrientation)
        c.pause().stop().destroy(); loop.idle()
    }

    // 25-12 (el usuario: «marca Canales temporalmente sin señal siendo que se estaba reproduciendo bien y si salgo y vuelvo
    // sigue funcionando»): un canal que ya se veía y cuyo reproductor se detiene con un error (aquí, sin memoria) se reabre
    // solo; si sigue fallando una y otra vez, recién ahí sale el aviso de caído
    @Test fun canalYaVistoQueFallaSeReabreSolo() {
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val h = (((System.currentTimeMillis() - t0) / 2000).toInt() + 3).coerceAtMost(29)
                    val body = if (req.contains(".m3u8")) {
                        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${h - 2}\n")
                        for (i in h - 2..h) sb.append("#EXTINF:2.000,\ns$i.ts\n")
                        sb.toString().toByteArray()
                    } else segs[Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()]
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ch = Api.Channel(25, "Visto", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 25).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(PhoneLiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): androidx.media3.exoplayer.ExoPlayer? {
            return PhoneLiveActivity::class.java.getDeclaredField("player").apply { isAccessible = true }.get(act) as androidx.media3.exoplayer.ExoPlayer?
        }
        val err = act.findViewById<android.view.View>(dev.tvchile.app.R.id.downCard)
        fun seen(s: Int): Boolean { for (i in 0 until s * 10) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100); if (player()?.isPlaying == true) return true }; return false }
        fun fallar() {
            player()!!.createMessage { _, _ -> throw androidx.media3.exoplayer.ExoPlaybackException.createForUnexpected(RuntimeException(OutOfMemoryError("prueba"))) }.send()
            for (i in 0 until 50) { loop.idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(20); if (player()?.isPlaying != true) return }
        }
        org.junit.Assert.assertTrue("el canal no partió", seen(8))
        repeat(2) { n ->
            fallar()
            org.junit.Assert.assertTrue("no se reabrió solo (${n + 1})", seen(8))
            org.junit.Assert.assertNotEquals("marcó caído un canal que funciona", android.view.View.VISIBLE, err.visibility)
        }
        fallar() // la 3.ª en menos de 5 min: ya no insiste, sale el aviso
        for (i in 0 until 10) { loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(20) }
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, err.visibility)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }
}
