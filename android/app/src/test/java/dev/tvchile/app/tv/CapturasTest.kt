package dev.tvchile.app.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.test.core.app.ApplicationProvider
import dev.tvchile.app.MainActivity
import dev.tvchile.app.phone.PhoneDetailActivity
import dev.tvchile.app.phone.PhoneSearchActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

// Herramienta de diseño (no es una prueba): dibuja las pantallas del Catálogo de verdad (TV y celular) y las guarda
// como PNG, sin equipo. Solo corre si se le dice dónde dejarlas:
//   ./gradlew testReleaseUnitTest --tests '*CapturasTest*' -Pcapturas=/carpeta -ProboDir=/opt/robo
// No gasta la API: una API local de mentira (ApiDeMentira) responde con datos de ejemplo guardados en
// src/test/resources/capturas (el inicio y tres fichas). Las imágenes (pósters, fondos, logos) sí se bajan de sus servidores públicos.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CapturasTest {
    private var server: ApiDeMentira? = null
    private var actual: Activity? = null
    private val out by lazy { File(System.getProperty("capturas")!!).apply { mkdirs() } }
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun apiLocal() {
        assumeTrue(System.getProperty("capturas") != null)
        org.robolectric.shadows.ShadowLog.stream = System.out
        server = ApiDeMentira(false).also { it.start() }
        // El inicio ya bajado, como cuando se entra a una ficha desde el Catálogo
        kotlinx.coroutines.runBlocking { runCatching { Api.home(20, ctx) } }
        // "Continuar viendo": una serie a medias y una película
        val cw = JSONArray()
            .put(JSONObject().put("id", "tt0903747").put("type", "series").put("title", "Breaking Bad").put("backdrop", CatalogUi.backdropOf("tt0903747")).put("pos", 1260.0).put("dur", 2820.0).put("season", 2).put("episode", 5))
            .put(JSONObject().put("id", "tt22084616").put("type", "movie").put("title", "Spider-Man: Un nuevo día").put("backdrop", CatalogUi.backdropOf("tt22084616")).put("pos", 3100.0).put("dur", 8700.0))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("continue", cw.toString()).commit()
    }

    @After fun cerrar() { server?.stop() }

    // Deja pasar el tiempo (la app pide, dibuja y baja imágenes en otros hilos)
    private fun esperar(seg: Int) {
        val loop = shadowOf(Looper.getMainLooper())
        val until = System.currentTimeMillis() + seg * 1000L
        while (System.currentTimeMillis() < until) {
            loop.idleFor(java.time.Duration.ofMillis(120)); Thread.sleep(60)
            // Glide espera el aviso "a punto de dibujar" para saber el tamaño de cada imagen; aquí hay que darlo a mano
            actual?.window?.decorView?.viewTreeObserver?.dispatchOnPreDraw()
        }
    }

    private fun guardar(a: Activity, name: String) {
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        // Dos veces: la primera echa a andar los fundidos de las imágenes; la segunda (medio segundo después) ya las trae
        repeat(2) {
            var done = false
            PixelCopy.request(a.window, bmp, { done = true }, Handler(Looper.getMainLooper()))
            val until = System.currentTimeMillis() + 10_000
            while (!done && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun <T : Activity> abrir(cls: Class<T>, intent: Intent? = null, seg: Int = 9, dedo: Boolean = !cls.name.contains(".tv."), antes: (T) -> Unit = {}): T {
        // Las pantallas de TV se manejan con el control (hay foco); las del celular, con el dedo (no lo hay)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(dedo)
        val c = if (intent != null) Robolectric.buildActivity(cls, intent) else Robolectric.buildActivity(cls)
        val a = c.setup().get()
        actual = a
        esperar(2); antes(a); esperar(seg)
        return a
    }

    private fun ficha(type: String, id: String) = Intent().putExtra("type", type).putExtra("id", id)

    // En vivo de la TV: la parte de arriba de la guía con un título y una descripción largos (1.9.151)
    // 1.9.211: pantalla de pausa estilo Netflix, en grande (pedido del usuario)
    private fun capturaPausa(name: String) {
        fun bmp(u: String) = java.net.URL(u).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        val frame = runCatching { bmp("https://episodes.metahub.space/tt0903747/1/2/w780.jpg") }.getOrNull()
        val lg = runCatching { bmp("https://images.metahub.space/logo/medium/tt0903747/img") }.getOrNull()
        val c = org.robolectric.Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get(); actual = a
        val root = android.widget.FrameLayout(a).also { a.setContentView(it) }
        root.addView(android.widget.ImageView(a).apply { setImageBitmap(frame); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }, -1, -1)
        esperar(1)
        dev.tvchile.app.PauseScreen.show(a, root, dev.tvchile.app.PauseScreen.Info(lg, "Breaking Bad", "T1:E2 El gato en la bolsa",
            dev.tvchile.app.PauseScreen.badges(2008, "+18", 48, 7.6),
            "Luego del fracaso de su primer negocio de drogas, Walt y Jesse deben deshacerse de dos cadáveres. Skyler sospecha que su marido no está involucrado en nada bueno.",
            17f / 48, "Quedan 31 min"))
        esperar(2)
        guardar(a, name)
    }

    // 1.9.231: fin de capítulo como Netflix (tarjeta del siguiente con el botón llenándose)
    private fun capturaFin(name: String) {
        fun bmp(u: String) = java.net.URL(u).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        val frame = runCatching { bmp("https://episodes.metahub.space/tt0903747/1/2/w780.jpg") }.getOrNull()
        val c = org.robolectric.Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get(); actual = a
        val root = android.widget.FrameLayout(a).also { a.setContentView(it) }
        root.addView(android.widget.ImageView(a).apply { setImageBitmap(frame); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }, -1, -1)
        esperar(1)
        val card = dev.tvchile.app.NextCard(a, root)
        card.show("https://episodes.metahub.space/tt0903747/1/3/w780.jpg", "E3 · …Y la bolsa está en el río")
        card.setFill(0.55f); card.focusPlay()
        esperar(3)
        guardar(a, name)
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFinDeCapitulo() = capturaFin("tv-fin-capitulo")
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celFinDeCapitulo() = capturaFin("cel-fin-capitulo")

    // 04-12: menú lateral abierto, a mitad del cierre (recorte + degradado que sigue el ancho que se ve) y cerrado
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvMenuLateral() {
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true))
        val content = a.findViewById<android.view.ViewGroup>(android.R.id.content)
        val bar = (0 until content.childCount).map { content.getChildAt(it) }.last { it.tag == FocusWall.TAG }
        val card = a.window.decorView.findFocus()
        (bar.getTag(dev.tvchile.app.R.id.sidebarActive) as android.view.View).requestFocus(); esperar(1)
        guardar(a, "tv-menu-abierto")
        // A mitad del cierre (fijo: guardar espera y la animación terminaría): recorte y degradado en el borde que se ve
        (bar as SideBar).visW = bar.width * 6 / 10; bar.invalidate()
        guardar(a, "tv-menu-cerrando")
        bar.visW = -1
        card?.requestFocus()
        esperar(1)
        guardar(a, "tv-menu-cerrado")
    }

    // 16-12: el menú lateral abierto y a mitad del cierre sobre la guía de En vivo (lo de atrás va como imagen guardada)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoMenu() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val a = abrir(LiveActivity::class.java, seg = 3)
        fun tecla(k: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); esperar(1) }
        tecla(android.view.KeyEvent.KEYCODE_MENU); esperar(2)
        tecla(android.view.KeyEvent.KEYCODE_DPAD_LEFT); esperar(1)
        guardar(a, "tv-envivo-menu-abierto")
        val content = a.findViewById<android.view.ViewGroup>(android.R.id.content)
        val bar = (0 until content.childCount).map { content.getChildAt(it) }.last { it.tag == FocusWall.TAG } as SideBar
        bar.visW = bar.width * 6 / 10; bar.invalidate()
        guardar(a, "tv-envivo-menu-cerrando")
    }

    // 1.9.231: letra «Muy grande» en la ficha, la guía de En vivo y el celular; «Mi lista» en el inicio
    private fun letra(i: Int) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putInt("textSize", i).commit()
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFichaLetraMuyGrande() { letra(2); try { guardar(abrir(DetailActivity::class.java, ficha("series", "tt0903747")), "tv-ficha-letra-muy-grande") } finally { letra(0) } }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoLetraMuyGrande() {
        letra(2)
        try {
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            val a = abrir(LiveActivity::class.java, seg = 3)
            a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MENU)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MENU))
            esperar(3)
            guardar(a, "tv-envivo-letra-muy-grande")
        } finally { letra(0) }
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celFichaLetraMuyGrande() { letra(2); try { guardar(abrir(PhoneDetailActivity::class.java, ficha("movie", "tt22084616")), "cel-ficha-letra-muy-grande") } finally { letra(0) } }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvInicioMiLista() {
        kotlinx.coroutines.runBlocking {
            Api.home(20, ctx).flatMap { it.items }.take(3).forEach { MyList.toggle(ctx, it) }
        }
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true))
        fun tecla(k: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); esperar(1) }
        tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        esperar(2)
        guardar(a, "tv-inicio-mi-lista")
        ctx.getSharedPreferences("mylist", Context.MODE_PRIVATE).edit().clear().commit()
    }

    // 05-12 (pedido del usuario, demo «E»): mientras carga, el logo tenue se llena de blanco de izquierda a derecha
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorCargando() {
        val hang = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")) // el video no llega nunca
        Thread { try { while (true) { val s = hang.accept(); Thread { try { s.getInputStream().read(ByteArray(4096)); Thread.sleep(60_000) } catch (_: Exception) {} }.start() } } catch (_: Exception) {} }.start()
        try {
            val req = JSONObject().put("directUrl", "http://127.0.0.1:${hang.localPort}/v.m3u8").put("title", "Breaking Bad")
                .put("backdrop", "https://images.metahub.space/background/medium/tt0903747/img").put("logo", "https://images.metahub.space/logo/medium/tt0903747/img")
            val intent = Intent(ctx, dev.tvchile.app.PlayerActivity::class.java).putExtra(dev.tvchile.app.PlayerActivity.EXTRA_REQUEST, req.toString())
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            val a = Robolectric.buildActivity(dev.tvchile.app.PlayerActivity::class.java, intent).setup().get(); actual = a
            esperar(4)
            dev.tvchile.app.PlayerActivity::class.java.getDeclaredMethod("setFill", Float::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, 0.64f)
            esperar(2)
            guardar(a, "tv-reproductor-cargando")
        } finally { hang.close() }
    }

    // 06-12 (pedido del usuario): controles nuevos. TV: diseño «A2» (logo con el capítulo, barra azul y botones redondos);
    // celular: como Netflix (título arriba, ±10 y pausa al medio, botones con nombre, bloquear y episodios)
    // 28-12: español e inglés que no vienen en el video (sin decir de dónde salen) y el aviso mientras se calzan
    private fun afuera(a: Activity) {
        val f = dev.tvchile.app.NetSubs::class.java.getDeclaredField("lists").apply { isAccessible = true }
        val c = listOf(dev.tvchile.app.NetSubs.Cand("http://127.0.0.1:9/a", "a"))
        @Suppress("UNCHECKED_CAST") (f.get(dev.tvchile.app.NetSubs) as MutableMap<String, Any>).let { it["series/tt0903747:1:1"] = mapOf("es" to c, "en" to c) }
        val k = dev.tvchile.app.PlayerActivity::class.java
        (k.getDeclaredField("req").apply { isAccessible = true }.get(a) as JSONObject).put("path", "/series/tt0903747")
        k.getDeclaredMethod("openPanel").apply { isAccessible = true }.invoke(a)
        esperar(1)
        val filas = a.findViewById<android.view.ViewGroup>(dev.tvchile.app.R.id.subsList).let { l -> (0 until l.childCount).map { ((l.getChildAt(it) as android.view.ViewGroup).getChildAt(1) as android.widget.TextView).text.toString() } }
        org.junit.Assert.assertEquals(listOf("Desactivados", "Español", "Inglés"), filas)
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorSubtitulosDeAfuera() = capturaControles("tv-reproductor-subtitulos-afuera", true) { afuera(it) }
    @Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun celReproductorSubtitulosDeAfuera() = capturaControles("cel-reproductor-subtitulos-afuera", false) { afuera(it) }

    private fun capturaControles(name: String, tv: Boolean, dosTemporadas: Boolean = false, paso: (Activity) -> Unit = {}) {
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("uiMode", if (tv) "tv" else "phone").commit()
        val hang = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")) // el video no llega nunca
        Thread { try { while (true) { val s = hang.accept(); Thread { try { s.getInputStream().read(ByteArray(4096)); Thread.sleep(60_000) } catch (_: Exception) {} }.start() } } catch (_: Exception) {} }.start()
        try {
            val eps = org.json.JSONArray()
            listOf("Piloto", "El gato está en la bolsa…", "…Y la bolsa está en el río", "Paciente con cáncer", "Materia gris").forEachIndexed { i, t ->
                eps.put(org.json.JSONArray().put(1).put(i + 1).put(t).put("Walter White, un profesor de química, toma un giro inesperado.").put("https://episodes.metahub.space/tt0903747/1/${i + 1}/w780.jpg"))
            }
            if (dosTemporadas) eps.put(org.json.JSONArray().put(2).put(1).put("Siete treinta y siete").put("").put(""))
            val req = JSONObject().put("directUrl", "http://127.0.0.1:${hang.localPort}/v.m3u8").put("title", "Breaking Bad · T1:E1 Piloto")
                .put("show", "Breaking Bad").put("season", 1).put("episode", 1).put("path", "series/tt0903747:1:1").put("episodes", eps)
                .put("backdrop", "https://images.metahub.space/background/medium/tt0903747/img").put("logo", "https://images.metahub.space/logo/medium/tt0903747/img")
            val intent = Intent(ctx, dev.tvchile.app.PlayerActivity::class.java).putExtra(dev.tvchile.app.PlayerActivity.EXTRA_REQUEST, req.toString())
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(!tv)
            val a = Robolectric.buildActivity(dev.tvchile.app.PlayerActivity::class.java, intent).setup().get(); actual = a
            esperar(4)
            val k = dev.tvchile.app.PlayerActivity::class.java
            fun field(n: String) = k.getDeclaredField(n).apply { isAccessible = true }
            // Como si el video ya estuviera andando: el fondo del título hace de imagen
            field("loaded").setBoolean(a, true)
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.loading).visibility = android.view.View.GONE
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.buffering).visibility = android.view.View.GONE
            a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.artBg).alpha = 1f
            k.getDeclaredMethod("setControls", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, true)
            // El reproductor no tiene video (no sabe la duración): se suelta para que no borre la barra de ejemplo
            (field("player").get(a) as? androidx.media3.common.Player)?.release(); field("player").set(a, null)
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.epsButton).visibility = android.view.View.VISIBLE
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.nextButton).visibility = android.view.View.VISIBLE
            val seek = a.findViewById<android.widget.SeekBar>(dev.tvchile.app.R.id.seek)
            seek.isEnabled = true; seek.max = 3480; seek.progress = 1306; seek.secondaryProgress = 1800
            a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.remaining).text = "36:14"
            a.findViewById<android.widget.TextView?>(dev.tvchile.app.R.id.elapsed)?.text = "21:46"
            esperar(3)
            paso(a)
            esperar(1)
            if (a.findViewById<android.view.View>(dev.tvchile.app.R.id.lockButton)?.let { field("locked").getBoolean(a) } == true)
                k.getDeclaredMethod("showLockOverlay").apply { isAccessible = true }.invoke(a)
            guardar(a, name)
        } finally { hang.close() }
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorControles() = capturaControles("tv-reproductor-controles", true)
    // Celular en modo TV (pantalla baja y ancha): los controles se achican en proporción
    @Config(sdk = [35], qualifiers = "w769dp-h346dp-land-xxhdpi")
    @Test fun celTvReproductorControles() = capturaControles("celtv-reproductor-controles", true)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorEpisodios() = capturaControles("tv-reproductor-episodios", true) {
        it.findViewById<android.view.View>(dev.tvchile.app.R.id.epsButton).performClick()
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorControles() = capturaControles("cel-reproductor-controles", false)
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorOmitirIntro() = capturaControles("cel-reproductor-omitir-intro", false) { omitirIntro(it) }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorOmitirIntro() = capturaControles("tv-reproductor-omitir-intro", true) { omitirIntro(it) }
    // «Omitir intro» a la vista con los controles abiertos (en el celular, a media altura junto a pausa)
    private fun omitirIntro(a: Activity) {
        val root = a.findViewById<android.view.ViewGroup>(dev.tvchile.app.R.id.root)
        val s = dev.tvchile.app.SkipIntro(a, root, dev.tvchile.app.SkipPrint.Tap(), "", "", "tt0903747", 1, 1) {}
        s.button.text = "Omitir intro"; s.button.visibility = android.view.View.VISIBLE
        esperar(1)
        s.controlsShown(true)
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorBloqueado() = capturaControles("cel-reproductor-bloqueado", false) {
        it.findViewById<android.view.View>(dev.tvchile.app.R.id.lockButton).performClick()
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorEpisodios() = capturaControles("cel-reproductor-episodios", false) {
        it.findViewById<android.view.View>(dev.tvchile.app.R.id.epsButton).performClick()
    }

    // 31-12: con más de una temporada, la flecha pegada a «Temporada 1»
    @Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun celReproductorEpisodiosTemporadas() = capturaControles("cel-reproductor-episodios-temporadas", false, dosTemporadas = true) {
        it.findViewById<android.view.View>(dev.tvchile.app.R.id.epsButton).performClick()
    }

    // Velocidad (27-12): número grande en el celular, tarjetas en la TV
    private fun velocidad(a: Activity) { a.findViewById<android.view.View>(dev.tvchile.app.R.id.speedButton).performClick() }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorVelocidad() = capturaControles("cel-reproductor-velocidad", false) { velocidad(it) }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorVelocidad() = capturaControles("tv-reproductor-velocidad", true) { velocidad(it) }

    // Capa al costado al adelantar/atrasar en el celular (15-12, como Netflix)
    private fun capa(a: Activity, fwd: Boolean, n: Int) {
        val k = dev.tvchile.app.PlayerActivity::class.java
        k.getDeclaredMethod("setControls", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, false)
        val m = k.getDeclaredMethod("sideLayer", Boolean::class.javaPrimitiveType, Long::class.javaPrimitiveType, Float::class.javaPrimitiveType, java.lang.Long::class.java).apply { isAccessible = true }
        repeat(n) { m.invoke(a, fwd, if (fwd) 10_000L else -10_000L, 500f, null) }
        // Para la foto: que no se esconda sola y la onda quede a mitad
        fun f(n: String) = k.getDeclaredField(n).apply { isAccessible = true }.get(a)
        (f("ui") as android.os.Handler).removeCallbacks(f("sideHide") as Runnable)
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorAdelantar() = capturaControles("cel-reproductor-adelantar", false) { capa(it, true, 2) }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorAdelantar() = capturaControles("tv-reproductor-adelantar", true) { capa(it, true, 3) }
    // 15-12: con los botones ±10 del celular no sale la franja: gira el ícono y al lado sale cuánto
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorBotonAdelantar() = capturaControles("cel-reproductor-boton-adelantar", false) { a ->
        val k = dev.tvchile.app.PlayerActivity::class.java
        val m = k.getDeclaredMethod("buttonSkip", android.view.View::class.java, Boolean::class.javaPrimitiveType, Long::class.javaPrimitiveType).apply { isAccessible = true }
        val b = a.findViewById<android.view.View>(dev.tvchile.app.R.id.forward)
        repeat(2) { m.invoke(a, b, true, 10_000L) }
        fun f(n: String) = k.getDeclaredField(n).apply { isAccessible = true }.get(a)
        (f("ui") as android.os.Handler).removeCallbacks(f("btnHide") as Runnable)
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-land-xxhdpi")
    @Test fun celReproductorAtrasar() = capturaControles("cel-reproductor-atrasar", false) { capa(it, false, 1) }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorPausa() = capturaPausa("tv-reproductor-pausa")

    // El caso de la foto del usuario (celular en modo TV, 2000x900): nombre y resumen largos
    @Config(sdk = [35], qualifiers = "w762dp-h343dp-land-xxhdpi")
    @Test fun celTvReproductorPausaLargo() {
        fun bmp(u: String) = java.net.URL(u).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        val frame = runCatching { bmp("https://images.metahub.space/background/medium/tt9471404/img") }.getOrNull()
        val lg = runCatching { bmp("https://images.metahub.space/logo/medium/tt9471404/img") }.getOrNull()
        val c = org.robolectric.Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get(); actual = a
        val root = android.widget.FrameLayout(a).also { a.setContentView(it) }
        root.addView(android.widget.ImageView(a).apply { setImageBitmap(frame); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }, -1, -1)
        esperar(1)
        dev.tvchile.app.PauseScreen.show(a, root, dev.tvchile.app.PauseScreen.Info(lg, "The Chosen", "T1:E1 Te he llamado por tu nombre",
            dev.tvchile.app.PauseScreen.badges(2017, "+13", 54, 9.0),
            "Dos hermanos luchan con sus deudas fiscales con Roma mientras una mujer atormentada por demonios busca liberarse. Nicodemo investiga.",
            0.02f, "Quedan 53 min"))
        esperar(2)
        guardar(a, "celtv-reproductor-pausa-largo")
    }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celReproductorPausa() = capturaPausa("cel-reproductor-pausa")

    // 21-12 (foto del usuario): «El mago de Oz» no mostraba la descripción (una sola frase de 227 letras). Celular
    // acostado (2000x900) y TV, con el diseño «A» elegido
    private fun capturaPausaOz(name: String) {
        fun bmp(u: String) = java.net.URL(u).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        val frame = runCatching { bmp("https://image.tmdb.org/t/p/w1280/wJcVHjcW3lv8bCHKuL4G48XXhrD.jpg") }.getOrNull()
        val lg = runCatching { bmp("https://image.tmdb.org/t/p/w500/48DB3bkp5NCcaDj8Ra6GTb9Oxcy.png") }.getOrNull()
        val c = org.robolectric.Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get(); actual = a
        val root = android.widget.FrameLayout(a).also { a.setContentView(it) }
        root.addView(android.widget.ImageView(a).apply { setImageBitmap(frame); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }, -1, -1)
        esperar(1)
        dev.tvchile.app.PauseScreen.show(a, root, dev.tvchile.app.PauseScreen.Info(lg, "El mago de Oz", null,
            dev.tvchile.app.PauseScreen.badges(1939, "TE", 101, 8.1),
            "Dorothy Gale es arrastrada de una granja en Kansas a una tierra mágica de Oz en un tornado y se embarca en una búsqueda con sus nuevos amigos para ver al Mago que puede ayudarla a volver a casa en Kansas y ayudar a sus amigos también.",
            5f / 101, "Quedan 1 h 36 min"))
        esperar(2)
        guardar(a, name)
    }
    @Config(sdk = [35], qualifiers = "w762dp-h343dp-land-xxhdpi")
    @Test fun celReproductorPausaOz() = capturaPausaOz("cel-reproductor-pausa-oz")
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvReproductorPausaOz() = capturaPausaOz("tv-reproductor-pausa-oz")
    // Lo más alto que puede quedar (capítulo, letra «Muy grande», celular acostado): el bloque se achica y entra entero
    @Config(sdk = [35], qualifiers = "w762dp-h343dp-land-xxhdpi")
    @Test fun celReproductorPausaLetraMuyGrande() { org.robolectric.RuntimeEnvironment.setFontScale(1.25f); capturaPausa("cel-reproductor-pausa-letra-muy-grande") }

    // 1.9.211: pantalla de error del reproductor (demo «Error A» elegida por el usuario)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvErrorReproducir() = capturaError("tv-error-reproducir")
    // 30-12: demos del diseño de TV (el usuario: «haz mejor ese»)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvErrorDemos() { for (l in listOf("A", "B", "C", "D")) { dev.tvchile.app.ErrorScreen.tvLook = l; capturaError("tv-error-demo-$l") }; dev.tvchile.app.ErrorScreen.tvLook = "B" }

    // 1.9.279 (el usuario con foto: «el diseño es más grande que la pantalla»): celular en modo TV, pantalla baja y letra
    // muy grande: el bloque se achica entero y entra con aire arriba y abajo
    @Config(sdk = [35], qualifiers = "w762dp-h343dp-land-xxhdpi")
    @Test fun celTvErrorLetraMuyGrande() { org.robolectric.RuntimeEnvironment.setFontScale(1.25f); capturaError("celtv-error-letra-muy-grande") }

    // 1.9.341 (el usuario con foto: «se ve muy grande en pantallas chicas»): celular acostado de 2000x900
    @Config(sdk = [35], qualifiers = "w667dp-h300dp-land-xxhdpi")
    @Test fun celErrorReproducir() = capturaError("cel-error-reproducir")

    // 30-12: demos del diseño de celular (el usuario: «muestra varias demos»), acostado y parado
    @Config(sdk = [35], qualifiers = "w667dp-h300dp-land-xxhdpi")
    @Test fun celErrorDemos() { for (l in listOf("A", "B", "C", "D")) { dev.tvchile.app.ErrorScreen.phoneLook = l; capturaError("cel-error-demo-$l") }; dev.tvchile.app.ErrorScreen.phoneLook = "N" }
    @Config(sdk = [35], qualifiers = "w393dp-h852dp-port-xxhdpi")
    @Test fun celErrorDemosParado() { for (l in listOf("A", "B", "C", "D")) { dev.tvchile.app.ErrorScreen.phoneLook = l; capturaError("cel-error-demo-parado-$l") }; dev.tvchile.app.ErrorScreen.phoneLook = "N" }

    private fun capturaError(name: String) {
        fun bmp(u: String) = java.net.URL(u).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        val bg = runCatching { bmp("https://images.metahub.space/background/medium/tt15239678/img") }.getOrNull()
        val lg = runCatching { bmp("https://images.metahub.space/logo/medium/tt15239678/img") }.getOrNull()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val c = org.robolectric.Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get(); actual = a
        // 30-12: el celular tiene su propio diseño; las capturas «tv»/«celtv» van con la interfaz de TV
        a.getSharedPreferences("tv", android.content.Context.MODE_PRIVATE).edit().putString("uiMode", if (name.startsWith("cel-")) "phone" else "tv").commit()
        val root = android.widget.FrameLayout(a).also { a.setContentView(it) }
        esperar(1)
        dev.tvchile.app.ErrorScreen.show(a, root, dev.tvchile.app.ErrorScreen.Kind.GENERIC, bg, lg, {}, {})
        esperar(2)
        guardar(a, name)
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoArriba() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val a = abrir(LiveActivity::class.java, seg = 3)
        a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroLabel).text = "EN VIVO"
        a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroName).text = "Misterios en el museo : Hank Williams, los soldados y el hombre de la máscara"
        a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroDesc).text = "La muerte de una leyenda de la música country; instrumentos de cirugía vinculados a un misterio médico; el caso más viejo de gripa en la historia humana."
        a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroIni).text = ""
        a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.heroArt).setImageDrawable(android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF8899AA.toInt(), 0xFF223344.toInt())))
        esperar(1)
        guardar(a, "tv-envivo-arriba")
    }

    // En vivo de la TV con la guía abierta, tras bajar varios canales con el control (1.9.169: rendimiento de la guía)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoGuia() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val a = abrir(LiveActivity::class.java, seg = 3)
        fun tecla(k: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); esperar(1) }
        tecla(android.view.KeyEvent.KEYCODE_MENU)
        repeat(7) { tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
        esperar(2)
        guardar(a, "tv-envivo-guia")
    }

    // DEMO (no definido): la guía sin la fila de grupos de arriba
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoGuiaSinGrupos() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val a = abrir(LiveActivity::class.java, seg = 3)
        fun tecla(k: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); esperar(1) }
        tecla(android.view.KeyEvent.KEYCODE_MENU)
        (a.findViewById<android.view.View>(dev.tvchile.app.R.id.chips).parent as android.view.View).visibility = android.view.View.GONE
        repeat(7) { tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
        esperar(2)
        guardar(a, "tv-envivo-guia-sin-grupos")
    }

    // DEMO (no definido): sin grupos y con el recuadro de arriba un poco más grande (+15 % y +25 %)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoGuiaSinGruposHeroGrande() {
        for (k in listOf(1.15f, 1.25f)) {
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            val a = abrir(LiveActivity::class.java, seg = 3)
            fun tecla(c: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, c)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, c)); esperar(1) }
            tecla(android.view.KeyEvent.KEYCODE_MENU)
            (a.findViewById<android.view.View>(dev.tvchile.app.R.id.chips).parent as android.view.View).visibility = android.view.View.GONE
            val box = a.findViewById<android.view.View>(dev.tvchile.app.R.id.heroImgBox)
            val row = box.parent as android.view.View
            box.layoutParams = box.layoutParams.apply { width = (width * k).toInt() }
            row.layoutParams = row.layoutParams.apply { height = row.paddingTop + ((height - row.paddingTop) * k).toInt() }
            val name = a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroName)
            val desc = a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroDesc)
            val f = 1f + (k - 1f) / 2
            name.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, name.textSize * f)
            desc.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, desc.textSize * f)
            repeat(7) { tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
            esperar(2)
            guardar(a, "tv-envivo-guia-sin-grupos-hero-" + (k * 100).toInt())
        }
    }

    // DEMO (no definido): formas de integrar el reloj en la guía (sin grupos, recuadro de arriba +15 %)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoGuiaRelojIntegrado() {
        for (v in listOf("a", "b", "c", "d")) {
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            val a = abrir(LiveActivity::class.java, seg = 3)
            fun tecla(c: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, c)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, c)); esperar(1) }
            fun dp(x: Float) = x * a.resources.displayMetrics.density
            tecla(android.view.KeyEvent.KEYCODE_MENU)
            (a.findViewById<android.view.View>(dev.tvchile.app.R.id.chips).parent as android.view.View).visibility = android.view.View.GONE
            val k = 1.15f
            val box = a.findViewById<android.view.View>(dev.tvchile.app.R.id.heroImgBox)
            val row = box.parent as android.view.View
            box.layoutParams = box.layoutParams.apply { width = (width * k).toInt() }
            row.layoutParams = row.layoutParams.apply { height = row.paddingTop + ((height - row.paddingTop) * k).toInt() }
            val name = a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroName)
            val desc = a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.heroDesc)
            name.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, name.textSize * 1.075f)
            desc.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, desc.textSize * 1.075f)
            repeat(7) { tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
            esperar(1)
            val clock = a.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.liveClock)
            val time = clock.text.toString().replace("a. m.", "a. m.").trim()
            clock.visibility = android.view.View.GONE
            val root = clock.parent as android.widget.FrameLayout
            val label = a.findViewById<android.view.View>(dev.tvchile.app.R.id.heroLabel)
            val lp = IntArray(2); label.getLocationInWindow(lp)
            val ip = IntArray(2); box.getLocationInWindow(ip)
            val labelMid = lp[1] + label.height / 2f
            val endMargin = dp(16f).toInt()
            fun add(t: android.widget.TextView, top: Float) {
                t.includeFontPadding = false
                root.addView(t, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.END).apply { marginEnd = endMargin })
                t.measure(0, 0)
                t.translationY = top
            }
            val fecha = java.text.SimpleDateFormat("EEEE d 'de' MMMM", java.util.Locale("es", "CL")).format(java.util.Date()).replaceFirstChar { it.uppercase() }
            when (v) {
                // a: sin tarjeta, blanca, a la altura de «EN VIVO» y alineada con el borde derecho de la lista
                "a" -> { val t = android.widget.TextView(a).apply { text = time; setTextColor(android.graphics.Color.WHITE); textSize = 28f }
                    t.measure(0, 0); add(t, labelMid - t.measuredHeight / 2f) }
                // b: como la etiqueta: chica y gris claro, misma línea que «EN VIVO»
                "b" -> { val t = android.widget.TextView(a).apply { text = time.uppercase(); setTextColor(0xFFE6E6E6.toInt()); textSize = 18f; letterSpacing = 0.04f }
                    t.measure(0, 0); add(t, labelMid - t.measuredHeight / 2f) }
                // c: grande y fina, arriba alineada con la imagen
                "c" -> { val t = android.widget.TextView(a).apply { text = time; setTextColor(android.graphics.Color.WHITE); textSize = 40f
                        typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
                    add(t, ip[1].toFloat() - dp(2f)) }
                // d: hora fina + fecha debajo, a la derecha, alineada arriba con la imagen
                else -> { val t = android.widget.TextView(a).apply {
                        val sb = android.text.SpannableStringBuilder(time)
                        sb.setSpan(android.text.style.TypefaceSpan("sans-serif-light"), 0, sb.length, 0)
                        val st = sb.length; sb.append("\n").append(fecha)
                        sb.setSpan(android.text.style.AbsoluteSizeSpan(17, true), st, sb.length, 0)
                        sb.setSpan(android.text.style.ForegroundColorSpan(0xFFA8A8AE.toInt()), st, sb.length, 0)
                        text = sb; setTextColor(android.graphics.Color.WHITE); textSize = 36f; gravity = android.view.Gravity.END; setLineSpacing(dp(2f), 1f) }
                    add(t, ip[1].toFloat() - dp(2f)) }
            }
            esperar(1)
            guardar(a, "tv-envivo-guia-reloj-$v")
        }
    }

    // 1.9.184: el reloj en «Mediano» con cada sombra (para elegir)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoRelojSombras() {
        for ((i, n) in listOf("suave", "fuerte", "muy-fuerte", "con-fondo").withIndex()) {
            LiveClock.setSize(ctx, 2); LiveClock.setShadow(ctx, i)
            val a = abrir(LiveActivity::class.java, seg = 3)
            // Una imagen clara detrás de la hora (lo más difícil de leer), justo debajo del reloj
            val clock = a.findViewById<android.view.View>(dev.tvchile.app.R.id.liveClock)
            val parent = clock.parent as android.view.ViewGroup
            parent.addView(android.view.View(a).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF8FA6BF.toInt(), 0xFFF2F5F8.toInt())) },
                parent.indexOfChild(clock), android.view.ViewGroup.LayoutParams(-1, -1))
            esperar(1)
            clock.visibility = android.view.View.VISIBLE // con el canal cargando no se ve (1.9.531)
            guardar(a, "tv-reloj-$n")
        }
        LiveClock.setSize(ctx, 1); LiveClock.setShadow(ctx, 0)
    }

    // 1.9.355: los estilos del reloj (A, C, G, I, J, K de las demos y el clásico) y el aviso «Sin internet»,
    // sobre una imagen clara
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoRelojYSinInternet() {
        LiveClock.setSize(ctx, 1); LiveClock.setShadow(ctx, 0)
        var a: Activity? = null
        // Cada estilo (Configuración → Reloj → Estilo); el último que queda es el de fábrica
        for (n in listOf("celeste", "contorno", "blanca", "noche", "isla", "clasico", "cristal", "limpio").zip(listOf(2, 3, 4, 5, 6, 7, 1, 0))) {
            LiveClock.setStyle(ctx, n.second)
            val b = abrir(LiveActivity::class.java, seg = 3); a = b
            val shade = b.findViewById<android.view.View>(dev.tvchile.app.R.id.liveClock)
            val parent = shade.parent as android.view.ViewGroup
            parent.addView(android.view.View(b).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF8FA6BF.toInt(), 0xFFF2F5F8.toInt())) },
                parent.indexOfChild(shade), android.view.ViewGroup.LayoutParams(-1, -1))
            esperar(1)
            shade.visibility = android.view.View.VISIBLE // con el canal cargando no se ve (1.9.531)
            guardar(b, "tv-reloj-${n.first}")
        }
        val last = a!!
        try {
            NetWatch.testOnline = false
            OfflineBadge.recheck()
            esperar(6)
            org.junit.Assert.assertEquals(android.view.View.VISIBLE, last.findViewById<android.view.View>(dev.tvchile.app.R.id.offlineBadge)?.visibility)
            guardar(last, "tv-reloj-sin-internet")
        } finally { NetWatch.testOnline = null; OfflineBadge.recheck() }
    }

    // 1.9.183: monitor de recursos (modo prueba) en En vivo de la TV
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoMonitor() {
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putBoolean("testMode", true).putBoolean("monitor", true).commit()
        val a = abrir(LiveActivity::class.java, seg = 4)
        guardar(a, "tv-envivo-monitor")
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().remove("testMode").remove("monitor").commit()
    }

    // DEMO (no definido): guía de En vivo con Navidad cristiana (evangélica), sin texto y con decoración:
    // a: Belén de noche (estrella, pueblo, establo con la familia, magos en camello); b: guirnalda de pino con esferas
    // y el pesebre; c: todo junto + detalles dorados en la guía
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoGuiaNavidadCristiana() {
        for (v in listOf("a", "b", "c")) {
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            val a = abrir(LiveActivity::class.java, seg = 3)
            fun tecla(k: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); esperar(1) }
            tecla(android.view.KeyEvent.KEYCODE_MENU)
            repeat(7) { tecla(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
            esperar(2)
            val d = a.resources.displayMetrics.density
            val root = a.window.decorView as android.widget.FrameLayout
            if (v == "c") {
                val list = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list)
                for (i in 0 until list.childCount) {
                    val row = list.getChildAt(i)
                    val bg = row.findViewById<android.view.View>(dev.tvchile.app.R.id.chanCell).background as? android.graphics.drawable.GradientDrawable ?: continue
                    if (bg.color?.defaultColor != 0xFF222933.toInt()) continue
                    val warm = 0xFF2A2418.toInt()
                    bg.setColor(warm)
                    (row.findViewById<android.view.View>(dev.tvchile.app.R.id.nextCell).background as? android.graphics.drawable.GradientDrawable)?.setColor(warm)
                    row.findViewById<android.view.View>(dev.tvchile.app.R.id.nowCell).background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 14 * d; setColor(warm); setStroke((2 * d).toInt(), 0xE6E8C877.toInt()) }
                }
                fun walk(x: android.view.View) {
                    if (x is android.widget.TextView && (x.text == "AHORA" || x.text == "A CONTINUACIÓN")) x.setTextColor(0xFFE8C877.toInt())
                    if (x is android.view.ViewGroup) for (k in 0 until x.childCount) walk(x.getChildAt(k))
                }
                walk(root)
            }
            root.addView(NavidadCristiana(a, v), android.widget.FrameLayout.LayoutParams(-1, -1))
            esperar(1)
            guardar(a, "tv-envivo-guia-navidad-cristiana-$v")
        }
    }

    class NavidadCristiana(ctx: Context, private val v: String) : android.view.View(ctx) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private var d = 1f
        private val gold = 0xFFE8C877.toInt()
        private val sil = 0xFFB8954A.toInt()      // siluetas doradas
        private val dark = 0xFF3A2E16.toInt()     // cerros y casas

        private fun fill(col: Int) { p.shader = null; p.style = android.graphics.Paint.Style.FILL; p.color = col }
        private fun stroke(col: Int, w: Float) { p.shader = null; p.style = android.graphics.Paint.Style.STROKE; p.color = col; p.strokeWidth = w; p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND }

        private fun star(c: android.graphics.Canvas, x: Float, y: Float, r: Float, ray: Float) {
            p.style = android.graphics.Paint.Style.FILL
            p.shader = android.graphics.RadialGradient(x, y, r * 4.5f, intArrayOf(0x70F3D98A, 0x22F3D98A, 0x00F3D98A), floatArrayOf(0f, 0.4f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r * 4.5f, p)
            p.shader = android.graphics.LinearGradient(x, y, x, y + ray, 0xBBF3D98A.toInt(), 0x00F3D98A, android.graphics.Shader.TileMode.CLAMP)
            c.drawPath(android.graphics.Path().apply { moveTo(x - r * 0.12f, y); lineTo(x + r * 0.12f, y); lineTo(x, y + ray); close() }, p)
            val path = android.graphics.Path()
            for (k in 0 until 16) {
                val ang = Math.toRadians(k * 22.5 - 90)
                val rr = when { k % 4 == 0 -> r; k % 2 == 0 -> r * 0.5f; else -> r * 0.17f }
                val px = x + (Math.cos(ang) * rr).toFloat(); val py = y + (Math.sin(ang) * rr).toFloat()
                if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
            p.shader = android.graphics.RadialGradient(x, y, r, 0xFFFFFFFF.toInt(), 0xFFF3D98A.toInt(), android.graphics.Shader.TileMode.CLAMP)
            c.drawPath(path, p); p.shader = null
        }
        private fun twinkle(c: android.graphics.Canvas, x: Float, y: Float, r: Float, a: Int) {
            fill(android.graphics.Color.argb(a, 0xF3, 0xE2, 0xB0))
            val path = android.graphics.Path()
            for (k in 0 until 8) {
                val ang = Math.toRadians(k * 45.0 - 90); val rr = if (k % 2 == 0) r else r * 0.28f
                val px = x + (Math.cos(ang) * rr).toFloat(); val py = y + (Math.sin(ang) * rr).toFloat()
                if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close(); c.drawPath(path, p)
        }
        private fun camel(c: android.graphics.Canvas, x: Float, y: Float, s: Float) {
            val u = s * d
            stroke(sil, 2.2f * u)
            for (lx in floatArrayOf(-8f, -5f, 5f, 8f)) c.drawLine(x + lx * u, y - 12 * u, x + lx * u + (if (lx < 0) -1 else 1) * u, y, p)
            fill(sil)
            c.drawOval(x - 11 * u, y - 20 * u, x + 11 * u, y - 10 * u, p)
            c.drawOval(x - 6 * u, y - 26 * u, x + 5 * u, y - 15 * u, p)
            stroke(sil, 3.2f * u)
            c.drawPath(android.graphics.Path().apply { moveTo(x + 9 * u, y - 15 * u); quadTo(x + 16 * u, y - 18 * u, x + 15 * u, y - 27 * u) }, p)
            fill(sil); c.drawOval(x + 13 * u, y - 31 * u, x + 21 * u, y - 26 * u, p)
            // rey mago con su corona
            c.drawPath(android.graphics.Path().apply { moveTo(x - 5 * u, y - 23 * u); lineTo(x + 3 * u, y - 23 * u); lineTo(x - 1 * u, y - 36 * u); close() }, p)
            c.drawCircle(x - 1 * u, y - 38 * u, 2.6f * u, p)
            fill(gold)
            c.drawPath(android.graphics.Path().apply { moveTo(x - 3.4f * u, y - 40 * u); lineTo(x - 3 * u, y - 44 * u); lineTo(x - 1.8f * u, y - 41.5f * u); lineTo(x - 1 * u, y - 45 * u); lineTo(x - 0.2f * u, y - 41.5f * u); lineTo(x + 1 * u, y - 44 * u); lineTo(x + 1.4f * u, y - 40 * u); close() }, p)
        }
        private fun house(c: android.graphics.Canvas, x: Float, y: Float, wv: Float, hv: Float, dome: Boolean) {
            fill(dark); c.drawRect(x, y - hv, x + wv, y, p)
            if (dome) c.drawArc(x + wv * 0.15f, y - hv - wv * 0.35f, x + wv * 0.85f, y - hv + wv * 0.35f, 180f, 180f, true, p)
            fill(0xCCF0C860.toInt()); c.drawRect(x + wv * 0.35f, y - hv * 0.55f, x + wv * 0.55f, y - hv * 0.3f, p)
        }
        /** Establo con la familia: José de pie con su cayado, María arrodillada y el niño en el pesebre */
        private fun stable(c: android.graphics.Canvas, cx: Float, base: Float, s: Float) {
            val u = s * d
            stroke(gold, 2f * u)
            c.drawPath(android.graphics.Path().apply { moveTo(cx - 46 * u, base - 32 * u); lineTo(cx, base - 58 * u); lineTo(cx + 46 * u, base - 32 * u) }, p)
            c.drawLine(cx - 39 * u, base - 36 * u, cx - 39 * u, base, p); c.drawLine(cx + 39 * u, base - 36 * u, cx + 39 * u, base, p)
            // pesebre
            stroke(gold, 1.6f * u)
            c.drawLine(cx - 12 * u, base - 12 * u, cx + 12 * u, base - 12 * u, p)
            c.drawLine(cx - 9 * u, base - 12 * u, cx + 5 * u, base, p); c.drawLine(cx + 9 * u, base - 12 * u, cx - 5 * u, base, p)
            fill(0xFFF3E2B0.toInt()); c.drawOval(cx - 8 * u, base - 18 * u, cx + 5 * u, base - 12 * u, p); c.drawCircle(cx + 7 * u, base - 15.5f * u, 2.8f * u, p)
            // María (arrodillada, a la izquierda)
            fill(sil)
            c.drawPath(android.graphics.Path().apply { moveTo(cx - 32 * u, base); lineTo(cx - 17 * u, base); quadTo(cx - 19 * u, base - 14 * u, cx - 23 * u, base - 22 * u); quadTo(cx - 29 * u, base - 14 * u, cx - 32 * u, base); close() }, p)
            c.drawCircle(cx - 22 * u, base - 24 * u, 3.6f * u, p)
            // José (de pie, a la derecha) con cayado
            c.drawPath(android.graphics.Path().apply { moveTo(cx + 17 * u, base); lineTo(cx + 31 * u, base); lineTo(cx + 27 * u, base - 30 * u); lineTo(cx + 21 * u, base - 30 * u); close() }, p)
            c.drawCircle(cx + 24 * u, base - 33 * u, 3.8f * u, p)
            stroke(sil, 1.5f * u)
            c.drawLine(cx + 34 * u, base, cx + 34 * u, base - 40 * u, p)
            c.drawArc(cx + 30 * u, base - 44 * u, cx + 36 * u, base - 36 * u, 180f, 180f, false, p)
        }
        private fun garland(c: android.graphics.Canvas, w: Float) {
            val span = 150 * d; val top = 0f; val sag = 7 * d
            val path = android.graphics.Path(); path.moveTo(0f, top)
            var x = 0f
            while (x < w) { path.quadTo(x + span / 2, top + sag * 2, x + span, top); x += span }
            val pm = android.graphics.PathMeasure(path, false)
            val pos = FloatArray(2); val rnd = java.util.Random(3)
            var t = 0f
            while (t < pm.length) {
                pm.getPosTan(t, pos, null)
                if (pos[0] > w - 240 * d) break
                stroke(if (rnd.nextBoolean()) 0xFF1E5C34.toInt() else 0xFF2F7A47.toInt(), 1.4f * d)
                repeat(3) {
                    val ang = rnd.nextDouble() * Math.PI * 2; val len = (4 + rnd.nextFloat() * 5) * d
                    c.drawLine(pos[0], pos[1], pos[0] + (Math.cos(ang) * len).toFloat(), pos[1] + (Math.sin(ang) * len * 0.7).toFloat(), p)
                }
                t += 2.2f * d
            }
            // esferas doradas y rojas colgando, y un moño rojo en cada punto de amarre
            var i = 0; t = span / 4
            while (t < pm.length) {
                pm.getPosTan(t, pos, null)
                if (pos[0] > w - 250 * d) break
                val col = if (i % 2 == 0) 0xFFE0B34A.toInt() else 0xFFC0392B.toInt()
                val by = pos[1] + 9 * d
                stroke(0xFF8D7A4A.toInt(), 1f * d); c.drawLine(pos[0], pos[1], pos[0], by - 4.5f * d, p)
                p.style = android.graphics.Paint.Style.FILL
                p.shader = android.graphics.RadialGradient(pos[0] - 1.5f * d, by - 1.5f * d, 5 * d, 0xFFFFF4D6.toInt(), col, android.graphics.Shader.TileMode.CLAMP)
                c.drawCircle(pos[0], by, 4.5f * d, p); p.shader = null
                t += span / 2; i++
            }
            var k = 0f
            while (k < w - 250 * d) {
                fill(0xFFC0392B.toInt())
                c.drawPath(android.graphics.Path().apply { moveTo(k, top + 3 * d); lineTo(k - 6 * d, top); lineTo(k - 6 * d, top + 6 * d); close() }, p)
                c.drawPath(android.graphics.Path().apply { moveTo(k, top + 3 * d); lineTo(k + 6 * d, top); lineTo(k + 6 * d, top + 6 * d); close() }, p)
                c.drawLine(k, top + 3 * d, k - 3 * d, top + 10 * d, p.apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 1.6f * d })
                c.drawLine(k, top + 3 * d, k + 3 * d, top + 10 * d, p)
                k += span
            }
        }
        private fun bethlehem(c: android.graphics.Canvas, w: Float) {
            val g = 168 * d                       // suelo de la escena
            val x0 = w - 300 * d; val x1 = w - 10 * d
            // cielo: estrellas chicas
            val rnd = java.util.Random(5)
            repeat(16) { twinkle(c, x0 + rnd.nextFloat() * (x1 - x0 - 120 * d), 50 * d + rnd.nextFloat() * 60 * d, (1.6f + rnd.nextFloat() * 2.4f) * d, 90 + rnd.nextInt(120)) }
            // cerros
            fill(0xFF241C0E.toInt())
            c.drawPath(android.graphics.Path().apply { moveTo(x0, g); quadTo(x0 + 70 * d, g - 22 * d, x0 + 150 * d, g - 8 * d); quadTo(x0 + 220 * d, g - 20 * d, x1, g - 6 * d); lineTo(x1, g + 2 * d); lineTo(x0, g + 2 * d); close() }, p)
            // pueblo
            house(c, x0 + 108 * d, g - 10 * d, 14 * d, 14 * d, false)
            house(c, x0 + 124 * d, g - 10 * d, 16 * d, 20 * d, true)
            house(c, x0 + 142 * d, g - 10 * d, 12 * d, 12 * d, false)
            // magos en camello
            camel(c, x0 + 22 * d, g - 4 * d, 0.62f); camel(c, x0 + 50 * d, g - 8 * d, 0.62f); camel(c, x0 + 78 * d, g - 11 * d, 0.62f)
            // establo y estrella
            val sx = x1 - 62 * d
            stable(c, sx, g - 6 * d, 0.95f)
            star(c, sx, 62 * d, 13 * d, 34 * d)
        }
        override fun onDraw(c: android.graphics.Canvas) {
            d = resources.displayMetrics.density
            val w = width.toFloat()
            when (v) {
                "a" -> bethlehem(c, w)
                "b" -> {
                    garland(c, w)
                    val sx = w - 140 * d; val base = 168 * d
                    val rnd = java.util.Random(9)
                    repeat(12) { twinkle(c, w - 300 * d + rnd.nextFloat() * 280 * d, 55 * d + rnd.nextFloat() * 50 * d, (1.6f + rnd.nextFloat() * 2.2f) * d, 90 + rnd.nextInt(120)) }
                    stable(c, sx, base, 1.25f)
                    star(c, sx, 62 * d, 14 * d, 30 * d)
                }
                "c" -> { garland(c, w); bethlehem(c, w) }
            }
        }
    }

    // DEMO (no definido): pantalla de carga de En vivo con tema navideño (dibujado encima solo para la captura)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoCargaNavidad() {
        for (v in listOf("hoy", "a", "b", "c")) {
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            val a = abrir(LiveActivity::class.java, seg = 3)
            val d = a.resources.displayMetrics.density
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility = android.view.View.GONE
            val card = a.findViewById<android.widget.FrameLayout>(dev.tvchile.app.R.id.loadCard)
            card.animate().cancel(); card.alpha = 1f; card.visibility = android.view.View.VISIBLE
            for (id in intArrayOf(dev.tvchile.app.R.id.loadErr, dev.tvchile.app.R.id.loadName, dev.tvchile.app.R.id.loadLogoBack))
                a.findViewById<android.view.View>(id).visibility = android.view.View.GONE
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.loadPulse).visibility = android.view.View.VISIBLE
            System.getProperty("capturas")?.let { "$it/fondo.jpg" }?.let { f -> android.graphics.BitmapFactory.decodeFile(f)?.let { b ->
                val tiny = android.graphics.Bitmap.createScaledBitmap(b, 240, 135, true).copy(android.graphics.Bitmap.Config.ARGB_8888, true)
                val dark = LiveActivity::class.java.getDeclaredMethod("blurDark", android.graphics.Bitmap::class.java).apply { isAccessible = true }.invoke(a, tiny) as android.graphics.Bitmap
                a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.loadArt).setImageBitmap(dark) } }
            System.getProperty("capturas")?.let { "$it/logo.png" }?.let { f -> android.graphics.BitmapFactory.decodeFile(f)?.let { b ->
                a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.loadLogo).apply {
                    layoutParams = layoutParams.apply { height = (143 * d).toInt() }; visibility = android.view.View.VISIBLE; alpha = 0.85f; setImageBitmap(b) } } }
            if (v != "hoy") card.addView(NavidadCarga(a, v), 1, android.widget.FrameLayout.LayoutParams(-1, -1))
            if (v == "c") {
                val pulse = a.findViewById<android.view.View>(dev.tvchile.app.R.id.loadPulse)
                card.addView(android.widget.TextView(a).apply {
                    text = "Felices fiestas"; setTextColor(0xFFE8C877.toInt()); textSize = 22f; letterSpacing = 0.12f
                    gravity = android.view.Gravity.CENTER
                }, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER).apply { topMargin = (112 * d).toInt() })
                pulse.translationY = -10 * d
            }
            esperar(1)
            guardar(a, "tv-envivo-carga-navidad-$v")
        }
    }

    /** a: copos de nieve de verdad, cayendo lentos, con un brillo dorado en las esquinas de abajo.
     *  b: sin nieve; luces de árbol desenfocadas (rojo, dorado, verde) abajo, como a lo lejos.
     *  c: nieve fina + brillo cálido + «Felices fiestas» bajo el logo. */
    class NavidadCarga(ctx: Context, private val v: String) : android.view.View(ctx) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private fun glow(c: android.graphics.Canvas, x: Float, y: Float, r: Float, col: Int, a: Int) {
            p.style = android.graphics.Paint.Style.FILL
            p.shader = android.graphics.RadialGradient(x, y, r, intArrayOf((col and 0xFFFFFF) or (a shl 24), (col and 0xFFFFFF) or ((a / 3) shl 24), col and 0xFFFFFF),
                floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r, p); p.shader = null
        }
        private fun flake(c: android.graphics.Canvas, x: Float, y: Float, r: Float, a: Int) {
            p.shader = null; p.style = android.graphics.Paint.Style.STROKE; p.strokeCap = android.graphics.Paint.Cap.ROUND
            p.strokeWidth = maxOf(1f, r / 6); p.color = android.graphics.Color.argb(a, 255, 255, 255)
            for (k in 0 until 6) {
                val ang = Math.toRadians(k * 60.0 + 15)
                val ex = x + (Math.cos(ang) * r).toFloat(); val ey = y + (Math.sin(ang) * r).toFloat()
                c.drawLine(x, y, ex, ey, p)
                val mx = x + (Math.cos(ang) * r * 0.55).toFloat(); val my = y + (Math.sin(ang) * r * 0.55).toFloat()
                for (s in intArrayOf(-1, 1)) {
                    val b = ang + s * Math.PI / 4
                    c.drawLine(mx, my, mx + (Math.cos(b) * r * 0.3).toFloat(), my + (Math.sin(b) * r * 0.3).toFloat(), p)
                }
            }
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val d = resources.displayMetrics.density
            val w = width.toFloat(); val h = height.toFloat()
            val rnd = java.util.Random(11)
            val gold = 0xFFE8B64C.toInt(); val red = 0xFFD84343.toInt(); val green = 0xFF3FA866.toInt()
            if (v == "a" || v == "c") {
                glow(c, 0f, h, 420 * d, gold, if (v == "a") 70 else 60)
                glow(c, w, h, 420 * d, gold, if (v == "a") 70 else 60)
            }
            if (v == "a") {
                repeat(34) {
                    val x = rnd.nextFloat() * w; val y = rnd.nextFloat() * h
                    // lejos del logo del centro
                    if (Math.abs(x - w / 2) < 230 * d && Math.abs(y - h / 2) < 110 * d) return@repeat
                    val r = (4 + rnd.nextFloat() * 9) * d
                    flake(c, x, y, r, 70 + rnd.nextInt(90))
                }
            }
            if (v == "b") {
                val cols = intArrayOf(gold, red, gold, green, gold, red)
                repeat(26) { i ->
                    val x = rnd.nextFloat() * w
                    val y = h - (rnd.nextFloat().let { it * it }) * 210 * d
                    val r = (18 + rnd.nextFloat() * 42) * d
                    glow(c, x, y, r, cols[i % cols.size], 55 + rnd.nextInt(60))
                }
                repeat(10) { i ->
                    val x = rnd.nextFloat() * w; val y = rnd.nextFloat() * 120 * d
                    glow(c, x, y, (14 + rnd.nextFloat() * 24) * d, cols[(i + 2) % cols.size], 30 + rnd.nextInt(35))
                }
            }
            if (v == "c") {
                repeat(130) {
                    val x = rnd.nextFloat() * w; val y = rnd.nextFloat() * h
                    if (Math.abs(x - w / 2) < 230 * d && Math.abs(y - h / 2) < 130 * d) return@repeat
                    p.style = android.graphics.Paint.Style.FILL
                    p.color = android.graphics.Color.argb(50 + rnd.nextInt(110), 255, 255, 255)
                    c.drawCircle(x, y, (0.9f + rnd.nextFloat() * 2.2f) * d, p)
                }
            }
        }
    }

    // Pantalla de carga sin imagen del programa (27-12): gris (de fábrica) y degradado elegido en /tv
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoCargaSinImagen() {
        for ((n, bg) in listOf("gris" to null, "degradado" to "#2a2aa8,#0b1020")) {
            ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
            val a = abrir(LiveActivity::class.java, seg = 3)
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility = android.view.View.GONE
            val ch = Api.Channel(1, "Mega", "Nacionales", "https://example.com/1.m3u8", null, loadBg = bg)
            LiveActivity::class.java.getDeclaredField("epgWaitOver").apply { isAccessible = true }.setBoolean(a, true)
            LiveActivity::class.java.getDeclaredMethod("showLoadCard", Api.Channel::class.java).apply { isAccessible = true }.invoke(a, ch)
            System.getProperty("capturas")?.let { "$it/logo.png" }?.let { f -> android.graphics.BitmapFactory.decodeFile(f)?.let { b ->
                a.findViewById<android.view.View>(dev.tvchile.app.R.id.loadName).visibility = android.view.View.GONE
                a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.loadLogo).apply { visibility = android.view.View.VISIBLE; alpha = 0.8f
                    layoutParams = layoutParams.apply { height = (143 * a.resources.displayMetrics.density).toInt() }; setImageBitmap(b) } } }
            guardar(a, "tv-carga-$n")
        }
    }

    // En vivo de la TV con un canal caído (1.9.180, demo «A»): el logo tenue y el mensaje sobre el fondo de la carga
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoCaido() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val a = abrir(LiveActivity::class.java, seg = 3)
        val all = LiveActivity::class.java.getDeclaredField("all").apply { isAccessible = true }.get(a) as List<*>
        val ch = (all.firstOrNull() as? Api.Channel) ?: Api.Channel(1, "Mega", "Nacionales", "https://example.com/1.m3u8", null)
        LiveActivity::class.java.getDeclaredMethod("showDown", Api.Channel::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, ch, false)
        // Imágenes de ejemplo (en la app salen del equipo): fondo del programa y logo blanco
        System.getProperty("capturas")?.let { "$it/fondo.jpg" }?.let { f -> android.graphics.BitmapFactory.decodeFile(f)?.let { b ->
            val dark = LiveActivity::class.java.getDeclaredMethod("blurDark", android.graphics.Bitmap::class.java).apply { isAccessible = true }.invoke(a, b.copy(android.graphics.Bitmap.Config.ARGB_8888, true)) as android.graphics.Bitmap
            a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.loadArt).setImageBitmap(dark) } }
        System.getProperty("capturas")?.let { "$it/logo.png" }?.let { f -> android.graphics.BitmapFactory.decodeFile(f)?.let { b ->
            a.findViewById<android.view.View>(dev.tvchile.app.R.id.errName).visibility = android.view.View.GONE
            a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.errLogo).apply { visibility = android.view.View.VISIBLE; setImageBitmap(b) } } }
        esperar(1)
        guardar(a, "tv-envivo-caido")
    }

    // Pausar y retroceder (1.9.300): la barra de abajo en un canal simulado (Heidi), con la lista de capítulos anteriores,
    // y en un canal de verdad que guarda 12 min
    private fun barraTiempo(nombre: String, st: LiveTimeshift.State, pasados: Boolean = false) {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().commit()
        val a = abrir(LiveActivity::class.java, seg = 3)
        a.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).visibility = android.view.View.GONE
        a.findViewById<android.view.View>(dev.tvchile.app.R.id.loadCard).visibility = android.view.View.VISIBLE
        System.getProperty("capturas")?.let { "$it/fondo.jpg" }?.let { f -> android.graphics.BitmapFactory.decodeFile(f)?.let { b ->
            a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.loadArt).setImageBitmap(b) } }
        for (id in intArrayOf(dev.tvchile.app.R.id.loadPulse, dev.tvchile.app.R.id.loadErr, dev.tvchile.app.R.id.loadNum)) a.findViewById<android.view.View>(id).visibility = android.view.View.GONE
        val root = a.findViewById<android.view.View>(dev.tvchile.app.R.id.guide).parent as android.widget.FrameLayout
        val now = System.currentTimeMillis()
        val eps = listOf("Hola abuelita", "Una ligera esperanza", "Te lo prometo abuelita", "Clara se tiene en pie", "Clara ya puede andar")
        val ts = LiveTimeshift(a, root, a.findViewById(dev.tvchile.app.R.id.guide), object : LiveTimeshift.Callbacks {
            override fun state() = st
            override fun pauseToggle() {}
            override fun back() {}
            override fun fwd() {}
            override fun fromStart() {}
            override fun live() {}
            override fun pasts() = eps.mapIndexed { i, t -> SimChannel.Past(SimChannel.Item(1, 47 + i, t, 1_550_000, "x", null), now - (eps.size - i) * 1_550_000L + 600_000) }
            override fun pickPast(p: SimChannel.Past) {}
        })
        ts.open()
        if (pasados) LiveTimeshift::class.java.getDeclaredMethod("showPasts").apply { isAccessible = true }.invoke(ts)
        esperar(1)
        guardar(a, nombre)
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoRetrocederSimulado() = barraTiempo("tv-envivo-retroceder-heidi",
        LiveTimeshift.State("T1:E49 · Te lo prometo abuelita", true, 754_000, true, 641_000, 1_550_000, Long.MAX_VALUE, true))
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoRetrocederCapitulos() = barraTiempo("tv-envivo-retroceder-capitulos",
        LiveTimeshift.State("T1:E49 · Te lo prometo abuelita", false, 754_000, true, 641_000, 1_550_000, Long.MAX_VALUE, true), pasados = true)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvEnVivoRetrocederCanal() = barraTiempo("tv-envivo-retroceder-canal",
        LiveTimeshift.State("Meganoticias Prime", false, 200_000, false, 0, 0, 720_000, true))

    // ---------- TV 16:9 (1920x1080) ----------
    // 13-12 (pedido del usuario): manteniendo OK en «Continuar viendo», el panel para mover, reordenar, anclar o quitar
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvContinuarViendoMenu() {
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true))
        val rows = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.tvRows)
        val fila = (rows.findViewHolderForAdapterPosition(0) as TvRowsAdapter.VH).list
        fila.getChildAt(1).requestFocus(); esperar(1)
        fila.getChildAt(1).performLongClick(); esperar(1)
        guardar(a, "tv-continuar-viendo-menu")
    }
    // 13-12: «Reordenar» con el control (la tarjeta marcada, las demás tenues y el aviso abajo)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvContinuarViendoReordenar() {
        val cw = JSONArray()
        for ((id, t) in listOf("tt0903747" to "Breaking Bad", "tt22084616" to "Spider-Man: Un nuevo día", "tt0096697" to "Los Simpson"))
            cw.put(JSONObject().put("id", id).put("type", "movie").put("title", t).put("backdrop", CatalogUi.backdropOf(id)).put("pos", 600.0).put("dur", 3000.0))
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("continue", cw.toString()).commit()
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true))
        val rows = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.tvRows)
        val fila = (rows.findViewHolderForAdapterPosition(0) as TvRowsAdapter.VH).list
        fila.getChildAt(0).requestFocus(); esperar(1)
        CwReorder.start(a, fila, "tt0903747") {}
        esperar(1)
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)); esperar(1)
        guardar(a, "tv-continuar-viendo-reordenar")
    }

    @Config(sdk = [35], qualifiers = "w393dp-h852dp-port-xxhdpi")
    @Test fun celContinuarViendoMenu() {
        val a = abrir(dev.tvchile.app.MainActivity::class.java)
        val rows = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.rows)
        (rows.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).scrollToPositionWithOffset(1, 0); esperar(1)
        val fila = (0 until rows.childCount).map { rows.getChildAt(it) }
            .first { it.findViewById<android.widget.TextView>(dev.tvchile.app.R.id.rowTitle)?.text?.toString() == "Continuar viendo" }
            .findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.rowList)
        fila.getChildAt(0).performLongClick(); esperar(1)
        guardar(a, "cel-continuar-viendo-menu")
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvInicio() { guardar(abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)), "tv-inicio") }
    // 12-12 (el usuario: «el banner no se desplaza como tal»): el banner a mitad de pasar al siguiente (la tarjeta se va por
    // la izquierda apagándose y la siguiente entra creciendo) y ya en el siguiente
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvInicioBannerDeslizando() {
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), 6)
        val b = a.findViewById<android.view.View>(dev.tvchile.app.R.id.tvBanner)
        val l = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.tvBannerList)
        // Sin el paso solo de cada 8 s (si no, la captura mezcla los dos pasos)
        (TvActivity::class.java.getDeclaredField("banner").apply { isAccessible = true }.get(a) as TvBanner).active = false
        b.requestFocus()
        guardar(a, "tv-banner-antes")
        // La tira a mitad de camino (como en un cuadro del deslizamiento): lo mismo que hace el paso con el control
        val step = l.getChildAt(1).left - l.getChildAt(0).left
        l.scrollBy(step * 45 / 100, 0)
        a.window.decorView.viewTreeObserver.dispatchOnPreDraw()
        guardar(a, "tv-banner-mitad")
        // Y el paso entero con la tecla (termina en la siguiente)
        l.scrollBy(-step * 45 / 100, 0)
        b.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        esperar(2)
        guardar(a, "tv-banner-siguiente")
    }
    // 07-12: celular acostado en modo TV (2000x900): la portada se acomoda al alto que queda
    @Config(sdk = [35], qualifiers = "w889dp-h400dp-land-xxhdpi")
    @Test fun celTvInicio() { guardar(abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)), "celtv-inicio") }

    // 04-12 (rediseño de la navbar, pedido del usuario con imagen): el menú lateral abierto sobre el catálogo real.
    // La sección activa (Catálogo) en celeste; el foco en «Búsqueda» (una sección NO activa) en píldora blanca
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvNavbar() {
        fun find(v: android.view.View): android.widget.LinearLayout? {
            if (v is android.widget.LinearLayout && v.tag == FocusWall.TAG) return v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), 6) { act ->
            find(act.window.decorView)?.getChildAt(0)?.requestFocus() // «Búsqueda» (no activa): se abre el menú
        }
        esperar(2)
        guardar(a, "tv-navbar")
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    // 13-12 (el usuario: «Continuar viendo queda cortado abajo»): con el foco en la 1.ª fila el banner se va y se ve entera
    @Test fun tvInicioContinuarEnfocado() {
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), 6)
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        esperar(8)
        guardar(a, "tv-inicio-continuar")
    }

    @Test fun tvInicioSegundaFila() {
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), 6)
        // Baja a la tercera fila y avanza dos tarjetas (como con el control)
        val rows = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.tvRows)
        (rows.findViewHolderForAdapterPosition(1) as? TvRowsAdapter.VH)?.list?.getChildAt(0)?.requestFocus()
        esperar(2)
        (rows.findViewHolderForAdapterPosition(2) as? TvRowsAdapter.VH)?.list?.getChildAt(0)?.requestFocus()
        esperar(1)
        (rows.findViewHolderForAdapterPosition(2) as? TvRowsAdapter.VH)?.list?.getChildAt(1)?.requestFocus()
        esperar(1)
        (rows.findViewHolderForAdapterPosition(2) as? TvRowsAdapter.VH)?.list?.getChildAt(2)?.requestFocus()
        esperar(8)
        guardar(a, "tv-inicio-fila3")
    }

    // 08-12 (el usuario: «el catálogo hay que mejorar su aspecto a full»): demos de los diseños A y B, arriba y tras
    // bajar 2 filas con la flecha (y avanzar 2 tarjetas en la 1.ª)
    private fun demoCatalogo(look: String) {
        TvRowsAdapter.look = look
        try {
            val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), 6)
            fun key(k: Int) {
                if (!a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)) && k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                    a.window.decorView.findFocus()?.focusSearch(android.view.View.FOCUS_RIGHT)?.requestFocus(android.view.View.FOCUS_RIGHT) // Robolectric no mueve el foco solo
                a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); esperar(1)
            }
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            esperar(3)
            guardar(a, "demo-catalogo-$look-1")
            key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT); key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            esperar(6)
            guardar(a, "demo-catalogo-$look-2")
        } finally { TvRowsAdapter.look = "" }
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun demoCatalogoA() = demoCatalogo("A")
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun demoCatalogoB() = demoCatalogo("B")

    // 1.9.214: el esqueleto de carga de la ficha (la API de mentira no responde a esta ficha: queda cargando)
    @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xxhdpi")
    @Test fun tvAngostoFichaCargando() { guardar(abrir(DetailActivity::class.java, ficha("movie", "tt9999999"), seg = 4), "tvmovil-ficha-cargando") }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFichaPelicula() { guardar(abrir(DetailActivity::class.java, ficha("movie", "tt22084616")), "tv-ficha-pelicula") }

    // 14-12: profundidad al abrir la ficha (como Disney+): cuadros del movimiento, para mostrarlos
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFichaProfundidad() {
        val a = abrir(DetailActivity::class.java, ficha("movie", "tt22084616"))
        // En Robolectric las animaciones terminan de golpe: se pone a mano cada momento con las mismas medidas y curva
        val loop = shadowOf(Looper.getMainLooper())
        val back = a.findViewById<android.view.View>(dev.tvchile.app.R.id.backLayer)
        val page = a.findViewById<android.view.View>(dev.tvchile.app.R.id.page1)
        val ease = android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)
        // El fundido de la imagen (Glide) empieza al primer dibujo y sigue el reloj: se dibuja una vez y se deja pasar
        (a.findViewById<android.widget.ImageView>(dev.tvchile.app.R.id.backdrop).drawable as? android.graphics.drawable.TransitionDrawable)?.let {
            it.resetTransition(); it.startTransition(0)
        }
        guardar(a, "tv-ficha-profundidad-previa")
        val rise = 26 * a.resources.displayMetrics.density
        val v = a.window.decorView
        for (ms in (0L..2000L step 67L)) {
            back.animate().cancel(); page.animate().cancel()
            val kb = ease.getInterpolation((ms / 1800f).coerceIn(0f, 1f))
            back.scaleX = 1.08f - 0.08f * kb; back.scaleY = back.scaleX
            val kp = ease.getInterpolation(((ms - 120) / 700f).coerceIn(0f, 1f))
            page.alpha = kp; page.translationY = rise * (1 - kp)
            loop.idle()
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            var done = false
            PixelCopy.request(a.window, bmp, { done = true }, Handler(Looper.getMainLooper()))
            val until = System.currentTimeMillis() + 10_000
            while (!done && System.currentTimeMillis() < until) { loop.idle(); Thread.sleep(10) }
            File(out, "tv-ficha-profundidad-%04d.png".format(ms)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    // 01-01: demos de espacios de la ficha (pedido del usuario: «está como muy cerca todo»)
    @Test fun tvFichaDemos() {
        try {
            for (l in listOf("A", "B", "C", "D")) {
                DetailLook.look = l
                guardar(abrir(DetailActivity::class.java, ficha("series", "tt0903747")), "tv-ficha-demo-$l-serie")
                guardar(abrir(DetailActivity::class.java, ficha("movie", "tt22084616")), "tv-ficha-demo-$l-pelicula")
            }
        } finally { DetailLook.look = "" }
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFichaSerie() { guardar(abrir(DetailActivity::class.java, ficha("series", "tt0903747")), "tv-ficha-serie") }

    // Los episodios: abajo desde los botones (como con el control)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFichaSerieEpisodios() {
        val a = abrir(DetailActivity::class.java, ficha("series", "tt0903747"), 7)
        a.findViewById<android.view.ViewGroup>(dev.tvchile.app.R.id.actions).getChildAt(0).requestFocus()
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        esperar(1)
        // desde la 1.9.213: el 1.er abajo va a las pestañas y el 2.º abre los episodios
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        esperar(6)
        guardar(a, "tv-ficha-serie-episodios")
    }

    // 29-12: «PRÓXIMAMENTE» como Apple TV (la línea de arriba y la tarjeta al final), con lo guardado en binario
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFichaProximamente() {
        val a = abrir(DetailActivity::class.java, ficha("series", "tt13918446"), 7)
        guardar(a, "tv-ficha-proximamente")
        a.findViewById<android.view.ViewGroup>(dev.tvchile.app.R.id.actions).getChildAt(0).requestFocus()
        repeat(2) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN)); esperar(2) }
        val strip = a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.strip)
        strip.findViewHolderForAdapterPosition(strip.adapter!!.itemCount - 1)!!.itemView.apply { requestFocus(); performClick() } // no hace nada
        esperar(3); guardar(a, "tv-ficha-proximamente-episodios")
        val d = kotlinx.coroutines.runBlocking { Api.details("series", "tt13918446") }
        val f = File.createTempFile("ficha", ".bin"); BinCache.writeDetails(f, d, "x")
        org.junit.Assert.assertEquals(d.soon, BinCache.readDetails(f)!!.second.soon); org.junit.Assert.assertNotNull(d.soonNow())
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celFichaProximamente() {
        val a = abrir(PhoneDetailActivity::class.java, ficha("series", "tt13918446"))
        guardar(a, "cel-ficha-proximamente")
        a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list).scrollBy(0, (700 * a.resources.displayMetrics.density).toInt())
        esperar(4); guardar(a, "cel-ficha-proximamente-episodios")
    }

    @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xxhdpi")
    @Test fun tvAngostoFichaSerieEpisodios() {
        val a = abrir(DetailActivity::class.java, ficha("series", "tt0903747"), 7)
        a.findViewById<android.view.ViewGroup>(dev.tvchile.app.R.id.actions).getChildAt(0).requestFocus()
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        esperar(1)
        // desde la 1.9.213: el 1.er abajo va a las pestañas y el 2.º abre los episodios
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        esperar(6)
        guardar(a, "tvmovil-ficha-serie-episodios")
    }

    // 1.9.183: Configuración → Reloj
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvConfiguracionReloj() {
        val a = abrir(SettingsActivity::class.java, seg = 2)
        val cats = SettingsActivity::class.java.getDeclaredField("catList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        val opts = SettingsActivity::class.java.getDeclaredField("optList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        cats.getChildAt(4).requestFocus(); esperar(1)
        opts.getChildAt(1).requestFocus(); esperar(1)
        guardar(a, "tv-configuracion-reloj")
    }

    // 1.9.182: Configuración como sección (categorías a la izquierda, opciones a la derecha); se enfoca una opción
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    // 31-12: cuadros de aviso nuevos (celular «D», TV «H»). Se dibuja la pantalla y encima el cuadro donde va
    private fun guardarConDialogo(a: Activity, name: String, tv: Boolean) {
        esperar(1)
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        var done = false
        PixelCopy.request(a.window, bmp, { done = true }, Handler(Looper.getMainLooper()))
        val until = System.currentTimeMillis() + 10_000
        while (!done && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        val dv = d.window!!.decorView
        val cv = android.graphics.Canvas(bmp)
        cv.drawColor(android.graphics.Color.argb(if (tv) 140 else 153, 0, 0, 0))
        val w = d.window!!.attributes.width.let { if (it > 0) it else v.width }
        val h = if (tv) v.height else -2
        dv.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            if (h > 0) android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY) else android.view.View.MeasureSpec.makeMeasureSpec(v.height, android.view.View.MeasureSpec.AT_MOST))
        dv.layout(0, 0, dv.measuredWidth, dv.measuredHeight)
        cv.save()
        if (tv) cv.translate((v.width - dv.measuredWidth).toFloat(), 0f)
        else cv.translate((v.width - dv.measuredWidth) / 2f, (v.height - dv.measuredHeight) / 2f)
        dv.draw(cv); cv.restore()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvDialogoDispositivo() {
        val a = abrir(SettingsActivity::class.java, seg = 2)
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("uiMode", "tv").commit()
        dev.tvchile.app.Device.showPicker(a); guardarConDialogo(a, "tv-dialogo-dispositivo", true)
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvDialogoPregunta() {
        val a = abrir(SettingsActivity::class.java, seg = 2)
        dev.tvchile.app.NvDialog.build(a, "Actualizar la app").message("Hay una versión nueva de la app. Toca «Instalar» esta única vez: desde ahora la app se actualizará sola, sin preguntar.")
            .button("Más tarde").button("Instalar").show()
        guardarConDialogo(a, "tv-dialogo-pregunta", true)
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvDialogoBajando() {
        val a = abrir(SettingsActivity::class.java, seg = 2)
        dev.tvchile.app.NvDialog.build(a, "Actualizaciones").message("Versión nueva: 1.9.590.\nBajándola…").progress(45).button("Cerrar").show()
        guardarConDialogo(a, "tv-dialogo-bajando", true)
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celDialogoBajando() {
        val a = abrir(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, seg = 2)
        dev.tvchile.app.NvDialog.build(a, "Actualizaciones").message("Versión nueva: 1.9.590.\nBajándola…").progress(45).button("Cerrar").show()
        guardarConDialogo(a, "cel-dialogo-bajando", false)
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celDialogoDispositivo() {
        val a = abrir(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, seg = 2)
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("uiMode", "phone").commit()
        dev.tvchile.app.Device.showPicker(a); guardarConDialogo(a, "cel-dialogo-dispositivo", false)
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celDialogoMenu() {
        val a = abrir(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, seg = 2)
        dev.tvchile.app.NvDialog.build(a, "Imagen y reproductor").options(listOf("Imagen de películas y series: Estirada", "Al salir con Home: Cerrar el video"), -1) {}.button("Cerrar").show()
        guardarConDialogo(a, "cel-dialogo-menu", false)
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celDialogoPregunta() {
        val a = abrir(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, seg = 2)
        dev.tvchile.app.NvDialog.build(a, "¿Salir de «Casa»?").message("Este equipo deja de ver los perfiles de la familia. Para volver, alguien de la familia lo tiene que aprobar otra vez.")
            .button("Cancelar").button("Salir").show()
        guardarConDialogo(a, "cel-dialogo-pregunta", false)
    }

    @Test fun tvConfiguracion() {
        val a = abrir(SettingsActivity::class.java, seg = 2)
        val cats = SettingsActivity::class.java.getDeclaredField("catList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        val opts = SettingsActivity::class.java.getDeclaredField("optList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        cats.getChildAt(2).requestFocus(); esperar(1)
        opts.getChildAt(1).requestFocus(); esperar(1)
        guardar(a, "tv-configuracion")
    }

    // 1.9.247: el logo negro de «El club del pie izquierdo» sobre fondo oscuro, antes (arriba) y aclarado (abajo)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun logoOscuroAclarado() {
        val src = java.net.URL("https://image.tmdb.org/t/p/w500/khKm6Yh0rWKyVLZBqEU1uIPSNzJ.png").openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        val img = Bitmap.createBitmap(src.width + 80, src.height * 2 + 120, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(img)
        cv.drawColor(0xFF0B0C0E.toInt())
        cv.drawBitmap(src, 40f, 40f, null)
        cv.drawBitmap(LogoTone.whiten(src), 40f, src.height + 80f, null)
        File(out, "logo-oscuro-aclarado.png").outputStream().use { img.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvBusqueda() { SearchKit.clearRecent(ctx); SearchKit.remember(ctx, "breaking bad"); SearchKit.remember(ctx, "la casa de papel"); guardar(abrir(SearchActivity::class.java), "tv-busqueda") }
    // 1.9.242: escribiendo con el teclado propio (resultados y nombres para completar)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    // 11-12 (pedido del usuario con foto del buscador de Netflix): demo del buscador estilo Netflix, sin escribir y escribiendo.
    // Al inicio de ejemplo se le suma la fila del Top 10 (la API real la trae) para ver la etiqueta «TOP 10»
    private fun conTop10() {
        val f = Api::class.java.getDeclaredField("homeMem").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val rows = (f.get(Api) as? List<Api.Row>).orEmpty()
        val pool = rows.flatMap { it.items }.filter { it.poster != null }.distinctBy { it.id }
        val top = listOf(4, 0, 9, 2, 13, 6, 11, 1, 7, 3).mapNotNull { pool.getOrNull(it) }
        f.set(Api, listOf(Api.Row("Top 10 de la semana en Chile", top, "", "top10~hoy")) + rows)
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvBusquedaNetflix() {
        SearchActivity.netflix = true
        try { conTop10(); SearchKit.clearRecent(ctx); SearchKit.remember(ctx, "breaking bad"); SearchKit.remember(ctx, "la casa de papel"); guardar(abrir(SearchActivity::class.java), "tv-busqueda-netflix") }
        finally { SearchActivity.netflix = false }
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvBusquedaNetflixEscribiendo() {
        SearchActivity.netflix = true
        try { conTop10(); guardar(abrir(SearchActivity::class.java) { a -> a.findViewById<android.widget.EditText>(dev.tvchile.app.R.id.query).setText("the") }, "tv-busqueda-netflix-escribiendo") }
        finally { SearchActivity.netflix = false }
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvBusquedaEscribiendo() { guardar(abrir(SearchActivity::class.java) { a -> a.findViewById<android.widget.EditText>(dev.tvchile.app.R.id.query).setText("the") }, "tv-busqueda-escribiendo") }

    // ---------- Celular en modo TV (2400x1080: 540 dp de alto, lo más apretado) ----------
    @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xxhdpi")
    @Test fun tvAngostoInicio() { guardar(abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true)), "tvmovil-inicio") }

    // Celular en modo TV, con el dedo (sin foco): como la captura que mandó el usuario
    @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xxhdpi")
    @Test fun tvAngostoFichaPeliculaDedo() { guardar(abrir(DetailActivity::class.java, ficha("movie", "tt12042730"), dedo = true), "tvmovil-ficha-pelicula-dedo") }

    @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xxhdpi")
    @Test fun tvAngostoFichaSerie() { guardar(abrir(DetailActivity::class.java, ficha("series", "tt0903747")), "tvmovil-ficha-serie") }

    // ---------- Celular ----------
    // En vivo del celular a pantalla completa (06-12, demo «A» elegida por el usuario): controles a la vista y deslizando
    @Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun celEnVivoPantallaCompleta() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("fsHint", 2).commit()
        val a = abrir(dev.tvchile.app.phone.PhoneLiveActivity::class.java, seg = 1)
        // Los controles se esconden solos a los 4 s (aquí el tiempo corre más rápido): se muestran de nuevo, como un toque
        a.javaClass.getDeclaredMethod("fsShow", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, true, false)
        esperar(1)
        guardar(a, "cel-envivo-completa")
        val m = a.javaClass.getDeclaredMethod("fsDrag", Float::class.javaPrimitiveType).apply { isAccessible = true }
        a.javaClass.getDeclaredMethod("fsShow", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, false, false)
        m.invoke(a, -0.42f * a.findViewById<android.view.View>(dev.tvchile.app.R.id.liveVideo).width)
        esperar(2)
        guardar(a, "cel-envivo-deslizando")
    }

    // Guía en pantalla completa (06-12): el panel de canales a la derecha, sin salir de pantalla completa
    @Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun celEnVivoGuiaCompleta() {
        ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit().clear().putInt("fsHint", 2).commit()
        val a = abrir(dev.tvchile.app.phone.PhoneLiveActivity::class.java, seg = 1)
        a.javaClass.getDeclaredMethod("fsGuide", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, true)
        esperar(2)
        guardar(a, "cel-envivo-guia-completa")
    }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celInicio() { guardar(abrir(MainActivity::class.java), "cel-inicio") }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celInicioFilas() {
        val a = abrir(MainActivity::class.java, null, 5)
        a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.rows).scrollBy(0, (620 * a.resources.displayMetrics.density).toInt())
        esperar(7)
        guardar(a, "cel-inicio-filas")
    }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    // 15-12: ficha con carátula vertical sin texto (keyArt), entera y sin recortar
    @Test fun celFichaCaratula() { guardar(abrir(PhoneDetailActivity::class.java, ficha("movie", "tt0351283")), "cel-ficha-caratula") }
    @Test fun celFichaPelicula() { guardar(abrir(PhoneDetailActivity::class.java, ficha("movie", "tt22084616")), "cel-ficha-pelicula") }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celFichaSerie() { guardar(abrir(PhoneDetailActivity::class.java, ficha("series", "tt0903747")), "cel-ficha-serie") }

    // 15-12: elegir temporada como Netflix (lista centrada sobre la ficha oscurecida y la X abajo)
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celSelectorTemporada() {
        val a = abrir(PhoneDetailActivity::class.java, ficha("series", "tt0903747"))
        a.findViewById<android.view.View>(dev.tvchile.app.R.id.seasonBtn).performClick()
        esperar(1)
        val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        val v = a.window.decorView; val dv = dlg.window!!.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp); v.draw(c)
        dv.measure(android.view.View.MeasureSpec.makeMeasureSpec(v.width, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(v.height, android.view.View.MeasureSpec.EXACTLY))
        dv.layout(0, 0, v.width, v.height); dv.draw(c)
        File(out, "cel-selector-temporada.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // 15-12 (el usuario con Futurama: «que se vea bien con varias temporadas»): 14 temporadas, elegida la 2 y la 13
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celSelectorTemporadaLarga() {
        for (sel in listOf(1, 12)) {
            val a = abrir(PhoneDetailActivity::class.java, ficha("series", "tt0903747"))
            dev.tvchile.app.phone.SeasonPicker.show(a, (1..14).map { "Temporada $it" }, sel) {}
            esperar(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            val v = a.window.decorView; val dv = dlg.window!!.decorView
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp); v.draw(c)
            dv.measure(android.view.View.MeasureSpec.makeMeasureSpec(v.width, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(v.height, android.view.View.MeasureSpec.EXACTLY))
            dv.layout(0, 0, v.width, v.height); dv.draw(c)
            File(out, "cel-selector-temporada-larga-${sel + 1}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            dlg.dismiss()
        }
    }

    // 15-12 (demo «B»): la ficha al bajar: episodios de la serie y carátulas similares de la película
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celFichaSerieEpisodios() {
        val a = abrir(PhoneDetailActivity::class.java, ficha("series", "tt0903747"))
        a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list).scrollBy(0, (700 * a.resources.displayMetrics.density).toInt())
        esperar(4); guardar(a, "cel-ficha-serie-episodios")
    }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celFichaSimilares() {
        val a = abrir(PhoneDetailActivity::class.java, ficha("movie", "tt22084616"))
        a.findViewById<androidx.recyclerview.widget.RecyclerView>(dev.tvchile.app.R.id.list).scrollBy(0, (700 * a.resources.displayMetrics.density).toInt())
        esperar(4); guardar(a, "cel-ficha-similares")
    }

    // 1.9.185: Configuración del celular como pantalla propia (con el modo prueba encendido, para ver todas las secciones)
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celConfiguracion() {
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putBoolean("testMode", true).commit()
        guardar(abrir(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, seg = 2), "cel-configuracion")
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().remove("testMode").commit()
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celBusqueda() { SearchKit.clearRecent(ctx); SearchKit.remember(ctx, "breaking bad"); SearchKit.remember(ctx, "la casa de papel"); guardar(abrir(PhoneSearchActivity::class.java), "cel-busqueda") }

    // 08-12: sección Juegos y la trivia (preguntas de la copia de la APK)
    private fun tecla(a: Activity, code: Int) {
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
    }
    // Juegos solo se ve con el modo prueba y «Mostrar «Juegos»» (08-12)
    private fun juegosOn() { ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putBoolean("testMode", true).putBoolean("showGames", true).commit() }
    private fun derecha(a: TriviaActivity): Int {
        val round = TriviaActivity::class.java.getDeclaredField("round").apply { isAccessible = true }.get(a) as List<*>
        val qi = TriviaActivity::class.java.getDeclaredField("qi").apply { isAccessible = true }.getInt(a)
        val q = round[qi]!!
        return q.javaClass.getDeclaredField("right").apply { isAccessible = true }.getInt(q)
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvJuegos() { juegosOn(); guardar(abrir(GamesActivity::class.java, seg = 2), "tv-juegos") }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvTrivia() {
        juegosOn()
        val a = abrir(TriviaActivity::class.java, seg = 2)
        fun campo(n: String) = TriviaActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(a)
        tecla(a, android.view.KeyEvent.KEYCODE_DPAD_RIGHT); esperar(1)
        guardar(a, "tv-trivia-1-portada")
        fun poco() { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600)); a.window.decorView.viewTreeObserver.dispatchOnPreDraw() }
        tecla(a, android.view.KeyEvent.KEYCODE_DPAD_LEFT); tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER); poco()
        guardar(a, "tv-trivia-2-ronda1")
        tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER); esperar(2)
        guardar(a, "tv-trivia-3-pregunta")
        // Dos aciertos seguidos (racha) y se ve el segundo
        tecla(a, android.view.KeyEvent.KEYCODE_1 + derecha(a)); esperar(1); tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER); esperar(1)
        tecla(a, android.view.KeyEvent.KEYCODE_1 + derecha(a)); esperar(1)
        guardar(a, "tv-trivia-4-acierto")
        tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER); esperar(1)
        tecla(a, android.view.KeyEvent.KEYCODE_1 + (derecha(a) + 1) % 4); esperar(1)
        guardar(a, "tv-trivia-5-error")
        tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER); esperar(1)
        tecla(a, android.view.KeyEvent.KEYCODE_DPAD_DOWN); tecla(a, android.view.KeyEvent.KEYCODE_DPAD_DOWN); tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER); esperar(1)
        guardar(a, "tv-trivia-6-cincuenta")
        // Hasta el final acertando; se guarda la pantalla de la ronda 2
        var vista2 = false
        repeat(40) {
            if (campo("screen").toString() != "QUIZ") return@repeat
            if (campo("inInterlude") as Boolean) {
                if (!vista2) { esperar(1); guardar(a, "tv-trivia-7-ronda2"); vista2 = true }
                tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER); esperar(1); return@repeat
            }
            tecla(a, android.view.KeyEvent.KEYCODE_1 + derecha(a)); esperar(1); tecla(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            if (!vista2 && campo("inInterlude") as Boolean) { poco(); guardar(a, "tv-trivia-7-ronda2"); vista2 = true }
            esperar(1)
        }
        esperar(2)
        guardar(a, "tv-trivia-8-final")
    }

    // ---------- 14-12: familias y perfiles (FamilyActivity), con una familia de ejemplo ----------
    private fun famDemo(pid: String = "p2") {
        val snap = """{"device":{"id":"x","name":"TV","kind":"tv"},"family":{"id":"f1","name":"Familia Soto","ver":1,"profiles":[
            {"id":"p1","name":"Casa","avatar":null,"pin":false,"house":true},{"id":"p2","name":"Pablo","avatar":null,"pin":true,"house":false},
            {"id":"p3","name":"Carla","avatar":null,"pin":false,"house":false},{"id":"p4","name":"Sofía","avatar":null,"pin":true,"house":false}]},
            "guests":[{"family":{"id":"f2","name":"Familia Rojas"},"until":${System.currentTimeMillis() + 3_600_000},"profiles":[{"id":"g1","name":"Tomás","avatar":null,"pin":false,"house":false}]}],
            "visiting":[],"avatars":1}"""
        ctx.getSharedPreferences("fam", Context.MODE_PRIVATE).edit().putString("snap", snap).putString("pid", pid).putLong("helloAt", System.currentTimeMillis()).commit()
        Family.markUnlocked(pid)
    }
    private fun fam(mode: String, tv: Boolean = true) = Intent().putExtra(dev.tvchile.app.family.FamilyActivity.EXTRA_MODE, mode)
    private val famTv = dev.tvchile.app.family.FamilyTvActivity::class.java
    private val famCel = dev.tvchile.app.family.FamilyActivity::class.java

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvPerfiles() { famDemo(); guardar(abrir(famTv, fam("who"), seg = 2, dedo = false), "tv-perfiles") }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvPerfilesAdministrar() { famDemo(); guardar(abrir(famTv, fam("manage"), seg = 2, dedo = false), "tv-perfiles-administrar") }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvPin() {
        famDemo(); Family.resetForTests()
        val a = abrir(famTv, fam("pin"), seg = 2, dedo = false)
        tecla(a, android.view.KeyEvent.KEYCODE_4); tecla(a, android.view.KeyEvent.KEYCODE_2); esperar(1)
        guardar(a, "tv-pin")
        Family.setKeypad(ctx, true)
        val b = abrir(famTv, fam("pin"), seg = 2, dedo = false)
        guardar(b, "tv-pin-numeros")
    }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvFamilia() { famDemo(); guardar(abrir(famTv, fam("family"), seg = 2, dedo = false), "tv-familia") }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvSinFamilia() { guardar(abrir(famTv, fam("family"), seg = 2, dedo = false), "tv-sin-familia") }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvUnirse() { guardar(abrir(famTv, fam("join"), seg = 3, dedo = false), "tv-unirse") }
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvConfiguracionFamilia() {
        famDemo()
        val a = abrir(SettingsActivity::class.java, seg = 2)
        val cats = SettingsActivity::class.java.getDeclaredField("catList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        val opts = SettingsActivity::class.java.getDeclaredField("optList").apply { isAccessible = true }.get(a) as android.view.ViewGroup
        cats.getChildAt(1).requestFocus(); esperar(1)
        opts.getChildAt(0).requestFocus(); esperar(1)
        guardar(a, "tv-configuracion-familia")
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celPerfiles() { famDemo(); guardar(abrir(famCel, fam("who"), seg = 2), "cel-perfiles") }
    // 15-12 (el usuario con fotos: «se ve mal»): «¿Quién está viendo?» y «Nuevo perfil» en el celular, también con la
    // letra grande del celular (Samsung con letra aumentada)
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celPerfilesLetraGrande() {
        famDemo(); org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        guardar(abrir(famCel, fam("who"), seg = 2), "cel-perfiles-letra-grande")
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celPerfilNuevo() {
        famDemo()
        val a = abrir(famCel, fam("who"), seg = 2)
        famCel.getDeclaredMethod("showEdit", Family.Profile::class.java, Class.forName("dev.tvchile.app.family.FamilyActivity\$Draft"))
            .apply { isAccessible = true }.invoke(a, null, null)
        esperar(1)
        guardar(a, "cel-perfil-nuevo")
    }
    // 15-12 (pedido del usuario): «Mi perfil» en vez de Configuración, con los ajustes adentro
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celMiPerfil() {
        famDemo("p3")
        kotlinx.coroutines.runBlocking { Api.home(20, ctx).flatMap { it.items }.distinctBy { it.id }.take(5).forEach { MyList.toggle(ctx, it) } }
        try { guardar(abrir(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, seg = 2), "cel-mi-perfil") }
        finally { ctx.getSharedPreferences("mylist", Context.MODE_PRIVATE).edit().clear().commit() }
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celMiPerfilSinFamilia() { guardar(abrir(dev.tvchile.app.phone.PhoneSettingsActivity::class.java, seg = 2), "cel-mi-perfil-sin-familia") }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celInicioBarraPerfil() { famDemo("p3"); guardar(abrir(dev.tvchile.app.MainActivity::class.java, seg = 3), "cel-inicio-barra-perfil") }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celPin() { famDemo(); Family.resetForTests(); guardar(abrir(famCel, fam("pin"), seg = 2), "cel-pin") }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celFamilia() { famDemo(); guardar(abrir(famCel, fam("family"), seg = 2), "cel-familia") }
    // 20-12 (el usuario con foto: en un celular angosto las 6 casillas del código se salían por los lados)
    @Config(sdk = [35], qualifiers = "w343dp-h760dp-port-xxhdpi")
    @Test fun celCodigoAngosto() {
        val a = abrir(famCel, fam("family"), seg = 1)
        a.javaClass.getDeclaredMethod("showCode", Int::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, 1)
        esperar(2)
        guardar(a, "cel-codigo-angosto")
    }
    // 20-12 (pedido del usuario: «quiero poder cambiar el perfil de casa, cambiarle el nombre»): el nombre se puede escribir
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celEditarCasa() {
        famDemo()
        val a = abrir(famCel, fam("family"), seg = 1)
        val casa = Family.profiles(ctx).first { it.house }
        a.javaClass.declaredMethods.first { it.name.startsWith("showEdit") && it.parameterTypes.size == 2 }.apply { isAccessible = true }.invoke(a, casa, null)
        esperar(2)
        val campo = generateSequence(listOf<android.view.View>(a.window.decorView)) { vs -> vs.flatMap { v -> if (v is android.view.ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }.takeIf { it.isNotEmpty() } }
            .flatten().filterIsInstance<android.widget.EditText>().first()
        org.junit.Assert.assertTrue("el nombre de la casa se puede cambiar", campo.isEnabled)
        org.junit.Assert.assertEquals("Casa", campo.text.toString())
        guardar(a, "cel-editar-casa")
    }
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
    @Test fun celUnirse() { guardar(abrir(famCel, fam("join"), seg = 3), "cel-unirse") }
    // 14-12 (pedido del usuario con foto): el perfil arriba en el menú lateral (cerrado: el círculo; abierto: su nombre)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvMenuConPerfil() {
        famDemo("p3")
        val a = abrir(TvActivity::class.java, Intent().putExtra(TvSidebar.EXTRA_CATALOG, true), seg = 3)
        guardar(a, "tv-menu-perfil-cerrado")
        fun find(v: android.view.View): android.view.View? = if (v is SideBar) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val bar = find(a.window.decorView)!! as android.view.ViewGroup
        (bar.getTag(dev.tvchile.app.R.id.sidebarActive) as android.view.View).requestFocus(); esperar(2)
        guardar(a, "tv-menu-perfil-abierto")
    }
}
