package dev.tvchile.subir

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Al encender el celular (o al actualizar la app) sigue sola con las subidas que quedaron a medias. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Jobs.all(ctx).any { it.state == "wait" || it.state == "run" }) runCatching { UploadService.start(ctx) }
    }
}
