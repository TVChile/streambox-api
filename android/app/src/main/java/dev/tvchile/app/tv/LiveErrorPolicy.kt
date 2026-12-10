package dev.tvchile.app.tv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

// En vivo, SOLO con `failFast` (canales de Mega): un 401/403/410 es el token vencido, que no se arregla reintentando;
// así falla al instante y la pantalla saca un token nuevo enseguida (1.9.112, «Mega 2 lo más rápido»).
// OJO (1.9.118): en la 1.9.112–117 esto valía para TODOS los canales y varios (Claro, rudo.video…) mostraban «No se
// pudo reproducir» al instante: esos servidores a veces responden 403 un momento y al reintentar funcionan. Sin
// `failFast`, todo se reintenta como siempre.
//
// `startup` (1.9.181, pedido del usuario 17-11: «tarda en aparecer; si un canal está muerto debe ser claro que no
// funciona»): mientras el enlace todavía NO se ha visto, el reproductor no insiste por su cuenta: un error HTTP 4xx o un
// servidor que no existe falla al instante y lo demás se reintenta 1 vez (antes 3, con esperas de 1–3 s y hasta 15 s de
// conexión cada una). El reintento de la pantalla (`plainRetry`, 1 vez) cubre el 403 pasajero de la 1.9.118. Cuando el
// canal ya se ve, todo vuelve a reintentarse como siempre (un corte a mitad no se rinde rápido).
@UnstableApi
class LiveErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    @Volatile var failFast = false
    @Volatile var startup = false
    /** Cuándo hubo el último error de carga (10-12: el rescate «sin respuesta» solo vale si el pedido está colgado, sin errores). */
    @Volatile var lastErrorAt = 0L

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        lastErrorAt = android.os.SystemClock.elapsedRealtime()
        val e = info.exception
        if (failFast && e is HttpDataSource.InvalidResponseCodeException && e.responseCode in setOf(401, 403, 410)) return C.TIME_UNSET
        if (startup && definitive(e)) {
            // 08-12 (el usuario: «marca canales temporalmente caídos, pero al cambiar y volver funcionan»): un TROZO de
            // video con 404/403 al partir casi siempre es pasajero (la lista anuncia un trozo que el servidor cercano
            // todavía no tiene): se reintenta cada 0,5 s. La lista principal con 4xx o un servidor que no existe siguen
            // sin reintento aquí (la pantalla lo reabre una vez antes de avisar)
            // 08-12 (2.ª vuelta, ESPN Premium de Claro): con 3 reintentos de 0,5 s no alcanzaba; ahora 5 de 1 s (el
            // servidor cercano suele tener el trozo a los pocos segundos)
            if (info.mediaLoadData.dataType == C.DATA_TYPE_MEDIA && e !is java.net.UnknownHostException) return 1000L
            return C.TIME_UNSET
        }
        return super.getRetryDelayMsFor(info)
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        if (startup) (if (dataType == C.DATA_TYPE_MEDIA) 5 else 1) else super.getMinimumLoadableRetryCount(dataType)

    companion object {
        // Errores que no se arreglan reintentando al momento: el servidor dice que no (4xx) o no existe
        fun definitive(e: Throwable?): Boolean {
            var t = e
            var n = 0
            while (t != null && n++ < 8) {
                if (t is HttpDataSource.InvalidResponseCodeException && t.responseCode in 400..499) return true
                if (t is java.net.UnknownHostException) return true
                t = t.cause
            }
            return false
        }
    }
}
