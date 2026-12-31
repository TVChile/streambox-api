package dev.tvchile.app.tv

import android.os.SystemClock

/**
 * El inicio que se está viendo NO cambia mientras se usa (31-12, el usuario: «hay veces que abro un título del feed, me
 * devuelvo atrás y ya no está, o a veces me aparece otra fila»; TV y celular). Desde la 1.9.488 lo que llegaba de fondo se
 * ponía al dejar la pantalla, y abrir una ficha es dejarla: al volver, las filas eran otras. Ahora, después del primer
 * toque o tecla, las filas quedan fijas (también al entrar y salir de fichas y del reproductor): lo nuevo espera a que se
 * vuelva a la app tras [LONG_MS] fuera, a que se abra de nuevo o a cambiar de perfil. «Continuar viendo» y «Mi lista» sí
 * se actualizan, y un nombre o póster cambiado en /mifuente se pone en su misma tarjeta.
 */
class HomeHold {
    var used = false
    private var rows: List<Api.Row> = emptyList()
    private var because: Api.Row? = null
    private var stoppedAt = 0L

    val fixed get() = used && rows.isNotEmpty()

    /** Lo que se dibuja: lo que ya se ve si se está usando; si no, lo último (y queda como lo que se ve). */
    fun home(latest: List<Api.Row>): List<Api.Row> { if (!fixed) rows = latest; return rows }
    fun because(latest: Api.Row?): Api.Row? { if (!fixed) because = latest; return because }

    fun stopped() { stoppedAt = SystemClock.elapsedRealtime() }
    /** ¿Volvió después de mucho rato fuera de la app? Entonces ya se puede poner lo nuevo. */
    fun started(): Boolean {
        if (!used || stoppedAt == 0L || longBackAt < stoppedAt) return false
        used = false
        return true
    }
    fun reset() { used = false; rows = emptyList(); because = null }

    /** Cambios de /mifuente: el nombre y el póster nuevos en las tarjetas que ya se ven, sin mover nada. */
    fun rename(latest: List<Api.Row>) {
        if (!fixed) return
        val by = HashMap<String, Api.Item>()
        for (r in latest) for (i in r.items) by["${i.type}:${i.id}"] = i
        rows = rows.map { r -> r.copy(items = r.items.map { i -> by["${i.type}:${i.id}"]?.let { n -> i.copy(title = n.title, poster = n.poster, posterEdited = n.posterEdited) } ?: i }) }
    }

    companion object {
        const val LONG_MS = 30 * 60_000L
        /** Cuándo se volvió a la app por última vez tras [LONG_MS] o más fuera (lo anota App). */
        @Volatile var longBackAt = 0L
    }
}
