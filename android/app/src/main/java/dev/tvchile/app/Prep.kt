package dev.tvchile.app

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.media3.common.MimeTypes
import org.json.JSONArray
import org.json.JSONObject
import dev.tvchile.app.tv.Api
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

// Video preparado de fondo AL ABRIR LA FICHA (1.9.175, pedido del usuario 16-11: «una película/serie debe cargar al
// instante»; eligió «al abrir la ficha»). Mientras se mira la ficha, la app pide a la API el mismo play que al tocar
// Reproducir, corre la carrera de fuentes y deja el enlace ganador ya comprobado. Al tocar Reproducir, PlayerActivity
// lo usa directo (0 espera de API y de fuentes); si ese enlace falla, sigue como siempre (API desde el principio).
//
// NUNCA NUVE+ (pedido explícito del usuario: «NUVE+ NO»; REGLA 4): el pedido va SIN nv=1, así la API ni siquiera la
// incluye, y si llegara algo de Nuve+ se descarta. Tampoco torrents (sin pf/lm: bajarían video) ni videoapi.la.
// Consumo: 1 consulta a la API por ficha abierta (como mucho 1 por título cada 10 min) + los pedidos de la carrera
// a fuentes gratis desde el teléfono. A Nuve+, nada.
object Prep {
    private const val TAG = "Prep"
    private const val FRESH_MS = 10 * 60_000L // un enlace preparado vale 10 min (los firmados duran más)
    private const val GRACE_MS = 2_500L
    // La fuente que ya funcionó en este título espera hasta 6 s antes de que otra pueda ganarle (1.9.189: «cada vez lo
    // reproduce en una fuente distinta»: con 2,5 s ganaba la que respondiera primero y cambiaba de una vez a otra)
    const val PREFERRED_GRACE_MS = 6_000L
    private const val MIFUENTE = "mifuente" // id de Mi fuente en la API (sourceId)
    private const val TIMEOUT_MS = 8_000L
    // 20-12 (el usuario viendo One Piece capítulo tras capítulo: «que lo consiga mucho antes»): al preparar el SIGUIENTE
    // capítulo mientras se ve el actual (a 4 min del final), un video de Filemoon también queda listo: se abre su
    // ventana escondida desde el reproductor (Filemoon ya no entrega el video sin ella). Solo ahí: al abrir una ficha
    // nunca se abren ventanas, ni en equipos débiles (que no se trabe la película que se está viendo). Una ventana de
    // ~5 s por capítulo, la misma que se abriría al pasar al siguiente (no es un pedido de más a Filemoon)
    private const val WINDOW_TIMEOUT_MS = 20_000L
    private val windowHosts = ConcurrentHashMap<String, java.lang.ref.WeakReference<android.app.Activity>>()
    private fun windowFor(item: String) = windowHosts[item]?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
    // 25-12 (el usuario: «busca la forma que las películas/series reproduzcan lo más rápido posible»): desde el 23-12
    // Filemoon SOLO entrega el video en su reproductor (la ventana escondida, ~6 s), y es el servidor de CineCalidad (la
    // 2.ª fuente en prioridad) y del anime: nada de eso quedaba preparado y al tocar Reproducir se esperaban 8–20 s. Ahora
    // también se abre desde la FICHA, mientras se mira: solo si nada de más prioridad lo tiene ya listo, con la ficha a la
    // vista (al salir de ella se cierra al tiro), con wifi o cable, y nunca en equipos débiles o que dibujan lento (donde
    // encender el navegador del equipo trabaría la pantalla). Es la misma ventana que se abriría al tocar Reproducir: su
    // video queda guardado 2 h y no se vuelve a abrir. Nunca desde el foco del Catálogo ni la portada
    private val fichaHosts = ConcurrentHashMap<String, java.lang.ref.WeakReference<android.app.Activity>>()
    private val pendingWindow = ConcurrentHashMap<String, JSONObject>() // lo que quedó sin preparar por falta de la ventana
    private val urgent = ConcurrentHashMap.newKeySet<String>()
    private const val WINDOW_WAIT_MS = 3_000L // lo que se espera a las demás antes de abrirla
    private fun fichaFor(item: String): android.app.Activity? = fichaHosts[item]?.get()?.takeIf { a ->
        !a.isFinishing && !a.isDestroyed && (a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true }
    private fun registerFicha(ctx: Context, item: String) {
        if (ctx !is android.app.Activity || dev.tvchile.app.tv.LiveLight.weakDevice(ctx) || FrameWatch.slowUi(ctx) || !VideoStart.unmetered(ctx)) return
        if (CineCalidad.windowUnlikely()) return // en este equipo no viene funcionando
        fichaHosts.entries.removeAll { it.value.get() == null }
        fichaHosts[item] = java.lang.ref.WeakReference(ctx)
    }
    /** Los avisos de una carrera para la ventana: ¿ya no hace falta?, ¿una de más prioridad está lista?, ¿aún la busca? */
    private class Turn(val stop: () -> Boolean, val better: () -> Boolean, val above: () -> Boolean)

    /** El video de Filemoon con la ventana, desde el reproductor o la ficha; null si no se puede o no hace falta. */
    private fun viaWindow(item: String, turn: Turn, open: (android.app.Activity, () -> Boolean) -> CineCalidad.Video): CineCalidad.Video? {
        windowFor(item)?.let { return open(it, turn.stop) }
        val end = SystemClock.elapsedRealtime() + WINDOW_WAIT_MS
        while (SystemClock.elapsedRealtime() < end && (turn.above() || fichaFor(item) == null)) {
            if (item in urgent || turn.stop() || turn.better()) return null
            Thread.sleep(50)
        }
        val a = fichaFor(item) ?: return null
        val stop = { item in urgent || turn.stop() || turn.better() || fichaFor(item) == null }
        return if (stop()) null else open(a, stop)
    }

    // La ficha llegó después de preparar desde el Catálogo (sin ventana): se saca ahora lo que quedó pendiente
    private fun windowNow(ctx: Context, item: String, e: JSONObject, req: JSONObject) {
        val alone = !ready.containsKey(item)
        if (alone) running.add(item)
        val since = System.currentTimeMillis()
        val g = gen.incrementAndGet()
        BgThread({
            try {
                val turn = Turn({ stale(g) }, { false }, { false })
                val win = runCatching { resolve(ctx, e, item, turn) }.getOrNull()
                if (win != null) {
                    missed.remove(item)
                    keepReady(ctx, item, win, since)
                    if (alone) running.remove(item)
                    if (!stale(g)) { precached.remove(item); if (wantsBytes(req, item)) doPrecache(ctx, item, win, startOf(req, item), g) }
                }
            } finally { if (alone) running.remove(item) }
        }, "preparar-video").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    private const val STAGGER_MS = 800L
    const val SLOW_WAIT_MS = 5_000L // 11-12: lo que se espera a otra opción antes de usar un servidor lento (SlowHosts)
    const val UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    class Ready(
        val url: String, val hls: Boolean, val headers: Map<String, String>, val ua: String,
        val source: String?, val sourceId: String?, val latino: String?, val at: Long = SystemClock.elapsedRealtime(),
        val player: String? = null, // videoapi.la: su reproductor (para cambiar de servidor si se traba)
    )

    private val ready = ConcurrentHashMap<String, Ready>()
    private val onTelegram = ConcurrentHashMap.newKeySet<String>() // Mi fuente en Telegram ya ubicada: no hay que esperar nada más
    // 16-12: títulos cuyo comienzo de video ya se bajó (o se está bajando) y los que lo piden mientras se prepara el enlace
    private val precached = ConcurrentHashMap.newKeySet<String>()
    private val wantPrecache = ConcurrentHashMap<String, Double>()
    private val started = ConcurrentHashMap<String, Long>()
    private val running = ConcurrentHashMap.newKeySet<String>()
    // 21-11 (el usuario: «tarda mucho en abrir las fichas»; los reportes de tiempos: fichas de 2–10 s y videos ya
    // preparados que partían a los 8–20 s): cada ficha abierta o título enfocado lanzaba una preparación (play de la API,
    // varias fuentes a la vez y hasta 25 MB de video) que NUNCA se cancelaba; al pasear por el catálogo quedaban 10 o más
    // peleándose el internet y el procesador. Ahora solo sigue la MÁS NUEVA (`gen`): las anteriores se cortan en el
    // próximo paso (no corren la carrera ni bajan video) y como mucho 2 trabajan a la vez
    private val gen = java.util.concurrent.atomic.AtomicInteger()
    private val slots = java.util.concurrent.Semaphore(2)
    private fun stale(g: Int) = g != gen.get()
    // Títulos en que la carrera terminó y NINGUNA fuente lo tenía (sin contar Nuve+, que no se probó): al tocar
    // Reproducir se va directo a Nuve+ en vez de repetir la carrera (pedido del usuario 16-11: «sería lento si la
    // película solamente está en Nuve+»). A Nuve+ se le pide recién al tocar Reproducir, como siempre
    private val missed = ConcurrentHashMap<String, Long>()

    fun onlyNuve(item: String): Boolean = missed[item]?.let { SystemClock.elapsedRealtime() - it < FRESH_MS } ?: false

    // Si se tocó Reproducir mientras se preparaba: se espera esa preparación (hasta maxMs) en vez de hacer otra igual
    // 1.9.272 (reportes de tiempos: muchos «preparado» tardaban ~10 s en tener el enlace): la preparación seguía «en
    // curso» mientras bajaba el comienzo del video (hasta 25 MB) y Reproducir esperaba eso aunque el enlace ya estaba
    // listo. Ahora se deja de esperar apenas el enlace está listo (lo que se alcanzó a bajar igual se usa)
    fun await(item: String, maxMs: Long) {
        val end = SystemClock.elapsedRealtime() + maxMs
        urgent.add(item) // ya se tocó Reproducir: la ventana de la ficha no hace esperar (el reproductor abre la suya)
        try { while (item in running && item !in onTelegram && !ready.containsKey(item) && SystemClock.elapsedRealtime() < end) Thread.sleep(30) }
        finally { urgent.remove(item) }
    }

    fun itemKey(req: JSONObject) = req.optString("path") +
        (if (req.has("season")) ":${req.optInt("season")}:${req.optInt("episode")}" else "")

    // El enlace preparado de este título/episodio, si está fresco (se entrega una sola vez)
    fun take(item: String): Ready? {
        val r = ready.remove(item) ?: return null
        started.remove(item) // 1.9.189: ya se usó; si se vuelve a abrir la ficha se puede preparar de nuevo
        precached.remove(item); wantPrecache.remove(item)
        return r.takeIf { SystemClock.elapsedRealtime() - it.at < FRESH_MS }
    }

    // ---------- Último enlace que se VIO bien (1.9.189, pedido del usuario: «al salir y volver a entrar igual tarda
    // mucho… optimiza al MÁXIMO») ----------
    // Cuando un video (película o episodio) empieza a verse, su enlace queda guardado en el equipo 3 h. Si se vuelve a
    // abrir (salir y entrar, o reabrir la app), se usa directo: sin preguntar a la API ni volver a probar las fuentes.
    // Si tiene más de 2 min se comprueba antes con 1 pedido corto (4 KB); si ya no sirve se olvida y se sigue como
    // siempre. Nunca Nuve+, torrents ni canales en vivo (videoapi.la sí desde la 1.9.333). Hasta 30 títulos. 0 peticiones a la API.
    private const val GOOD_MS = 3 * 3600_000L
    private const val GOOD_MAX = 30
    private fun goodPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("lastgood", Context.MODE_PRIVATE)

    // 1.9.333 (el usuario: «salí de un título, volví a entrar al tiro, se demoró igual y usó otra fuente»): videoapi.la
    // (Los Simpson) nunca se guardaba y al volver se corría la carrera de nuevo (ganaba otra). Ahora se guarda también,
    // con su reproductor (para cambiar de servidor si se traba); su enlace va atado al agente, que se guarda igual
    fun remember(ctx: Context, item: String, url: String, hls: Boolean, headers: Map<String, String>, ua: String, source: String?, sourceId: String?, latino: String?, player: String? = null) {
        if (item.isEmpty() || !url.startsWith("http")) return
        val now = System.currentTimeMillis()
        val j = JSONObject().put("url", url).put("hls", hls).put("ua", ua).put("t", now)
            .put("h", JSONObject(headers as Map<*, *>)).put("src", source ?: "").put("sid", sourceId ?: "").put("lat", latino ?: "").put("v", 1)
        if (!player.isNullOrEmpty()) j.put("pl", player)
        // 1.9.333 (el usuario: «La Odisea sonaba en CineCalidad, salí, entré al tiro y cambió a videoapi.la»): una
        // preparación de la ficha (que nunca usa CineCalidad: necesita abrir una ventana) terminó después de que ya sonaba
        // y al volver le ganaba al enlace que se estaba viendo. Lo que se vio bien manda: la preparación se descarta
        ready.remove(item); started.remove(item)
        val p = goodPrefs(ctx)
        val e = p.edit().putString(item, j.toString())
        // Que no crezca: se quedan los más nuevos
        val all = p.all
        if (all.size >= GOOD_MAX) all.entries.sortedBy { (it.value as? String)?.let { v -> runCatching { JSONObject(v).optLong("t") }.getOrNull() } ?: 0L }
            .take(all.size - GOOD_MAX + 1).forEach { e.remove(it.key) }
        e.apply()
    }

    fun forget(ctx: Context, item: String) { goodPrefs(ctx).edit().remove(item).apply() }

    /** 12-12: la API avisó que estos títulos cambiaron (/v1/edits: lo cambiado en /mifuente o una serie con la numeración
     *  de capítulos corregida). Lo guardado para reproducirlos podía ser de OTRO capítulo: se olvida lo preparado, el
     *  último enlace bueno, el plan y la fuente recordada (la próxima vez se pregunta a la API). 0 peticiones */
    fun forgetTitles(ctx: Context, ids: Set<String>) {
        if (ids.isEmpty()) return
        val paths = ids.flatMap { listOf("/series/$it", "/movies/$it") }
        fun ofTitle(key: String) = paths.any { key == it || key.startsWith("$it:") }
        ready.keys.removeAll { ofTitle(it) }
        started.keys.removeAll { ofTitle(it) }
        for (p in listOf(goodPrefs(ctx), planPrefs(ctx))) {
            val gone = p.all.keys.filter { ofTitle(it) }
            if (gone.isNotEmpty()) p.edit().apply { gone.forEach { remove(it) } }.apply()
        }
        SourceMemory.forgetTitles(ctx, paths)
    }

    // ---------- Mi fuente en Telegram: dónde está el video (05-12, pedido del usuario: «sigue buscando cómo hacer que
    // reproduzca lo más rápido posible») ----------
    // Los reportes: Mi fuente en Telegram siempre pasaba por la API al tocar Reproducir (1,2–3,6 s) aunque lo que entrega
    // (canal y mensajes del video) no cambia. Se guarda al preparar la ficha o al verse, y la próxima vez el reproductor (y
    // la preparación de la ficha) van DIRECTO a Telegram, sin la API. Si el video ya no está, falla y se pregunta a la API
    // como siempre. 12 h (por si se cambia el video asignado en /mifuente), hasta 60 títulos. 0 peticiones (menos: 1 play
    // menos a la API por vez)
    private const val TG_MS = 12 * 3600_000L
    private fun tgPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("tgwhere", Context.MODE_PRIVATE)

    fun rememberTelegram(ctx: Context, item: String, t: JSONObject, source: String?, sourceId: String?) {
        if (item.isEmpty()) return
        val p = tgPrefs(ctx)
        val e = p.edit().putString(item, JSONObject().put("t", System.currentTimeMillis()).put("tg", t)
            .put("src", source ?: "").put("sid", sourceId ?: "").toString())
        val all = p.all
        if (all.size >= PLAN_MAX) all.entries.sortedBy { (it.value as? String)?.let { v -> runCatching { JSONObject(v).optLong("t") }.getOrNull() } ?: 0L }
            .take(all.size - PLAN_MAX + 1).forEach { e.remove(it.key) }
        e.apply()
    }

    /** Los datos de Telegram guardados de este título/episodio (canal y mensajes), con la fuente; null si no hay o vencieron. */
    fun telegramFor(ctx: Context, item: String): Triple<JSONObject, String?, String?>? {
        val j = tgPrefs(ctx).getString(item, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (System.currentTimeMillis() - j.optLong("t") !in 0..TG_MS) { forgetTelegram(ctx, item); return null }
        val t = j.optJSONObject("tg") ?: return null
        return Triple(t, j.optString("src").ifEmpty { null }, j.optString("sid").ifEmpty { null })
    }

    fun forgetTelegram(ctx: Context, item: String) { tgPrefs(ctx).edit().remove(item).apply() }

    // ---------- Plan de cada título (1.9.190, pedido del usuario 17-11: «sigue siendo insuficiente, optimiza al máximo»)
    // La API tardaba de 1 a 14 s en cada play (medido desde la sesión). Pero lo que entrega casi no cambia: qué fuentes
    // lo tienen y los datos para sacarlo desde el teléfono (NetMirror, GnulaHD, VidRift) o sus enlaces directos. Ese
    // «plan» se guarda en el equipo 24 h por título/episodio; la próxima vez la carrera parte de inmediato con él, SIN
    // esperar a la API (y sin gastarla). Si ninguna opción del plan sirve, se olvida y se pregunta a la API como siempre.
    // Nunca Nuve+, torrents ni videoapi.la (no entran al plan). Hasta 60 títulos
    private const val PLAN_MS = 24 * 3600_000L
    private const val PLAN_MAX = 60
    private val PLAN_KEYS = listOf("url", "contentType", "headers", "source", "sourceId", "netmirror", "gnula", "vidrift", "moviedays", "cinecalidad", "hoster", "verified")
    private val BLOCKED = listOf("nuve", "peerflix", "lamovie", "nasriplay", "tonplayer", "extract")
    private fun planPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("plan", Context.MODE_PRIVATE)

    /** Guarda el plan de un play de la API (la opción elegida + las de la carrera), si se puede usar sin cuenta. */
    fun savePlan(ctx: Context, item: String, r: JSONObject) {
        if (item.isEmpty()) return
        val all = ArrayList<JSONObject>()
        all.add(r)
        r.optJSONArray("race")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { all.add(it) } }
        val out = JSONArray()
        for (e in all) {
            if (BLOCKED.any { e.optJSONObject(it) != null } || e.optString("sourceId") == "videoapi.la") continue
            if (listOf("netmirror", "gnula", "vidrift", "moviedays", "cinecalidad", "hoster").none { e.optJSONObject(it) != null } && !e.optString("url").startsWith("http")) continue
            val o = JSONObject()
            for (k in PLAN_KEYS) if (e.has(k) && !e.isNull(k)) o.put(k, e.get(k))
            out.put(o)
        }
        if (out.length() == 0) return
        val p = planPrefs(ctx)
        val ed = p.edit().putString(item, JSONObject().put("t", System.currentTimeMillis()).put("v", 1).put("e", out).toString())
        val saved = p.all
        if (saved.size >= PLAN_MAX) saved.entries.sortedBy { (it.value as? String)?.let { v -> runCatching { JSONObject(v).optLong("t") }.getOrNull() } ?: 0L }
            .take(saved.size - PLAN_MAX + 1).forEach { ed.remove(it.key) }
        ed.apply()
    }

    fun hasPlan(ctx: Context, item: String): Boolean = planEntries(ctx, item) != null

    /** Olvida el plan guardado del título/episodio (02-12: al elegir otra fuente a mano en el reproductor). */
    fun forgetPlan(ctx: Context, item: String) { planPrefs(ctx).edit().remove(item).apply() }

    /** Lo que entregó la API para este título (hasta 24 h), o null. */
    fun plan(ctx: Context, item: String): List<JSONObject>? = planEntries(ctx, item)

    private fun planEntries(ctx: Context, item: String): List<JSONObject>? {
        val j = planPrefs(ctx).getString(item, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (System.currentTimeMillis() - j.optLong("t") !in 0..PLAN_MS) { planPrefs(ctx).edit().remove(item).apply(); return null }
        val a = j.optJSONArray("e") ?: return null
        // 01-01: un plan de antes de conocer vids.st (GnulaHD) llevaba directo al Vidara lento: se pregunta de nuevo una vez
        if (j.optInt("v") < 1 && (0 until a.length()).any { a.optJSONObject(it)?.optJSONObject("hoster")?.optString("host") == "vidara" }) { planPrefs(ctx).edit().remove(item).apply(); return null }
        val skip = SourceMemory.skipped(ctx, item).toSet()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("sourceId") !in skip }.takeIf { it.isNotEmpty() }
    }

    /** La carrera con el plan guardado (sin la API). La fuente que ya funcionó en el título va primera. Null si no hay
     *  plan o ninguna opción sirvió (entonces el plan se olvida). Bloquea: llamar fuera del hilo principal. */
    fun fromPlan(ctx: Context, item: String, path: String): Ready? {
        val known = SourceMemory.preferred(ctx, path)
        if (known == "app.nuvehub.plus") return null // lo tiene Nuve+ (no va en el plan): directo a la API, sin perder tiempo
        val entries = planEntries(ctx, item) ?: return null
        // Mi fuente tiene el título (regla 18-11): el plan solo sirve si la incluye, y va primera
        val mine = Api.isMine(ctx, path)
        if (mine && entries.none { it.optString("sourceId") == MIFUENTE }) { planPrefs(ctx).edit().remove(item).apply(); return null }
        val pref = if ((known == "gnula" || known == "hoster.vidara") && entries.any { it.optString("sourceId") == "hoster.vidsst" }) "hoster.vidsst" else known
        val ordered = entries.sortedBy { if (mine && it.optString("sourceId") == MIFUENTE) -1 else if (pref != null && it.optString("sourceId") == pref) 0 else 1 }
        val grace = if (pref != null && ordered.first().optString("sourceId") == pref) PREFERRED_GRACE_MS else GRACE_MS
        val win = race(ctx, ordered, item, grace)
        if (win == null) planPrefs(ctx).edit().remove(item).apply()
        else Log.i(TAG, "plan guardado $item: ${win.source}")
        return win
    }

    /** El último enlace que se vio bien de este título/episodio (comprobado si tiene más de 2 min), o null. */
    fun lastGood(ctx: Context, item: String): Ready? {
        val j = goodPrefs(ctx).getString(item, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val age = System.currentTimeMillis() - j.optLong("t")
        if (age !in 0..GOOD_MS) { forget(ctx, item); return null }
        // Mi fuente tiene el título y lo guardado es de otra fuente: se pregunta a la API (Mi fuente va primera)
        if (j.optString("sid") != MIFUENTE && Api.isMine(ctx, item)) { forget(ctx, item); return null }
        val h = mutableMapOf<String, String>()
        j.optJSONObject("h")?.let { o -> o.keys().forEach { k -> h[k] = o.optString(k) } }
        val ua = j.optString("ua").ifEmpty { UA }
        var url = j.optString("url")
        if (age > 120_000L) url = probe(url, h, ua) ?: run { forget(ctx, item); return null }
        return Ready(url, j.optBoolean("hls"), h, ua, j.optString("src").ifEmpty { null }, j.optString("sid").ifEmpty { null }, j.optString("lat").ifEmpty { null },
            player = j.optString("pl").ifEmpty { null })
    }

    fun prepare(ctx: Context, req: JSONObject) {
        if (req.optBoolean("live") || req.optString("path").isEmpty()) return
        SlowHosts.init(ctx)
        Gnula.init(ctx) // 19-12: la página de cada título en GnulaHD (se salta la búsqueda en el sitio)
        CineCalidad.init(ctx) // 20-12: camino rápido de Filemoon apagado 12 h si da la dirección falsa
        HostGate.init(ctx) // 29-12: cuántas conexiones acepta cada servidor
        HostSpeed.init(ctx) // 16-12: el comienzo guardado en la misma calidad con que va a partir el reproductor
        val item = itemKey(req)
        if (req.optBoolean("window") && ctx is android.app.Activity && !dev.tvchile.app.tv.LiveLight.weakDevice(ctx))
            windowHosts[item] = java.lang.ref.WeakReference(ctx)
        if (req.optBoolean("ficha")) registerFicha(ctx, item)
        // 02-12: fijada a mano una fuente que aquí no se prepara (Nuve+, torrents): no se prepara otra que le gane al
        // tocar Reproducir (el usuario cambió a mano y seguía saliendo la anterior)
        SourceMemory.pinned(ctx, req.optString("path"))?.let { if (it == "app.nuvehub.plus" || it == "peerflix" || it == "lamovie") return }
        val now = SystemClock.elapsedRealtime()
        // Ya preparado o preparándose hace poco: no se repite
        // 16-12: si antes se preparó solo el enlace (foco o clic en el Catálogo, sin bajar video) y ahora se pide con el
        // comienzo del video (la ficha), se baja solo eso: con el enlace ya listo, o al terminar la preparación en curso
        val wants = req.optBoolean("precache", true)
        if (item !in running && fichaFor(item) != null) {
            // Quedó algo de Filemoon sin sacar y manda sobre lo que hay listo (o no hay nada listo)
            val r = ready[item]
            pendingWindow.remove(item)?.takeIf { r == null || (it.optJSONObject("cinecalidad") != null && r.sourceId != MIFUENTE && r.sourceId != "netmirror") }
                ?.let { windowNow(ctx.applicationContext, item, it, req); return }
        }
        ready[item]?.let { r -> if (now - r.at < FRESH_MS) { if (wants) precacheNow(ctx.applicationContext, item, r, req); return } }
        started[item]?.let { if (now - it < FRESH_MS) { if (wants && item in running) wantPrecache[item] = req.optDouble("start", 0.0); return } }
        precached.remove(item)
        // 1.9.189: ya hay un enlace que se vio bien hace menos de 3 h: no hace falta preguntar a la API ni a las fuentes.
        // 1.9.278: pero SÍ se deja listo para Reproducir (antes no se hacía nada y era justo lo más lento en la TV box:
        // «guardado» tardaba 5–11 s): se comprueba ese enlace ahora (no al tocar Reproducir) y se baja su comienzo, así el
        // reproductor parte del disco y con la conexión al servidor ya abierta
        var good = false
        goodPrefs(ctx).getString(item, null)?.let { v -> val j = runCatching { JSONObject(v) }.getOrNull()
            val t = j?.optLong("t") ?: 0L
            val mineBlocks = j?.optString("sid") != MIFUENTE && Api.mineIds?.contains(item.trim('/').substringBefore(':').replace('/', ':')) == true
            if (!mineBlocks && System.currentTimeMillis() - t in 0..(GOOD_MS - 600_000L)) good = true } // vence en más de 10 min: sirve
        started[item] = now
        missed.remove(item); onTelegram.remove(item)
        pendingWindow.remove(item)
        val app = ctx.applicationContext
        NetMirror.init(app)
        running.add(item)
        val g = gen.incrementAndGet()
        BgThread({
            var got = false
            try {
                // Espera turno (máx. 2 a la vez); si mientras tanto se abrió otra ficha, ni empieza
                while (!stale(g) && !got) got = slots.tryAcquire(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (stale(g)) { started.remove(item); return@BgThread }
                val warm = if (good) lastGood(app, item) else null
                if (warm != null) {
                    ready[item] = warm
                    if (!stale(g) && wantsBytes(req, item)) doPrecache(app, item, warm, startOf(req, item), g)
                } else run(app, req, item, g)
            } catch (e: Throwable) { Log.w(TAG, "no se pudo preparar: ${e.message}") }
            finally { if (got) slots.release(); running.remove(item) }
        }, "preparar-video").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    // 16-12: ¿se baja el comienzo del video? Si lo pidió esta preparación o alguien lo pidió mientras corría (la ficha que
    // se abrió mientras el foco del Catálogo preparaba el enlace). Se anota para no bajarlo dos veces
    private fun wantsBytes(req: JSONObject, item: String): Boolean {
        val asked = req.optBoolean("precache", true) || wantPrecache.containsKey(item)
        return asked && precached.add(item)
    }
    private fun startOf(req: JSONObject, item: String) = wantPrecache.remove(item) ?: req.optDouble("start", 0.0)

    // ¿Alguien quiere el video de este título (la ficha está abierta o ya se tocó Reproducir)? Desde qué segundo; null = no
    // (nunca al preparar el capítulo siguiente: el que se está viendo tiene todo el internet)
    private fun wanted(req: JSONObject, item: String): Double? = if (windowFor(item) != null) null else wantPrecache[item]
        ?: req.optDouble("start", 0.0).takeIf { req.optBoolean("precache", true) || item in urgent }

    // Si se cortó por otra ficha, queda sin marcar: al volver a esta ficha se sigue (lo ya bajado está en el disco)
    private fun doPrecache(ctx: Context, item: String, r: Ready, start: Double, g: Int) {
        try { VideoStart.precache(ctx, r.url, r.hls, r.headers, r.ua, start, r.latino, maxQuality(ctx), stop = { stale(g) }, calm = windowFor(item) != null) }
        finally { if (stale(g)) precached.remove(item) }
    }

    // El enlace ya está listo (de una preparación sin video): solo se baja el comienzo, de fondo, en su propio turno
    private fun precacheNow(app: Context, item: String, r: Ready, req: JSONObject) {
        if (!r.url.startsWith("http") || !precached.add(item)) return
        val g = gen.incrementAndGet()
        BgThread({
            runCatching { if (!stale(g)) doPrecache(app, item, r, req.optDouble("start", 0.0), g) else precached.remove(item) }
        }, "preparar-video").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    /**
     * 31-12: el foco (o la portada) lleva un rato quieto en un título: además del enlace, lo esencial para partir (las listas o
     * el índice y el primer trozo, ~1–3 MB). «Reproducir» del banner o de «Continuar viendo» no pasa por la ficha y partía sin
     * nada bajado. Solo con wifi o cable, nunca en equipos débiles, y se corta apenas se pasa a otro título.
     */
    fun essential(ctx: Context, req: JSONObject) {
        val app = ctx.applicationContext
        if (dev.tvchile.app.tv.LiveLight.weakDevice(app) || FrameWatch.slowUi(app) || !VideoStart.unmetered(app)) return
        val item = itemKey(req)
        val g = gen.get()
        BgThread({
            val end = SystemClock.elapsedRealtime() + 6_000
            while (item in running && !ready.containsKey(item) && !stale(g) && SystemClock.elapsedRealtime() < end) Thread.sleep(100)
            val r = ready[item]
            // Backblaze regala poca descarga al día: ahí el video se baja recién en la ficha
            if (r != null && !stale(g) && r.url.startsWith("http") && item !in precached && !r.url.contains("backblazeb2.com"))
                runCatching { VideoStart.precache(app, r.url, r.hls, r.headers, r.ua, req.optDouble("start", 0.0), r.latino, maxQuality(app), stop = { stale(g) }) { false } }
        }, "preparar-comienzo").apply { priority = Thread.MIN_PRIORITY + 1 }.start()
    }

    // 1.9.192: ninguna fuente gratis lo tuvo al prepararlo: se avisa a la API (las que dijeron «no lo tengo»), así los
    // demás equipos no las vuelven a probar (`/seen`, como al reproducir). 1 pedido, solo cuando falla todo
    private fun reportMiss(ctx: Context, req: JSONObject, item: String) {
        val miss = SourceMemory.skipped(ctx, item)
        if (miss.isEmpty()) return
        runCatching {
            val ep = if (req.has("season")) "/${req.getInt("season")}/${req.getInt("episode")}" else ""
            val key = req.optString("key").takeIf { it.isNotEmpty() }?.let { "key=" + enc(it) + "&" } ?: ""
            val c = URL("${req.getString("api").trimEnd('/')}/v1${req.getString("path")}/seen$ep?${key}miss=" + enc(miss.joinToString(","))).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.inputStream.use { it.readBytes() }
        }
    }

    /** Una preparación que empezó antes de que algo se viera bien en este título no se guarda (1.9.333). */
    private fun keepReady(ctx: Context, item: String, win: Ready, since: Long) {
        val seen = goodPrefs(ctx).getString(item, null)?.let { runCatching { JSONObject(it).optLong("t") }.getOrNull() } ?: 0L
        if (seen >= since) return
        ready[item] = win
    }

    private fun run(ctx: Context, req: JSONObject, item: String, g: Int = gen.get()) {
        val since = System.currentTimeMillis()
        // 05-12: Mi fuente en Telegram ya ubicada: se prepara directo (sin la API)
        telegramFor(ctx, item)?.let { (t, _, _) -> Telegram.prepare(ctx, t, req.getString("api"), req.optString("key")); started.remove(item); return }
        // 1.9.190: con plan guardado, la carrera parte ya, sin preguntar a la API
        fromPlan(ctx, item, req.optString("path"))?.let { win ->
            keepReady(ctx, item, win, since)
            if (!stale(g) && wantsBytes(req, item)) doPrecache(ctx, item, win, startOf(req, item), g)
            return
        }
        val ep = if (req.has("season")) "/${req.getInt("season")}/${req.getInt("episode")}" else ""
        // SIN nv=1 (Nuve+), SIN pf/lm (torrents): la API no los incluye
        // va=1 (1.9.203): videoapi.la también entra a la carrera (Videoapi.kt): un título que solo está ahí queda listo
        // 16-12 (pedido del usuario: «que obtengan lo más rápido posible el video»): cc=1 y hs=1. CineCalidad (su camino
        // rápido, sin ventana) y los videos guardados en su servidor (Vimeos de AllCalidad/CineCalidad.am, Filemoon,
        // Vidara, Savefiles, Dropload, StreamWish) también quedan listos al abrir la ficha. Antes una película pasaba casi
        // siempre por la API y la carrera al tocar Reproducir (6–21 s) esperando a CineCalidad, y un título que solo
        // tenía AllCalidad no se preparaba nunca. Voe y Vidhide (necesitan la ventana) siguen solo al tocar Reproducir
        val q = StringBuilder("?attempt=0&maxq=${maxQuality(ctx)}&codecs=${codecs()}&nm=1&np=1&vr=1&gn=1&cc=1&hs=3&va=1&md=1&tg=2&prep=1&stream=1")
        SourceMemory.preferred(ctx, req.optString("path"))?.takeIf { it != "app.nuvehub.plus" }?.let { q.append("&prefer=").append(enc(it)) }
        if (SourceMemory.pinned(ctx, req.optString("path")) != null) q.append("&pin=1")
        val dis = (req.optString("disabled").split(',') + SourceMemory.skipped(ctx, item) + "app.nuvehub.plus").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        q.append("&disabled=").append(enc(dis.joinToString(",")))
        req.optString("key").takeIf { it.isNotEmpty() }?.let { q.append("&key=").append(enc(it)) }
        val url = "${req.getString("api").trimEnd('/')}/v1${req.getString("path")}/play$ep$q"
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", UA)
        // 29-12 (1.9.548, el usuario: «que arranque lo más rápido posible, casi instantáneo»): la API manda cada fuente que
        // saca el teléfono apenas la sabe (una línea {"early": …}, ~0,3 s) y al final la lista entera (~1–2 s). Se van sacando
        // mientras tanto; si NetMirror (la primera después de Mi fuente; la API no la adelanta si el título es de Mi fuente)
        // ya lo tiene, queda listo sin esperar el resto. Con otra fuente fijada a mano, no
        val early = Early(ctx, item, g)
        var won: Ready? = null
        val free = SourceMemory.pinned(ctx, req.optString("path")) == null
        val canWin = free && !Api.isMine(ctx, req.optString("path"))
        // 31-12: Mi fuente en Telegram, adelantada por la API: se deja listo ya, sin esperar el resto de la respuesta
        early.onTelegram = { e -> if (!stale(g)) {
            rememberTelegram(ctx, item, e.getJSONObject("telegram"), e.optString("source").ifEmpty { null }, e.optString("sourceId").ifEmpty { null })
            onTelegram.add(item); started.remove(item)
            Telegram.prepare(ctx, e.getJSONObject("telegram"), req.getString("api"), req.optString("key"))
        } }
        early.onLink = { e, l ->
            // 31-12: Mi fuente (va siempre primera, REGLA 5) también queda lista apenas la API la adelanta y responde
            val mine = (if (e.optBoolean("mine")) free else canWin && e.optJSONObject("netmirror") != null) && !stale(g) && !SlowHosts.isSlowUrl(l.url) &&
                synchronized(early) { if (won == null) { won = l; keepReady(ctx, item, l, since); true } else false }
            if (mine) { Log.i(TAG, "listo $item: ${l.source} (sin esperar a la API)"); if (wantsBytes(req, item)) doPrecache(ctx, item, l, startOf(req, item), g) }
        }
        val r = try {
            if (c.responseCode != 200) return
            readPlay(c.inputStream) { early.offer(it) }
        } finally { c.disconnect() } ?: run { early.await(); return }
        if (stale(g)) { started.remove(item); return } // se abrió otra ficha: no se corre la carrera
        // Solo lo que se puede sacar sin cuenta y sin bajar video (nunca Nuve+ ni torrents). 1.9.203: videoapi.la sí
        val blocked = listOf("nuve", "peerflix", "lamovie", "tonplayer", "telegram")
        // Mi fuente en Telegram (01-12): no se prepara otra fuente (va primero, REGLA 5). 05-12: además del encendido,
        // se dejan listos el comienzo, el índice y los primeros MB del video (Telegram.prepare): parte al instante
        r.optJSONObject("telegram")?.let { t ->
            if (item in onTelegram) return // ya se dejó listo con lo adelantado
            rememberTelegram(ctx, item, t, r.optString("source").ifEmpty { null }, r.optString("sourceId").ifEmpty { null })
            Telegram.prepare(ctx, t, req.getString("api"), req.optString("key")); started.remove(item); return
        }
        if (blocked.any { r.optJSONObject(it) != null }) return
        val entries = ArrayList<JSONObject>()
        // videoapi.la elegida con enlaces atados: el teléfono la saca de su reproductor (como en la carrera)
        r.optJSONObject("extract")?.let { x -> r.put("videoapi", JSONObject().put("player", x.optString("player"))) }
            ?: r.optString("videoapiPlayer").takeIf { it.isNotEmpty() }?.let { pl -> r.put("videoapi", JSONObject().put("url", r.optString("url")).put("player", pl)) }
        SideSubs.notePlay(r)
        entries.add(r)
        r.optJSONArray("race")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { e -> if (blocked.none { e.optJSONObject(it) != null }) entries.add(e) } }
        val pref = SourceMemory.preferred(ctx, req.optString("path"))
        synchronized(early) { won }?.let { savePlan(ctx, item, r); return }
        val win = race(ctx, entries, item, if (pref != null && r.optString("sourceId") == pref) PREFERRED_GRACE_MS else GRACE_MS, early, { wanted(req, item) }) { stale(g) || synchronized(early) { won != null } }
            ?: synchronized(early) { won }?.let { savePlan(ctx, item, r); return }
            ?: run { if (stale(g)) started.remove(item) else if (!pendingWindow.containsKey(item)) { missed[item] = SystemClock.elapsedRealtime(); reportMiss(ctx, req, item) }; return } // 25-12: con uno de Filemoon pendiente no es «nadie lo tiene» (antes iba primero a Nuve+)
        savePlan(ctx, item, r) // solo si alguna opción sirvió (1.9.191: un título solo de Nuve+ no deja un plan inútil)
        keepReady(ctx, item, win, since)
        Log.i(TAG, "listo $item: ${win.source}")
        // El comienzo del video (o donde quedó) guardado en el equipo (VideoStart); solo para la ficha que sigue siendo la actual
        if (!stale(g) && wantsBytes(req, item)) doPrecache(ctx, item, win, startOf(req, item), g)
    }

    /** La respuesta de la preparación: líneas {"early": …} y al final el play. null si no hay nada que reproducir. */
    internal fun readPlay(i: java.io.InputStream, onEarly: (JSONObject) -> Unit): JSONObject? = i.bufferedReader().use { b ->
        var last: JSONObject? = null
        while (true) {
            val l = b.readLine() ?: break
            if (l.isBlank()) continue
            val o = JSONObject(l)
            o.optJSONObject("early")?.let(onEarly) ?: run { last = o }
        }
        last?.takeIf { !it.has("error") }
    }

    /** Las fuentes que la API adelantó: se van sacando y la carrera usa lo que ya haya (o esté por salir). */
    private class Early(val ctx: Context, val item: String, val g: Int) {
        val runs = java.util.concurrent.ConcurrentHashMap<String, Run>()
        @Volatile var onLink: ((JSONObject, Ready) -> Unit)? = null
        private val threads = java.util.Collections.synchronizedList(ArrayList<Thread>())
        @Volatile var onTelegram: ((JSONObject) -> Unit)? = null
        fun key(e: JSONObject): String? = when {
            e.optString("sourceId") == MIFUENTE -> if (e.optJSONObject("telegram") != null) null else MIFUENTE + ":" + e.optString("url").substringBefore('?')
            e.optJSONObject("netmirror") != null || e.optJSONObject("gnula") != null || e.optJSONObject("vidrift") != null || e.optJSONObject("cinecalidad") != null -> e.optString("sourceId")
            else -> e.optJSONObject("hoster")?.let { h -> h.optString("host") + ":" + h.optString("code") }
        }
        fun offer(e: JSONObject) {
            if (e.optJSONObject("telegram") != null) { if (e.optBoolean("mine")) runCatching { onTelegram?.invoke(e) }; return }
            val k = key(e)?.ifEmpty { null } ?: return
            if (k in SourceMemory.skipped(ctx, item) || runs.containsKey(k)) return
            // Lo que puede necesitar la ventana escondida espera su turno en la carrera
            if (e.optJSONObject("hoster")?.optString("host") in setOf("filemoon", "voe", "vidhide")) return
            val run = Run()
            val cc = e.optJSONObject("cinecalidad")
            if (cc == null) runs[k] = run
            threads += Thread {
                try {
                    // CineCalidad: solo la búsqueda en su sitio (queda guardada); el video lo saca la carrera
                    if (cc != null) try { CineCalidad.codeFor(cc.optString("base").trimEnd('/'), cc) }
                        catch (_: CineCalidad.NotFound) { SourceMemory.notHave(ctx, item, "cinecalidad"); run.done = true; runs[k] = run }
                    else run.link = resolve(ctx, e, item, Turn({ stale(g) }, { false }, { false }))
                } catch (_: Throwable) { }
                run.done = true
                run.link?.let { l -> runCatching { onLink?.invoke(e, l) } }
            }.also { it.start() }
        }
        fun await() { synchronized(threads) { threads.toList() }.forEach { it.join(TIMEOUT_MS) } }
    }

    private class Run { @Volatile var done = false; @Volatile var link: Ready? = null; val at = SystemClock.elapsedRealtime() }

    // 31-12 (el usuario: «que cargue prácticamente instantáneo… sin sacrificar que después se pegue»): mientras se espera a que una
    // fuente de más prioridad diga si lo tiene (hasta 8 s: NetMirror, GnulaHD), de la mejor que YA está lista se va bajando lo
    // esencial para partir (las listas o el índice y el primer trozo). Si termina ganando, la imagen sale al instante; si gana otra,
    // se deja. La prioridad de las fuentes no cambia. Solo con wifi o cable, y si alguien quiere el video (la ficha abierta o ya se
    // tocó Reproducir). Reporte: «Ana de las tejas verdes», su enlace listo a los 3,9 s y recién a los 8,6 empezó a bajar
    private const val CAND_WAIT_MS = 300L
    private class Advance(val ctx: Context, val start: () -> Double?) {
        @Volatile private var cur: Ready? = null
        @Volatile private var over = false
        private var used = 0
        fun offer(l: Ready) {
            if (over || cur === l || used >= 2 || !l.url.startsWith("http") || !VideoStart.unmetered(ctx)) return
            val at = start() ?: return
            cur = l; used++
            BgThread({
                runCatching { VideoStart.precache(ctx, l.url, l.hls, l.headers, l.ua, at, l.latino, maxQuality(ctx), stop = { cur !== l }) { false } }
            }, "adelanto-candidato").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
        }
        /** Terminó la carrera: si ganó otra, lo adelantado se corta. */
        fun end(winner: Ready?) { over = true; if (winner !== cur) cur = null }
    }

    private fun race(ctx: Context, entries: List<JSONObject>, item: String, grace: Long = GRACE_MS, early: Early? = null, start: () -> Double? = { null }, stop: () -> Boolean = { false }): Ready? {
        val adv = Advance(ctx, start)
        var won: Ready? = null
        try { return raceInner(ctx, entries, item, grace, early, adv, stop).also { won = it } } finally { adv.end(won) }
    }

    private fun raceInner(ctx: Context, entries: List<JSONObject>, item: String, grace: Long, early: Early?, adv: Advance, stop: () -> Boolean): Ready? {
        val runs = arrayOfNulls<Run>(entries.size)
        val decided = java.util.concurrent.atomic.AtomicBoolean(false)
        fun start(i: Int) {
            early?.key(entries[i])?.let { k -> early.runs[k] }?.let { runs[i] = it; return } // ya partió con lo adelantado por la API
            val run = Run(); runs[i] = run
            val turn = Turn({ decided.get() || stop() }, { (0 until i).any { runs[it]?.link?.let { l -> !SlowHosts.isSlowUrl(l.url) } == true } },
                { (0 until i).any { runs[it]?.done != true } })
            Thread { run.link = try { resolve(ctx, entries[i], item, turn) } catch (_: Throwable) { null }; run.done = true }.start()
        }
        val direct = { e: JSONObject -> listOf("netmirror", "gnula", "vidrift", "videoapi", "nasriplay").none { e.optJSONObject(it) != null } }
        entries.forEachIndexed { i, e -> if (i == 0 || direct(e) || early?.key(e)?.let { early.runs.containsKey(it) } == true) start(i) }
        val n0 = System.nanoTime()
        val t0 = SystemClock.elapsedRealtime()
        // 11-12: un enlace de un servidor que hace poco no arrancó (SlowHosts) solo gana si no hay otro: se espera a los
        // demás (como mucho SLOW_WAIT_MS desde que quedó listo)
        var slowCand: Ready? = null
        var slowSince = 0L
        // La ventana de Filemoon desde la ficha: CineCalidad y los videos guardados en Filemoon tienen más plazo
        val viaWin = { e: JSONObject -> e.optJSONObject("hoster")?.optString("host") == "filemoon" || e.optJSONObject("cinecalidad") != null }
        try { while (true) {
            if (stop()) return null // se abrió otra ficha: lo que falta ni parte
            val now = SystemClock.elapsedRealtime()
            if (now - t0 >= STAGGER_MS) entries.indices.forEach { if (runs[it] == null) start(it) }
            var waiting = false
            for (i in entries.indices) {
                val run = runs[i]
                if (run == null || !run.done) {
                    if (run != null && now - run.at > (if ((windowFor(item) != null || fichaFor(item) != null) && viaWin(entries[i])) WINDOW_TIMEOUT_MS else TIMEOUT_MS)) continue
                    waiting = true
                    // Respeta la prioridad (pedido del usuario 03-12): NetMirror/GnulaHD, que el teléfono tarda unos
                    // segundos en sacar, bloquean a las de menor prioridad (videoapi.la) hasta que confirmen; si dicen
                    // «no lo tengo» (run.done sin enlace) la carrera pasa enseguida
                    val e = entries[i]
                    val hiPri = e.optJSONObject("netmirror") != null || e.optJSONObject("gnula") != null || e.optJSONObject("cinecalidad") != null
                    val hold = if (e.optJSONObject("cinecalidad") != null && fichaFor(item) != null) WINDOW_TIMEOUT_MS else if (i == 0) grace else if (hiPri) TIMEOUT_MS else GRACE_MS
                    if (now - t0 < hold) break else continue
                }
                run.link?.let { l ->
                    if (!SlowHosts.isSlowUrl(l.url)) return l
                    if (slowCand == null) { slowCand = l; slowSince = now }
                }
            }
            // La mejor de las que ya están listas (si no es de un servidor que hace poco no arrancó), mientras se espera a las de arriba
            if (waiting && System.nanoTime() - n0 >= CAND_WAIT_MS * 1_000_000) runs.firstNotNullOfOrNull { r -> r?.link?.takeIf { !SlowHosts.isSlowUrl(it.url) } }?.let { adv.offer(it) }
            if (!waiting || (slowCand != null && now - slowSince >= SLOW_WAIT_MS)) return slowCand
            Thread.sleep(40)
        } } finally { decided.set(true) }
    }

    private fun resolve(ctx: Context, e: JSONObject, item: String, turn: Turn): Ready? {
        val source = e.optString("source").ifEmpty { null }
        val sourceId = e.optString("sourceId").ifEmpty { null }
        e.optJSONObject("netmirror")?.let { nm ->
            return try {
                val v = NetMirror.video(nm)
                Ready(v.url, true, v.headers, NetMirror.UA, source, sourceId, v.latinoName)
            } catch (_: NetMirror.NotFound) { SourceMemory.notHave(ctx, item, "netmirror"); null }
        }
        e.optJSONObject("gnula")?.let { gn ->
            dev.tvchile.app.tv.LiveSearch.rememberGnula(ctx, gn.optString("base")) // la búsqueda en vivo usa el mismo dominio
            return try {
                // 13-12: cada servidor comprobado; si uno no responde, el siguiente (sin la ventana de Filemoon: eso solo al tocar Reproducir)
                val v = Gnula.resolve(gn, check = { x -> probe(x.url, x.headers, x.ua) })
                Ready(v.url, v.hls, v.headers, v.ua, source, sourceId, v.latino)
            } catch (_: Gnula.NotFound) { SourceMemory.notHave(ctx, item, "gnula"); null }
        }
        e.optJSONObject("nasriplay")?.let { np ->
            return try { Ready(NasriPlay.resolve(np), true, emptyMap(), UA, source, sourceId, null) } catch (_: NasriPlay.NotFound) { null }
        }
        // MovieDays (1.9.272): el MP4 desde el teléfono (2 pedidos chicos)
        e.optJSONObject("moviedays")?.let { md ->
            return try { Ready(MovieDays.resolve(md), false, emptyMap(), MovieDays.UA, source, sourceId, null) } catch (_: Exception) { null }
        }
        // videoapi.la (1.9.203): su reproductor, con su agente de PC (sus enlaces «atados» solo responden a ese)
        e.optJSONObject("videoapi")?.let { va ->
            return try {
                val v = Videoapi.resolve(va)
                Ready(v.url, true, emptyMap(), Videoapi.UA, source, sourceId, null, player = v.player)
            } catch (_: Videoapi.NotFound) { null }
        }
        e.optJSONObject("vidrift")?.let { vr ->
            return try {
                val v = VidRift.resolve(vr)
                Ready(v.url, true, v.headers, VidRift.UA, source, sourceId, null)
            } catch (_: VidRift.NotFound) { SourceMemory.notHave(ctx, item, "vidrift"); null }
        }
        // 16-12: CineCalidad, solo su camino rápido (sin ventana). Si no la tiene, queda anotado y al tocar Reproducir lo
        // preparado se usa directo (ya no se corre la carrera esperando a CineCalidad)
        e.optJSONObject("cinecalidad")?.let { cc ->
            return try {
                val v = CineCalidad.fast(cc) ?: viaWindow(item, turn) { a, stop -> CineCalidad.resolve(a, cc, stop = stop) }
                    ?: run { pendingWindow[item] = e; return null } // la tiene, pero hace falta la ventana: desde la ficha o al tocar Reproducir
                Ready(v.url, true, v.headers, CineCalidad.UA, source, sourceId, v.latino)
            } catch (_: CineCalidad.NotFound) { SourceMemory.notHave(ctx, item, "cinecalidad"); null }
        }
        e.optJSONObject("hoster")?.let { hs -> return hoster(hs, source, sourceId, item, turn) ?: run { if (hs.optString("host") == "filemoon") pendingWindow.putIfAbsent(item, e); null } }
        val url = e.optString("url").ifEmpty { null } ?: return null
        val h = mutableMapOf<String, String>()
        e.optJSONObject("headers")?.let { o -> o.keys().forEach { k -> h[k] = o.getString(k) } }
        val hls = e.optString("contentType").contains("mpegurl", true) || url.contains(".m3u8")
        val ok = probeEx(url, h, UA, patient = sourceId == MIFUENTE).first ?: return null
        return Ready(ok, hls, h, UA, source, sourceId, null)
    }

    // 16-12: un video guardado en su servidor (REGLA 6), solo lo que se abre sin ventana. Igual que resolveHoster del
    // reproductor; null si no sirve (Voe y Vidhide: la ventana, solo al tocar Reproducir)
    private fun hoster(h: JSONObject, source: String?, sourceId: String?, item: String, turn: Turn): Ready? {
        val host = h.optString("host"); val code = h.optString("code").ifEmpty { return null }
        return try {
            when (host) {
                "filemoon" -> (CineCalidad.fastCode(code) ?: viaWindow(item, turn) { a, stop -> CineCalidad.resolveCode(a, code, stop = stop) })
                    ?.let { v -> Ready(v.url, true, v.headers, CineCalidad.UA, source, sourceId, v.latino) }
                "vidara", "savefiles" -> Gnula.byCode(host, code)?.let { v ->
                    probe(v.url, v.headers, v.ua)?.let { ok -> Ready(ok, true, v.headers, v.ua, source, sourceId, v.latino) } }
                // El enlace va atado al User-Agent con que se saca: el reproductor usa el mismo (Ready.ua)
                "dropload", "supervideo" -> Dropload.resolve(host, code, UA)?.let { v ->
                    probe(v.url, v.headers, UA)?.let { ok -> Ready(ok, true, v.headers, UA, source, sourceId, null) } }
                "streamwish" -> EmbedHosts.streamwish(code, UA)?.let { v ->
                    EmbedHosts.firstWorking(v.alts.ifEmpty { listOf(v.url) }, v.headers, v.ua, 10_000L).first?.let { ok ->
                        Ready(ok, true, v.headers, v.ua, source, sourceId, null) } }
                "okru", "mp4upload", "uqload", "sendvid", "yourupload", "mixdrop", "vidsonic", "vidsst" -> EmbedHosts.page(host, code, UA)?.let { v ->
                    probe(v.url, v.headers, UA)?.let { ok -> Ready(ok, v.hls, v.headers, UA, source, sourceId, null) } }
                "vimeos" -> {
                    val player = "https://vimeos.net/embed-$code.html"
                    Videoapi.extract(player)?.let { u -> Ready(u, true, emptyMap(), Videoapi.UA, source, sourceId, null, player = player) }
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    // ¿El enlace responde con video de verdad? Un pedido de 4 KB (la lista m3u8 o el comienzo del archivo), con poca
    // espera. Devuelve la dirección FINAL (tras los saltos), para no repetir el salto, o null si no sirve
    fun probe(url: String, h: Map<String, String>, ua: String): String? = probeEx(url, h, ua).first

    /**
     * Como [probe], y además dice si la falla es DE LA FUENTE (true): respondió 4xx/5xx (salvo 429), el servidor no
     * existe o rechazó la conexión, o entregó una página en vez de video. Una demora o un corte de internet = false
     * (02-12: así se suspenden solas las fuentes que no funcionan, nunca por la red de la casa).
     */
    /** [patient] (26-12, Mi fuente): archive.org a ratos tarda más de 9 s en contestar; se le espera en vez de darlo por malo. */
    fun probeEx(url: String, h: Map<String, String>, ua: String, patient: Boolean = false): Pair<String?, Boolean> {
        var real = false
        val r = probeInner(url, h, ua, patient) { real = it }
        return r to (r == null && real)
    }

    private fun probeInner(url: String, h: Map<String, String>, ua: String, patient: Boolean, real: (Boolean) -> Unit): String? {
        if (!url.startsWith("http")) return url
        val c = try { URL(url).openConnection() as HttpURLConnection } catch (_: Exception) { return null }
        c.connectTimeout = if (patient) 8000 else 4000; c.readTimeout = if (patient) 15000 else 5000
        c.setRequestProperty("User-Agent", ua)
        h.forEach { (k, v) -> c.setRequestProperty(k, v) }
        // 1.9.252: a una lista m3u8 no se le pide por partes (se leen 4 KB y se corta): hay servidores cuya caché guarda la
        // primera respuesta sin mirar el rango y la entregarían cortada a todos
        if (!url.substringBefore('?').endsWith(".m3u8") && !url.contains(".m3u8?")) c.setRequestProperty("Range", "bytes=0-4095")
        return try {
            val code = c.responseCode
            if (code !in 200..299) { real(code >= 400 && code != 429); return null }
            val b = c.inputStream.use { inp -> val buf = ByteArray(4096); var n = 0; while (n < buf.size) { val r = inp.read(buf, n, buf.size - n); if (r < 0) break; n += r }; buf.copyOf(n) }
            val head = String(b, Charsets.ISO_8859_1).trimStart().take(15).lowercase()
            val good = b.isNotEmpty() && !head.startsWith("<!doctype") && !head.startsWith("<html") && !head.startsWith("{")
            // 31-12: una lista principal chica que llegó entera sirve para el reproductor: un viaje menos (GnulaHD: ~1 s)
            if (good && b.size < 4096 && head.startsWith("#extm3u")) String(b).let { m -> if (m.contains("#EXT-X-STREAM-INF")) MasterMemo.put(url, m) }
            // Solo se usa la final si el salto quedó en el mismo tipo de enlace (https); si no, la original
            if (!good) { real(true); null } else c.url.toString().takeIf { it.startsWith("https") || !url.startsWith("https") } ?: url
        } catch (x: java.net.UnknownHostException) { real(true); null
        } catch (x: java.net.ConnectException) { real(true); null
        } catch (_: Exception) { null } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun has(mime: String) = Codecs.has(mime) // 1.9.287: leído una vez (Codecs)

    private fun codecs(): String = listOfNotNull(
        "h264".takeIf { has(MimeTypes.VIDEO_H264) },
        "h265".takeIf { has(MimeTypes.VIDEO_H265) },
        "av1".takeIf { has(MimeTypes.VIDEO_AV1) },
    ).joinToString(",")

    private fun maxQuality(ctx: Context): Int {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION") val mode = wm.defaultDisplay.mode
        val short = mode?.let { minOf(it.physicalHeight, it.physicalWidth) } ?: 1080
        return if (short >= 2160) 2160 else 1080
    }
}
