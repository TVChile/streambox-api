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
// conexión cada una). Desde el 11-12 la pantalla ya no reabre el canal: la lista con 4xx se reintenta aquí 2 veces (cubre
// el 403 pasajero de la 1.9.118). Cuando el canal ya se ve, el reproductor insiste solo mucho más (PLAYING_RETRIES).
@UnstableApi
class LiveErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    @Volatile var failFast = false
    @Volatile var startup = false
    /** Cuándo hubo el último error de carga (10-12: el rescate «sin respuesta» solo vale si el pedido está colgado, sin errores). */
    @Volatile var lastErrorAt = 0L
    /** Qué fue el último error de carga y cuántos van (11-12: para el reporte «vivo-trabado», solo se mira). */
    @Volatile var lastErrorText: String? = null
    @Volatile var loadErrors = 0

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        lastErrorAt = android.os.SystemClock.elapsedRealtime()
        val e = info.exception
        loadErrors++
        lastErrorText = (if (e is HttpDataSource.InvalidResponseCodeException) "HTTP ${e.responseCode}" else e.javaClass.simpleName) +
            " " + (generateSequence(e as Throwable) { it.cause }.take(4).lastOrNull()?.message ?: "").take(90)
        if (failFast && e is HttpDataSource.InvalidResponseCodeException && e.responseCode in setOf(401, 403, 410)) return C.TIME_UNSET
        if (startup && definitive(e)) {
            // 08-12 (el usuario: «marca canales temporalmente caídos, pero al cambiar y volver funcionan»): un TROZO de
            // video con 404/403 al partir casi siempre es pasajero (la lista anuncia un trozo que el servidor cercano
            // todavía no tiene): se reintenta cada 1 s, hasta 5 veces
            if (info.mediaLoadData.dataType == C.DATA_TYPE_MEDIA && e !is java.net.UnknownHostException) return 1000L
            // 11-12 (sin reconexiones de la pantalla): la lista con 4xx o un nombre que no responde se reintenta aquí 2
            // veces, a 1 s, con el mismo reproductor (antes no se reintentaba aquí y la pantalla reabría el canal entero)
            return if (info.errorCount <= STARTUP_LIST_RETRIES) 1000L else C.TIME_UNSET
        }
        // 29-12 (reporte de TVN en la TV box: 66 s pegado, 103 errores 404 con internet bueno): con el canal ya visto, un
        // TROZO con 404/410 es uno que el servidor ya botó o que nunca va a tener; antes se le insistía ~45 s con el canal
        // congelado. Se pide cada 1 s hasta 10 veces (por si el servidor cercano aún no lo tiene) y, si no, la pantalla
        // sigue en el vivo con el mismo reproductor (goneSegment). Mientras quede video guardado no se nota
        if (!startup && info.mediaLoadData.dataType == C.DATA_TYPE_MEDIA && e is HttpDataSource.InvalidResponseCodeException && e.responseCode in GONE)
            return if (info.errorCount <= GONE_RETRIES) 1000L else C.TIME_UNSET
        return super.getRetryDelayMsFor(info)
    }

    /** Hasta [max] veces cada [perMs]. */
    class Budget(private val max: Int, private val perMs: Long) {
        private val at = ArrayDeque<Long>()
        fun take(): Boolean {
            val now = android.os.SystemClock.elapsedRealtime()
            while (at.isNotEmpty() && now - at.first() > perMs) at.removeFirst()
            if (at.size >= max) return false
            at.addLast(now)
            return true
        }
    }

    // 11-12 (pedido del usuario: «quitarle todas las reconexiones, que solo reconecte cuando se va el internet y
    // vuelve»): con el canal ya visto, un corte no lo resuelve la pantalla reabriendo el canal (pantalla negra y de cero)
    // sino el propio reproductor, que sigue pidiendo lo que falta (0, 1, 2… hasta 5 s entre intentos) mientras muestra
    // lo que ya tiene guardado: unos 45 s de insistencia por pedido antes de darse por vencido (antes 3 intentos, ~3 s,
    // y después la pantalla lo reabría)
    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        if (startup) (if (dataType == C.DATA_TYPE_MEDIA) 5 else STARTUP_LIST_RETRIES) else PLAYING_RETRIES

    companion object {
        const val STARTUP_LIST_RETRIES = 2
        const val PLAYING_RETRIES = 12
        const val GONE_RETRIES = 10
        private val GONE = setOf(404, 410)
        /** ¿El canal se detuvo por un trozo de video que el servidor ya no tiene? (no la lista) */
        fun goneSegment(e: Throwable?): Boolean = generateSequence(e) { it.cause }.take(8)
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            ?.let { it.responseCode in GONE && !it.dataSpec.uri.toString().contains(".m3u8") && !it.dataSpec.uri.toString().contains(".mpd") } == true
        /** 25-12: ¿el canal falló porque a la APP le faltó memoria? (no es el canal ni su servidor) */
        fun appFault(e: Throwable?): Boolean = generateSequence(e) { it.cause }.take(10).any { it is OutOfMemoryError }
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
