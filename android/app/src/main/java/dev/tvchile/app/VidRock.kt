package dev.tvchile.app

import java.net.HttpURLConnection
import java.net.URL

/** VidRock (29-12): películas en su idioma original hasta 1080p (~4,5 Mb/s, H.264). Su servidor entrega la lista por el número de
 *  IMDb, sin página, cuenta ni permiso: medido con 10 películas de 1941 a 2026, las tenía todas y contesta en 0,1–0,6 s. Solo para
 *  LatinMix (su imagen con el sonido latino) y la pista en inglés; no agrega títulos ni pasa por la API. */
object VidRock {
    const val UA = CineCalidad.UA
    internal var base = "https://vedge.cursed.st" // las pruebas apuntan a un servidor local
    fun url(imdb: String) = "$base/movie/$imdb/master.m3u8"
    /** La lista principal, o null si no la tiene. Bloquea; lanza si no contesta. */
    fun master(imdb: String): String? {
        if (!imdb.startsWith("tt")) return null
        return LatinMix.insist {
            val c = URL(url(imdb)).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 8000; c.setRequestProperty("User-Agent", UA)
            try { when (val s = c.responseCode) { 200 -> c.inputStream.bufferedReader().readText(); in 500..599 -> throw java.io.IOException("VidRock $s"); else -> null } } finally { c.disconnect() }
        }?.takeIf { LatinMix.sizes(it).isNotEmpty() }
    }
}
