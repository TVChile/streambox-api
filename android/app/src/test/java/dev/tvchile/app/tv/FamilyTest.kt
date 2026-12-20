package dev.tvchile.app.tv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

// 14-12 (familias y perfiles): sin familia todo queda en el equipo como siempre; con un perfil activo, Continuar viendo
// y Mi lista se guardan por perfil, cada cambio se manda a la API y lo que dice la API pasa al equipo
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FamilyTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var srv: ServerSocket
    private val posted = CopyOnWriteArrayList<JSONObject>() // eventos que llegaron a /v1/fam/state
    private val devs = CopyOnWriteArrayList<String>() // cabeceras X-Dev que llegaron
    private val to = CopyOnWriteArrayList<String>() // a nombre de quién llegó cada envío a /v1/fam/state (p)
    private val postedTo = CopyOnWriteArrayList<Pair<String, JSONObject>>() // cada evento con su perfil
    private val homes = CopyOnWriteArrayList<String>() // pedidos de /v1/home
    @Volatile private var p2State = """{"profile":"p2","ver":3,"cw":[{"k":"movie:tt9","at":5,"e":{"id":"tt9","type":"movie","title":"Del celular","pos":600,"dur":5400,"at":5}}],"list":[{"k":"series:tt8","at":4,"e":{"id":"tt8","type":"series","title":"Serie","year":2020,"poster":""}}],"cwDel":{},"listDel":{}}"""

    private val snap = """{"device":{"id":"x","name":"TV","kind":"tv"},"family":{"id":"f1","name":"Familia Soto","ver":1,
        "profiles":[{"id":"p1","name":"Casa","avatar":null,"pin":false,"house":true,"pos":0},{"id":"p2","name":"Ana","avatar":3,"pin":true,"house":false,"pos":1}]},
        "guests":[],"visiting":[],"avatars":7}"""

    private fun server() {
        srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val ins = so.getInputStream()
                        fun line(): String { val sb = StringBuilder(); while (true) { val c = ins.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()) }; return sb.toString() }
                        val (method, path) = line().split(" ").let { it[0] to it[1] }
                        var len = 0
                        while (true) {
                            val h = line(); if (h.isEmpty()) break
                            val (n, v) = h.split(":", limit = 2).let { it[0].trim().lowercase() to it.getOrElse(1) { "" }.trim() }
                            if (n == "content-length") len = v.toInt()
                            if (n == "x-dev") devs += v
                        }
                        val bodyIn = if (len > 0) String(ins.readNBytes(len)) else ""
                        val out = when {
                            path.startsWith("/v1/fam/state") && method == "POST" -> {
                                val b = JSONObject(bodyIn); val ev = b.getJSONArray("events")
                                to += b.getString("p")
                                for (i in 0 until ev.length()) { posted += ev.getJSONObject(i); postedTo += b.getString("p") to ev.getJSONObject(i) }
                                // Responde lo del perfil como lo dejaría la API: el Continuar viendo mandado A ESE perfil
                                val cw = JSONArray()
                                for ((who, e) in postedTo) if (who == b.getString("p") && e.optString("t") == "prog" && e.opt("cw") is JSONObject) cw.put(JSONObject().put("k", e.getString("k")).put("at", e.getLong("at")).put("e", e.getJSONObject("cw")))
                                JSONObject().put("profile", b.getString("p")).put("ver", posted.size).put("cw", cw).put("list", JSONArray()).toString()
                            }
                            path.startsWith("/v1/fam/state") -> if (path.contains("p=p2")) p2State else """{"profile":"p1","ver":0,"cw":[],"list":[]}"""
                            path.startsWith("/v1/fam") -> if (noFamily) snap.replace(Regex("\"family\":\\{.*?\\]\\},", RegexOption.DOT_MATCHES_ALL), "\"family\":null,") else snap
                            path.startsWith("/v1/home") -> { homes += path; "{\"rows\":[]}" }
                            else -> """{"rows":[]}"""
                        }
                        val b = out.toByteArray()
                        so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                }
            }
        }
        for ((name, v) in listOf("base" to "http://127.0.0.1:${srv.localPort}", "key" to "prueba")) {
            Api::class.java.getDeclaredField(name).apply { isAccessible = true }.set(Api, v)
        }
        for (p in listOf("fam", "tv", "mylist", "search")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        Family.resetForTests()
    }

    @Volatile private var noFamily = false

    @After fun fin() { runCatching { srv.close() } }

    private fun play(id: String, title: String, pos: Long, dur: Long) =
        ContinueWatching.save(ctx, JSONObject().put("path", "/movies/$id").put("name", title).put("poster", "p.jpg").put("year", 2024), pos, dur)

    // 14-12 (el usuario: «incluso un usuario sin familia se le debe adaptar el feed»): sin familia, Continuar viendo y
    // Mi lista quedan en el equipo como siempre, pero lo que se ve se manda a nombre del equipo (p=dev) y el inicio se
    // pide con p=dev (la API lo arma para este equipo)
    @Test fun sinFamiliaTodoQuedaEnElEquipo() = runBlocking {
        server()
        play("tt1", "Una película", 1_200_000, 6_000_000)
        assertEquals("tt1", ContinueWatching.load(ctx).single().optString("id"))
        assertEquals("", Family.suffix(ctx))
        assertEquals(Family.DEV, Family.sendId(ctx))
        Family.sync(ctx)
        assertTrue(posted.any { it.optString("t") == "prog" && it.optString("k") == "movie:tt1" })
        assertEquals(setOf(Family.DEV), to.toSet())
        assertEquals("tt1", ContinueWatching.load(ctx).single().optString("id")) // lo de la API no lo pisa
        Api.home(30, ctx)
        assertTrue(homes.single().contains("p=dev"))
        assertTrue(devs.last().matches(Regex("[0-9a-f]{32}\\.[0-9a-f]{64}")))
    }

    // La primera vez con esta versión, lo que el equipo sin familia ya tenía se manda una sola vez
    @Test fun sinFamiliaMandaLoQueYaTeniaUnaVez() = runBlocking {
        server()
        noFamily = true
        ContinueWatching.replace(ctx, "", listOf(JSONObject().put("id", "tt5").put("type", "series").put("title", "Serie").put("season", 3).put("episode", 5).put("pos", 100.0).put("dur", 2700.0).put("at", 7L)))
        MyList.replace(ctx, "", listOf(Api.Item("tt6", "movie", "Para después", 2023, null)))
        SearchKit.remember(ctx, "terror")
        posted.clear()
        Family.onAppOpen(ctx, tv = true)
        var waited = 0
        while (posted.size < 3 && waited < 5000) { Thread.sleep(50); waited += 50 }
        assertTrue(posted.any { it.optString("t") == "prog" && it.optString("k") == "series:tt5" && it.optString("ep") == "3:5" })
        assertTrue(posted.any { it.optString("t") == "list" && it.optString("k") == "movie:tt6" })
        assertTrue(posted.any { it.optString("t") == "q" && it.optString("q") == "terror" })
        assertTrue(to.all { it == Family.DEV })
        val n = posted.size
        Family.hello(ctx, force = true)
        Family.sync(ctx)
        Thread.sleep(300)
        assertEquals(n, posted.size) // no se vuelve a mandar
    }

    @Test fun conPerfilSeMandaYSeTraeLoDelPerfil() = runBlocking {
        server()
        // Antes de entrar a la familia el equipo ya tenía algo visto y en Mi lista
        play("tt1", "Una película", 1_200_000, 6_000_000)
        MyList.toggle(ctx, Api.Item("tt2", "movie", "Para después", 2023, null))
        Family.hello(ctx, force = true)
        assertTrue(Family.inFamily(ctx))
        assertEquals(listOf("Casa", "Ana"), Family.profiles(ctx).map { it.name })
        assertEquals("p1", Family.activeId(ctx)) // recién unido: queda en «Casa»
        assertTrue(devs.first().matches(Regex("[0-9a-f]{32}\\.[0-9a-f]{64}")))

        // 20-12 (el usuario: «me uní a una familia y se pasó todo lo que tengo guardado con el perfil de la familia, cosas
        // que ellos no vieron»): lo que tenía el equipo NO pasa al perfil ni se manda a su nombre
        assertTrue(ContinueWatching.load(ctx).isEmpty())
        assertTrue(MyList.load(ctx).isEmpty())
        Family.sync(ctx)
        assertTrue(postedTo.none { (who, e) -> who == "p1" && (e.optString("k") == "movie:tt1" || e.optString("k") == "movie:tt2") })

        // Ver algo con el perfil: va a la API con su progreso y el orden
        posted.clear()
        play("tt3", "Otra", 2_000_000, 6_000_000)
        Family.sync(ctx)
        val prog = posted.first { it.optString("t") == "prog" }
        assertEquals("movie:tt3", prog.getString("k"))
        assertEquals(2000.0, prog.getDouble("pos"), 0.1)
        assertEquals("Otra", prog.getString("title"))
        assertTrue(posted.any { it.optString("t") == "cword" })

        // Quitar de Continuar viendo y buscar también van
        posted.clear()
        ContinueWatching.remove(ctx, "tt3")
        SearchKit.remember(ctx, "dune")
        Family.sync(ctx)
        assertTrue(posted.any { it.optString("t") == "cwdel" && it.optString("k") == "movie:tt3" })
        assertTrue(posted.any { it.optString("t") == "q" && it.optString("q") == "dune" })

        // Otro perfil: trae lo suyo (de otro equipo) y no se mezcla con el de antes
        Family.select(ctx, "p2", "pase")
        Family.sync(ctx)
        assertEquals("tt9", ContinueWatching.load(ctx).single().optString("id"))
        assertEquals("tt8", MyList.load(ctx).single().id)
        assertTrue(SearchKit.recent(ctx).isEmpty())
        Family.select(ctx, "p1")
        assertTrue(ContinueWatching.load(ctx).none { it.optString("id") == "tt9" || it.optString("id") == "tt1" })
        assertEquals(listOf("dune"), SearchKit.recent(ctx))
        // Lo del equipo sin perfil sigue ahí (si sale de la familia, vuelve a lo de antes)
        Family.select(ctx, null)
        assertEquals("tt1", ContinueWatching.load(ctx).single().optString("id"))
        assertFalse(Family.needsPin(ctx))
        assertNull(Family.active(ctx))
    }

    // 15-12 (el usuario: «que no me pida cada vez que abro la app el PIN, que recuerde»)
    @Test fun pinSeRecuerdaAlVolverAAbrir() = runBlocking {
        server()
        Family.hello(ctx, force = true)
        Family.select(ctx, "p2", "pase")
        assertFalse(Family.needsPin(ctx)) // recién elegido con su PIN
        Family.reopenForTests() // la app se cerró y se volvió a abrir: no lo vuelve a pedir
        assertFalse(Family.needsPin(ctx))
        Family.resetForTests() // sin nada desbloqueado (otro perfil antes), sí
        assertTrue(Family.needsPin(ctx))
        Family.markUnlocked("p2")
        assertFalse(Family.needsPin(ctx))
    }

    // Al abrir la app con un perfil con PIN, se pide el PIN antes de seguir (en la TV, la pantalla de TV)
    @Test fun alAbrirPideElPin() = runBlocking {
        server()
        Family.hello(ctx, force = true)
        Family.select(ctx, "p2", "pase")
        Family.resetForTests() // se cerró la app
        dev.tvchile.app.family.FamilyActivity.gateOpen = false
        SinRed.aplicar()
        ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putString("startAt", "catalog").commit()
        val a = org.robolectric.Robolectric.buildActivity(TvActivity::class.java).setup().get()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val next = org.robolectric.Shadows.shadowOf(a).nextStartedActivity
        assertEquals(dev.tvchile.app.family.FamilyTvActivity::class.java.name, next?.component?.className)
        assertEquals("pin", next?.getStringExtra("mode"))
        dev.tvchile.app.family.FamilyActivity.gateOpen = false
    }
}
