package dev.tvchile.app.tv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

// En vivo: un 401/403/410 no se arregla reintentando (token vencido de Mega, enlace caducado, fuera de Chile). El
// reproductor por defecto lo reintenta varias veces con espera creciente (segundos perdidos) antes de avisar; así falla
// al instante y la pantalla saca un enlace nuevo enseguida (Mega: token fresco). 1.9.112, «Mega 2 lo más rápido».
// Los demás errores (red, 5xx) se reintentan como siempre.
@UnstableApi
class LiveErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = info.exception
        if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode in setOf(401, 403, 410)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(info)
    }
}
