package dev.tvchile.app.tv

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

// 1.9.401 (08-12, el usuario: «en la versión de celular arranca de inmediato, en la versión de TV no», tras «sigue
// pasando»): servidores de canales que aceptan UNA transmisión a la vez desde la casa.
//
// Casi 25 canales van por el mismo servidor de GTD (tv-mgmt.gtd.cl, Broadpeak detrás del filtro de Radware). El celular
// abre un canal con UN reproductor. La TV, en cambio, al abrir un canal de GTD le pedía a la vez: el canal que suena,
// el anterior «estacionado» (60 s), la reserva del siguiente, la precarga liviana del siguiente y del anterior y, en la
// guía, la vista previa: 4–5 transmisiones juntas desde la misma IP. Los reportes de la 1.9.400 (mismo equipo, en modo
// TV) muestran a GTD rechazando la conexión en 0,15–0,3 s («NETWORK_CONNECTION_FAILED») y hasta respondiendo con un
// certificado que el equipo no reconoce («Trust anchor for certification path not found»), y el mismo canal partiendo
// al instante en la interfaz del celular.
//
// En estos servidores la TV hace lo mismo que el celular: nada de reserva, vista previa, precarga ni canal estacionado
// (solo suena el canal elegido) y, antes de abrir uno de ellos, se suelta todo lo demás que esté en ese servidor.
// La lista trae GTD de fábrica y aprende sola (para siempre, en el equipo): si un canal no llega a verse porque su
// servidor rechazó la conexión mientras otra transmisión de la app estaba en ese mismo servidor, ese servidor pasa a la
// lista. Consumo: 0 API; menos pedidos a los servidores de video (sin transmisiones de más).
object LiveHosts {
    private val SEED = setOf("tv-mgmt.gtd.cl")
    private val learned = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var prefs: android.content.SharedPreferences? = null
    @Volatile private var app: Context? = null

    fun init(ctx: Context) {
        val a = ctx.applicationContext
        if (app === a) return
        val p = a.getSharedPreferences("livehosts", Context.MODE_PRIVATE)
        learned.clear() // otra aplicación (en las pruebas, una por prueba): se lee de nuevo lo suyo
        p.getString("solo", null)?.split(',')?.filter { it.isNotBlank() }?.let { learned.addAll(it) }
        prefs = p; app = a
    }

    fun hostOf(url: String?): String? {
        if (url == null) return null
        val s = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        return s.substringAfterLast('@').substringBefore(':').lowercase().takeIf { it.isNotEmpty() }
    }

    /** ¿El servidor de [url] acepta una sola transmisión a la vez? */
    fun solo(url: String?): Boolean {
        val h = hostOf(url) ?: return false
        return h in SEED || h in learned
    }

    /** ¿[a] y [b] van al mismo servidor? */
    fun sameHost(a: String?, b: String?): Boolean { val h = hostOf(a); return h != null && h == hostOf(b) }

    /** Anota el servidor de [url] como «de una transmisión a la vez». true si es nuevo. */
    fun learn(url: String?): Boolean {
        val h = hostOf(url) ?: return false
        if (h == "localhost" || h.startsWith("127.") || h == "[::1]") return false // el equipo mismo (pruebas, proxys locales)
        if (h in SEED || !learned.add(h)) return false
        prefs?.edit()?.putString("solo", learned.joinToString(","))?.apply()
        return true
    }
}
