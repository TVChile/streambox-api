package dev.tvchile.app.tv

import android.content.Context
import android.content.Intent
import dev.tvchile.app.PlayerActivity
import org.json.JSONArray
import org.json.JSONObject

// Arma el "play" igual que la web (public/app/app.js: playNative) y abre el reproductor nativo que ya existe
// (PlayerActivity). El reproductor hace todo lo demás: pide el enlace a la API, Nuve+ desde la casa, descargar, etc.
object PlayLauncher {
    fun playMovie(ctx: Context, d: Api.Details, startSec: Double = 0.0) {
        val req = base(ctx, d, "/movies/${d.id}", d.title).put("start", startSec)
        launch(ctx, req)
    }

    // Al abrir la ficha (1.9.175): se deja preparado de fondo el video del botón principal (lo que reproduciría
    // playBest: donde quedó o el comienzo), para que al tocar Reproducir parta al instante. Nunca Nuve+ (Prep)
    fun prepareBest(ctx: Context, d: Api.Details, precache: Boolean = true) {
        val cw = ContinueWatching.load(ctx).firstOrNull { it.optString("id") == d.id }
        val req = if (d.type == "series") {
            val first = d.seasons.firstOrNull()?.episodes?.firstOrNull()
            val (s, e) = if (cw != null) cw.optInt("season") to cw.optInt("episode") else (first?.season ?: return) to first.episode
            base(ctx, d, "/series/${d.id}", d.title).put("season", s).put("episode", e)
        } else base(ctx, d, "/movies/${d.id}", d.title)
        // Donde quedó: así se guarda el comienzo desde ahí (VideoStart); la portada del celular no guarda video
        req.put("start", cw?.optDouble("pos", 0.0) ?: 0.0).put("precache", precache)
        // 25-12: desde la ficha (no la portada del celular) un video de Filemoon también queda listo (Prep, «ventana»)
        if (precache) req.put("ficha", true)
        dev.tvchile.app.Prep.prepare(ctx, req)
    }

    // 1.9.189 (pedido del usuario: «que reproduzca al instante… optimiza al MÁXIMO»): preparar ANTES, sin esperar la
    // ficha. Película: lo que se reproduciría (donde quedó o el comienzo). Serie: solo si está en «Continuar viendo»
    // (sin la ficha no se sabe cuál es su primer episodio). Lo usan el foco quieto sobre una tarjeta del catálogo, el
    // abrir la ficha (antes de que llegue) y «Continuar viendo» del celular. Prep no repite lo ya preparado
    // 16-12 (el usuario: «los pósters se demoran en cargar»): con [precache] = false solo se deja listo el ENLACE (unos KB),
    // no el comienzo del video (hasta 25 MB): lo usan el foco y el clic del Catálogo y la búsqueda, donde esa bajada le
    // quitaba el internet a los pósters de la pantalla. El comienzo se baja al abrir la ficha (prepareBest), después de
    // su fondo y su logo (VideoStart.holdForImages): Prep no repite el enlace, solo agrega esa bajada
    fun prepareQuick(ctx: Context, type: String, id: String, precache: Boolean = true) {
        quickReq(ctx, type, id)?.let { dev.tvchile.app.Prep.prepare(ctx, it.put("precache", precache)) }
    }

    /** 31-12: el foco lleva un rato quieto en este título: también lo esencial para partir (Prep.essential). */
    fun prepareStart(ctx: Context, type: String, id: String) { quickReq(ctx, type, id)?.let { dev.tvchile.app.Prep.essential(ctx, it) } }

    private fun quickReq(ctx: Context, type: String, id: String): JSONObject? {
        if (id.isEmpty() || id.startsWith("?")) return null // «?»: resultado de búsqueda aún sin identificar
        val cw = ContinueWatching.load(ctx).firstOrNull { it.optString("id") == id }
        val req = JSONObject().put("native", true).put("api", Api.base()).put("key", Api.key())
        if (type == "series") {
            // 1.9.193: una serie que no se ha visto parte casi siempre por el 1×1: se prepara ese sin esperar la ficha
            req.put("path", "/series/$id").put("season", cw?.optInt("season") ?: 1).put("episode", cw?.optInt("episode") ?: 1)
        } else req.put("path", "/movies/$id")
        return req.put("start", cw?.optDouble("pos", 0.0) ?: 0.0)
    }

    // Un episodio puntual (el foco quieto sobre su tarjeta en la ficha): queda preparado por si se elige
    fun prepareEpisode(ctx: Context, d: Api.Details, season: Int, episode: Int, startSec: Double = 0.0) {
        dev.tvchile.app.Prep.prepare(ctx, base(ctx, d, "/series/${d.id}", d.title).put("season", season).put("episode", episode).put("start", startSec))
    }

    fun playEpisode(ctx: Context, d: Api.Details, season: Int, episode: Int, startSec: Double = 0.0) {
        val all = d.seasons.flatMap { it.episodes }
        val ep = all.firstOrNull { it.season == season && it.episode == episode }
        val label = "${d.title} · T$season:E$episode" + (ep?.title?.takeIf { it.isNotBlank() }?.let { " $it" } ?: "")
        val req = base(ctx, d, "/series/${d.id}", label)
            .put("season", season).put("episode", episode).put("show", d.title).put("start", startSec)
        // 1.9.226 (pedido del usuario): en una serie, la pantalla de carga usa la imagen DEL CAPÍTULO (la misma de su
        // tarjeta en la ficha, ya bajada); si el capítulo no tiene, queda el fondo de la serie
        req.optString("backdrop").takeIf { it.isNotBlank() }?.let { req.put("showBackdrop", it) } // 29-11: respaldo si la del capítulo no existe
        epArt(ep?.thumbnail)?.takeIf { it.isNotBlank() }?.let { req.put("backdrop", it) }
        // Los episodios desde el actual (como la web): el reproductor pasa solo al siguiente
        val i = all.indexOfFirst { it.season == season && it.episode == episode }
        if (i >= 0) {
            val eps = JSONArray()
            // 1.9.211: con el resumen de cada episodio (los 60 primeros) para la pantalla de pausa
            all.drop(i).take(300).forEachIndexed { k, it -> eps.put(JSONArray().put(it.season).put(it.episode).put(it.title).apply { if (k < 60) put(it.overview ?: "").put(epArt(it.thumbnail) ?: "").put(it.rating ?: 0.0) }) }
            req.put("episodes", eps)
        }
        launch(ctx, req)
    }

    /** Lo que toca ver de un título: donde quedó (si está en "Continuar viendo") o desde el principio. false = no hay qué reproducir. */
    fun playBest(ctx: Context, d: Api.Details): Boolean {
        val cw = ContinueWatching.load(ctx).firstOrNull { it.optString("id") == d.id }
        val pos = cw?.optDouble("pos", 0.0) ?: 0.0
        if (d.type == "series") {
            val first = d.seasons.firstOrNull()?.episodes?.firstOrNull()
            if (cw != null) playEpisode(ctx, d, cw.optInt("season"), cw.optInt("episode"), pos)
            else if (first != null) playEpisode(ctx, d, first.season, first.episode)
            else return false
        } else playMovie(ctx, d, pos)
        return true
    }

    // Canal "En vivo": enlace m3u8 directo (no pasa por el play de la API)
    fun playLive(ctx: Context, ch: Api.Channel) {
        val req = JSONObject()
            .put("native", true).put("live", true)
            .put("api", Api.base()).put("key", Api.key())
            .put("directUrl", ch.url).put("title", ch.name).put("name", ch.name)
        ch.drm?.let { req.put("drm", it) } // canales con DRM (1.9.85)
        // Cabeceras del video del canal (Referer, Origin…) y su User-Agent, si las tiene (09-11): PlayerActivity ya las usa
        val extra = ch.extraHeaders()
        if (extra.isNotEmpty()) req.put("headers", JSONObject(extra))
        ch.userAgent()?.let { req.put("directUa", it) }
        if (ch.volume != 100) req.put("volume", ch.volume) // volumen del canal (09-11)
        launch(ctx, req)
    }

    private fun base(ctx: Context, d: Api.Details, path: String, title: String): JSONObject = JSONObject()
        .put("native", true)
        .put("api", Api.base())
        .put("key", Api.key())
        .put("path", path)
        .put("title", title)
        .put("name", d.title)
        .put("poster", d.poster ?: "")
        // 1.9.224 (pedido del usuario: «la imagen de carga no debería ser otra»): el MISMO fondo de la ficha (el elegido),
        // ya bajado: no se baja una 2.ª imagen
        .put("backdrop", CatalogUi.sized(BackPick.chosen(ctx, d.id) ?: d.backPick ?: CatalogUi.backdropOf(d.id) ?: d.backdrop) ?: "")
        .put("logo", d.logo ?: "")
        .put("logoDark", d.logoDark) // 1.9.247: el reproductor lo aclara igual que la ficha
        // Pantalla de pausa (1.9.211): resumen, año y duración (0 peticiones: ya vienen en la ficha)
        .put("overview", d.overview ?: "")
        .put("lang", d.language ?: "") // idioma original: cómo se llama la pista de la copia de mejor imagen
        .put("year", d.year ?: 0)
        .put("runtime", d.runtime ?: 0)
        .put("rating", d.rating ?: 0.0) // nota de IMDb para la pantalla de pausa (1.9.294)
        .put("age", d.age ?: "") // 21-12: la edad (TE, +13…) en la pantalla de pausa, como en la ficha

    // Imagen del capítulo para la pantalla completa de carga: la de TMDB viene en w300 (borrosa estirada) → w780
    private fun epArt(url: String?): String? = url?.takeIf { it.isNotBlank() }?.replace("/t/p/w300/", "/t/p/w780/")

    private fun launch(ctx: Context, req: JSONObject) {
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString()))
    }
}
