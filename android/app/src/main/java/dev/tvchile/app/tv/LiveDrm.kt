package dev.tvchile.app.tv

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import org.json.JSONArray
import org.json.JSONObject

// Canales en vivo con DRM (1.9.85, pedido del usuario: "de todo tipo"). El DRM de cada canal se guarda en /tv y llega
// en GET /v1/live ya normalizado por el Worker (livetv.js, parseDrm):
//   { "type": "clearkey", "keys": [ { "kid": "<base64url>", "k": "<base64url>" }, … ] }   (claves en el equipo)
//   { "type": "widevine" | "playready" | "clearkey", "license": "https://…", "headers": { … } }  (servidor de licencias)
// Sirve para DASH (.mpd) y también HLS (.m3u8) si el canal lo usa.
// ClearKey: las claves se entregan al reproductor desde el equipo (LocalMediaDrmCallback), sin pedir nada a internet.
// Widevine / PlayReady: el reproductor pide la licencia al servidor indicado, con las cabeceras indicadas.
@OptIn(UnstableApi::class)
object LiveDrm {

    fun mimeOf(url: String): String? = when {
        url.contains(".mpd", true) -> MimeTypes.APPLICATION_MPD
        url.contains(".m3u8", true) -> MimeTypes.APPLICATION_M3U8
        else -> null
    }

    // ---------- Colchón del vivo (11-12, el usuario: «el canal se sigue pegando!!!») ----------
    // Los reportes de la TV box de Entel: TODOS los canales pegados eran de GTD (TVN, Canal 13, Chilevisión), «cargando»
    // con 0,02–0,17 s guardados. En vivo el reproductor solo puede guardar lo que hay entre donde va y el borde del vivo:
    // sin ajuste, 3 trozos (GTD: trozos de ~4 s → ~12 s); y después de cada pegón ACELERABA un poco (hasta 1,03x) para
    // volver a esa distancia, gastando el colchón que había ganado. Si GTD se demora más que eso (en esa caja, a veces 13–16
    // s solo en contestar), la imagen se pega. Ahora:
    //  - nunca acelera ni frena para «alcanzar» el vivo (velocidad fija 1x): lo ganado tras un pegón se queda de colchón;
    //  - en GTD (ventana del servidor de ~30 s, medida en los reportes) va 20 s detrás del vivo: ~20 s guardados en vez de 12.
    // Si se queda atrás de lo que guarda el servidor, el reproductor sigue en el vivo solo (BEHIND_LIVE_WINDOW). 0 peticiones.
    const val GTD_OFFSET_MS = 20_000L
    fun liveConfig(url: String): MediaItem.LiveConfiguration {
        val lc = MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f)
        val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
        if (host.endsWith("gtd.cl", ignoreCase = true)) lc.setTargetOffsetMs(GTD_OFFSET_MS)
        return lc.build()
    }

    // El MediaItem del canal, con su configuración de DRM (si tiene)
    // ¿Se puede cargar en la reserva y en la vista previa de la guía? Sin DRM, o ClearKey con las claves en el canal
    // (09-11, pedido del usuario: Chilevisión, Mega Tiempo, CHV Contigo): no pide licencia a ningún servidor ni usa el
    // decodificador protegido. Widevine/PlayReady (y ClearKey con servidor) NO: piden una licencia por cada carga y
    // suelen usar el decodificador protegido, del que muchas TV tienen uno solo (el del canal que suena).
    fun canPreload(drm: JSONObject?): Boolean =
        drm == null || (drm.optString("type") == "clearkey" && drm.optString("license").isEmpty() && (drm.optJSONArray("keys")?.length() ?: 0) > 0)

    fun mediaItem(url: String, drm: JSONObject?): MediaItem {
        val b = MediaItem.Builder().setUri(url)
        mimeOf(url)?.let { b.setMimeType(it) }
        b.setLiveConfiguration(liveConfig(url))
        when (drm?.optString("type")) {
            "clearkey" -> if (drm.optString("license").isEmpty()) {
                // Claves en el equipo: el JSON va en la marca del item y el proveedor de abajo lo entrega al reproductor
                b.setDrmConfiguration(MediaItem.DrmConfiguration.Builder(C.CLEARKEY_UUID).build())
                b.setTag(ClearKeyTag(jwk(drm)))
            } else license(b, C.CLEARKEY_UUID, drm) // ClearKey con servidor de licencias
            "widevine", "playready" ->
                license(b, if (drm.optString("type") == "widevine") C.WIDEVINE_UUID else C.PLAYREADY_UUID, drm)
        }
        return b.build()
    }

    private fun license(b: MediaItem.Builder, uuid: java.util.UUID, drm: JSONObject) {
        run {
                val headers = mutableMapOf<String, String>()
                drm.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.optString(k) } }
                b.setDrmConfiguration(
                    MediaItem.DrmConfiguration.Builder(uuid)
                        .setLicenseUri(drm.optString("license").ifEmpty { null })
                        .setLicenseRequestHeaders(headers)
                        .setMultiSession(true)
                        .build()
                )
        }
    }

    private class ClearKeyTag(val jwk: ByteArray)

    // Respuesta de licencia ClearKey (formato JWK que entiende el CDM de Android)
    private fun jwk(drm: JSONObject): ByteArray {
        val arr = JSONArray()
        val keys = drm.optJSONArray("keys") ?: JSONArray()
        for (i in 0 until keys.length()) {
            val o = keys.optJSONObject(i) ?: continue
            arr.put(JSONObject().put("kty", "oct").put("kid", o.optString("kid")).put("k", o.optString("k")))
        }
        return JSONObject().put("keys", arr).put("type", "temporary").toString().toByteArray()
    }

    // Proveedor de DRM para el reproductor: ClearKey con las claves del canal; Widevine/PlayReady por su servidor
    fun provider(http: DataSource.Factory): DrmSessionManagerProvider {
        val def = DefaultDrmSessionManagerProvider().apply { setDrmHttpDataSourceFactory(http) }
        return DrmSessionManagerProvider { item ->
            val tag = item.localConfiguration?.tag as? ClearKeyTag
            if (tag != null) {
                DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .setMultiSession(true)
                    .build(LocalMediaDrmCallback(tag.jwk))
            } else def.get(item)
        }
    }
}
