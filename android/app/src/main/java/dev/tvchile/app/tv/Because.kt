package dev.tvchile.app.tv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * «Porque viste…» (1.9.314, pedido del usuario 02-12: «hazlo tal cual como lo hace Netflix»): una fila con las
 * sugerencias de lo último que se vio, debajo de «Continuar viendo» y «Mi lista». Las sugerencias ya vienen dentro de la
 * ficha (`related`, la arma la API) y la ficha de lo que se vio está guardada en el equipo: 0 peticiones. Si la ficha no
 * está en el equipo, se prueba con lo anterior que se vio (hasta 4) y, si nada, con lo último guardado en «Mi lista».
 */
object Because {
    private const val MIN = 8

    suspend fun row(ctx: Context): Api.Row? = withContext(Dispatchers.IO) {
        if (Api.homePersonal) return@withContext null // 14-12: el inicio del perfil ya trae sus «Porque viste…» (la API)
        runCatching {
            val seen = ContinueWatching.load(ctx).take(4).map { it.optString("type") to it.optString("id") } +
                MyList.load(ctx).take(2).map { it.type to it.id }
            for ((type, id) in seen) {
                if (id.isEmpty()) continue
                val d = Api.detailsLocal(type.ifEmpty { "movie" }, id) ?: continue
                val items = Api.related(d).filter { it.poster != null }
                if (items.size < MIN) continue
                return@runCatching Api.Row("Porque viste ${d.title}", items, "", "porque~${d.id}")
            }
            null
        }.getOrNull()
    }
}
