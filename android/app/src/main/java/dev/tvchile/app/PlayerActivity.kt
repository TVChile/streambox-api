package dev.tvchile.app

import android.graphics.Color
import android.media.MediaCodecList
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Reproductor nativo (ExoPlayer/Media3): MKV, MP4 y HLS con los decodificadores del equipo (HEVC, 4K y AC3/EAC3
// por hardware si los tiene), pistas de audio y subtítulos, sin CORS ni proxy. Pide el enlace a la API igual que
// la web: si uno falla, la siguiente alternativa (attempt); si ninguno, avisa (/dead) y se oculta el título.
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_REQUEST = "request"
        private const val UA = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/130 Mobile Safari/537.36 TVChileApp"
        private val VIDEOAPI_PLAYER = Regex("^https://vimeos\\.net/embed-[\\w-]+\\.html")
        private val M3U8 = Regex("https?://[^\\s\"']+\\.m3u8[^\\s\"']*")
        private const val RECONNECTS = 3 // reintentos del mismo enlace si se corta a mitad de la película
    }

    private lateinit var req: JSONObject
    private lateinit var view: PlayerView
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private var attempt = 0
    private var remaining = 0
    private var link: Link? = null
    private var position = 0L
    private var reconnects = 0

    private data class Link(val url: String, val hls: Boolean, val headers: Map<String, String>)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        req = JSONObject(intent.getStringExtra(EXTRA_REQUEST) ?: "{}")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        view = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            setShowSubtitleButton(true)
            setShowNextButton(false)
            setShowPreviousButton(false)
        }
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
        }
        setContentView(FrameLayout(this).apply {
            addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        })
        showStatus(req.optString("title").ifEmpty { "Cargando…" })
        load()
    }

    // ---------- Pedir el enlace a la API ----------

    private fun apiUrl(action: String): String {
        val path = req.getString("path") // "/movies/tt123" o "/series/tt123"
        val ep = if (req.has("season")) "/${req.getInt("season")}/${req.getInt("episode")}" else ""
        return "${req.getString("api").trimEnd('/')}/v1$path/$action$ep"
    }

    private fun load() {
        showStatus(if (attempt == 0) "Cargando…" else "Cambiando de servidor…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { fetchLink() } }
            result.onSuccess { l -> if (l != null) play(l) else next("No se pudo abrir este enlace") }
                .onFailure { showStatus(it.message ?: "No se pudo reproducir") }
        }
    }

    // El enlace de este intento (o null si no sirve). Lanza excepción si la API responde un error (ej. límite)
    private fun fetchLink(): Link? {
        val q = StringBuilder("?attempt=$attempt&maxq=${maxQuality()}&codecs=${codecs()}")
        req.optString("key").takeIf { it.isNotEmpty() }?.let { q.append("&key=").append(URLEncoder.encode(it, "UTF-8")) }
        req.optString("disabled").takeIf { it.isNotEmpty() }?.let { q.append("&disabled=").append(URLEncoder.encode(it, "UTF-8")) }
        val (code, body) = httpGet(apiUrl("play") + q)
        val r = JSONObject(body)
        if (code != 200) throw IllegalStateException(r.optJSONObject("error")?.optString("message") ?: "Error $code")
        remaining = r.optInt("remaining", 0)
        val headers = mutableMapOf<String, String>()
        r.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.getString(k) } }
        // videoapi.la sin enlace libre: se saca aquí, desde el teléfono (con su IP), como la extensión en la web
        val url = r.optJSONObject("extract")?.let { extractVideoapi(it.getString("player")) ?: return null } ?: r.getString("url")
        val type = r.optString("contentType")
        val hls = r.has("extract") && !r.isNull("extract") || type.contains("mpegurl", true) || url.contains(".m3u8")
        return Link(url, hls, headers)
    }

    private fun extractVideoapi(playerUrl: String): String? {
        if (!VIDEOAPI_PLAYER.containsMatchIn(playerUrl)) return null
        var last: String? = null
        repeat(4) {
            val (code, html) = httpGet(playerUrl, desktop = true)
            if (code != 200) return null
            val url = M3U8.find(html.replace("\\/", "/"))?.value ?: return null
            if (!URL(url).host.equals("p3.vimeos.zip", true)) return url // p3: certificado vencido
            last = url
        }
        return last
    }

    private fun httpGet(url: String, desktop: Boolean = false): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.setRequestProperty("User-Agent", if (desktop) "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36" else UA)
        return try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            code to (stream?.bufferedReader()?.use { it.readText() } ?: "{}")
        } finally {
            c.disconnect()
        }
    }

    // ---------- Reproducir ----------

    private fun play(l: Link) {
        link = l
        player?.release()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
            .setDefaultRequestProperties(l.headers)
        val p = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http)).build()
        // Español primero (audio); subtítulos desactivados salvo que se elijan
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages("es", "spa", "es-419", "lat")
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) showStatus(null)
                if (state == Player.STATE_BUFFERING && p.currentPosition > 0) showStatus(null)
            }

            override fun onPlayerError(error: PlaybackException) {
                onError(error)
            }
        })
        val item = MediaItem.Builder().setUri(l.url).apply { if (l.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        p.setMediaItem(item, position)
        p.prepare()
        p.playWhenReady = true
        view.player = p
        player = p
    }

    // Se cortó: si ya se estaba viendo, el MISMO enlace en el mismo punto (hasta RECONNECTS veces); si no, el siguiente
    private fun onError(e: PlaybackException) {
        val p = player ?: return
        if (p.currentPosition > position) position = p.currentPosition
        val l = link
        if (l != null && position > 3000 && reconnects < RECONNECTS) {
            reconnects++
            showStatus("Reconectando…")
            play(l)
            return
        }
        next(e.errorCodeName)
    }

    private fun next(reason: String) {
        if (remaining > 0) {
            attempt++
            reconnects = 0
            load()
            return
        }
        player?.release()
        player = null
        showStatus("No se pudo reproducir este título")
        // Ningún enlace reprodujo: la API lo oculta al instante (REGLA 2)
        lifecycleScope.launch(Dispatchers.IO) { runCatching { httpGet(apiUrl("dead") + keyParam()) } }
    }

    private fun keyParam() = req.optString("key").takeIf { it.isNotEmpty() }?.let { "?key=" + URLEncoder.encode(it, "UTF-8") } ?: ""

    private fun showStatus(text: String?) {
        status.text = text ?: ""
        status.visibility = if (text == null) android.view.View.GONE else android.view.View.VISIBLE
    }

    // ---------- Lo que este equipo reproduce (la API elige un enlace compatible) ----------

    private fun has(mime: String) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
    }

    private fun codecs(): String = listOfNotNull(
        "h264".takeIf { has(MimeTypes.VIDEO_H264) },
        "h265".takeIf { has(MimeTypes.VIDEO_H265) },
        "av1".takeIf { has(MimeTypes.VIDEO_AV1) },
    ).joinToString(",")

    // 4K solo en pantallas 4K (TV); si no, 1080p
    private fun maxQuality(): Int {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.mode else @Suppress("DEPRECATION") windowManager.defaultDisplay.mode
        val short = mode?.let { minOf(it.physicalHeight, it.physicalWidth) } ?: 1080
        return if (short >= 2160) 2160 else 1080
    }

    override fun onStop() {
        super.onStop()
        player?.let { if (it.currentPosition > position) position = it.currentPosition }
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
