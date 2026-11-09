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
@UnstableApi
class LiveErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    @Volatile var failFast = false

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = info.exception
        if (failFast && e is HttpDataSource.InvalidResponseCodeException && e.responseCode in setOf(401, 403, 410)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(info)
    }
}
