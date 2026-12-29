package dev.tvchile.app.tv

import android.content.Context
import android.view.KeyEvent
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
        // Sin la lista de canales que haya dejado guardada otra prueba (esta prueba es «sin lista»)
        java.io.File(ctx.filesDir, "live_cache.bin").delete()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertFalse(c.get().isFinishing)
        // Al abrir con un canal guardado: el canal a pantalla completa, sin la guía encima (12-11). Sin canal y sin
        // lista (estas pruebas no tienen red): la guía, para poder ir a otra sección
        val guide = c.get().findViewById<android.view.View>(dev.tvchile.app.R.id.guide)
        org.junit.Assert.assertEquals(if (last != null) android.view.View.GONE else android.view.View.VISIBLE, guide.visibility)
        c.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // 1.9.177 (foto del usuario: al abrir salía solo el fondo de color): la pantalla de carga del último canal sale al
    // instante con el fondo que tuvo la vez anterior (guardado en el equipo), aunque todavía no haya guía ni imágenes
    private fun sinGuia(ctx: Context) {
        // Otra prueba pudo dejar la guía bajándose de fondo: se espera a que termine (si no, llega en medio de esta)
        Api.webOverride = "http://127.0.0.1:9/" // la guía tampoco sale a internet
        val refreshing = Epg::class.java.getDeclaredField("refreshing").apply { isAccessible = true }
        val until = System.currentTimeMillis() + 20_000
        while (refreshing.getBoolean(Epg) && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(50) }
        for ((n, v) in listOf("chans" to emptyList<Any>(), "loadedAt" to 0L, "refreshing" to false, "forced" to false, "matchOf" to null))
            runCatching { Epg::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Epg, v) }
        java.io.File(ctx.filesDir, "epg_cache.bin").delete(); java.io.File(ctx.filesDir, "epg_cache.json").delete()
    }

    @Test fun cargaConFondoGuardado() {
        val ch = Api.Channel(7, "Siete", "Nacionales", "https://example.com/7.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        sinGuia(ctx)
        val bmp = android.graphics.Bitmap.createBitmap(150, 84, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt()) }
        java.io.File(ctx.filesDir, "loadcard2.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(ch)).putInt("loadSnapId", 7).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val art = c.get().findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.loadArt)
        org.junit.Assert.assertNotNull("sin el fondo guardado", art.drawable)
        c.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle()
        Api.webOverride = null
    }

    // 1.9.239 (pedido del usuario con fotos: «cada vez que abro la app primero muestra el background fallback y no el de
    // la EPG»): mientras la guía no está leída, la carga del primer canal usa el fondo que tuvo la última vez (el del
    // programa), NO la imagen de fondo del canal; si la guía no llega en 0,8 s, recién ahí la del canal
    @Test fun alAbrirNoSaleElFondoDelCanal() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        sinGuia(ctx)
        val fondoCanal = "https://x.test/fondo-canal.jpg"
        val ch = Api.Channel(7, "Siete", "Nacionales", "https://example.com/7.m3u8", null, image = fondoCanal, tvgId = "siete", loadBg = "img")
        // La imagen de fondo del canal ya está guardada (roja) y el fondo de la última vez (azul)
        EpgArt.init(ctx) // la carpeta de EpgArt queda fija desde la primera prueba que la usó
        val dir = (EpgArt::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(EpgArt) as java.io.File).apply { mkdirs() }
        java.io.File(dir, sha1Hex(fondoCanal) + ".jpg").outputStream().use {
            android.graphics.Bitmap.createBitmap(600, 338, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFF0000.toInt()) }.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
        }
        java.io.File(ctx.filesDir, "loadcard2.png").outputStream().use {
            android.graphics.Bitmap.createBitmap(150, 84, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF0000FF.toInt()) }.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(ch)).putInt("loadSnapId", 7).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val a = c.get()
        val art = a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.loadArt)
        fun color(): Int { val b = (art.drawable as android.graphics.drawable.BitmapDrawable).bitmap; return b.getPixel(b.width / 2, b.height / 2) }
        val paint = LiveActivity::class.java.getDeclaredMethod("paintLoadArt", Api.Channel::class.java).apply { isAccessible = true }
        val waitOver = LiveActivity::class.java.getDeclaredField("epgWaitOver").apply { isAccessible = true }
        // Como al abrir: la guía todavía sin leer → el fondo de la última vez (azul), no el del canal (rojo)
        Epg::class.java.getDeclaredField("chans").apply { isAccessible = true }.set(Epg, emptyList<Any>())
        waitOver.setBoolean(a, false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)); Thread.sleep(300) // lo que el canal de prueba alcanzó a guardar
        java.io.File(ctx.filesDir, "loadcard2.png").outputStream().use {
            android.graphics.Bitmap.createBitmap(150, 84, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF0000FF.toInt()) }.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().putInt("loadSnapId", 7).commit()
        waitOver.setBoolean(a, false) // durante la espera de 1 s se cumplen los 0,8 s: se vuelve a dejar «guía pendiente»
        Epg::class.java.getDeclaredField("chans").apply { isAccessible = true }.set(Epg, emptyList<Any>())
        paint.invoke(a, ch)
        val c0 = color()
        org.junit.Assert.assertTrue("salió el fondo del canal antes que la guía", android.graphics.Color.blue(c0) > android.graphics.Color.red(c0))
        // La guía no llegó en 0,8 s (aquí no existe): recién ahí el del canal, como siempre
        waitOver.setBoolean(a, true)
        paint.invoke(a, ch)
        val c1 = color()
        org.junit.Assert.assertTrue("sin guía no se puso el fondo del canal", android.graphics.Color.red(c1) > android.graphics.Color.blue(c1))
        // 27-12 (pedido del usuario): solo los canales elegidos en /tv usan su imagen de fondo; los demás, gris o degradado
        Thread.sleep(300); ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().remove("loadSnapId").commit() // sin fondo guardado
        paint.invoke(a, ch.copy(loadBg = null))
        org.junit.Assert.assertNull("un canal sin elegir usó su imagen de fondo", art.drawable)
        org.junit.Assert.assertEquals(LiveImages.LOAD_GRAY, (art.background as android.graphics.drawable.ColorDrawable).color)
        val grad = Api.channelFrom(Api.channelJson(ch.copy(loadBg = "#ff0000,#0000ff")))!!
        paint.invoke(a, grad)
        org.junit.Assert.assertNull(art.drawable)
        org.junit.Assert.assertTrue(art.background is android.graphics.drawable.GradientDrawable)
        org.junit.Assert.assertArrayEquals("negro suave del 25 %", intArrayOf(0xFFBF0000.toInt(), 0xFF0000BF.toInt()), (art.background as android.graphics.drawable.GradientDrawable).colors)
        c.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle()
        Api.webOverride = null
    }

    // 1.9.180 (demo «A»): un canal caído muestra el aviso claro sobre el fondo de la carga y NO abre la guía
    @Test fun canalCaidoSinAbrirGuia() {
        val ch = Api.Channel(9, "Nueve", "Nacionales", "https://example.com/9.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 9).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val a = c.get()
        LiveActivity::class.java.getDeclaredMethod("showDown", Api.Channel::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, ch, false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, a.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr).visibility)
        org.junit.Assert.assertEquals(android.view.View.GONE, a.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility)
        org.junit.Assert.assertTrue(a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.errText).text.contains("Nueve"))
        c.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle()
    }

    // 1.9.295 (pedido del usuario con el archivo): con el aviso de canal caído suena su audio; se corta al dejar la app
    @Test fun canalCaidoConAudio() {
        org.robolectric.shadows.ShadowMediaPlayer.setMediaInfoProvider { org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(5000, 0) }
        val ch = Api.Channel(9, "Nueve", "Nacionales", "https://example.com/9.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 9).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val a = c.get()
        val field = LiveActivity::class.java.getDeclaredField("downSound").apply { isAccessible = true }
        LiveActivity::class.java.getDeclaredMethod("showDown", Api.Channel::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, ch, false)
        // 1.9.307: no suena al instante, sino si se sigue 20 s en el canal; después cada vez espera el doble
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofMillis(500))
        org.junit.Assert.assertNull("sonó al instante", field.get(a))
        loop.idleFor(java.time.Duration.ofSeconds(20))
        val mp = field.get(a) as android.media.MediaPlayer?
        org.junit.Assert.assertNotNull("sin audio del canal caído", mp)
        org.junit.Assert.assertTrue("el audio no suena", mp!!.isPlaying)
        loop.idleFor(java.time.Duration.ofSeconds(6)) // terminó (5 s)
        org.junit.Assert.assertFalse("sigue sonando", mp.isPlaying)
        val wait = LiveActivity::class.java.getDeclaredField("downWait").apply { isAccessible = true }
        org.junit.Assert.assertEquals(40_000L, wait.get(a))
        loop.idleFor(java.time.Duration.ofSeconds(30))
        org.junit.Assert.assertFalse("se repitió antes de los 40 s", mp.isPlaying)
        loop.idleFor(java.time.Duration.ofSeconds(11))
        org.junit.Assert.assertTrue("no se repitió a los 40 s", mp.isPlaying)
        c.pause().stop(); shadowOf(Looper.getMainLooper()).idle()
        org.junit.Assert.assertNull("el audio sigue con la app atrás", field.get(a))
        c.destroy(); shadowOf(Looper.getMainLooper()).idle()
    }

    // 1.9.181 (pedido del usuario: «tarda en aparecer»): un canal sin respaldo cuyo servidor dice «no existe» (404)
    // muestra el aviso de canal caído enseguida, y uno cuyo servidor no contesta nunca, a los 20 s como máximo
    private fun caido(srv: (java.net.Socket) -> Unit): Long {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val keep = java.util.Collections.synchronizedList(mutableListOf<java.net.Socket>())
        Thread { try { while (true) { val s = server.accept(); keep.add(s); Thread { try { srv(s) } catch (_: Exception) {} }.start() } } catch (_: Exception) {} }.start()
        try {
            val ch = Api.Channel(11, "Once", "Nacionales", "http://127.0.0.1:${server.localPort}/muerto.m3u8", null)
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 11).putString("lastCh", Api.channelJson(ch)).commit()
            SinRed.aplicar()
            val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
            val a = c.get()
            val loop = shadowOf(Looper.getMainLooper())
            val err = a.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr)
            var simulado = 0L
            val until = System.currentTimeMillis() + 40_000
            while (err.visibility != android.view.View.VISIBLE && System.currentTimeMillis() < until) {
                loop.idleFor(java.time.Duration.ofMillis(250)); simulado += 250; Thread.sleep(30)
            }
            org.junit.Assert.assertEquals("no salió el aviso", android.view.View.VISIBLE, err.visibility)
            org.junit.Assert.assertEquals(android.view.View.GONE, a.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility)
            c.pause().stop().destroy(); loop.idle()
            return simulado
        } finally { server.close(); keep.forEach { try { it.close() } catch (_: Exception) {} } }
    }

    // 1.9.197 (pedido del usuario: «al irse el internet y volver, el canal no retoma la conexión»): sin internet sale
    // «Sin conexión a internet» (no «canal caído») y, al volver la conexión, el canal se vuelve a abrir solo
    @Test fun sinInternetRetomaSolo() {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val pedidos = java.util.concurrent.atomic.AtomicInteger()
        Thread { try { while (true) { val s = server.accept(); pedidos.incrementAndGet(); Thread { try { s.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); s.close() } catch (_: Exception) {} }.start() } } catch (_: Exception) {} }.start()
        try {
            NetWatch.testOnline = false
            val ch = Api.Channel(12, "Doce", "Nacionales", "http://127.0.0.1:${server.localPort}/a.m3u8", null)
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 12).putString("lastCh", Api.channelJson(ch)).commit()
            SinRed.aplicar()
            val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
            val a = c.get(); val loop = shadowOf(Looper.getMainLooper())
            val err = a.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr)
            val until = System.currentTimeMillis() + 30_000
            while (err.visibility != android.view.View.VISIBLE && System.currentTimeMillis() < until) { loop.idleFor(java.time.Duration.ofMillis(250)); Thread.sleep(30) }
            org.junit.Assert.assertEquals(android.view.View.VISIBLE, err.visibility)
            org.junit.Assert.assertEquals("Sin conexión a internet", a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.errTitle).text.toString())
            val antes = pedidos.get()
            // Vuelve internet: el canal se abre de nuevo solo
            NetWatch.testOnline = true
            NetWatch.testBack()
            val until2 = System.currentTimeMillis() + 15_000
            while (pedidos.get() == antes && System.currentTimeMillis() < until2) { loop.idleFor(java.time.Duration.ofMillis(250)); Thread.sleep(30) }
            org.junit.Assert.assertTrue("no volvió a abrir el canal", pedidos.get() > antes)
            c.pause().stop().destroy(); loop.idle()
        } finally { NetWatch.testOnline = null; server.close() }
    }

    @Test fun canalMuertoAvisaEnseguida() {
        val t = caido { s -> s.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); s.close() }
        org.junit.Assert.assertTrue("tardó $t ms", t <= 6_000)
    }

    @Test fun canalQueNoContestaAvisaALos20s() {
        val t = caido { s -> s.getInputStream().read(ByteArray(4096)); Thread.sleep(120_000) } // acepta y nunca responde
        org.junit.Assert.assertTrue("tardó $t ms", t <= 22_000)
    }

    // 1.9.183 (modo prueba): con la precarga liviana el zapping no arma un 2.º reproductor, y el monitor se ve
    @Test fun precargaLivianaYMonitor() {
        val a1 = Api.Channel(1, "A", "Nacionales", "https://example.com/a.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putBoolean("testMode", true).putBoolean("lightPreload", true).putBoolean("monitor", true).commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(a1)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        val b = Api.Channel(2, "B", "Nacionales", "https://example.com/b.m3u8", null)
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, listOf(a1, b))
        LiveActivity::class.java.getDeclaredMethod("zapPreloadLater", Long::class.javaPrimitiveType).apply { isAccessible = true }.invoke(act, 10L)
        loop.idleFor(java.time.Duration.ofSeconds(3))
        org.junit.Assert.assertNull("armó un 2.º reproductor", LiveActivity::class.java.getDeclaredField("standby").apply { isAccessible = true }.get(act))
        org.junit.Assert.assertTrue(LivePreheat.isWarm("https://example.com/b.m3u8"))
        val mon = LiveActivity::class.java.getDeclaredField("monitorView").apply { isAccessible = true }.get(act) as android.view.View?
        org.junit.Assert.assertNotNull("no salió el monitor", mon)
        // 1.9.184: el monitor no debe tocar el reproductor desde otro hilo (en la 1.9.183 eso cerraba la app en la TV)
        val errores = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val antes = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> errores.add(e) }
        val mainB = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act)
        repeat(5) { loop.idleFor(java.time.Duration.ofSeconds(2)); Thread.sleep(150) }
        Thread.setDefaultUncaughtExceptionHandler(antes)
        org.junit.Assert.assertTrue("el monitor falló en otro hilo: $errores", errores.isEmpty())
        org.junit.Assert.assertNotNull(mainB)
        org.junit.Assert.assertTrue("el monitor se apagó", LiveMonitor.on(act))
        LivePreheat.stop()
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().remove("testMode").remove("lightPreload").remove("monitor").commit()
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.184: el canal que se deja queda estacionado 60 s y, si se vuelve a él, sale con el mismo reproductor (al instante)
    @Test fun volverAlCanalAnteriorAlInstante() {
        val a1 = Api.Channel(1, "Mega 2", "Nacionales", "https://example.com/a.m3u8", null)
        val b = Api.Channel(2, "B", "Nacionales", "https://example.com/b.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(a1)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        fun f(n: String) = LiveActivity::class.java.getDeclaredField(n).apply { isAccessible = true }
        val play = LiveActivity::class.java.getDeclaredMethod("play", Api.Channel::class.java, Boolean::class.javaPrimitiveType, Int::class.javaObjectType).apply { isAccessible = true }
        val mainA = f("main").get(act)
        f("everReady").set(act, true) // A ya se estaba viendo
        play.invoke(act, b, false, null); loop.idleFor(java.time.Duration.ofSeconds(1))
        val prev = f("prev").get(act)
        org.junit.Assert.assertNotNull("A no quedó estacionado", prev)
        org.junit.Assert.assertNotSame(mainA, f("main").get(act))
        play.invoke(act, a1, false, null); loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertSame("al volver no usó el reproductor estacionado", mainA, f("main").get(act))
        // A los 60 s sin volver, el estacionado se suelta solo
        f("everReady").set(act, true)
        play.invoke(act, b, false, null); loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertNotNull(f("prev").get(act))
        loop.idleFor(java.time.Duration.ofSeconds(61))
        org.junit.Assert.assertNull("no se soltó a los 60 s", f("prev").get(act))
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.187: con la franja del canal a la vista, Atrás la cierra (y no avisa para salir)
    @Test fun atrasCierraLaFranja() {
        val ch = Api.Channel(3, "Tres", "Nacionales", "https://example.com/3.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 3).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        LiveActivity::class.java.declaredMethods.first { it.name == "showZap" && it.parameterCount == 3 }.apply { isAccessible = true }.invoke(act, null, ch, true)
        loop.idleFor(java.time.Duration.ofMillis(600))
        val zap = act.findViewById<android.view.View>(dev.tvchile.app.R.id.zap)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, zap.visibility)
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertEquals("la franja sigue a la vista", android.view.View.GONE, zap.visibility)
        org.junit.Assert.assertEquals(0L, LiveActivity::class.java.getDeclaredField("backAt").apply { isAccessible = true }.get(act))
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.235 (pedido del usuario con foto: «a veces se abre el panel inferior y el superior no»): con los recientes
    // abiertos, si algo pide mostrar la franja (llega la lista, se cierra la guía…), la franja de arriba NO se esconde sola
    @Test fun recientesConLaFranjaArriba() {
        val ch = Api.Channel(3, "Tres", "Nacionales", "https://example.com/3.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 3).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        LiveActivity::class.java.getDeclaredField("loadFor").apply { isAccessible = true }.set(act, -1) // el canal ya se ve
        // con lista de canales (la guardada en el equipo; sin lista, desde la 1.9.302 OK no arma la fila vacía)
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, listOf(ch, Api.Channel(4, "Cuatro", "Nacionales", "https://example.com/4.m3u8", null)))
        LiveActivity::class.java.getDeclaredMethod("showOverlay").apply { isAccessible = true }.invoke(act)
        loop.idleFor(java.time.Duration.ofMillis(500))
        // Llega la lista de canales con los recientes abiertos (antes programaba esconder la franja a los 8 s)
        LiveActivity::class.java.getDeclaredMethod("zapWhenLoaded").apply { isAccessible = true }.invoke(act)
        val touch = LiveActivity::class.java.getDeclaredMethod("touchOverlay").apply { isAccessible = true }
        repeat(3) { loop.idleFor(java.time.Duration.ofSeconds(4)); touch.invoke(act) } // se sigue usando la fila
        val zap = act.findViewById<android.view.View>(dev.tvchile.app.R.id.zap)
        val rs = act.findViewById<android.view.View>(dev.tvchile.app.R.id.recentsScroll)
        org.junit.Assert.assertEquals("la fila de abajo se cerró", android.view.View.VISIBLE, rs.visibility)
        org.junit.Assert.assertEquals("la franja de arriba se escondió sola", android.view.View.VISIBLE, zap.visibility)
        org.junit.Assert.assertTrue(zap.alpha > 0.9f)
        // Se cierran juntas
        loop.idleFor(java.time.Duration.ofSeconds(9))
        org.junit.Assert.assertEquals(android.view.View.GONE, rs.visibility)
        org.junit.Assert.assertEquals(android.view.View.GONE, zap.visibility)
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.290 (el usuario: «al abrir la app se ve vacío»): sin canales vistos, la fila de recientes se llena con los primeros
    // canales de la lista (sin el que suena): «Guía de TV» + 9
    @Test fun recientesNuncaVacios() {
        val chans = (1..12).map { Api.Channel(it, "C$it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 3).putString("lastCh", Api.channelJson(chans[2])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chans)
        LiveActivity::class.java.getDeclaredField("loadFor").apply { isAccessible = true }.set(act, -1)
        // Solo se vio el que suena (3): antes la fila quedaba solo con «Guía de TV»
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().putString("recent", "3").commit()
        LiveActivity::class.java.getDeclaredMethod("showOverlay").apply { isAccessible = true }.invoke(act)
        loop.idleFor(java.time.Duration.ofMillis(500))
        val box = act.findViewById<android.widget.LinearLayout>(dev.tvchile.app.R.id.recents)
        org.junit.Assert.assertEquals("Guía de TV + 9 canales", 10, box.childCount)
        @Suppress("UNCHECKED_CAST")
        val list = LiveActivity::class.java.getDeclaredField("recentList").apply { isAccessible = true }.get(act) as List<Api.Channel?>
        org.junit.Assert.assertEquals(listOf(1, 2, 4, 5, 6, 7, 8, 9, 10), list.drop(1).map { it!!.id })
        c.pause().stop().destroy(); loop.idle()
    }

    // 11-12 (el usuario: «en la barra de abajo con Guía de TV y canales recientes puedo mantener la flecha derecha, pero
    // al mantener la izquierda para volver no deja»): la izquierda mantenida vuelve hasta «Guía de TV», igual que la derecha
    @Test fun recientesIzquierdaMantenida() {
        val chans = (1..12).map { Api.Channel(it, "C$it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 3).putString("lastCh", Api.channelJson(chans[2])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chans)
        LiveActivity::class.java.getDeclaredField("loadFor").apply { isAccessible = true }.set(act, -1)
        val sel = LiveActivity::class.java.getDeclaredField("recSel").apply { isAccessible = true }
        fun key(code: Int, action: Int, rep: Int = 0) { act.dispatchKeyEvent(KeyEvent(0L, 0L, action, code, rep)); loop.idleFor(java.time.Duration.ofMillis(50)) }
        // Con el control (no táctil), como en la TV
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        loop.idleFor(java.time.Duration.ofMillis(200))
        // OK abre la fila (como con el control)
        key(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_UP)
        loop.idleFor(java.time.Duration.ofMillis(500))
        // La fila no toma el foco de Android (las flechas las maneja la pantalla con su propia marca)
        val box = act.findViewById<android.widget.LinearLayout>(dev.tvchile.app.R.id.recents)
        org.junit.Assert.assertFalse("un recuadro toma el foco", (0 until box.childCount).any { box.getChildAt(it).isFocusable })
        org.junit.Assert.assertFalse("la fila toma el foco", act.findViewById<android.view.View>(dev.tvchile.app.R.id.recentsScroll).isFocusable)
        org.junit.Assert.assertTrue("no se abrió la fila", LiveActivity::class.java.getDeclaredField("overlay").apply { isAccessible = true }.getBoolean(act))
        fun hold(code: Int, n: Int) { for (r in 0 until n) key(code, KeyEvent.ACTION_DOWN, r); key(code, KeyEvent.ACTION_UP) }
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, 6)
        val tras = sel.getInt(act)
        org.junit.Assert.assertEquals("la derecha mantenida no avanzó (foco: ${act.window.decorView.findFocus()})", 6, tras)
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 6)
        org.junit.Assert.assertEquals("la izquierda mantenida no volvió (foco: ${act.window.decorView.findFocus()})", 0, sel.getInt(act))
        // Y de a un toque también
        key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN); key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_UP)
        key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN); key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_UP)
        key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_DOWN); key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_UP)
        org.junit.Assert.assertEquals(1, sel.getInt(act))
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.291 (el usuario: «a veces abre sin el reloj aunque esté activado»): al cerrar los recientes eligiendo «Guía de
    // TV», la guía cortaba la animación de salida y el reloj (que volvía al final de ella) quedaba escondido
    @Test fun relojVuelveTrasLosRecientes() {
        val chans = (1..4).map { Api.Channel(it, "C$it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(chans[0])).commit()
        LiveClock.setOn(ctx, true)
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chans)
        LiveActivity::class.java.getDeclaredField("loadFor").apply { isAccessible = true }.set(act, -1)
        val clock = act.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.liveClock)
        LiveActivity::class.java.getDeclaredMethod("showOverlay").apply { isAccessible = true }.invoke(act)
        loop.idleFor(java.time.Duration.ofMillis(500))
        org.junit.Assert.assertEquals(android.view.View.GONE, clock.visibility)
        // OK sobre «Guía de TV» (la primera): se cierran los recientes y se abre la guía en el mismo momento
        LiveActivity::class.java.getDeclaredMethod("activateRec").apply { isAccessible = true }.invoke(act)
        loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertEquals("el reloj quedó escondido", android.view.View.VISIBLE, clock.visibility)
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.188: con En vivo atrás (una película encima), aunque algo intente abrir un canal, no suena; al volver, sí
    @Test fun noSuenaConLaPantallaAtras() {
        val a1 = Api.Channel(1, "A", "Nacionales", "https://example.com/a.m3u8", null)
        val b = Api.Channel(2, "B", "Nacionales", "https://example.com/b.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(a1)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        c.pause().stop(); loop.idle()
        val play = LiveActivity::class.java.getDeclaredMethod("play", Api.Channel::class.java, Boolean::class.javaPrimitiveType, Int::class.javaObjectType).apply { isAccessible = true }
        play.invoke(act, b, false, null); loop.idleFor(java.time.Duration.ofSeconds(1))
        val main = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act)
        val p = main!!.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(main) as androidx.media3.exoplayer.ExoPlayer
        org.junit.Assert.assertFalse("el canal quedó para sonar con la pantalla atrás", p.playWhenReady)
        c.restart().resume(); loop.idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertTrue("al volver no se reanudó", p.playWhenReady)
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.354: «Sin internet · Reconectando» solo si la falta de internet dura 4 s; se va apenas vuelve.
    // Un corte breve no lo muestra
    @Test fun avisoSinInternet() {
        val ch = Api.Channel(5, "Cinco", "Nacionales", "https://example.com/5.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 5).putString("lastCh", Api.channelJson(ch)).commit()
        LiveClock.setOn(ctx, true); LiveClock.setShadow(ctx, 0)
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        fun badge() = act.findViewById<android.view.View>(dev.tvchile.app.R.id.offlineBadge)
        // El reloj de fábrica (1.9.527: «Limpio») sin caja, en la esquina (1.9.530), y el «a. m.» del mismo tamaño que la hora
        val clock = act.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.liveClock)
        org.junit.Assert.assertNull("el reloj con caja", clock.background)
        org.junit.Assert.assertEquals("el reloj lejos de la derecha", 10f * act.resources.displayMetrics.density, 10 * act.resources.displayMetrics.density - clock.translationX + clock.paddingRight, 1f)
        org.junit.Assert.assertTrue("el reloj lejos de arriba", clock.translationY < 0f)
        org.junit.Assert.assertTrue("el a. m. con otro tamaño", (clock.text as? android.text.Spanned)
            ?.getSpans(0, clock.text.length, android.text.style.RelativeSizeSpan::class.java).isNullOrEmpty())
        try {
            // Corte breve (2 s): nada
            NetWatch.testOnline = false; OfflineBadge.recheck()
            loop.idleFor(java.time.Duration.ofSeconds(2))
            NetWatch.testOnline = true; OfflineBadge.recheck()
            loop.idleFor(java.time.Duration.ofSeconds(5))
            org.junit.Assert.assertTrue("salió por un corte breve", badge() == null || badge()!!.visibility != android.view.View.VISIBLE)
            // Sin internet de verdad: a los 4 s
            NetWatch.testOnline = false; OfflineBadge.recheck()
            loop.idleFor(java.time.Duration.ofSeconds(3))
            org.junit.Assert.assertTrue("salió antes de tiempo", badge() == null || badge()!!.visibility != android.view.View.VISIBLE)
            loop.idleFor(java.time.Duration.ofSeconds(2))
            org.junit.Assert.assertEquals("no salió", android.view.View.VISIBLE, badge()!!.visibility)
            // Vuelve: se va al tiro (con su salida de 0,2 s)
            NetWatch.testOnline = true; OfflineBadge.recheck()
            loop.idleFor(java.time.Duration.ofMillis(400))
            org.junit.Assert.assertEquals("no se fue al volver internet", android.view.View.GONE, badge()!!.visibility)
        } finally { NetWatch.testOnline = null; OfflineBadge.recheck() }
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.528: con la guía abierta la hora va centrada con la línea «EN VIVO» y termina donde las filas de canales
    @Test @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi") fun relojEnLaLineaDeEnVivo() {
        val ch = Api.Channel(5, "Cinco", "Nacionales", "https://example.com/5.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 5).putString("lastCh", Api.channelJson(ch)).commit()
        LiveClock.setOn(ctx, true); LiveClock.setSize(ctx, 1)
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        LiveActivity::class.java.declaredMethods.first { it.name == "showGuide" && it.parameterTypes.size == 1 }.apply { isAccessible = true }.invoke(act, true)
        loop.idleFor(java.time.Duration.ofSeconds(1))
        val root = act.window.decorView
        root.measure(android.view.View.MeasureSpec.makeMeasureSpec(root.width, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(root.height, android.view.View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.width, root.height)
        fun at(v: android.view.View) = IntArray(2).also { v.getLocationInWindow(it) }
        val clock = act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveClock); val label = act.findViewById<android.view.View>(dev.tvchile.app.R.id.heroLabel)
        val list = act.findViewById<android.view.View>(dev.tvchile.app.R.id.list)
        org.junit.Assert.assertEquals("no quedó en la línea de EN VIVO", at(label)[1] + label.height / 2f, at(clock)[1] + clock.height / 2f, 3f)
        org.junit.Assert.assertEquals("no termina donde las filas", (at(list)[0] + list.width - list.paddingRight).toFloat(), (at(clock)[0] + clock.width).toFloat(), 2f)
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.183: el reloj sale como se eligió en Configuración (escondido, o más grande y transparente)
    @Test fun relojAGusto() {
        val ch = Api.Channel(5, "Cinco", "Nacionales", "https://example.com/5.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 5).putString("lastCh", Api.channelJson(ch)).commit()
        LiveClock.setOn(ctx, true); LiveClock.setSize(ctx, 4); LiveClock.setOpacity(ctx, 2); LiveClock.setShadow(ctx, 3)
        LiveClock.setStyle(ctx, LiveClock.CLASSIC) // la sombra «Con fondo» es solo del clásico
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val clock = c.get().findViewById<android.widget.TextView>(dev.tvchile.app.R.id.liveClock)
        // 1.9.531: mientras el canal carga no está; con la guía abierta sí, y vuelve apenas el canal se ve
        fun call(name: String, arg: Any, type: Class<*>) = LiveActivity::class.java.getDeclaredMethod(name, type).apply { isAccessible = true }.invoke(c.get(), arg)
        val bool = Boolean::class.javaPrimitiveType!!
        call("showLoadCard", ch, Api.Channel::class.java)
        org.junit.Assert.assertEquals("el reloj sobre la carga", android.view.View.GONE, clock.visibility)
        call("showGuide", true, bool)
        org.junit.Assert.assertEquals("la guía sin reloj", android.view.View.VISIBLE, clock.visibility)
        call("showGuide", false, bool)
        org.junit.Assert.assertEquals("el reloj sobre la carga al cerrar la guía", android.view.View.GONE, clock.visibility)
        call("hideLoadCard", false, bool)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, clock.visibility)
        org.junit.Assert.assertEquals(0.6f, clock.alpha, 0.01f)
        org.junit.Assert.assertEquals(46f, clock.textSize / clock.resources.displayMetrics.scaledDensity, 0.5f)
        org.junit.Assert.assertNotNull("sin el recuadro oscuro de «Con fondo»", clock.background)
        // Apagado en Configuración: al volver a la pantalla ya no está
        LiveClock.setOn(ctx, false)
        c.pause().stop().restart().resume(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        org.junit.Assert.assertEquals(android.view.View.GONE, clock.visibility)
        LiveClock.setOn(ctx, true); LiveClock.setSize(ctx, 1); LiveClock.setOpacity(ctx, 0); LiveClock.setShadow(ctx, 0)
        LiveClock.setStyle(ctx, LiveClock.CLEAN)
        c.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle()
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
        fun call(name: String, vararg args: Any?) {
            val m = LiveActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            m.isAccessible = true; m.invoke(act, *args)
        }
        fun field(name: String): Any? = LiveActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(act)
        for (next in listOf(b, d)) {
            LiveActivity::class.java.getDeclaredField("preloadPending").apply { isAccessible = true }.set(act, next)
            call("startStandby", next, true)
            loop.idleFor(java.time.Duration.ofSeconds(2))
            org.junit.Assert.assertNotNull("la reserva no se armó", field("standby"))
            call("play", next, false, null)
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
        call("play", b, false, null); loop.idleFor(java.time.Duration.ofSeconds(2))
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
        call("play", ck, false, null); loop.idleFor(java.time.Duration.ofSeconds(2))
        org.junit.Assert.assertNull(field("standby"))
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // Marcar canales con los números del control (15-11: se cerraba): 0, uno en rango, uno mayor que el último, y el
    // que ya suena; la franja sale al cargar
    @Test fun canalesPorNumero() {
        val chans = (1..5).map { Api.Channel(it, "C$it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(chans[0])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chans)
        fun press(vararg keys: Int) {
            for (k in keys) {
                act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k))
                act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k))
                loop.idleFor(java.time.Duration.ofMillis(300))
            }
            loop.idleFor(java.time.Duration.ofSeconds(3))
        }
        fun playingId() = (LiveActivity::class.java.getDeclaredField("playing").apply { isAccessible = true }.get(act) as Api.Channel?)?.id
        press(android.view.KeyEvent.KEYCODE_3); org.junit.Assert.assertEquals(3, playingId())
        press(android.view.KeyEvent.KEYCODE_0); org.junit.Assert.assertEquals(1, playingId())
        press(android.view.KeyEvent.KEYCODE_9, android.view.KeyEvent.KEYCODE_9); org.junit.Assert.assertEquals(5, playingId())
        press(android.view.KeyEvent.KEYCODE_5); org.junit.Assert.assertEquals(5, playingId())
        // Con la guía abierta: el número enfoca el canal en la guía y no lo pone a sonar
        LiveActivity::class.java.declaredMethods.first { it.name == "show" && it.parameterCount == 0 }.apply { isAccessible = true }.invoke(act)
        LiveActivity::class.java.declaredMethods.first { it.name == "showGuide" && it.parameterCount == 1 }.apply { isAccessible = true }.invoke(act, true)
        loop.idleFor(java.time.Duration.ofSeconds(1))
        press(android.view.KeyEvent.KEYCODE_2)
        org.junit.Assert.assertEquals(5, playingId())
        org.junit.Assert.assertEquals(1, LiveActivity::class.java.getDeclaredField("selected").apply { isAccessible = true }.get(act))
        // y queda al centro de la lista (15-11: quedaba arriba un momento)
        loop.idleFor(java.time.Duration.ofMillis(500))
        val list = act.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list)
        val row = list.findViewHolderForAdapterPosition(1)?.itemView
        org.junit.Assert.assertNotNull("la fila elegida no está armada", row)
        val rowMid = row!!.top + row.height / 2; val listMid = list.height / 2
        val tope = !list.canScrollVertically(-1) || !list.canScrollVertically(1) // los extremos pueden no quedar al centro
        org.junit.Assert.assertTrue("no está al centro: fila $rowMid, lista $listMid (alto ${list.height})", kotlin.math.abs(rowMid - listMid) <= 4 || tope)
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // Guía: al bajar con la flecha, el canal enfocado ya está al centro en el mismo instante (15-11: se veía abajo y luego
    // se centraba)
    // Zapping a pantalla completa con las flechas, como en la guía (1.9.171): abajo = siguiente, arriba = anterior
    @Test fun zappingConFlechas() {
        val chans = (1..5).map { Api.Channel(it, "C$it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(chans[0])).commit()
        SinRed.aplicar()
        val act = Robolectric.buildActivity(LiveActivity::class.java).setup().get(); val loop = shadowOf(Looper.getMainLooper())
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chans)
        loop.idleFor(java.time.Duration.ofMillis(300))
        val playing = LiveActivity::class.java.getDeclaredField("playing").apply { isAccessible = true }
        fun tecla(k: Int) {
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k))
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k))
            loop.idleFor(java.time.Duration.ofMillis(300))
        }
        fun ahora() = (playing.get(act) as Api.Channel).id
        org.junit.Assert.assertEquals(1, ahora())
        tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        org.junit.Assert.assertEquals("abajo desde el 1 va al 2", 2, ahora())
        tecla(android.view.KeyEvent.KEYCODE_DPAD_UP)
        org.junit.Assert.assertEquals("arriba desde el 2 vuelve al 1", 1, ahora())
        tecla(android.view.KeyEvent.KEYCODE_DPAD_UP)
        org.junit.Assert.assertEquals("arriba desde el 1 da la vuelta al último", 5, ahora())
        tecla(android.view.KeyEvent.KEYCODE_CHANNEL_UP)
        org.junit.Assert.assertEquals("CH+ desde el último da la vuelta al 1", 1, ahora())
    }

    @Test fun guiaCentradaAlBajar() {
        val chans = (1..12).map { Api.Channel(it, "C$it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 3).putString("lastCh", Api.channelJson(chans[2])).commit()
        // Con el control (sin modo táctil): si no, las filas no pueden recibir el foco y las flechas no bajan
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chans)
        LiveActivity::class.java.declaredMethods.first { it.name == "show" && it.parameterCount == 0 }.apply { isAccessible = true }.invoke(act)
        LiveActivity::class.java.declaredMethods.first { it.name == "showGuide" && it.parameterCount == 1 }.apply { isAccessible = true }.invoke(act, true)
        loop.idleFor(java.time.Duration.ofSeconds(1))
        val list = act.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list)
        fun focusedOff(): String {
            val f = act.window.decorView.findFocus() ?: return "sin foco"
            val row = list.findContainingItemView(f) ?: return "foco fuera de la lista"
            val pos = list.getChildAdapterPosition(row)
            return "pos=$pos fila=${row.top + row.height / 2} lista=${list.height / 2}"
        }
        fun centered(): Boolean {
            val f = act.window.decorView.findFocus() ?: return false
            val row = list.findContainingItemView(f) ?: return false
            return kotlin.math.abs(row.top + row.height / 2 - list.height / 2) <= 4 || !list.canScrollVertically(-1) || !list.canScrollVertically(1)
        }
        org.junit.Assert.assertTrue("al abrir: ${focusedOff()}", centered())
        repeat(4) { i ->
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
            // sin esperar nada: lo que se dibujaría en el cuadro siguiente
            org.junit.Assert.assertTrue("bajada ${i + 1}, recién apretada: ${focusedOff()}", centered())
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
            loop.idleFor(java.time.Duration.ofMillis(400))
            org.junit.Assert.assertTrue("bajada ${i + 1}, después: ${focusedOff()}", centered())
            // y el foco de verdad bajó un canal (empieza en el 3, posición 2) y el recuadro de arriba lo muestra (1.9.169)
            org.junit.Assert.assertTrue("bajada ${i + 1}, posición: ${focusedOff()}", focusedOff().startsWith("pos=${3 + i} "))
            org.junit.Assert.assertEquals("bajada ${i + 1}, recuadro", "C${4 + i}", act.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroName).text.toString())
        }
        // Con el dedo (celular en modo TV): tocar el canal de abajo lo centra en el mismo instante en que se marca
        run {
            val sel = LiveActivity::class.java.getDeclaredField("selected").apply { isAccessible = true }
            val cur = sel.get(act) as Int
            val below = list.findViewHolderForAdapterPosition(cur + 1)!!.itemView
            below.performClick()
            val mid = below.top + below.height / 2
            org.junit.Assert.assertEquals(cur + 1, sel.get(act))
            org.junit.Assert.assertTrue("al tocar: fila $mid, lista ${list.height / 2}", kotlin.math.abs(mid - list.height / 2) <= 4 || !list.canScrollVertically(1))
            loop.idleFor(java.time.Duration.ofMillis(400))
        }
        c.pause().stop().destroy(); loop.idle()
    }

    // Fuera de la app más de 1 min: al volver, el canal se recarga (pantalla de carga) en vez de seguir lo de antes
    @Test fun recargaAlVolver() {
        // Un servidor que acepta y no contesta: el canal sigue «cargando» sin fallar (1.9.181: un enlace muerto ahora
        // avisa enseguida, y aquí se prueba solo el volver a la app)
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val keep = java.util.Collections.synchronizedList(mutableListOf<java.net.Socket>())
        Thread { try { while (true) keep.add(server.accept()) } catch (_: Exception) {} }.start()
        try { recargaAlVolver(server.localPort) } finally { server.close(); keep.forEach { try { it.close() } catch (_: Exception) {} } }
    }
    private fun recargaAlVolver(port: Int) {
        val a = Api.Channel(1, "A", "Nacionales", "http://127.0.0.1:$port/a.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 1).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(2))
        val card = act.findViewById<android.view.View>(dev.tvchile.app.R.id.loadCard)
        LiveActivity::class.java.declaredMethods.first { it.name == "hideLoadCard" && it.parameterCount == 1 }.apply { isAccessible = true }.invoke(act, false)
        loop.idleFor(java.time.Duration.ofSeconds(1))
        // fuera 20 s: sigue como estaba (sin pantalla de carga)
        c.pause().stop(); loop.idleFor(java.time.Duration.ofSeconds(20)); c.restart().resume()
        org.junit.Assert.assertNotEquals("con 20 s fuera no debe recargar", android.view.View.VISIBLE, card.visibility)
        // fuera 90 s: se recarga el canal (sale la pantalla de carga)
        c.pause().stop(); loop.idleFor(java.time.Duration.ofSeconds(90)); c.restart().resume()
        org.junit.Assert.assertEquals("con 90 s fuera debe recargar", android.view.View.VISIBLE, card.visibility)
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    @Test fun sinCanalGuardado() = open(null)
    @Test fun conCanalNormal() = open(Api.Channel(7, "Prueba", "Nacionales", "https://example.com/live.m3u8", null))
    @Test fun conCanalMega() = open(Api.Channel(8, "Mega 2", "Nacionales", "mega:631a1d95d3d77c082535e614", null))

    // Enlaces de respaldo (09-11): el principal no responde → pasa solo al respaldo; el respaldo que funcionó se recuerda
    @Test fun respaldoSiFallaElPrincipal() {
        val bk = org.json.JSONArray().put(org.json.JSONObject().put("url", "http://127.0.0.1:9/respaldo.m3u8"))
        val a = Api.Channel(7, "A", "Nacionales", "http://127.0.0.1:9/principal.m3u8", null, backups = bk)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 7).putString("lastCh", Api.channelJson(a)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get()
        val loop = shadowOf(Looper.getMainLooper())
        fun field(name: String): Any? = LiveActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(act)
        val until = System.currentTimeMillis() + 20_000
        while ((field("cur") as? Api.Channel)?.url?.endsWith("respaldo.m3u8") != true && System.currentTimeMillis() < until) {
            loop.idleFor(java.time.Duration.ofMillis(200)); Thread.sleep(50)
        }
        org.junit.Assert.assertEquals("no pasó al respaldo", "http://127.0.0.1:9/respaldo.m3u8", (field("cur") as Api.Channel).url)
        org.junit.Assert.assertEquals(1, field("alt"))
        // El canal guardado sigue siendo el de la lista (con su principal y respaldos), no el respaldo
        org.junit.Assert.assertEquals("http://127.0.0.1:9/principal.m3u8", Api.channelFrom(ctx.getSharedPreferences("live", Context.MODE_PRIVATE).getString("lastCh", null))!!.url)
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // Lo que funcionó se recuerda 3 h; el principal que vuelve a funcionar borra el recuerdo
    @Test fun recuerdaElRespaldo() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        val bk = org.json.JSONArray().put(org.json.JSONObject().put("url", "https://x/b.mpd").put("drm", org.json.JSONObject().put("type", "clearkey")))
            .put(org.json.JSONObject().put("url", "page:https://x/"))
        val a = Api.Channel(9, "A", "N", "https://x/a.m3u8", null, backups = bk)
        org.junit.Assert.assertEquals(3, a.variants().size)
        org.junit.Assert.assertEquals("clearkey", a.variants()[1].drm?.optString("type"))
        org.junit.Assert.assertEquals(0, LiveFallback.pick(ctx, a).first)
        LiveFallback.worked(ctx, a, 2, "page:https://x/")
        org.junit.Assert.assertEquals(2, LiveFallback.pick(ctx, a).first)
        org.junit.Assert.assertNull(LiveFallback.next(a, 2))
        LiveFallback.worked(ctx, a, 0, a.url)
        org.junit.Assert.assertEquals(0, LiveFallback.pick(ctx, a).first)
        // tvg-id propio del respaldo (otra señal): la variante lo usa; sin él, el del canal
        val b2 = org.json.JSONArray().put(org.json.JSONObject().put("url", "https://x/samsung.m3u8").put("tvgId", "grjngo-samsung"))
            .put(org.json.JSONObject().put("url", "https://x/otro.m3u8"))
        val g = Api.Channel(10, "Grjngo", "N", "https://x/plex.m3u8", null, tvgId = "grjngo", backups = b2)
        org.junit.Assert.assertEquals(listOf("grjngo", "grjngo-samsung", "grjngo"), g.variants().map { it.tvgId })
        LiveFallback.setActive(g, g.variants()[1], 1)
        org.junit.Assert.assertEquals("grjngo-samsung", LiveFallback.active[10]?.tvgId)
        LiveFallback.setActive(g, g, 0)
        org.junit.Assert.assertNull(LiveFallback.active[10])
        // Ida y vuelta por el JSON guardado en el equipo
        org.junit.Assert.assertEquals(3, Api.channelFrom(Api.channelJson(a))!!.variants().size)
    }

    // Canal simulado 24/7 (29-11, Heidi): al abrirlo pone el capítulo que va según el reloj, desde su segundo, con los
    // siguientes en lista (todos los equipos calculan lo mismo); la grilla sale de la web (/sim/<nombre>.json)
    @Test fun canalSimuladoSegunElReloj() {
        // Video de verdad muy chico (64x36, 70 s, hecho con ffmpeg: resources/sim/video.mp4) para que el reproductor ande
        val mp4 = javaClass.classLoader!!.getResourceAsStream("sim/video.mp4")!!.readBytes()
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${srv.localPort}"
        val json = """{"epoch":0,"items":[{"e":1,"t":"Uno","dur":60000,"url":"$base/1.mp4"},{"e":2,"t":"Dos","dur":60000,"url":"$base/2.mp4"},{"e":3,"t":"Tres","dur":60000,"url":"$base/3.mp4"},{"e":4,"t":"Cuatro","dur":60000,"url":"$base/4.mp4"}]}"""
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val video = req.contains(".mp4")
                    val b = if (video) mp4 else json.toByteArray()
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: ${if (video) "video/mp4" else "application/json"}\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b) } } }
            }
        }
        val ch = Api.Channel(21, "Heidi", "Canales 24/7", "sim:prueba", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        java.io.File(ctx.filesDir, "sim_prueba.json").delete()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 21).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        Api.webOverride = "http://127.0.0.1:${srv.localPort}/"
        SimChannel.nowOverride = { 60000L * 4 * 10 + 60000 + 25000 } // 10 vueltas + capítulo 2, segundo 25
        try {
            val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
            val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
            var p: androidx.media3.exoplayer.ExoPlayer? = null
            for (i in 0 until 50) {
                loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(50)
                val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: continue
                p = m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
                if (p.mediaItemCount == 3) break
            }
            org.junit.Assert.assertEquals(3, p!!.mediaItemCount)
            org.junit.Assert.assertEquals("$base/2.mp4", p.getMediaItemAt(0).localConfiguration?.uri.toString())
            org.junit.Assert.assertEquals("$base/4.mp4", p.getMediaItemAt(2).localConfiguration?.uri.toString())
            org.junit.Assert.assertTrue("no partió en el segundo 25: ${p.currentPosition}", p.currentPosition in 24_000L..32_000L)
            // Pausar y retroceder (1.9.300): Play/Pausa del control pausa y abre la barra; otra vez sigue
            fun key(k: Int) { act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)); act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); loop.idleFor(java.time.Duration.ofMillis(100)) }
            key(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            val ts = LiveActivity::class.java.getDeclaredField("ts").apply { isAccessible = true }.get(act) as LiveTimeshift
            org.junit.Assert.assertTrue("no abrió la barra", ts.shown)
            org.junit.Assert.assertFalse("no pausó", p.playWhenReady)
            key(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            org.junit.Assert.assertTrue("no siguió", p.playWhenReady)
            // −30 s desde el segundo ~25 del capítulo 2: queda en el capítulo 1, ~30 s atrás del vivo (el reloj de prueba está quieto)
            key(android.view.KeyEvent.KEYCODE_MEDIA_REWIND)
            var p2: androidx.media3.exoplayer.ExoPlayer = p
            for (i in 0 until 50) {
                loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(50)
                val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: continue
                p2 = m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
                if (p2.mediaItemCount == 3 && p2.getMediaItemAt(0).localConfiguration?.uri.toString().endsWith("/1.mp4")) break
            }
            org.junit.Assert.assertEquals("$base/1.mp4", p2.getMediaItemAt(0).localConfiguration?.uri.toString())
            // Capítulos anteriores: los 10 de antes + el que va (el 1 ahora; el último de la lista es el que suena)
            val cb = LiveActivity::class.java.getDeclaredField("tsCallbacks").apply { isAccessible = true }.get(act) as LiveTimeshift.Callbacks
            val past = cb.pasts()!!
            org.junit.Assert.assertEquals(1, past.last().item.e)
            org.junit.Assert.assertEquals(4, past[past.size - 2].item.e)
            assertFalse(act.isFinishing)
            c.pause().stop().destroy(); loop.idle()
        } finally { Api.webOverride = null; SimChannel.nowOverride = null; srv.close() }
    }

    // Un canal de verdad sin nada guardado para atrás: Play/Pausa no hace nada (no aparece la barra)
    @Test fun canalSinRetrocesoIgnoraPausa() {
        val ch = Api.Channel(22, "Normal", "Nacionales", "https://example.com/n.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 22).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofSeconds(1))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        loop.idleFor(java.time.Duration.ofMillis(200))
        val ts = LiveActivity::class.java.getDeclaredField("ts").apply { isAccessible = true }.get(act) as LiveTimeshift
        assertFalse(ts.shown)
        assertFalse(act.isFinishing)
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.306 (pedido del usuario: «a los segundos de entrar no permite retroceder ni pausar hasta que completa un mínimo
    // de guardado»): en un canal en vivo recién abierto (servidor que guarda solo 6 s), Pausa funciona al instante
    @Test fun pausaAlInstanteEnCualquierCanal() {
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
        val ch = Api.Channel(23, "Vivo", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 23).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        var p: androidx.media3.exoplayer.ExoPlayer? = null
        for (i in 0 until 40) {
            loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100)
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: continue
            p = m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
            if (p.isPlaying) break
        }
        org.junit.Assert.assertTrue("el canal no partió", p?.isPlaying == true)
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        loop.idleFor(java.time.Duration.ofMillis(200))
        val ts = LiveActivity::class.java.getDeclaredField("ts").apply { isAccessible = true }.get(act) as LiveTimeshift
        org.junit.Assert.assertTrue("no abrió la barra", ts.shown)
        org.junit.Assert.assertFalse("no pausó", p!!.playWhenReady)
        // 1.9.308 (el usuario: «al pausar o despausar… como que lo vuelve a abrir»): con la barra abierta, otra pausa
        // solo cambia el estado; los mismos botones siguen ahí y no se vuelve a animar la entrada
        val btns = LiveTimeshift::class.java.getDeclaredField("buttons").apply { isAccessible = true }.get(ts) as android.view.ViewGroup
        val panel = LiveTimeshift::class.java.getDeclaredField("panel").apply { isAccessible = true }.get(ts) as android.view.View
        loop.idleFor(java.time.Duration.ofMillis(400))
        val first = btns.getChildAt(0)
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        org.junit.Assert.assertTrue("no siguió", p.playWhenReady)
        org.junit.Assert.assertSame("volvió a armar la barra", first, btns.getChildAt(0))
        org.junit.Assert.assertEquals("volvió a animar la entrada", 1f, panel.alpha, 0.01f)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 11-12 (pedido del usuario: «quitarle todas las reconexiones, que solo reconecte cuando se va el internet y
    // vuelve»; antes, 1.9.306, un canal que dejaba de avanzar se volvía a abrir solo): el servidor deja de entregar los
    // trozos unos segundos y después vuelve. El canal NO se reabre (mismo reproductor, ningún arranque nuevo) y sigue solo
    @Test fun canalCortadoSigueSinReabrir() {
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        val hang = java.util.concurrent.atomic.AtomicBoolean(false)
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
                    } else { if (hang.get()) Thread.sleep(120_000); segs[Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()] }
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ch = Api.Channel(24, "Vivo", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 24).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): androidx.media3.exoplayer.ExoPlayer? {
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: return null
            return m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
        }
        val calls = LiveActivity::class.java.getDeclaredField("startCalls").apply { isAccessible = true }
        for (i in 0 until 40) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100); if (player()?.isPlaying == true) break }
        org.junit.Assert.assertTrue("el canal no partió", player()?.isPlaying == true)
        val p0 = player()
        val arranques = (calls.get(act) as Collection<*>).size
        hang.set(true) // los trozos dejan de llegar: se acaba lo cargado y se queda esperando
        for (i in 0 until 120) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100) }
        hang.set(false) // vuelven los trozos
        for (i in 0 until 300) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100); if (player()?.isPlaying == true) break }
        val err = act.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr)
        org.junit.Assert.assertNotEquals("lo marcó como caído", android.view.View.VISIBLE, err.visibility)
        org.junit.Assert.assertSame("armó otro reproductor", p0, player())
        org.junit.Assert.assertEquals("volvió a abrir el canal: ${calls.get(act)}", arranques, (calls.get(act) as Collection<*>).size)
        org.junit.Assert.assertTrue("no siguió solo", player()?.isPlaying == true)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 29-12 (reporte de TVN: 66 s pegado con 404 e internet bueno): si el servidor botó el trozo que toca, el canal sigue en
    // el vivo con el mismo reproductor en vez de insistir ~45 s con ese trozo
    @Test fun trozoBotadoSigueEnElVivo() {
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
        val ch = Api.Channel(26, "Botado", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 26).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): androidx.media3.exoplayer.ExoPlayer? {
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: return null
            return m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
        }
        fun step() { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100) }
        for (i in 0 until 60) { step(); if (player()?.isPlaying == true) break }
        org.junit.Assert.assertTrue("el canal no partió", player()?.isPlaying == true)
        val p0 = player()
        val calls = LiveActivity::class.java.getDeclaredField("startCalls").apply { isAccessible = true }
        val arranques = (calls.get(act) as Collection<*>).size
        val gone = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(404, "Not Found", null, emptyMap(),
            androidx.media3.datasource.DataSpec(android.net.Uri.parse("http://127.0.0.1:${srv.localPort}/s1.ts")), ByteArray(0))
        repeat(2) { n ->
            player()!!.createMessage { _, _ -> throw androidx.media3.exoplayer.ExoPlaybackException.createForSource(gone, androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) }.send()
            for (i in 0 until 50) { loop.idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(20); if (player()?.isPlaying != true) break }
            org.junit.Assert.assertFalse("la prueba no detuvo el canal", player()?.isPlaying == true)
            for (i in 0 until 80) { step(); if (player()?.isPlaying == true) break }
            org.junit.Assert.assertTrue("no siguió (${n + 1})", player()?.isPlaying == true)
            org.junit.Assert.assertSame("armó otro reproductor", p0, player())
            org.junit.Assert.assertEquals("reabrió el canal", arranques, (calls.get(act) as Collection<*>).size)
        }
        org.junit.Assert.assertNotEquals(android.view.View.VISIBLE, act.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr).visibility)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 29-12 (cierre de la app en la TV box, 3 veces): la lista llega cuando ya se salió de En vivo
    @Test fun listaQueLlegaConLaPantallaCerrada() {
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        c.pause().stop().destroy()
        val ch = Api.Channel(27, "Tarde", "Nacionales", "http://127.0.0.1:9/x.m3u8", "http://127.0.0.1:9/logo.png")
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, listOf(ch))
        LiveActivity::class.java.getDeclaredMethod("warmZap", Api.Channel::class.java).apply { isAccessible = true }.invoke(act, ch)
        LiveActivity::class.java.getDeclaredMethod("playOrAdopt", Api.Channel::class.java).apply { isAccessible = true }.invoke(act, ch)
        org.junit.Assert.assertNull(LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act))
        loop.idle()
    }

    // 14-12 (la TV box de Entel se cerró sin memoria tras 14 h viendo canales): hacer zapping muchas veces no deja
    // reproductores vivos de más (el que suena, el anterior estacionado, la reserva y el de repuesto: 4 como mucho)
    @Test fun zappingLargoNoAcumulaReproductores() {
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
        val chans = (1..4).map { Api.Channel(60 + it, "Z$it", "Nacionales", "http://127.0.0.1:${srv.localPort}/c$it/live.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 61).putString("lastCh", Api.channelJson(chans[0])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chans)
        fun esperar(ms: Long) { val until = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < until) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(40) } }
        esperar(2500)
        repeat(30) { i ->
            val k = if (i % 7 == 6) android.view.KeyEvent.KEYCODE_DPAD_UP else android.view.KeyEvent.KEYCODE_DPAD_DOWN
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k))
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k))
            esperar(1500)
        }
        repeat(3) { System.gc(); Thread.sleep(100) }
        val s = GatedLoadControl.summary()
        println("REPRODUCTORES $s")
        val n = s.substringBefore(' ').toInt()
        org.junit.Assert.assertTrue("quedan $s reproductores de En vivo", n <= 4)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 08-12 (el usuario: «marca canales temporalmente caídos, pero al cambiar y volver funcionan»): un trozo de video que
    // al partir responde 404 un par de veces (el servidor cercano todavía no lo tenía) no marca el canal como caído
    @Test fun trozoConError404PasajeroNoMarcaCaido() {
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        val fallas = java.util.concurrent.atomic.AtomicInteger(2)
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val h = (((System.currentTimeMillis() - t0) / 2000).toInt() + 3).coerceAtMost(29)
                    if (!req.contains(".m3u8") && fallas.getAndDecrement() > 0) {
                        s.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use
                    }
                    val body = if (req.contains(".m3u8")) {
                        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${h - 2}\n")
                        for (i in h - 2..h) sb.append("#EXTINF:2.000,\ns$i.ts\n")
                        sb.toString().toByteArray()
                    } else segs[Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()]
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ch = Api.Channel(26, "Pasajero", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 26).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): androidx.media3.exoplayer.ExoPlayer? {
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: return null
            return m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
        }
        val err = act.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr)
        for (i in 0 until 100) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100); if (player()?.isPlaying == true || err.visibility == android.view.View.VISIBLE) break }
        org.junit.Assert.assertNotEquals("lo marcó como caído", android.view.View.VISIBLE, err.visibility)
        org.junit.Assert.assertTrue("el canal no partió", player()?.isPlaying == true)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 08-12 (el usuario: «varios canales tardan mucho en iniciar, pero al cambiar a otro y volver reproducen al
    // instante»): el primer trozo queda colgado (como una conexión guardada que el módem cortó en silencio). El propio
    // reproductor deja ese pedido a los 5 s y lo repite (11-12: sin rearmar el canal, que ya no se reabre por su cuenta)
    @Test fun arranqueTrabadoSigueSinRearmar() {
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        val colgado = java.util.concurrent.atomic.AtomicBoolean(true)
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
                    } else {
                        if (colgado.getAndSet(false)) Thread.sleep(120_000) // el 1.er trozo nunca llega
                        segs[Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()]
                    }
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ch = Api.Channel(25, "Trabado", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 25).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): androidx.media3.exoplayer.ExoPlayer? {
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: return null
            return m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
        }
        var simulado = 0L
        for (i in 0 until 120) { loop.idleFor(java.time.Duration.ofMillis(100)); simulado += 100; Thread.sleep(100); if (player()?.isPlaying == true) break }
        // 1.9.398: el pedido trabado se deja a los 5 s (antes 20) y el reintento va por otra conexión
        org.junit.Assert.assertTrue("el canal no partió", player()?.isPlaying == true)
        org.junit.Assert.assertTrue("tardó $simulado ms", simulado <= 10_000)
        val calls = LiveActivity::class.java.getDeclaredField("startCalls").apply { isAccessible = true }.get(act) as Collection<*>
        org.junit.Assert.assertEquals("se rearmó el canal: $calls", 1, calls.size)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 1.9.403 (reportes de la 1.9.402, History Channel de GTD: el arranque «armado» 32 veces en 20 s y ni un byte de
    // video): pedir el MISMO canal mientras todavía carga no vuelve a preparar el reproductor (seguía de cero cada vez)
    @Test fun mismoEnlaceCargandoNoSeVuelveAPreparar() {
        val pedidosTrozo = java.util.concurrent.atomic.AtomicInteger()
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    if (!req.contains(".m3u8")) { pedidosTrozo.incrementAndGet(); Thread.sleep(120_000); return@use }
                    val body = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:2.000,\ns1.ts\n#EXTINF:2.000,\ns2.ts\n".toByteArray()
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ch = Api.Channel(27, "Cargando", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 27).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        for (i in 0 until 10) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(30) }
        val play = LiveActivity::class.java.getDeclaredMethod("play", Api.Channel::class.java, Boolean::class.javaPrimitiveType, Int::class.javaObjectType).apply { isAccessible = true }
        val playing = LiveActivity::class.java.getDeclaredField("playing").apply { isAccessible = true }
        val antes = pedidosTrozo.get()
        repeat(6) { play.invoke(act, playing.get(act), true, null); loop.idleFor(java.time.Duration.ofMillis(150)); Thread.sleep(40) }
        val calls = (LiveActivity::class.java.getDeclaredField("startCalls").apply { isAccessible = true }.get(act) as Collection<*>).joinToString(" | ")
        org.junit.Assert.assertTrue("no se frenó: $calls", calls.split("repetido").size - 1 >= 6)
        org.junit.Assert.assertTrue("volvió a pedir el trozo ${pedidosTrozo.get() - antes} veces", pedidosTrozo.get() - antes <= 1)
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 1.9.404 (CAUSA de El Gourmet y los demás de GTD: en la TV nunca partían, en el celular sí): el servidor manda la
    // lista a otra dirección (redirección) y los trozos van con dirección relativa. La TV armaba las direcciones de los
    // trozos con la dirección PEDIDA (no la final), pedía trozos que no existen y reabría el canal cada ~1 s sin fin
    @Test fun listaRedirigidaConTrozosRelativos() {
        val segs = (0 until 30).map { javaClass.classLoader!!.getResourceAsStream("rewind/s$it.ts")!!.readBytes() }
        val t0 = System.currentTimeMillis()
        val malos = java.util.concurrent.atomic.AtomicInteger()
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val out = s.getOutputStream()
                    val h = (((System.currentTimeMillis() - t0) / 2000).toInt() + 3).coerceAtMost(29)
                    when {
                        req.contains("/bpk-tv/canal/index.m3u8") && !req.contains("/edge/") -> {
                            out.write("HTTP/1.1 302 Found\r\nLocation: /edge/ses1/bpk-tv/canal/index.m3u8\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        req.contains("/edge/ses1/") && req.contains(".m3u8") -> {
                            val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${h - 2}\n")
                            for (i in h - 2..h) sb.append("#EXTINF:2.000,\ns$i.ts\n")
                            val body = sb.toString().toByteArray()
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                        }
                        req.contains("/edge/ses1/") -> {
                            val body = segs[Regex("/s(\\d+)\\.ts").find(req)!!.groupValues[1].toInt()]
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                        }
                        else -> { malos.incrementAndGet(); out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }
                    }
                } } }
            }
        }
        val ch = Api.Channel(28, "Redirigido", "Cable", "http://127.0.0.1:${srv.localPort}/bpk-tv/canal/index.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 28).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): androidx.media3.exoplayer.ExoPlayer? {
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: return null
            return m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
        }
        for (i in 0 until 60) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100); if (player()?.isPlaying == true) break }
        val calls = (LiveActivity::class.java.getDeclaredField("startCalls").apply { isAccessible = true }.get(act) as Collection<*>).joinToString(" | ")
        org.junit.Assert.assertTrue("el canal no partió (trozos pedidos mal: ${malos.get()}; $calls)", player()?.isPlaying == true)
        org.junit.Assert.assertEquals("pidió trozos con la dirección pedida en vez de la final", 0, malos.get())
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 11-12 (pedido del usuario: «quitarle todas las reconexiones»; antes, 08-12, un canal que no recibía video se
    // rescataba cada 4–9 s con un reproductor nuevo): el servidor entrega la lista y nunca un trozo. El canal no se rearma
    // mientras espera (mismo reproductor, un solo arranque) y a los 20 s como mucho sale el aviso de canal caído (sin respaldo)
    @Test fun arranqueSinVideoNoSeRearma() {
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    if (!req.contains(".m3u8")) { Thread.sleep(120_000); return@use } // ningún trozo llega nunca
                    val body = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:2.000,\ns1.ts\n#EXTINF:2.000,\ns2.ts\n".toByteArray()
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ch = Api.Channel(26, "Mudo", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 26).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): Any? {
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: return null
            return m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m)
        }
        for (i in 0 until 10) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
        val p0 = player()
        val err = act.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr)
        var simulado = 1000L
        while (err.visibility != android.view.View.VISIBLE && simulado < 25_000) {
            loop.idleFor(java.time.Duration.ofMillis(250)); simulado += 250; Thread.sleep(20)
            if (err.visibility != android.view.View.VISIBLE) org.junit.Assert.assertSame("armó otro reproductor a los $simulado ms", p0, player())
        }
        val calls = LiveActivity::class.java.getDeclaredField("startCalls").apply { isAccessible = true }.get(act) as Collection<*>
        org.junit.Assert.assertEquals("se rearmó el canal: $calls", 1, calls.size)
        org.junit.Assert.assertEquals("no salió el aviso", android.view.View.VISIBLE, err.visibility)
        org.junit.Assert.assertTrue("tardó $simulado ms", simulado <= 22_000) // la lista que no avanza la da por estancada antes
        c.pause().stop().destroy(); loop.idle(); srv.close()
    }

    // 1.9.309 (el usuario: «el canal se actualiza sin que se haya pegado, todo el tiempo»): un canal que anda bien, con la
    // ventana del servidor que avanza sola (sin guardar para retroceder, como pasa al llenarse lo guardado), no se reabre
    @Test fun canalQueAndaNoSeReabre() {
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
        val off = LiveRewind::class.java.getDeclaredField("off").apply { isAccessible = true }
        off.setBoolean(LiveRewind, true)
        try {
            val ch = Api.Channel(25, "Vivo", "Nacionales", "http://127.0.0.1:${srv.localPort}/live.m3u8", null)
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 25).putString("lastCh", Api.channelJson(ch)).commit()
            SinRed.aplicar()
            val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
            val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
            for (i in 0 until 260) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(100) }
            val calls = LiveActivity::class.java.getDeclaredField("startCalls").apply { isAccessible = true }.get(act) as Collection<*>
            org.junit.Assert.assertEquals("se reabrió sin estar pegado: $calls", 1, calls.size)
            c.pause().stop().destroy(); loop.idle()
        } finally { off.setBoolean(LiveRewind, false); srv.close() }
    }

    // 1.9.302: OK antes de que llegue la lista de canales no arma la fila de recientes vacía (salía el número «0»)
    @Test fun okAntesDeLaListaNoMuestraCero() {
        val ch = Api.Channel(31, "Mega", "Nacionales", "https://example.com/m.m3u8", null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 31).putString("lastCh", Api.channelJson(ch)).commit()
        SinRed.aplicar() // la lista nunca llega (sin red)
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(java.time.Duration.ofMillis(300))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER))
        act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveVideo).performClick()
        loop.idleFor(java.time.Duration.ofMillis(500))
        val overlay = LiveActivity::class.java.getDeclaredField("overlay").apply { isAccessible = true }.getBoolean(act)
        assertFalse("abrió la fila vacía", overlay)
        org.junit.Assert.assertNotEquals("0", act.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.zapNum).text.toString())
        c.pause().stop().destroy(); loop.idle()
    }

    // 1.9.302: con la lista guardada en el equipo (cualquier apertura después de la primera), OK abre los recientes al
    // instante con el número del canal, aunque la API no responda
    @Test fun okConListaGuardadaAlInstante() {
        val chs = (1..5).map { Api.Channel(40 + it, "Canal $it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        BinCache.writeLive(java.io.File(ctx.filesDir, "live_cache.bin"), chs, "x|y")
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 43).putString("lastCh", Api.channelJson(chs[2])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        for (i in 0 until 20) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idleFor(java.time.Duration.ofMillis(500))
        val overlay = LiveActivity::class.java.getDeclaredField("overlay").apply { isAccessible = true }.getBoolean(act)
        org.junit.Assert.assertTrue("no abrió los recientes", overlay)
        org.junit.Assert.assertEquals("3", act.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.zapNum).text.toString())
        org.junit.Assert.assertTrue(act.findViewById<android.widget.LinearLayout>(dev.tvchile.app.R.id.recents).childCount > 1)
        c.pause().stop().destroy(); loop.idle()
        // que la lista guardada no quede para las demás pruebas
        java.io.File(ctx.filesDir, "live_cache.bin").delete()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
    }

    // 04-12 (el usuario: «a veces al abrir la guía está vacía, se demora en cargar»): con la API colgada (TV box recién
    // abierto, red lenta), la guía se arma igual con la lista guardada en el equipo, sin esperar la respuesta
    @Test fun guiaConListaGuardadaSinEsperarLaApi() {
        val chs = (1..5).map { Api.Channel(40 + it, "Canal $it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        BinCache.writeLive(java.io.File(ctx.filesDir, "live_cache.bin"), chs, "x|y")
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 43).putString("lastCh", Api.channelJson(chs[2])).commit()
        // Una API que acepta la conexión y no contesta nunca
        val server = java.net.ServerSocket(0)
        val held = java.util.Collections.synchronizedList(ArrayList<java.net.Socket>())
        Thread { runCatching { while (true) held.add(server.accept()) } }.apply { isDaemon = true }.start()
        SinRed.aplicar()
        Api::class.java.getDeclaredField("base").apply { isAccessible = true }.set(Api, "http://127.0.0.1:${server.localPort}")
        try {
            val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
            val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
            for (i in 0 until 10) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
            LiveActivity::class.java.getDeclaredMethod("showGuide", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(act, true)
            loop.idleFor(java.time.Duration.ofMillis(300))
            val list = act.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list)
            org.junit.Assert.assertEquals("la guía no tiene los canales guardados", 5, list.adapter?.itemCount ?: 0)
            org.junit.Assert.assertTrue("la API respondió (la prueba no sirve)", held.isNotEmpty())
            c.pause().stop().destroy(); loop.idle()
        } finally {
            runCatching { server.close() }; held.forEach { runCatching { it.close() } }
            java.io.File(ctx.filesDir, "live_cache.bin").delete()
            for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        }
    }

    // 02-12 (el usuario: «en En vivo con el menú abierto, OK en "En vivo" no cierra el menú»): OK en la sección en la que
    // ya se está devuelve el foco a la guía (el canal marcado) y el menú se cierra
    @Test fun okEnEnVivoCierraElMenu() {
        val chs = (1..5).map { Api.Channel(40 + it, "Canal $it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        BinCache.writeLive(java.io.File(ctx.filesDir, "live_cache.bin"), chs, "x|y")
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 43).putString("lastCh", Api.channelJson(chs[2])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        for (i in 0 until 20) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
        LiveActivity::class.java.getDeclaredMethod("showGuide", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(act, true)
        loop.idleFor(java.time.Duration.ofMillis(500))
        val live = act.window.decorView.let { root ->
            val found = ArrayList<android.view.View>(); root.findViewsWithText(found, "En vivo", android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION); found.first()
        }
        // Como una persona: izquierda desde la guía (15-12: el foco solo entra al menú así)
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_LEFT))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_LEFT))
        loop.idleFor(java.time.Duration.ofMillis(300))
        if (!live.hasFocus()) { live.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(300)) }
        org.junit.Assert.assertTrue("el menú no tomó el foco", live.hasFocus())
        live.performClick(); loop.idleFor(java.time.Duration.ofMillis(500))
        val focused = act.window.decorView.findFocus()
        org.junit.Assert.assertFalse("el foco sigue en el menú", focused === live)
        val list = act.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list)
        org.junit.Assert.assertTrue("el foco no volvió a la guía", focused != null && list.findContainingItemView(focused) != null)
        c.pause().stop().destroy(); loop.idle()
        java.io.File(ctx.filesDir, "live_cache.bin").delete()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
    }

    // 04-12 (pedidos del usuario): 1) izquierda desde la guía entra al menú en «En vivo» (antes caía en Configuración);
    // 2) derecha en un canal de la guía no sube a las píldoras de grupos (tope); 3) si se va a otra sección con el foco
    // en el menú, al quedar tapada el menú se cierra al instante y el foco vuelve a la guía (al volver no se ve cerrarse)
    // 14-12 (el usuario: «en el Catálogo aprieto GUÍA, me lleva a la guía pero arriba/abajo recorren el menú lateral»)
    @Test fun guiaDesdeOtraSeccionQuedaEnLaGuia() {
        val chs = (1..5).map { Api.Channel(40 + it, "Canal $it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        BinCache.writeLive(java.io.File(ctx.filesDir, "live_cache.bin"), chs, "x|y")
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 43).putString("lastCh", Api.channelJson(chs[2])).commit()
        SinRed.aplicar()
        TvSidebar.openGuide = true
        val act = Robolectric.buildActivity(LiveActivity::class.java).setup().get(); val loop = shadowOf(Looper.getMainLooper())
        for (i in 0 until 20) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
        val list = act.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list)
        fun inGuide() = act.window.decorView.findFocus()?.let { list.findContainingItemView(it) } != null
        org.junit.Assert.assertTrue("la guía no tiene el foco: " + act.window.decorView.findFocus()?.let { f -> "$f «${(f as? android.widget.TextView)?.text}» en ${(f.parent as? android.view.View)?.let { p -> act.resources.getResourceEntryName(p.id.takeIf { it > 0 } ?: android.R.id.content) }} guía=${act.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility} lista=${list.adapter?.itemCount} hijos=${list.childCount} alto=${list.height} sel=${LiveActivity::class.java.getDeclaredField("selected").apply { isAccessible = true }.get(act)}" }, inGuide())
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        loop.idleFor(java.time.Duration.ofMillis(300))
        org.junit.Assert.assertTrue("abajo no siguió en la guía: " + act.window.decorView.findFocus(), inGuide())
        // 15-12: si el foco cae solo en el menú (sin apretar izquierda), vuelve a la guía
        val row = act.window.decorView.let { root -> val found = ArrayList<android.view.View>(); root.findViewsWithText(found, "Catálogo", android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION); found.first() }
        row.requestFocus()
        loop.idleFor(java.time.Duration.ofMillis(300))
        org.junit.Assert.assertTrue("el foco se quedó en el menú: " + act.window.decorView.findFocus(), inGuide())
        // 15-12, 2.ª vez («enfoca la navbar y rápido la guía»): con el foco fuera de la lista (el video, el menú), arriba y
        // abajo van directo al canal marcado SIN pasar ni un instante por el menú
        val content = act.findViewById<android.view.ViewGroup>(android.R.id.content)
        val bar = (0 until content.childCount).map { content.getChildAt(it) }.last { it.tag == FocusWall.TAG }
        var touched = false
        act.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, n -> if (n != null && generateSequence(n.parent) { it.parent }.any { it === bar }) touched = true }
        for (k in listOf(android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN)) {
            act.findViewById<android.view.View>(dev.tvchile.app.R.id.liveVideo).apply { isFocusable = true; requestFocus() }
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k))
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k))
            loop.idleFor(java.time.Duration.ofMillis(300))
            org.junit.Assert.assertFalse("la flecha pasó por el menú", touched)
            org.junit.Assert.assertTrue("la flecha no llevó a la guía: " + act.window.decorView.findFocus() + " hijos=${list.childCount} guía=${act.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility}", inGuide())
        }
        // Sin dejar la lista guardada para las pruebas que siguen (sinCanalGuardado espera no tener canales)
        java.io.File(ctx.filesDir, "live_cache.bin").delete()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        TvSidebar.openGuide = false
    }

    @Test fun menuYTopesDeLaGuia() {
        val chs = (1..5).map { Api.Channel(40 + it, "Canal $it", if (it % 2 == 0) "Deportes" else "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        BinCache.writeLive(java.io.File(ctx.filesDir, "live_cache.bin"), chs, "x|y")
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 43).putString("lastCh", Api.channelJson(chs[2])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        for (i in 0 until 20) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
        LiveActivity::class.java.getDeclaredMethod("showGuide", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(act, true)
        loop.idleFor(java.time.Duration.ofMillis(500))
        val list = act.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list)
        fun press(k: Int) {
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k))
            act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k))
            loop.idleFor(java.time.Duration.ofMillis(300))
        }
        fun inGuide() = act.window.decorView.findFocus()?.let { list.findContainingItemView(it) } != null
        if (!inGuide()) { list.getChildAt(list.childCount / 2)?.requestFocus(); loop.idleFor(java.time.Duration.ofMillis(300)) }
        org.junit.Assert.assertTrue("la guía no tiene el foco", inGuide())
        // 2) derecha: tope (no se va a las píldoras de grupos)
        val antes = act.window.decorView.findFocus()
        press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        org.junit.Assert.assertTrue("derecha sacó el foco de la guía", inGuide())
        org.junit.Assert.assertSame("derecha movió el foco", antes, act.window.decorView.findFocus())
        // 1) izquierda: al menú, en «En vivo»
        press(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        val f = act.window.decorView.findFocus()
        org.junit.Assert.assertEquals("el menú no abrió en En vivo", "En vivo", f?.contentDescription)
        // 3) se tapa con otra sección: el menú queda cerrado y el foco en la guía
        c.pause().stop(); loop.idleFor(java.time.Duration.ofMillis(500))
        org.junit.Assert.assertTrue("el foco no volvió a la guía", inGuide())
        val bar = act.window.decorView.let { root -> val found = ArrayList<android.view.View>(); root.findViewsWithText(found, "En vivo", android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION); found.first().parent as android.view.View }
        org.junit.Assert.assertEquals("el menú quedó abierto", (72 * act.resources.displayMetrics.density).toInt(), bar.layoutParams.width)
        c.destroy(); loop.idle()
        java.io.File(ctx.filesDir, "live_cache.bin").delete()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
    }

    // 04-12 (el usuario: «al ir por el menú de otra sección a En vivo, primero abre el canal en pantalla completa y luego
    // carga la guía encima»): con la guía abierta, la capa del video se esconde al irse y vuelve después de que la guía se
    // dibujó; y si En vivo se rearma llegando desde el menú, abre con la guía
    @Test fun alVolverLaGuiaAntesQueElVideo() {
        val chs = (1..3).map { Api.Channel(60 + it, "Canal $it", "Nacionales", "https://example.com/$it.m3u8", null) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
        BinCache.writeLive(java.io.File(ctx.filesDir, "live_cache.bin"), chs, "x|y")
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("lastId", 61).putString("lastCh", Api.channelJson(chs[0])).commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        for (i in 0 until 10) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
        LiveActivity::class.java.getDeclaredMethod("showGuide", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(act, true)
        loop.idleFor(java.time.Duration.ofMillis(300))
        val guide = act.findViewById<android.view.View>(dev.tvchile.app.R.id.guide)
        val sv = act.findViewById<androidx.media3.ui.PlayerView>(dev.tvchile.app.R.id.liveVideo).videoSurfaceView!!
        c.pause().stop(); loop.idleFor(java.time.Duration.ofSeconds(90))
        org.junit.Assert.assertEquals("tapada, la capa del video debe quedar escondida", android.view.View.INVISIBLE, sv.visibility)
        c.restart().start()
        org.junit.Assert.assertEquals("la guía debe seguir abierta", android.view.View.VISIBLE, guide.visibility)
        org.junit.Assert.assertEquals("el video no debe salir antes que la guía", android.view.View.INVISIBLE, sv.visibility)
        c.resume(); loop.idleFor(java.time.Duration.ofMillis(200))
        org.junit.Assert.assertEquals("el video debe volver tras dibujarse la guía", android.view.View.VISIBLE, sv.visibility)
        c.pause().stop().destroy(); loop.idle()
        // Rearmada desde el menú: con la guía
        val c2 = Robolectric.buildActivity(LiveActivity::class.java, android.content.Intent().putExtra(TvSidebar.EXTRA_MENU, true)).setup()
        loop.idleFor(java.time.Duration.ofMillis(300))
        org.junit.Assert.assertEquals("desde el menú debe abrir con la guía", android.view.View.VISIBLE, c2.get().findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility)
        c2.pause().stop().destroy(); loop.idle()
        java.io.File(ctx.filesDir, "live_cache.bin").delete()
        for (n in listOf("liveMem", "liveMemDir")) Api::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Api, null)
    }

    // 17-12 (el usuario: «la app se pega harto al inicio… luego anda mejor»): ARRANQUE TRANQUILO. Lo pesado de fondo (imágenes
    // y logos de todos los canales, DNS, guía por internet, banner del Catálogo) no sale hasta que el canal anda un rato, y
    // después sale de a una, en orden de importancia y con espacio entre cada una. Antes salía todo junto a los 1,5 s
    @Test fun arranqueTranquiloDeAUna() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        SinRed.aplicar()
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        val cls = LiveActivity::class.java
        @Suppress("UNCHECKED_CAST")
        val queue = cls.getDeclaredField("heavyQueue").apply { isAccessible = true }.get(act) as Map<String, Any>
        // Que la lista (sin red) termine de pedir lo suyo
        val until = System.currentTimeMillis() + 8_000
        while ("banner" !in queue && System.currentTimeMillis() < until) { loop.idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(30) }
        org.junit.Assert.assertTrue("la lista pidió sus tareas de fondo", "banner" in queue)
        val after = cls.getDeclaredMethod("afterStart", String::class.java, Function0::class.java).apply { isAccessible = true }
        val ran = ArrayList<Pair<String, Long>>()
        fun job(k: String): () -> Unit = { ran.add(k to android.os.SystemClock.uptimeMillis()) }
        for (k in listOf("banner", "dns", "epg", "logos")) after.invoke(act, k, job(k))
        val slow = cls.getDeclaredMethod("getCalmSlow").apply { isAccessible = true }.invoke(act) as Boolean
        val calm = if (slow) 15_000L else 3_000L; val gap = if (slow) 3_000L else 800L
        // Se ve la primera imagen del canal
        cls.getDeclaredMethod("startedSoon").apply { isAccessible = true }.invoke(act)
        val t0 = android.os.SystemClock.uptimeMillis()
        loop.idleFor(java.time.Duration.ofMillis(calm - 300))
        org.junit.Assert.assertTrue("nada de fondo antes de que el canal ande un rato: $ran", ran.isEmpty())
        loop.idleFor(java.time.Duration.ofSeconds(60))
        org.junit.Assert.assertEquals("en orden de importancia", listOf("epg", "logos", "dns", "banner"), ran.map { it.first })
        org.junit.Assert.assertTrue("la primera, recién cuando el canal anduvo un rato", ran[0].second - t0 >= calm)
        ran.zipWithNext().forEach { (a, b) -> org.junit.Assert.assertTrue("de a una (${a.first} → ${b.first})", b.second - a.second >= gap) }
        // Ya salió todo: lo nuevo corre al instante
        after.invoke(act, "otra", job("otra"))
        org.junit.Assert.assertEquals("otra", ran.last().first)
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
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        fun player(): androidx.media3.exoplayer.ExoPlayer? {
            val m = LiveActivity::class.java.getDeclaredField("main").apply { isAccessible = true }.get(act) ?: return null
            return m.javaClass.getDeclaredField("p").apply { isAccessible = true }.get(m) as androidx.media3.exoplayer.ExoPlayer
        }
        val err = act.findViewById<android.view.View>(dev.tvchile.app.R.id.loadErr)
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

    // 27-12 (pedido del usuario): en la pantalla de carga el número del canal no lleva fondo negro; el fondo negro solo
    // aparece en digitBox al teclear números con el mando TV para cambiar de canal
    @Test fun numeroEnCargaSinFondoYAlTeclearConFondo() {
        val chs = listOf(Api.Channel(1, "Mega", "Nacionales", "https://example.com/1.m3u8", null))
        val c = Robolectric.buildActivity(LiveActivity::class.java).setup()
        val act = c.get(); val loop = shadowOf(Looper.getMainLooper())
        LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.set(act, chs)
        LiveActivity::class.java.getDeclaredMethod("showLoadCard", Api.Channel::class.java).apply { isAccessible = true }.invoke(act, chs[0])
        val loadNum = act.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.loadNum)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, loadNum.visibility)
        org.junit.Assert.assertEquals("1", loadNum.text.toString())
        org.junit.Assert.assertNull("el número en carga no debe tener fondo", loadNum.background)

        act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_1))
        val digitBox = LiveActivity::class.java.getDeclaredField("digitBox").apply { isAccessible = true }.get(act) as? android.widget.TextView
        org.junit.Assert.assertNotNull("no se creó digitBox al teclear", digitBox)
        org.junit.Assert.assertEquals(android.view.View.VISIBLE, digitBox!!.visibility)
        org.junit.Assert.assertEquals("1", digitBox.text.toString())
        org.junit.Assert.assertNotNull("digitBox debe conservar su fondo negro al teclear", digitBox.background)
        val bg = digitBox.background as android.graphics.drawable.GradientDrawable
        org.junit.Assert.assertEquals(0xB0000000.toInt(), bg.color!!.defaultColor)
        c.pause().stop().destroy(); loop.idle()
    }
}
