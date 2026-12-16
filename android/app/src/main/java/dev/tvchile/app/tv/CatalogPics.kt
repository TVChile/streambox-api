package dev.tvchile.app.tv

import android.content.Context
import android.os.SystemClock
import com.bumptech.glide.load.DataSource
import dev.tvchile.app.ImgStat
import org.json.JSONObject

/**
 * Cuánto tardan las imágenes del Catálogo de la TV al abrirlo (16-12, el usuario: «las imágenes del carrusel, logos y
 * pósters se demoran en cargar»). Desde que se abre el Catálogo: cuándo salió el fondo de la 1.ª tarjeta del banner y su
 * logo (y de dónde: memoria, disco o internet, con el detalle de ImgStat si fue internet), y cuándo estuvieron los
 * primeros 12 pósters de las filas (cuántos llegaron por internet). Un reporte «imagenes» a los 15 s (va en el paquete
 * de tiempos de siempre: 0 peticiones nuevas). Solo mide.
 */
object CatalogPics {
    private const val WINDOW_MS = 15_000L
    private const val POSTERS = 12
    @Volatile private var t0 = 0L
    @Volatile private var on = false
    private var banner = -1L; private var bannerDe: String? = null; private var bannerUrl: String? = null
    private var bannerAsked = 0L; private var bannerReady = 0L
    private var logo = -1L; private var logoDe: String? = null
    private var posters = 0; private var postersRed = 0; private var postersMem = 0; private var postersMs = -1L; private var firstPoster = -1L

    @Synchronized fun begin() {
        t0 = SystemClock.elapsedRealtime(); on = true
        banner = -1; bannerDe = null; bannerUrl = null; bannerAsked = 0; bannerReady = 0; logo = -1; logoDe = null
        posters = 0; postersRed = 0; postersMem = 0; postersMs = -1; firstPoster = -1
    }

    private fun live() = on && SystemClock.elapsedRealtime() - t0 < WINDOW_MS

    @Synchronized fun bannerAsked(url: String?) { if (live() && bannerAsked == 0L) { bannerAsked = SystemClock.elapsedRealtime(); bannerUrl = url } }

    @Synchronized fun bannerReady(url: String?, ds: DataSource) {
        if (!live() || banner >= 0 || url != bannerUrl) return
        bannerReady = SystemClock.elapsedRealtime(); banner = bannerReady - t0; bannerDe = ImgStat.source(ds)
    }

    @Synchronized fun logoReady(ds: DataSource?) {
        if (!live() || logo >= 0) return
        logo = SystemClock.elapsedRealtime() - t0; logoDe = ds?.let { ImgStat.source(it) }
    }

    /** Una tarjeta de póster es del Catálogo (y no de la búsqueda o una ficha) */
    fun inCatalog(v: android.view.View): Boolean {
        if (!on) return false
        var c = v.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        return c is TvActivity
    }

    @Synchronized fun poster(ds: DataSource) {
        if (!live() || posters >= POSTERS) return
        val now = SystemClock.elapsedRealtime() - t0
        if (firstPoster < 0) firstPoster = now
        posters++
        if (ds == DataSource.REMOTE) postersRed++ else if (ds == DataSource.MEMORY_CACHE) postersMem++
        if (posters == POSTERS) postersMs = now
    }

    /** Lo manda (una vez por apertura del Catálogo), al pasar la ventana de 15 s. */
    @Synchronized fun report(ctx: Context) {
        if (!on) return
        on = false
        val ev = JSONObject().put("banner", banner).put("logo", logo).put("poster1", firstPoster)
            .put("posters", postersMs).put("pedidos", posters).put("postersRed", postersRed).put("postersMem", postersMem)
            .put("pantalla", "tv").put("enCarril", ImgLane.waiting()) // 16-12: cargas de antemano esperando su turno
        bannerDe?.let { ev.put("bannerDe", it); ev.put("bannerPedido", bannerAsked - t0); ImgStat.describe(ev, "banner", bannerUrl, bannerAsked, bannerReady) }
        logoDe?.let { ev.put("logoDe", it) }
        dev.tvchile.app.TimingReport.add(ctx, "imagenes", ev)
    }
}
