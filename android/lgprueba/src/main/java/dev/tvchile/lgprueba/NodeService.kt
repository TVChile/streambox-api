package dev.tvchile.lgprueba

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.system.Os
import java.io.File

/**
 * Corre el servicio de la app de LG (service.js de la .ipk) con Node, en su propio proceso (":node"), como el
 * servicio de webOS: escucha solo en 127.0.0.1:47811 y la página lo usa igual que en la TV.
 * Para cambiar de versión, LgActivity termina este proceso y lo vuelve a abrir.
 */
class NodeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(NodeService::class.java) {
            if (!running) {
                val dir = Pkg.currentDir(this)
                val script = dir?.let { File(it, "service/service.js") }
                if (script != null && script.exists()) {
                    running = true
                    try { Os.setenv("HOME", filesDir.absolutePath, true); Os.setenv("TMPDIR", cacheDir.absolutePath, true) } catch (_: Throwable) {}
                    // Node necesita una pila grande (el hilo normal de Android es chico)
                    Thread(null, { NodeBridge.start(arrayOf("node", script.absolutePath)) }, "node", 16L * 1024 * 1024).start()
                }
            }
        }
        return START_STICKY
    }

    companion object { @Volatile private var running = false }
}
