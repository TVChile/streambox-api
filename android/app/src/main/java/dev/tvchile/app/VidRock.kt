package dev.tvchile.app

import java.net.HttpURLConnection
import java.net.URL

/** VidRock (29-12): películas y series en su idioma original hasta 1080p (~4,5 Mb/s, H.264). Su servidor entrega la lista por el número de
 *  IMDb, sin página, cuenta ni permiso: medido con 10 películas de 1941 a 2026, las tenía todas y contesta en 0,1–0,6 s. Solo para
 *  LatinMix (su imagen con el sonido latino) y la pista en inglés; no agrega títulos ni pasa por la API. */
object VidRock {
    const val UA = CineCalidad.UA
    internal var base = "https://vedge.cursed.st" // las pruebas apuntan a un servidor local
    /** [ep]: temporada y capítulo como los numera TMDB (Futurama llega a la 11, no a la 14 de IMDb). */
    fun url(imdb: String, ep: Pair<Int, Int>? = null) = "$base/${if (ep == null) "movie/$imdb" else "tv/$imdb/${ep.first}/${ep.second}"}/master.m3u8"
    /** La lista principal, o null si no la tiene. Bloquea; lanza si no contesta. */
    fun master(imdb: String, ep: Pair<Int, Int>? = null): String? {
        if (!imdb.startsWith("tt")) return null
        return LatinMix.insist {
            val c = URL(url(imdb, ep)).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 8000; c.setRequestProperty("User-Agent", UA)
            try { when (val s = c.responseCode) { 200 -> c.inputStream.bufferedReader().readText(); in 500..599 -> throw java.io.IOException("VidRock $s"); else -> null } } finally { c.disconnect() }
        }?.takeIf { LatinMix.sizes(it).isNotEmpty() }
    }
}
