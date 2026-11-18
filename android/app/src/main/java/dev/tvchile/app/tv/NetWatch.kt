package dev.tvchile.app.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

// ¿Hay internet? y aviso cuando vuelve (1.9.197, pedido del usuario 18-11: «al irse el internet y volver, el canal no
// retoma la conexión»). Sin internet un canal no se da por caído: se espera, y apenas vuelve la conexión se retoma solo.
// 0 peticiones (lo dice Android).
object NetWatch {
    // Pruebas: forzar con o sin internet, y avisar «volvió» a mano
    @Volatile internal var testOnline: Boolean? = null
    internal val testBacks = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    internal fun testBack() { testBacks.forEach { it() } }

    // Prudente: «sin internet» solo si Android no ve NINGUNA red con internet (algunos equipos informan mal la red
    // principal; ahí un canal caído de verdad debe seguir pasando a su respaldo). En las pruebas, con internet
    fun online(ctx: Context): Boolean = testOnline ?: if (android.os.Build.FINGERPRINT == "robolectric") true else try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val main = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        @Suppress("DEPRECATION")
        main?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true ||
            cm.allNetworks.any { n -> cm.getNetworkCapabilities(n)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }
    } catch (_: Exception) { true } // si no se puede saber, se asume que sí (como antes)

    /** Llama a [onBack] (en el hilo principal) cada vez que vuelve una conexión. Devuelve con qué quitar el aviso. */
    fun listen(ctx: Context, onBack: () -> Unit): () -> Unit {
        testBacks.add(onBack)
        val stopTest: () -> Unit = { testBacks.remove(onBack); Unit }
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return stopTest
        val ui = Handler(Looper.getMainLooper())
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { ui.post(onBack) }
        }
        return try {
            cm.registerDefaultNetworkCallback(cb)
            val stop: () -> Unit = { stopTest(); runCatching { cm.unregisterNetworkCallback(cb) }; Unit }
            stop
        } catch (_: Exception) { stopTest }
    }
}
