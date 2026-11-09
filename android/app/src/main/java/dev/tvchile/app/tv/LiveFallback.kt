package dev.tvchile.app.tv

import android.content.Context

// Enlaces de respaldo de un canal en vivo (pedido del usuario, 09-11: «si falla uno, que siga otro»). En /tv cada canal
// puede tener hasta 4 respaldos (m3u8, mpd, page:… o mega:…, cada uno con su DRM y cabeceras). La pantalla empieza por
// el principal y, si falla, sigue sola con el siguiente. El que funcionó se recuerda en el equipo 3 h: al volver al
// canal se entra directo a él, sin esperar a que el principal vuelva a fallar. Pasadas las 3 h (o al abrirlo otra vez
// después) se vuelve a empezar por el principal. No se vuelve a probar el principal mientras se mira (no corta el canal
// ni gasta internet). Consumo: 0 Worker/D1; solo se abre un respaldo cuando el anterior falló.
object LiveFallback {
    private const val KEEP_MS = 3 * 60 * 60_000L

    // Enlace de respaldo que está sonando de cada canal (id → variante), para que la guía (Epg) muestre la programación
    // del respaldo si tiene su propio tvg-id (09-11: el Grjngo de Samsung es otra señal que el de Plex). Sin entrada,
    // la guía del canal como siempre
    val active = java.util.concurrent.ConcurrentHashMap<Int, Api.Channel>()
    fun setActive(base: Api.Channel, variant: Api.Channel, idx: Int) {
        if (idx > 0) active[base.id] = variant else active.remove(base.id)
    }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("liveAlt", Context.MODE_PRIVATE)

    // Qué enlace usar al elegir el canal: el respaldo que funcionó hace poco (si sigue siendo el mismo enlace) o el principal
    fun pick(ctx: Context, ch: Api.Channel): Pair<Int, Api.Channel> {
        val vs = ch.variants()
        if (vs.size > 1) {
            val s = prefs(ctx).getString("c${ch.id}", null)
            if (s != null) {
                val at = s.substringBefore('|').toLongOrNull() ?: 0L
                val url = s.substringAfter('|')
                val i = vs.indexOfFirst { it.url == url }
                if (i > 0 && System.currentTimeMillis() - at < KEEP_MS) return i to vs[i]
            }
        }
        return 0 to ch
    }

    // El siguiente enlace después de `idx`, o null si no quedan
    fun next(ch: Api.Channel, idx: Int): Api.Channel? = ch.variants().getOrNull(idx + 1)

    // Este enlace funcionó: si es un respaldo se recuerda 3 h; si es el principal se olvida el respaldo guardado
    fun worked(ctx: Context, ch: Api.Channel, idx: Int, url: String) {
        val p = prefs(ctx)
        if (idx > 0) p.edit().putString("c${ch.id}", "${System.currentTimeMillis()}|$url").apply()
        else if (p.contains("c${ch.id}")) p.edit().remove("c${ch.id}").apply()
    }

    // Fallaron todos: la próxima vez se empieza por el principal
    fun forget(ctx: Context, ch: Api.Channel) { prefs(ctx).edit().remove("c${ch.id}").apply() }
}
