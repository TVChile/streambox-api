package dev.tvchile.app

import dev.tvchile.app.phone.chevronDown
import android.Manifest
import android.animation.ValueAnimator
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.util.Rational
import android.content.pm.PackageManager
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodecList
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.Executors
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

// Reproductor nativo (ExoPlayer/Media3) con diseño tipo Netflix: controles propios que aparecen al tocar (o con el
// control de la TV), ±10 s, barra azul con tiempo restante y un panel "Audio y subtítulos" con TODAS las pistas del
// video. Audio con los decodificadores del equipo y, si no los tiene (AC3, EAC3, DTS, TrueHD…), con FFmpeg.
// Pide el enlace a la API igual que la web: si uno falla, la siguiente alternativa (attempt); si ninguno, avisa
// (/dead) y se oculta el título. Series: al terminar un episodio sigue con el siguiente (la web manda la lista).
// Recuerda en el equipo el audio y los subtítulos elegidos a mano (SharedPreferences "player"), para todo lo que se vea.
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity(), dev.tvchile.app.tv.Presence.Watching {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) } // 1.9.231: tamaño de letra
    companion object {
        // 15-12 (el usuario: «ponle un overlay negro a la pantalla de carga»): la imagen de fondo de la carga, más oscura
        // (antes 0,6 en el diseño y 1 al pasar al siguiente capítulo)
        const val ART_ALPHA = 0.4f
        const val LOGO_AREA_DP = 240f * 80f // superficie del logo de la carga (14-12)
        const val EXTRA_REQUEST = "request"
        const val EXTRA_AUTO_RETRY = "autoRetry" // 17-12: este reproductor es el «Reintentar» solo de otro que falló
        const val EXTRA_USER_RETRY = "userRetry" // 17-12: abierto con el botón Reintentar de la pantalla de error
        // 12-12: eventos de lucha libre y MMA (nunca están en CineCalidad; lo mismo que `SPORT_EVENT` de cinecalidad.js)
        private val CC_NEVER = Regex("^(WWE|WWF|AEW|NXT|WCW|ECW|TNA|ROH|NJPW|UFC|Bellator|Impact Wrestling|Lucha Underground|AAA)\\b", RegexOption.IGNORE_CASE)

        // Dónde quedó al salir (JSON: pos y dur en segundos, path, season, episode): MainActivity se lo pasa a la
        // web (Continuar viendo). Se escribe en onPause, que ocurre ANTES de MainActivity.onResume (onStop, después)
        @Volatile var pendingProgress: String? = null
        private const val UA = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/130 Mobile Safari/537.36 TVChileApp"
        private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36"
        private const val RECONNECTS = 3 // reintentos del mismo enlace si se corta a mitad de la película
        private const val NET_RETRIES = 6 // sin internet: reintentos con espera creciente (1, 2, 4, 8, 15, 15 s)
        private const val SKIP_MS = 10_000L
        private const val PIP_ACTION = "dev.tvchile.app.PIP"
        private const val BG_KEEP_MS = 10 * 60_000L // 02-12: cuánto sigue cargando de fondo un video que aún no empezaba
        private const val BACK_MS = 20_000L // lo ya visto que queda en memoria (atrasar al instante)
        private const val TAP_JOIN_MS = 400L // toques seguidos de ±10 s fuera de lo cargado: un solo salto
        // Carrera de fuentes (1.9.172): ventaja de las de más arriba y espera máxima de cada una
        private const val RACE_GRACE_MS = 2_500L
        // CineCalidad con la película confirmada: ventaja para sacar su video. 16-12: 8 s (antes 14): su camino rápido tarda
        // ~1 s y la ventana ~6 s; los reportes tenían gente que se iba a los 5–17 s esperando a CineCalidad con otra
        // fuente ya lista (y casi siempre queda preparado al abrir la ficha: ver Prep)
        private const val CC_GRACE_MS = 8_000L
        private const val CC_SEARCH_GRACE_MS = 6_000L // CineCalidad buscando en el sitio: confirma o descarta rápido
        // 25-12: GnulaHD buscando el título en su sitio (después de encontrarlo se la espera como siempre, GNULA_TIMEOUT_MS)
        private const val GN_SEARCH_GRACE_MS = 6_000L
        private const val RACE_TIMEOUT_MS = 8_000L
        private const val WINDOW_MAX_MS = 48_000L // 29-12: tope de una opción cuya ventana escondida sigue avanzando
        // 13-12: GnulaHD prueba sus servidores uno por uno y, al final, la ventana de Filemoon (~6 s). 15-12: también
        // StreamWish (su servidor arma la lista en el momento y a veces tarda más de 8 s). 20-12: también Filemoon (su ventana escondida tarda 5–9 s)
        private const val GNULA_TIMEOUT_MS = 20_000L
        // «Failed to connect to s27.makhi21.xyz/1.2.3.4 (port 443)…» → s27.makhi21.xyz
        private val FAILED_HOST = Regex("""(?:connect to|resolve host) "?([A-Za-z0-9.-]+\.[A-Za-z]{2,})""")
        private const val NUVE_RACE_DELAY_MS = 1_500L // Nuve+ (si no es la 1.ª opción) parte a 1,5 s si nada está listo
        private const val TORRENT_RACE_DELAY_MS = 2_500L // los torrents, a 2,5 s si nada está listo
        private const val HIDE_MS = 4_000L
        private const val LOCK_SHOW_MS = 3_000L // candado de la pantalla bloqueada (06-12)
        // El aviso «Siguiente episodio» sin saber dónde empiezan los créditos: en los últimos 20 s (antes 40; 02-01-2027,
        // el usuario: «aparece antes de que termine el capítulo y tapa la pantalla»). Sabiéndolo, aparece en los créditos
        private const val NEXT_SHOW_MS = 20_000L
        private const val NEXT_COUNTDOWN = 5 // al terminar, segundos antes de empezar el siguiente solo
        private const val NEXT_FILL_MS = 15_000L // 1.9.231: el botón «Siguiente episodio» se llena en los últimos 15 s
        private const val MAX_AUTO_EPISODES = 3 // seguidos sin tocar nada: después pregunta "¿Sigues viendo?"
        private const val MIN_EPISODE_MS = 5 * 60_000L // videos más cortos: sin aviso antes de terminar
        // 17-12: video ya empezado que se queda sin datos (stallWatch): sin llegar NADA en 6 s se reabre el mismo enlace
        // en el mismo punto (tras reabrir o cambiar, 10 s: conectar a un servidor lejano y su primera respuesta tardan);
        // llegando a gotas (menos de 1/4 de lo que pide el video), a los 12 s. 2 reaperturas por enlace y, si no, otra fuente
        const val STALL_SILENT_MS = 6_000L
        const val STALL_SILENT_AFTER_MS = 10_000L
        const val STALL_SLOW_MS = 12_000L
        const val STALL_REOPENS = 2
        // 29-12 («One Piece» T23:E6 de Mi fuente, bucket que no entregaba nada: reabierto cada 8 s durante minutos sin fin, con el
        // capítulo en otra fuente). Mi fuente sigue siendo la primera (REGLA 5), pero muerta de verdad se pasa a otra (REGLA 6)
        const val STALL_REOPENS_MINE = 3
        const val STALL_MAX_WAIT_MS = 25_000L // 25-12: lo que se está dispuesto a esperar juntando video tras una trabada
        // 05-12 (el usuario: «VisionQuest: esperé y esperé y no pasó nada, tuve que salir y volver»): vigilante de arranque
        // 19-12 (el usuario: «se demora demasiado en pasar a la otra»; reporte: un Vidara guardado que entregó la lista y
        // ningún trozo se abandonó recién a los 20 s): sin imagen a los 9 s y sin llegar NADA en los últimos 7 s → muda
        // (antes 20 s / 10 s); y el tope, 30 s (antes 45). Lento pero llegando no se toca (rescate rápido aparte)
        const val START_QUIET_MS = 9_000L
        const val CW_EVERY_MS = 20_000L // «Continuar viendo»: cada cuánto se guarda en el equipo mientras se ve (20-12)
        const val START_QUIET_GAP_MS = 7_000L
        const val START_MAX_MS = 30_000L
        // 11-12 (rescate rápido): con OTRA opción ya lista de la carrera, una que arranca lentísimo se deja antes
        const val RESCUE_CHECK_MS = 9_000L // desde aquí: si baja a menos del 70 % de lo que pide el video, se cambia
        // 25-12 (reportes: «sin imagen en 20 s» y «en 30 s»): un enlace que gotea (menos de 1/6 de lo que pide el video)
        // no va a partir nunca: a los 12 s se deja aunque no haya otra lista (antes a los 18–30 s). Si nada más sirve, se vuelve
        const val DRIP_MS = 12_000L
        const val RESCUE_MAX_MS = 18_000L // y a los 18 s sin estar lista, se cambia igual
        private const val START_SLOW_MAX_MS = 20_000L // 15-12: llegando MUY justo (< 0,85 de lo que pide), 20 s
        private const val START_UNSURE_MS = 4_000L // 29-12: sin poder medir todavía si alcanza (o alcanza justo)
        private const val START_SLOW_MS = 8_000L // Nuve+ llegando lento: lo que se junta antes de partir (antes 1,5 s)
        private const val RESCUE_WINDOW_MS = 6_000L // la velocidad se mide en los últimos ~6 s
        private const val RESCUE_DEFAULT_BPS = 2_500_000 // si el video aún no dice cuánto pide (1080p H.264 típico)
        private const val START_CHECK_MS = 2_500L
        private const val SIDE_LEAD_MS = 10_000L // a cuánto de aquí se hace el relevo de la imagen
        private const val SIDE_FULL_MS = 8_000L // lo que debe tener guardado la copia nueva para tomarlo
        private const val SIDE_MAX_MS = 150_000L
        private const val MIX_START_BPS = 8_500_000L // la mezcla parte en 1080p (~5,5 Mb/s); el 4K (~16) solo si de verdad llega
        const val START_BPS = 4_000_000L // 1.9.206: películas y series parten suponiendo 4 Mb/s (VideoStart guarda esa calidad)
        private const val NEXT_PREP_MS = 4 * 60_000L // a 4 min del final se deja listo el siguiente episodio (Prep, sin Nuve+)
        private val ES = Locale("es")
        private val SPANISH = Regex("espa|spanish|latin|castell")
        private val ENGLISH = Regex("english|ingl[eé]s")
        private val EN_AUDIO = Regex("""TYPE=AUDIO[^\n]*LANGUAGE="en""", RegexOption.IGNORE_CASE)
        private val FORCED = Regex("forced|forzad", RegexOption.IGNORE_CASE)
        // Nombres de fuentes que algunas meten en el nombre de TODAS sus pistas (no dicen nada del idioma)
        private val SOURCE_TAGS = Regex("latino ?streams|latinostream", RegexOption.IGNORE_CASE)
        private val BRACKETS = Regex("""\[[^\]]*\]""")
        private val CASTILIAN = Regex("castell|españa|espana|spain|castilian|es-es|ib[ée]ric")
        private val LATINO = Regex("lat|419|m[ée]x|-mx|-us|am[ée]rica")
    }

    private lateinit var req: JSONObject
    private lateinit var video: PlayerView
    private lateinit var subs: SubtitleView
    private lateinit var artBg: ImageView
    private lateinit var buffering: View
    private lateinit var bufLogo: ImageView
    private lateinit var bufLogoBack: ImageView
    private var logoReady = false // hay logo: la carga lo muestra (si no, el círculo)
    private var loaded = false // el video ya empezó una vez (el fondo ya no se muestra)
    // 17-12 (el usuario: «entré a un capítulo de One Piece, me dio error, puse Reintentar y funcionó: no debe marcar error
    // si funciona»): el enlace que YA mostró video en este título/episodio. Si falla al poco de partir, se vuelve a abrir
    // ese mismo (como hacía Reintentar) en vez de saltar a otra fuente o al error; y nunca se avisa /dead de un título que
    // se estaba viendo
    private var playedUrl: String? = null
    private var playedItem: String? = null
    private lateinit var loading: View
    private lateinit var spinner: View
    private lateinit var status: TextView
    private lateinit var seekHint: TextView
    private lateinit var controls: View
    private lateinit var playPause: ImageButton
    private lateinit var seek: SeekBar
    private lateinit var timeLeft: TextView
    private var timeElapsed: TextView? = null // 07-12: solo en la TV (lo visto, a la izquierda de la barra)
    private lateinit var tracksButton: View
    private lateinit var panel: View
    private lateinit var audioList: LinearLayout
    private lateinit var subsList: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var nextButton: View
    private lateinit var downloadButton: View
    // 1.9.233 (modo prueba, pedido del usuario: «poder cambiar de Mi fuente a Nuve+ y viceversa»): elegir la fuente
    private lateinit var sourceButton: View
    private val knownSources = LinkedHashMap<String, String>() // fuentes de este título/episodio: id → nombre
    private var forcedSource: String? = null // la elegida a mano: el play se pide solo con ella
    private lateinit var nextUp: TextView
    private lateinit var nextCard: NextCard // 1.9.231: fin de capítulo como Netflix
    // «Omitir intro» (02-12): el paso que escucha el sonido (huella) y el botón del capítulo que suena
    private val skipTap = SkipPrint.Tap()
    private var voiceTap = VoiceTap() // 28-12: las voces de lo que suena, para calzar los subtítulos de afuera
    private var skipIntro: SkipIntro? = null

    private var player: ExoPlayer? = null
    private var attempt = 0
    private var alternatives = 0 // enlaces que quedan después de este (de la API)
    private var nuveCached = false // el enlace de Nuve+ salió de lo guardado (no se le pidió a Nuve+)
    private var skip = 0 // opciones que se saltan sin pedirlas (Nuve+ no lo tiene: tampoco su cuenta de respaldo)
    // Carrera (1.9.172, pedido del usuario 16-11: «que reproduzca de forma instantánea»): la API manda junto con la
    // opción elegida las siguientes que el teléfono puede sacar (NetMirror, GnulaHD, VidRift y enlaces ya verificados)
    // y se prueban A LA VEZ. Las de más arriba tienen RACE_GRACE_MS de ventaja; pasado eso parte la primera lista.
    // Las que terminan de fondo quedan guardadas: si la elegida falla, se pasa a otra sin volver a la API.
    private var total = 0 // opciones en total (de la API)
    // Nuve+ de respaldo que ya vino en la 1.ª respuesta (1.9.191): si se llega a ella, sin volver a la API
    private val standby = java.util.concurrent.ConcurrentHashMap<Int, JSONObject>()
    private var planCandidate: JSONObject? = null // la 1.ª respuesta de la API, para el plan del título
    private var seenSent: String? = null // ya se avisó a la API qué fuente reprodujo este título/episodio
    private val tried: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet() // opciones ya probadas (o descartadas) en este título/episodio
    private val runs = java.util.concurrent.ConcurrentHashMap<Int, RaceRun>()
    @Volatile private var preparedForRace: Prep.Ready? = null // 1.9.343: enlace ya preparado al abrir la ficha, inyectado en la carrera
    @Volatile private var pendingSourceId: String? = null
    private var sourceId: String? = null
    private var nextPrepped = false // ya se preparó el siguiente episodio (Prep)
    private var prepTried = false // ya se miró si había un video preparado al abrir la ficha (Prep)
    private var fromPrep = false // el que suena salió de lo preparado: si falla, se empieza con la API
    // 1.9.253: tiempos para el reporte (TimingReport): desde que se tocó Reproducir (o pasó al siguiente episodio)
    private var tOpen = SystemClock.elapsedRealtime().also { VideoStart.diskRead.set(0) } // 1.9.278: lo leído del disco, desde cero
    private var tVia = "api"      // de dónde salió el enlace: preparado, guardado, plan, api, nuve (directo)
    private var tApiMs = 0L       // esperando a la API (play)
    private var tRaceMs = 0L      // sacando el enlace en la carrera de fuentes
    private var tLinkMs = -1L     // hasta tener el 1.er enlace
    private var tLinks = 0        // enlaces probados (más de 1 = falló alguno)
    private var tDone = false     // ya se anotó este título/episodio
    // 1.9.272: el tramo «del enlace a la imagen» por partes (para encontrar qué lo demora): el 1.er trozo de video que
    // llegó (cuándo, cuánto pesó y cuánto tardó en bajar) y cuándo el reproductor quedó listo para mostrar
    private var tChunkAt = -1L; private var tChunkKb = 0L; private var tChunkMs = 0L; private var tReadyAt = -1L
    // 1.9.278: cada paso del arranque (pedido del usuario: «optimización extrema»): la 1.ª lista del video (cuándo y cuánto
    // tardó en bajar), el decodificador de video (cuándo quedó listo y cuánto tardó en encenderse) y lo leído del disco
    private var tListAt = -1L; private var tListMs = 0L; private var tDecAt = -1L; private var tDecMs = 0L; private var tDiskKb = -1L
    private var sessionItem: String? = null // título/episodio de la memoria de fuentes (SourceMemory)
    private var sessionPrefer: String? = null
    private var sessionSkip: List<String> = emptyList()
    // 1.9.204 (pedido del usuario 18-11, «El deshielo» no reproducía y GnulaHD sí la tenía): la memoria de «no lo tiene»
    // (del equipo o de otros equipos) saltaba fuentes. Si NADA reproduce y algo se saltó, una última pasada solo con lo
    // saltado (fresh=1), sin repetir lo ya probado (va en disabled: tampoco se le vuelve a pedir a Nuve+)
    private var freshPass = false
    private var apiSkipped = 0
    private val pass1Sources = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var autoEpisodes = 0 // episodios seguidos que empezaron solos, sin tocar nada
    private var link: Link? = null
    // De qué fuente sale el video (lo dice la API: "VidRift", "Nuve+"…); se avisa una vez al empezar a verse
    @Volatile private var pendingSource: String? = null
    private var source: String? = null
    private var sourceShown = true
    private var position = 0L
    private var reconnects = 0
    @Volatile private var megaFresh = false
    private val megaRetries = ArrayDeque<Long>()
    private var refetched = false // ya se pidió a la API un enlace nuevo del mismo servidor (el anterior venció)
    // 1.9.268: cuándo se pidió el último enlace nuevo. Los MP4 de MovieDays vencen a los ~40 min: en una película larga
    // puede vencer más de una vez, así que pasados 10 min se puede volver a pedir uno (antes solo una vez por título)
    private var refetchedAt = 0L
    private var netFails = 0 // fallos seguidos por red (no son culpa del enlace: nunca cambian de servidor ni lo dan por caído)
    private var failed = false // quedó el aviso de error: OK/play vuelve a intentar
    private var extractFailed = false // no se pudo sacar el enlace de videoapi.la (red): no es motivo para darlo por caído
    // 1.9.264 (el usuario: «sigue pegándose, no bajes la calidad»): cada 30 s, mientras se ve con AV1 por software, va
    // al reporte de tiempos cuántas imágenes se mostraron, se botaron y cuántas veces saltó hasta la próxima imagen
    // completa (el equipo no alcanzó), con el procesador del equipo: así se sabe cuánto le falta. ≤ 1 envío cada 3 min
    @Volatile private var videoDecoder: String? = null
    private var decStats: IntArray? = null
    private val decReport: Runnable = Runnable {
        val p = player ?: return@Runnable
        val name = videoDecoder ?: return@Runnable
        if (!name.contains("dav1d", true) && (!calmDevice || decStats != null)) return@Runnable // 01-01-2027: en un equipo lento, una vez por video
        val c = p.videoDecoderCounters
        if (c != null) {
            c.ensureUpdated()
            val now = intArrayOf(c.renderedOutputBufferCount, c.droppedBufferCount, c.droppedToKeyframeCount, c.skippedOutputBufferCount, c.queuedInputBufferCount)
            val prev = decStats ?: IntArray(5)
            decStats = now
            if (p.isPlaying) {
                val f = p.videoFormat
                dev.tvchile.app.TimingReport.add(this, "decodificador", org.json.JSONObject()
                    .put("titulo", req.optString("title")).put("decodificador", name)
                    .put("mostradas", now[0] - prev[0]).put("botadas", now[1] - prev[1]).put("saltosAClave", now[2] - prev[2])
                    .put("saltadas", now[3] - prev[3]).put("entradas", now[4] - prev[4]).put("seguidas", c.maxConsecutiveDroppedBufferCount)
                    .put("fuente", source ?: "").put("suave", HostGate.ease < HostGate.FREE)
                    .put("fps", f?.frameRate ?: -1f).put("video", "${f?.width}x${f?.height}")
                    .put("abi", android.os.Process.is64Bit().let { if (it) "64" else "32" } + " " + (android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: ""))
                    .put("nucleos", Runtime.getRuntime().availableProcessors())
                    .put("chip", (if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else android.os.Build.HARDWARE) ?: "")
                    .put("liviano", androidx.media3.decoder.av1.Dav1dLight.light))
            }
        }
        window.decorView.postDelayed(decReport, 30_000)
    }
    private var nuveDeviceFail = false // 1.9.262: Nuve+ tenía el video pero este equipo no lo pudo mostrar
    private var unsure = false // NetMirror no se pudo consultar (pase, red) en algún intento: no se da el título por caído
    private var nmBusy = false // NetMirror respondió "ocupado" (bloqueo temporal por muchas peticiones): no es caído
    private var ccError: String? = null // por qué CineCalidad (Filemoon) no dio el video (ccerr, se ve en /v1/status)
    private var gnError: String? = null // por qué GnulaHD no dio el video (va a la API: gnerr, se ve en /v1/status)
    private var vrError: String? = null // por qué VidRift no dio el video (se avisa en pantalla y va a la API: vrerr)
    private var nmError: String? = null // por qué falló NetMirror
    private var lmError: String? = null // por qué falló LaMovie (se avisa una vez y se ve en /v1/status) (se muestra y va a la API en el siguiente pedido: registros)
    private var apiRetries = 0 // la API dijo "no hay enlace" (videoapi.la tardó): se reintenta antes de rendirse
    private var resumeOnStart = false // se salió de la app: al volver se sigue en el mismo punto
    private var leftAt = 0L
    private var bgKept = false // 02-12: salió de la app mientras cargaba: el video sigue cargando en pausa
    // Si queda mucho rato atrás, se suelta como antes (al volver se sigue en el mismo punto)
    private val bgRelease = Runnable { releaseInBg() }
    private fun releaseInBg() {
        if (started || !bgKept) return
        sideDrop(null)
        bgKept = false
        ui.removeCallbacks(bgRelease)
        player?.let {
            if (it.currentPosition > 0) position = it.currentPosition
            keptBps = it.videoFormat?.bitrate ?: -1
            it.release(); player = null; video.player = null
            resumeOnStart = true
        }
    }
    // 29-12: al volver a abrir el MISMO enlace se parte en la calidad que se veía: es la que está bajada en el disco
    private var keptBps = -1
    private var keptMaster: Pair<String, String>? = null // la lista principal del enlace que suena (dirección, texto)
    // Android pide memoria con la app atrás: se suelta el reproductor (lo bajado al disco queda)
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) releaseInBg()
    }
    /** Cuánto se espera con la app atrás antes de soltar el reproductor (tiene tomado el decodificador del equipo). */
    private fun bgKeepMs() = if (!loaded) BG_KEEP_MS else if (dev.tvchile.app.tv.LiveLight.weakDevice(this)) 60_000L else if (tvUi) 3 * 60_000L else BG_KEEP_MS
    private var started = false // la pantalla está visible (entre onStart y onStop). Lifecycle aún dice CREATED
                                // DENTRO de onStart: por eso al volver se quedaba cargando para siempre
    private var audioPicked = false // ya se eligió el audio de este enlace
    // Nombre de la pista latina que indicó la fuente (NetMirror/Prime trae dos "Spanish": la 1.ª es la latina)
    private var latinoHint: String? = null
    // 07-12: la latina de NetMirror ya escuchada (SpaPick) le gana a la que se supuso al sacar el enlace
    private fun latHint(): String? = SpaPick.known(link?.url) ?: latinoHint
    private var userAudio: Format? = null // audio elegido a mano: se mantiene al reconectar o cambiar de servidor
    private val stalls = ArrayDeque<Long>() // trabadas recientes (no las de un salto)
    private var lastSeekAt = 0L
    private var serverSwitches = 0
    private var resumed = false // recién vuelto a la app: si el enlace falla, venció (se pide otro del mismo servidor)
    private var dragging = false
    private var subsPicked = false // ya se pusieron los subtítulos recordados en este enlace
    private var pendingSeek: Long? = null // flecha mantenida: a dónde se va al soltarla (sin saltar en cada repetición)
    // 1.9.202: toques seguidos de ±10 s fuera de lo cargado se juntan en UN salto (antes cada toque saltaba y
    // cortaba lo que se estaba bajando para el anterior)
    private var tapTarget: Long? = null
    private val tapSeek = Runnable { tapTarget?.let { tapTarget = null; fastSeek(it) } }

    // Series: episodios desde el actual (temporada, episodio, nombre), en orden. Vacío en películas
    private data class Ep(val season: Int, val episode: Int, val title: String, val overview: String = "", val thumb: String = "",
                          val rating: Double = 0.0) // nota de IMDb del capítulo (1.9.294, pantalla de pausa)
    private var episodes: List<Ep> = emptyList()
    private var nextDismissed = false // se cerró el aviso del siguiente (quiere ver los créditos)
    private var countdown = 0
    private val prefs by lazy { getSharedPreferences("player", MODE_PRIVATE) }
    private var speed = 1f // velocidad elegida en el reproductor (06-12)
    private val tvUi by lazy { PlayerOptions.tvUi(this) } // 06-12: controles de la TV (A2) o del celular (Netflix)
    // 1.9.231 (pedido del usuario: «recordar el idioma por serie»): en una serie, el audio y los subtítulos elegidos a
    // mano se guardan SOLO para esa serie (prefs `trackshow`, «<id>.audioLang»…); una serie sin elección propia usa la
    // general (la de las películas y lo elegido antes de esta versión)
    private val showPrefs by lazy { getSharedPreferences("trackshow", MODE_PRIVATE) }
    private val showKey: String? get() = req.optString("path").takeIf { it.startsWith("/series/") }?.substringAfter("/series/")?.substringBefore('/')?.takeIf { it.isNotEmpty() }
    private fun trackPref(key: String, def: String? = null): String? {
        val k = showKey
        if (k != null && showPrefs.contains("$k.$key")) return showPrefs.getString("$k.$key", def)
        return prefs.getString(key, def)
    }
    private fun saveTrackPrefs(vararg kv: Pair<String, String>) {
        val k = showKey
        if (k != null) showPrefs.edit().apply { kv.forEach { (a, b) -> putString("$k.$a", b) } }.apply()
        else prefs.edit().apply { kv.forEach { (a, b) -> putString(a, b) } }.apply()
    }
    // 1.9.209 (pedido del usuario 18-11): los textos que delatan la fuente o el servidor («Fuente: …», «Probando otro
    // servidor…», «Buscando en GnulaHD…», las personas de un torrent…) solo salen con Configuración → Modo prueba →
    // «Mostrar fuentes y servidores». Sin eso, la pantalla de carga queda limpia (solo el logo o el círculo)
    private val showSources get() = prefs.getBoolean("testMode", false) && prefs.getBoolean("showSources", false)
    private fun dbg(text: String, normal: String = "") = if (showSources) text else normal
    // Permiso para mostrar el aviso de la descarga (Android 13+); si lo niegan, la descarga igual funciona
    private val askNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val ui = Handler(Looper.getMainLooper())
    private val downloads = Executors.newFixedThreadPool(6) // conexiones a la vez para los trozos de un HLS
    private var prefetcher = HlsPrefetcher() // trozos siguientes bajados por adelantado (uno nuevo por enlace)
    private var readAhead: ReadAhead? = null // minutos siguientes al disco (1.9.195)
    private var nuveList: Any? = null // Nuve+ en HLS: la última lista pasada al adelanto (1.9.208)
    private val hideControls = Runnable { setControls(false) }
    private val hideHint = Runnable { seekHint.visibility = View.GONE }
    private val countdownTick = object : Runnable {
        override fun run() {
            val ep = nextEp() ?: return
            if (countdown <= 0) {
                // ¿Sigues viendo? Tras 3 episodios seguidos sin tocar nada, no sigue solo (nadie mira: no se gastan
                // reproducciones de las cuentas ni peticiones). OK (o tocar el aviso) sigue
                if (autoEpisodes >= MAX_AUTO_EPISODES) {
                    nextCard.setPrompt("¿Sigues viendo?"); nextCard.setPlayText("Siguiente episodio"); nextCard.setFill(0f)
                    return
                }
                autoEpisodes++
                return playEpisode(ep)
            }
            nextCard.setPlayText("Siguiente en $countdown")
            nextCard.setFill(1f - countdown.toFloat() / NEXT_COUNTDOWN)
            countdown--
            ui.postDelayed(this, 1000)
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            cwTick()
            // Torrent cargando: cuánta gente y a qué velocidad (para que se vea que avanza)
            if (link?.torrent != null && player?.playbackState == Player.STATE_BUFFERING) Torrent.statusText()?.takeIf { showSources }?.let { showStatus(it) }
            ui.postDelayed(this, 500)
        }
    }

    // 20-12 (el usuario: «en Continuar viendo se queda atrasado, debería guardar de inmediato lo que se está viendo,
    // aunque se vea poco»): apenas el video se ve (y al pasar a otro capítulo) queda en «Continuar viendo» y se manda al
    // perfil; mientras sigue sonando se guarda cada 20 s solo en el equipo (0 peticiones); al salir, como siempre.
    // Consumo: 1 petición más por título o capítulo abierto (la del comienzo).
    private var cwKey: String? = null
    private var cwAt = 0L
    private var cwPlayed = false // el video llegó a verse (lo que nunca se vio no entra a «Continuar viendo»)
    private fun cwTick() {
        if (!req.optBoolean("native") || req.optBoolean("live")) return
        val p = player ?: return
        if (!p.isPlaying) return // sonando = se está viendo (no mientras carga)
        val key = req.optString("path") + ":" + req.optInt("season") + ":" + req.optInt("episode")
        val now = SystemClock.elapsedRealtime()
        val first = key != cwKey
        if (!first && now - cwAt < CW_EVERY_MS) return
        cwKey = key; cwAt = now; cwPlayed = true
        val dur = p.duration.takeIf { it > 0 } ?: 0L
        runCatching { dev.tvchile.app.tv.ContinueWatching.save(this, req, p.currentPosition, dur, push = first) }
    }

    // ua: el agente con que se pide el video. Los enlaces "atados" de videoapi.la (i=0.3) solo responden al MISMO
    // agente con que se abrió su reproductor (con otro: 403); por eso se sacan y se reproducen con DESKTOP_UA
    private class ApiError(val status: Int, val code: String?, message: String) : Exception(message)

    // player: el reproductor de videoapi.la del que salió (para pedir otro servidor si este se traba)
    // torrent: Peerflix (Torrent.kt): el video sale del archivo que va bajando el teléfono, no de una dirección
    // nuve: la cuenta de Nuve+ de la que salió (el video va por UNA conexión y, si falla, se vuelve a pedir)

    private data class Link(val url: String, val hls: Boolean, val headers: Map<String, String>, val ua: String = UA, val player: String? = null, val torrent: Torrent.Stream? = null, val nuve: String? = null, val drm: org.json.JSONObject? = null, val latino: String? = null, val telegram: Telegram.FileInfo? = null, val spoken: String? = null, val mix: Mix? = null)
    /** El video es de una copia en inglés y el sonido, de [latino], corrido [offMs] (LatinMix, prueba del 29-12). */
    // [reversed] (29-12, el usuario: «siempre debe usar el mejor video, si cambio a inglés y en español la calidad es mejor usa el
    // video de español y el audio inglés»): el video es el de la copia latina y [latino] es la copia de donde sale el sonido en inglés
    private class Mix(val latino: Link, val offMs: Long, val name: String, val height: Int, val reversed: Boolean = false, val english: Boolean = false) {
        /** Cuánto cambia la hora respecto de la copia latina. */
        val shift get() = if (reversed) 0L else offMs
    }

    // Una opción de la carrera sacándose de fondo (en su propio hilo: los pedidos no se pueden cortar a la mitad)
    private class RaceRun(val entry: JSONObject) {
        val at = SystemClock.elapsedRealtime()
        @Volatile var done = false
        @Volatile var link: Link? = null
        // CineCalidad (02-12): el sitio ya confirmó que tiene la película (falta abrir el reproductor de Filemoon)
        @Volatile var found = false
        val source: String? get() = entry.optString("source").ifEmpty { null }
        val sourceId: String? get() = entry.optString("sourceId").ifEmpty { null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HostGate.init(this) // 29-12: cuántas conexiones acepta cada servidor
        HostSpeed.init(this) // 16-12: lo que entregó cada servidor (calidad con que se parte)
        req = JSONObject(intent.getStringExtra(EXTRA_REQUEST) ?: "{}")
        if (!req.optBoolean("live")) NetTrace.begin(tOpen) // 12-12: tiempos de red del arranque (reporte «reproducir»)
        NetMirror.init(this)
        SlowHosts.init(this) // 11-12: servidores que hace poco no arrancaron (quedan para después)
        Gnula.init(this) // 19-12: la página de cada título en GnulaHD (se salta la búsqueda en el sitio)
        CineCalidad.init(this) // 20-12: si el camino rápido de Filemoon da la dirección falsa, la ventana parte al instante
        Nuve.init(getSharedPreferences("nuvebad", MODE_PRIVATE)) // enlaces de Nuve+ que este equipo no puede mostrar
        position = (req.optDouble("start", 0.0) * 1000).toLong().coerceAtLeast(0) // Continuar viendo
        episodes = req.optJSONArray("episodes")?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { e -> Ep(e.optInt(0), e.optInt(1), e.optString(2), e.optString(3), e.optString(4), e.optDouble(5, 0.0)) } }
        }.orEmpty()
        loadAllEpisodes()
        // Android cerró la app mientras estaba en otra: se sigue donde quedó, con el mismo servidor
        savedInstanceState?.let {
            position = it.getLong("position", position)
            attempt = it.getInt("attempt", attempt)
            // Ya había pasado a otro episodio: sigue en ese
            if (it.containsKey("season")) req.put("season", it.getInt("season")).put("episode", it.getInt("episode")).put("title", it.getString("title"))
        }
        pendingProgress = null
        // Siempre horizontal (también en equipos que no respetan el manifiesto); gira entre los dos lados horizontales
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Toda la pantalla, también la franja de la cámara (en "Completa" el video queda centrado y no la toca)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContentView(R.layout.activity_player)
        video = findViewById(R.id.video)
        subs = findViewById(R.id.subs)
        artBg = findViewById(R.id.artBg)
        buffering = findViewById(R.id.buffering)
        bufLogo = findViewById(R.id.bufLogo)
        bufLogoBack = findViewById(R.id.bufLogoBack)
        subs.setUserDefaultStyle() // tamaño y estilo de subtítulos del sistema (Accesibilidad)
        subs.setUserDefaultTextSize()
        ext = ExtSubs(this, subs, voiceTap, { player?.currentPosition ?: 0L }, { k -> subfit(k, null) }, { b -> Bg.thread("subs-comparte") { runCatching { subfit(null, b) } } }, { t -> subsApi("subtr", "", JSONObject().put("title", req.optString("title")).put("texts", JSONArray(t)), 45_000) }) { s, n -> extStatus(s, n) }
        video.subtitleView?.visibility = View.GONE
        loading = findViewById(R.id.loading)
        spinner = findViewById(R.id.spinner)
        status = findViewById(R.id.status)
        seekHint = findViewById(R.id.seekHint)
        // 06-12: controles de la TV (diseño A2) o del celular (como Netflix)
        findViewById<android.view.ViewStub>(R.id.controlsStub).apply {
            layoutResource = if (tvUi) R.layout.player_controls_tv else R.layout.player_controls_phone
        }.inflate()
        controls = findViewById(R.id.controls)
        if (tvUi) (controls.parent as View).addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) v.post { fitTvControls(r - l, b - t) }
        }
        playPause = findViewById(R.id.playPause)
        seek = findViewById(R.id.seek)
        timeLeft = findViewById(R.id.remaining)
        timeElapsed = findViewById(R.id.elapsed)
        tracksButton = findViewById(R.id.tracksButton)
        panel = findViewById(R.id.panel)
        audioList = findViewById(R.id.audioList)
        subsList = findViewById(R.id.subsList)
        titleView = findViewById(R.id.title)
        nextButton = findViewById(R.id.nextButton)
        downloadButton = findViewById(R.id.downloadButton)
        sourceButton = findViewById(R.id.sourceButton)
        findViewById<View>(R.id.nextUp).visibility = View.GONE // el aviso viejo (antes de la 1.9.231)
        nextCard = NextCard(this, findViewById(R.id.root))
        nextUp = nextCard.play
        nextCard.credits.setOnClickListener { dismissNext() }

        showTitle()
        setupControls()
        controls.visibility = View.GONE // hasta que cargue
        showArt()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    locked -> showLockOverlay() // bloqueada: Atrás no saca del video (como Netflix)
                    findViewById<View>(R.id.epsPanel).visibility == View.VISIBLE -> closeEpisodes()
                    SpeedPanel.of(findViewById(R.id.root)) != null -> closeSpeed()
                    panel.visibility == View.VISIBLE -> closePanel()
                    // Atrás con el aviso del siguiente: se queda viendo los créditos (si ya terminó, sale)
                    nextCard.shown -> {
                        dismissNext()
                        if (player?.playbackState == Player.STATE_ENDED) finish()
                    }
                    // Atrás con los controles a la vista los cierra y sigue la película (1.9.172, pedido del usuario 16-11);
                    // un segundo Atrás, ya sin controles, sale del reproductor. Si falló, sale de una
                    controls.visibility == View.VISIBLE && loaded && !failed -> setControls(false)
                    else -> finish()
                }
            }
        })
        showStatus("") // sin texto: solo el logo (o el círculo)
        load()
    }

    // ---------- Pedir el enlace a la API ----------

    private fun apiUrl(action: String): String {
        val path = req.getString("path") // "/movies/tt123" o "/series/tt123"
        val ep = if (req.has("season")) "/${req.getInt("season")}/${req.getInt("episode")}" else ""
        return "${req.getString("api").trimEnd('/')}/v1$path/$action$ep"
    }

    private fun load() {
        failed = false
        showStatus(if (netFails > 0) "Reconectando…" else if (attempt == 0) "" else dbg("Probando otro servidor…"))
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { fetchLink() } }
            result.onSuccess { l -> netFails = 0; apiRetries = 0; if (l != null) play(l) else next() }
                .onFailure { e ->
                    // "No hay ningún enlace" suele ser videoapi.la lento: se reintenta 2 veces (2 s y 4 s)
                    // 1.9.203: 1 reintento a los 1,5 s (antes 2, a los 2 y 4 s: hasta 6 s de espera antes de avisar)
                    if (e is ApiError && e.code == "unavailable" && apiRetries < 1) {
                        apiRetries++
                        delay(1500L)
                        if (!isFinishing) load()
                        return@onFailure
                    }
                    apiRetries = 0
                    // Sin conexión o la API tardó: se reintenta solo, esperando cada vez más
                    if (e is IOException && netFails < NET_RETRIES) {
                        netFails++
                        showStatus("Reconectando…")
                        delay(backoff())
                        if (!isFinishing) load()
                    } else {
                        netFails = 0
                        // 17-12: definitivo (sin «Reintentar» solo): la API dijo que no queda ningún enlace y lo probado antes
                        // también dijo que no lo tiene, o las cuentas llegaron a su límite. Si la API no contestó, no
                        val definitive = e is ApiError && playedItem != itemKey() &&
                            (e.code == "limited" || (e.code == "unavailable" && !extractFailed && !unsure))
                        // 12-12: con internet en la casa, lo que no contestó fue la API: no es «sin conexión»
                        fail(if (e is IOException && !homeOnline()) "Sin conexión a internet. Pulsa OK para reintentar." else if (showSources) e.message ?: "No se pudo reproducir" else "No se pudo reproducir este título", definitive)
                    }
                }
        }
    }

    private fun backoff() = minOf(15_000L, 1000L shl (netFails - 1).coerceAtMost(4))

    // El enlace de este intento (o null si no sirve). Lanza excepción si la API responde un error (ej. límite)
    private fun fetchLink(): Link? {
        // Canal "En vivo": enlace m3u8 directo, no se pide nada a la API
        req.optString("directUrl").takeIf { it.isNotEmpty() }?.let { u ->
            alternatives = 0
            // Mega (mega:<id>): el enlace con token se saca aquí, en el equipo, con la página de mega.cl (Mega.kt)
            if (Mega.isMega(u)) {
                ui.post { showStatus("Conectando con ${req.optString("name").ifEmpty { "Mega" }}…") }
                val fresh = megaFresh
                megaFresh = false
                val m = runBlocking { Mega.resolve(this@PlayerActivity, Mega.idOf(u), fresh) }
                    ?: throw Exception("No se pudo abrir la señal (solo se ve desde Chile)")
                return Link(m, true, Mega.headers(), Mega.UA)
            }
            // Canal simulado 24/7 (sim:<nombre>, 29-11): el capítulo que va según el reloj, desde su segundo. Al terminar ese
            // capítulo se cierra la pantalla completa y En vivo del celular sigue con el siguiente (al segundo que va)
            if (dev.tvchile.app.tv.SimChannel.isSim(u)) {
                val pl = runBlocking { dev.tvchile.app.tv.SimChannel.plan(this@PlayerActivity, u) }
                    ?: throw Exception("No se pudo abrir el canal")
                position = pl.startMs
                return Link(pl.urls[0], pl.urls[0].contains(".m3u8", true), pl.headers, pl.ua ?: UA)
            }
            // page:<url>: canal cuyo m3u8 cambia de servidor; se busca el actual en el equipo (LiveResolve.kt)
            if (LiveResolve.isPage(u)) {
                ui.post { showStatus("Conectando con ${req.optString("name").ifEmpty { "el canal" }}…") }
                val fresh = megaFresh
                megaFresh = false
                val m = runBlocking { LiveResolve.resolve(this@PlayerActivity, LiveResolve.pageOf(u), fresh) }
                    ?: throw Exception("No se pudo abrir la señal del canal")
                return Link(m, true, LiveResolve.headers(LiveResolve.pageOf(u)), LiveResolve.UA)
            }
            // Cabeceras y UA opcionales (p. ej. Mega/Mediastream: Referer propio y UA de navegador)
            val dh = mutableMapOf<String, String>()
            req.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> dh[k] = h.getString(k) } }
            val dua = req.optString("directUa").ifEmpty { UA }
            // DRM del canal en vivo (ClearKey/Widevine/PlayReady), si trae (1.9.85)
            return Link(u, u.contains(".m3u8", true), dh, dua, drm = req.optJSONObject("drm"))
        }
        // Video ya preparado al abrir la ficha (Prep, 1.9.175): se usa directo, sin esperar a la API ni a las fuentes.
        // Nunca es de Nuve+. Si falla, next() vuelve a empezar con la API desde la opción 0
        if (attempt == 0 && !prepTried && forcedSource == null) {
            prepTried = true
            // Se tocó Reproducir mientras se preparaba: se espera esa preparación (no se hace otra igual desde cero)
            Prep.await(itemKey(), 10_000L)
            // 1.9.189: si no hay uno recién preparado, el último enlace que se vio bien (salir y volver a entrar: al instante)
            val ready = Prep.take(itemKey())?.also { tVia = "preparado" } ?: Prep.lastGood(this, itemKey())?.also { tVia = "guardado" }
            // 1.9.343 (pedido del usuario 03-12: «CineCalidad tiene prioridad sobre GnulaHD»): CineCalidad no se puede
            // preparar al abrir la ficha (abre una ventana al tocar Reproducir), pero tiene más prioridad que GnulaHD y el
            // resto (solo debajo de Mi fuente y NetMirror). Si lo preparado es de MENOR prioridad y es una PELÍCULA que no
            // está fijada a mano, NO se usa directo: se corre la carrera (que SÍ incluye CineCalidad) y el enlace ya
            // preparado se inyecta en ella (runRaceInner): gana al instante solo si CineCalidad no tiene la película
            // 30-12 (el usuario: «que parta lo más rápido posible»): lo que ya se VIO bien hace poco (salir y volver a entrar) no
            // vuelve a esperar la carrera por CineCalidad: cuando se vio, ya ganó (1.9.333: «lo que se vio bien manda»). Antes cada
            // vuelta a una película pasaba por la API y la carrera (1,5–8 s) aunque el enlace estuviera listo
            val ccMayOutrank = ready != null && tVia != "guardado" && !req.has("season") && SourceMemory.pinned(this, showKey()) == null &&
                ready.sourceId != "mifuente" && ready.sourceId != "netmirror" && ready.sourceId != "cinecalidad" &&
                !CineCalidad.windowUnlikely() && // 25-12: en este equipo Filemoon no viene entregando el video: no se la espera
                "cinecalidad" !in SourceMemory.skipped(this, itemKey()) && // CineCalidad ya dijo «no la tengo»: se usa lo preparado directo
                // 12-12: un evento de lucha libre o MMA nunca está en CineCalidad (la API ya no la ofrece): lo preparado, directo
                !CC_NEVER.containsMatchIn(req.optString("name").ifEmpty { req.optString("title") })
            if (ready != null && !ccMayOutrank) {
                fromPrep = true
                pendingSource = ready.source
                pendingSourceId = ready.sourceId
                latinoHint = ready.latino
                return Link(ready.url, ready.hls, ready.headers, ready.ua, ready.player, latino = ready.latino)
            }
            if (ready != null) {
                preparedForRace = ready // se inyecta en la carrera como opción ya resuelta de su fuente (gana al instante si CineCalidad no lo tiene)
            } else if (!tgGaveUp && Prep.telegramFor(this, itemKey()) != null) {
                // 05-12: Mi fuente en Telegram ya ubicada: directo a Telegram, sin la API (1,2–3,6 s menos). Si falla, la API
                val (t, src, sid) = Prep.telegramFor(this, itemKey())!!
                fromPrep = true; tVia = "telegram guardado"
                pendingSource = src; pendingSourceId = sid
                return resolveTelegram(t) ?: run { Prep.forgetTelegram(this, itemKey()); null }
            } else if (!Prep.onlyNuve(itemKey())) {
                // 1.9.190: el plan guardado de este título (qué fuentes lo tienen): la carrera parte ya, sin esperar a la API
                Prep.fromPlan(this, itemKey(), showKey())?.let { p ->
                    fromPrep = true; tVia = "plan"
                    pendingSource = p.source
                    pendingSourceId = p.sourceId
                    latinoHint = p.latino
                    return Link(p.url, p.hls, p.headers, p.ua, latino = p.latino)
                }
            }
        }
        val maxq = maxQuality()
        // nm=1 / np=1: esta versión sabe sacar NetMirror (NetMirror.kt) y NasriPlay (NasriPlay.kt) desde el teléfono
        // pf=1: y reproducir los torrents latinos de Peerflix (Torrent.kt). Solo en equipos ARM (el motor de torrents
        // viene solo para ARM: casi todos los celulares y TV)
        // nv=1: y pedirle los enlaces a Nuve+ desde la casa (Nuve.kt): la API ya no le pide nada a Nuve+
        // vr=1: y sacar VidRift (audio dual latino + inglés) desde el teléfono (VidRift.kt)
        // gn=1: y sacar el enlace de GnulaHD (Vidara 1080p / Savefiles) desde el teléfono (Gnula.kt)
        // va=1 (1.9.203): y sacar videoapi.la en la carrera, a la vez que las demás (Videoapi.kt)
        // md=1 (1.9.272): y sacar el MP4 de MovieDays en la carrera (MovieDays.kt): el play de la API ya no lo espera
        val q = StringBuilder("?attempt=$attempt&maxq=$maxq&codecs=${codecs()}&nm=1&np=1&nv=1&vr=1&gn=1&cc=1&lm=1&va=1&md=1&tg=2&hs=3") // cc=1 (02-12): sabe sacar CineCalidad (Filemoon); tg=1 (01-12): sabe ver Mi fuente en Telegram
        if (Torrent.supported) q.append("&pf=1")
        // Configuración → "Probar VidRift primero": en este equipo VidRift va antes que Nuve+
        if (prefs.getBoolean("vrFirst", false)) q.append("&vrfirst=1")
        // Pantalla 4K: los códecs que el equipo decodifica en 4K (sin esto la API nunca elige 4K)
        if (maxq >= 2160) uhdCodecs().takeIf { it.isNotEmpty() }?.let { q.append("&uhd=").append(it) }
        req.optString("key").takeIf { it.isNotEmpty() }?.let { q.append("&key=").append(URLEncoder.encode(it, "UTF-8")) }
        // Memoria de fuentes (1.9.172): la que ya funcionó en este título va primera y las que no lo tienen se saltan.
        // Se fija una vez por título/episodio: así el número de cada opción (attempt) no cambia a mitad de camino
        val item = itemKey()
        if (sessionItem != item) {
            sessionItem = item
            slowFallbacks.clear()
            // Al preparar, ninguna otra fuente lo tenía: directo a Nuve+ (sin repetir la carrera). Si Nuve+ tampoco, sigue el resto
            sessionPrefer = if (Prep.onlyNuve(item)) "app.nuvehub.plus" else SourceMemory.preferred(this, showKey())
            sessionSkip = SourceMemory.skipped(this, item)
            tried.clear(); runs.clear(); total = 0; standby.clear()
            freshPass = false; apiSkipped = 0; pass1Sources.clear()
            tgGaveUp = false
        }
        // Fuente elegida a mano (modo prueba): todas las demás conocidas quedan fuera de este play
        val forcedOff = forcedSource?.let { f -> knownSources.keys.filter { it != f } }.orEmpty()
        if (forcedSource != null) sessionPrefer = forcedSource
        val deadPrep = prepDead?.takeIf { it.first == item && !freshPass && forcedSource == null }?.second
        val dis = (req.optString("disabled").split(',') + (if (forcedSource != null) forcedOff else sessionSkip) + (if (freshPass) pass1Sources.toList() else emptyList()) + listOfNotNull(deadPrep))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (freshPass) q.append("&fresh=1")
        if (dis.isNotEmpty()) q.append("&disabled=").append(URLEncoder.encode(dis.joinToString(","), "UTF-8"))
        sessionPrefer?.let { q.append("&prefer=").append(URLEncoder.encode(it, "UTF-8")) }
        // 02-12: elegida a mano (ahora o antes, fijada): va primera también delante de NetMirror
        if (forcedSource != null || (sessionPrefer != null && sessionPrefer == SourceMemory.pinned(this, showKey()))) q.append("&pin=1")
        nmError?.let { q.append("&nmerr=").append(URLEncoder.encode(it.take(200), "UTF-8")) }
        nmError = null // se avisa una vez (antes se repetía en cada intento siguiente)
        vrError?.let { q.append("&vrerr=").append(URLEncoder.encode(it.take(200), "UTF-8")) }
        vrError = null
        gnError?.let { q.append("&gnerr=").append(URLEncoder.encode(it.take(200), "UTF-8")) }
        ccError?.let { q.append("&ccerr=").append(URLEncoder.encode(it.take(200), "UTF-8")) }
        gnError = null
        lmError?.let { q.append("&lmerr=").append(URLEncoder.encode(it.take(200), "UTF-8")) }
        lmError = null
        // 1.9.191: la carrera falló y lo que sigue es Nuve+, cuyos datos ya vinieron: directo, sin volver a la API
        val sb = standby.remove(attempt)
        if (sb != null) tVia = "nuve directo"
        val r = if (sb != null) JSONObject().put("nuve", sb.getJSONObject("nuve")).put("source", sb.optString("source"))
            .put("sourceId", sb.optString("sourceId")).put("attempt", attempt).put("remaining", (total - attempt - 1).coerceAtLeast(0))
        else {
            val tA = SystemClock.elapsedRealtime()
            // 31-12: sin nada preparado, la respuesta se lee por partes: lo que la API adelanta se va sacando ya (askInParts)
            val inParts = attempt == 0 && !freshPass && forcedSource == null && prepDead?.first != item
            val got = try { if (inParts) askInParts(apiUrl("play") + q + "&stream=1") else httpGet(apiUrl("play") + q) } finally { tApiMs += SystemClock.elapsedRealtime() - tA }
            if (got == null) { // ganó una adelantada (Mi fuente o NetMirror): si falla, next() empieza con la API
                fromPrep = true; tVia = "adelantada"
                return earlyWin!!.let { w -> pendingSource = w.source; pendingSourceId = w.sourceId; latinoHint = w.link?.latino; w.link }
            }
            val (code, body) = got
            fillStage(0.15f)
            if (!fromPrep) tVia = "api"
            val j = JSONObject(body)
            if (code != 200) throw ApiError(code, j.optJSONObject("error")?.optString("code"), j.optJSONObject("error")?.optString("message") ?: "Error $code")
            j.optJSONArray("standby")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { e -> if (e.optJSONObject("nuve") != null) standby[e.optInt("attempt")] = e } }
            noteSources(j)
            SideSubs.notePlay(j)
            // Qué fuentes entraron en esta pasada (para no repetirlas en la última) y cuántas saltó la API por memoria
            if (!freshPass) {
                j.optString("sourceId").ifEmpty { null }?.let { pass1Sources.add(it) }
                j.optJSONArray("race")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.optString("sourceId")?.ifEmpty { null }?.let { pass1Sources.add(it) } }
                j.optJSONArray("standby")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.optString("sourceId")?.ifEmpty { null }?.let { pass1Sources.add(it) } }
                apiSkipped = maxOf(apiSkipped, j.optJSONArray("skipped")?.length() ?: 0)
            }
            j
        }
        alternatives = r.optInt("remaining", 0)
        pendingSource = r.optString("source").ifEmpty { null }
        latinoHint = null // solo la pone NetMirror, para su propio enlace
        total = attempt + alternatives + 1
        pendingSourceId = r.optString("sourceId").ifEmpty { null }
        if (attempt == 0 && sb == null) planCandidate = r // 1.9.190: se guarda al verse bien (la próxima vez parte sin la API)
        // Carrera: la elegida y las siguientes, a la vez (no con Nuve+, torrents ni videoapi.la: esas van solas)
        // 1.9.203: videoapi.la elegida también va en la carrera (su reproductor se abre desde la carrera)
        if (r.has("race")) {
            r.optJSONObject("extract")?.let { x -> r.put("videoapi", JSONObject().put("player", x.optString("player"))) }
                ?: r.optString("videoapiPlayer").takeIf { it.isNotEmpty() }?.let { pl -> r.put("videoapi", JSONObject().put("url", r.optString("url")).put("player", pl)) }
        }
        // 1.9.203 («deben en paralelo buscarse fuentes, nada debe frenar a nada»): siempre en carrera, también Nuve+ y torrents
        // Mi fuente en Telegram (01-12): va sola, sin carrera (REGLA 5: Mi fuente siempre primero si lo tiene). La 1.ª vez
        // en un equipo entra solo a Telegram (la API aprueba) y tarda unos segundos; si falla, la siguiente opción
        r.optJSONObject("telegram")?.let { return resolveTelegram(it) }
        r.optJSONArray("race")?.takeIf { raceable(r) }?.let { return runRace(r, it) }
        val headers = mutableMapOf<String, String>()
        r.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.getString(k) } }
        // NetMirror: se saca aquí, desde el teléfono (su pase no se da a servidores). La 1.ª vez el pase tarda ~40 s
        r.optJSONObject("netmirror")?.let { nm ->
            extractFailed = false
            if (NetMirror.needsPass(nm.optString("base").trimEnd('/'))) ui.post { showStatus("Preparando el video (la primera vez tarda un poco)…") }
            val v = try {
                NetMirror.video(nm)
            } catch (e: NetMirror.Busy) {
                // Ocupado (bloqueo temporal): pasa a otra fuente; si no hay, al final se avisa "servidores saturados"
                nmBusy = true
                nmError = null
                return null
            } catch (e: NetMirror.NotFound) {
                nmError = e.message
                SourceMemory.notHave(this, itemKey(), "netmirror")
                return null // no lo tiene o no trae latino: la siguiente alternativa
            } catch (e: Exception) {
                nmError = e.message ?: e.javaClass.simpleName
                extractFailed = true
                unsure = true
                return null
            }
            latinoHint = v.latinoName
            return Link(v.url, true, v.headers, NetMirror.UA)
        }
        // MovieDays (1.9.272): la opción elegida es MovieDays: el MP4 se saca aquí (2 pedidos chicos)
        r.optJSONObject("moviedays")?.let { md ->
            extractFailed = false
            return try { Link(MovieDays.resolve(md), false, emptyMap(), MovieDays.UA) }
            catch (e: Exception) { playErrors.add("MovieDays: ${e.message?.take(60)}"); unsure = true; null }
        }
        // NasriPlay: se saca aquí, desde el teléfono (el servidor no alcanza nsrplay). Enlace directo de vimeos (libre)
        r.optJSONObject("nasriplay")?.let { np ->
            extractFailed = false
            val url = try {
                NasriPlay.resolve(np)
            } catch (e: NasriPlay.NotFound) {
                return null // no lo tiene en latino: la siguiente alternativa
            } catch (e: Exception) {
                extractFailed = true
                unsure = true
                return null
            }
            return Link(url, true, emptyMap(), UA)
        }
        // VidRift: m3u8 con audio dual (latino + inglés), sacado desde el teléfono. Sin latino: la siguiente opción
        r.optJSONObject("vidrift")?.let { vr ->
            extractFailed = false
            ui.post { showStatus(dbg("Buscando en VidRift (latino + inglés)…")) }
            val v = try {
                VidRift.resolve(vr)
            } catch (e: VidRift.NotFound) {
                SourceMemory.notHave(this, itemKey(), "vidrift")
                vidriftFailed("VidRift ${e.message}")
                return null // no lo tiene o no trae latino: la siguiente alternativa
            } catch (e: Exception) {
                vidriftFailed("VidRift falló: " + (e.message ?: e.javaClass.simpleName))
                extractFailed = true
                unsure = true
                return null
            }
            return Link(v.url, true, v.headers, VidRift.UA)
        }
        // GnulaHD: se busca y se saca el enlace aquí, desde la casa (a los servidores GnulaHD no les muestra el sitio)
        r.optJSONObject("gnula")?.let { gn ->
            extractFailed = false
            ui.post { showStatus(dbg("Buscando en GnulaHD (latino)…")) }
            val v = try {
                gnulaResolve(gn)
            } catch (e: Gnula.NotFound) {
                SourceMemory.notHave(this, itemKey(), "gnula")
                gnError = "GnulaHD ${e.message}"
                return null // no lo tiene en latino: la siguiente alternativa
            } catch (e: Exception) {
                gnError = "GnulaHD falló: " + (e.message ?: e.javaClass.simpleName)
                extractFailed = true
                unsure = true
                return null
            }
            return Link(v.url, v.hls, v.headers, v.ua, latino = v.latino)
        }
        // CineCalidad (02-12): su Filemoon se abre aquí, en una ventana escondida (CineCalidad.kt)
        r.optJSONObject("cinecalidad")?.let { cc ->
            extractFailed = false
            ui.post { showStatus(dbg("Buscando en CineCalidad (Filemoon)…")) }
            return resolveCineCalidad(cc) ?: run { if (ccError?.startsWith("CineCalidad falló") == true) { extractFailed = true; unsure = true }; null }
        }
        // REGLA 6 (02-12): el video guardado en su servidor (Filemoon/Vidara/Savefiles), sin pasar por el sitio
        r.optJSONObject("hoster")?.let { h -> extractFailed = false; return resolveHoster(h) ?: run { extractFailed = true; null } }
        // Nuve+: la lista y la redirección se piden desde aquí (la casa), solo ahora que se tocó Reproducir (Nuve.kt)
        r.optJSONObject("nuve")?.let { nv ->
            extractFailed = false
            val base = nv.getString("base")
            // Cuenta descansando (avisó límite o rechazó): no se le pide nada; la siguiente opción (el respaldo)
            if (Nuve.paused(prefs, base)) {
                unsure = true
                return null
            }
            val v = try {
                nuveCached = Nuve.cached(nv)
                nuveInfo = nv
                Nuve.video(nv, Nuve.Device(maxq, has(MimeTypes.VIDEO_H265), av1Ok(),
                    has(MimeTypes.VIDEO_DOLBY_VISION), uhdCodecs().contains("h265")))
            } catch (e: Nuve.NotFound) {
                // Nuve+ no lo tiene: la cuenta de respaldo tampoco (es el mismo catálogo). Se salta sin pedírselo
                playErrors.add("Nuve+: no lo tiene (${e.message?.take(60)})")
                nuveSaidNo = true
                skip = nv.optInt("next", 0)
                return null
            } catch (e: Exception) {
                playErrors.add("Nuve+: ${e.javaClass.simpleName} ${e.message?.take(60)}")
                // Límite o cuenta rechazada: descansa y se avisa a la API. Sin red: solo la siguiente opción
                if (e is Nuve.Limited || e is Nuve.Rejected) {
                    Nuve.pause(prefs, base, e is Nuve.Rejected)
                    reportNuve(nv.optInt("slot", 0), if (e is Nuve.Rejected) "rejected" else "limit")
                }
                extractFailed = true
                unsure = true
                return null
            }
            return Link(v.url, v.hls, v.headers, Nuve.UA, nuve = base)
        }
        // LaMovie: torrent dual latino+inglés 1080p, lo saca la app desde la casa y se reproduce con Peerflix
        r.optJSONObject("lamovie")?.let { lm ->
            extractFailed = false
            val magnet = try {
                LaMovie.resolve(lm)
            } catch (e: LaMovie.NotFound) {
                lmError = e.message
                return null // no lo tiene o sin dual: la siguiente alternativa
            } catch (e: Throwable) {
                lmError = e.message ?: e.javaClass.simpleName
                extractFailed = true
                unsure = true
                return null
            }
            val stream = try {
                val cands = Torrent.candidatesFromMagnet(magnet.uri, magnet.title)
                ui.post { showStatus("Buscando el video…") }
                Torrent.open(this, cands, { !isFinishing && !isDestroyed }) { t -> ui.post { showStatus(t) } }
            } catch (e: Torrent.NotFound) {
                return null
            } catch (e: Throwable) {
                extractFailed = true
                unsure = true
                return null
            }
            return Link("torrent://${stream.hash}/${stream.fileIdx}", false, emptyMap(), UA, torrent = stream)
        }
        // Peerflix: torrent latino, bajado y reproducido desde el teléfono SIN compartir (Torrent.kt)
        r.optJSONObject("peerflix")?.let { pf ->
            extractFailed = false
            val stream = try {
                val device = Torrent.Device(maxq, has(MimeTypes.VIDEO_H265), av1Ok())
                val cands = Torrent.candidates(this, pf, device)
                ui.post { showStatus("Buscando el video…") }
                Torrent.open(this, cands, { !isFinishing && !isDestroyed }) { t -> ui.post { showStatus(t) } }
            } catch (e: Torrent.NotFound) {
                return null // no lo tiene en latino o nadie lo comparte: la siguiente alternativa
            } catch (e: Throwable) {
                extractFailed = true // no se pudo consultar Peerflix (red): no es motivo para dar el título por caído
                unsure = true
                return null
            }
            return Link("torrent://${stream.hash}/${stream.fileIdx}", false, emptyMap(), UA, torrent = stream)
        }
        // videoapi.la sin enlace libre: se saca aquí, desde el teléfono (con su IP), como la extensión en la web
        val extract = r.optJSONObject("extract")
        extractFailed = false
        val url = extract?.let { extractVideoapi(it.getString("player")) ?: run { extractFailed = true; return null } } ?: r.getString("url")
        val type = r.optString("contentType")
        val hls = extract != null || type.contains("mpegurl", true) || url.contains(".m3u8")
        val player = r.optString("videoapiPlayer").ifEmpty { null } ?: extract?.optString("player")
        return Link(url, hls, headers, if (extract != null) DESKTOP_UA else UA, player)
    }

    // ---------- Sin nada preparado: la API por partes (31-12, el usuario: «que cargue prácticamente instantáneo») ----------
    // La API sabe en ~0,4 s que el título es de Mi fuente o cómo sacarlo de NetMirror, GnulaHD, VidRift…, pero respondía recién con
    // TODO armado (1,2–1,7 s) y ahí partía la carrera. Ahora manda cada una apenas la sabe (stream=1) y se van sacando mientras
    // llega el resto; la carrera usa lo ya empezado (startRun). Si es de Mi fuente (va siempre primera, REGLA 5) o NetMirror (la
    // que sigue) y ya está lista, se reproduce sin esperar nada más. Ninguna otra gana antes: la prioridad no cambia
    private val earlyRuns = java.util.concurrent.ConcurrentHashMap<String, RaceRun>()
    @Volatile private var earlyWin: RaceRun? = null

    private fun earlyKey(e: JSONObject): String? = when {
        e.optString("sourceId") == "mifuente" -> if (e.optJSONObject("telegram") != null) "tg" else e.optString("url").substringBefore('?').ifEmpty { null }
        e.optJSONObject("netmirror") != null || e.optJSONObject("gnula") != null || e.optJSONObject("vidrift") != null -> e.optString("sourceId").ifEmpty { null }
        // Los que pueden necesitar la ventana escondida esperan su turno en la carrera
        else -> e.optJSONObject("hoster")?.takeIf { it.optString("host") !in setOf("filemoon", "voe", "vidhide") }?.let { it.optString("host") + ":" + it.optString("code") }
    }

    /** La respuesta del play (código y cuerpo), o null si antes quedó lista una adelantada que va primera (`earlyWin`). */
    private fun askInParts(url: String): Pair<Int, String>? {
        earlyRuns.clear(); earlyWin = null
        val item = itemKey()
        val pinned = SourceMemory.pinned(this, showKey()) != null
        val answer = java.util.concurrent.atomic.AtomicReference<Result<Pair<Int, String>>>()
        BgThread {
            answer.set(runCatching {
                val rq = okhttp3.Request.Builder().url(url).header("User-Agent", UA).build()
                httpClient.newCall(rq).execute().use { r ->
                    var last = ""
                    r.body()?.charStream()?.buffered()?.forEachLine { l ->
                        val e = if (l.startsWith("{\"early\"")) runCatching { JSONObject(l).getJSONObject("early") }.getOrNull() else null
                        if (e == null) { if (l.isNotBlank()) last += l }
                        else if (earlyWin == null && itemKey() == item) earlyKey(e)?.takeIf { e.optString("sourceId") !in sessionSkip }?.let { k -> if (!earlyRuns.containsKey(k)) earlyRuns[k] = startRun(e) }
                    }
                    val j = if (r.code() == 200) runCatching { JSONObject(last) }.getOrNull() else null
                    if (earlyWin != null) j?.takeIf { !it.has("error") }?.let { full -> ui.post { if (itemKey() == item) { planCandidate = full; noteSources(full) } } }
                    (if (j?.has("error") == true) 503 else r.code()) to last.ifEmpty { "{}" }
                }
            })
        }.start()
        while (true) {
            if (!pinned) earlyRuns.values.firstOrNull { r -> r.done && r.link != null && (r.entry.optBoolean("mine") || r.entry.optJSONObject("netmirror") != null) && !SlowHosts.isSlowUrl(r.link!!.url) }
                ?.let { earlyWin = it; return null }
            answer.get()?.let { return it.getOrThrow() }
            if (isFinishing) throw IOException("cerrada")
            Thread.sleep(20)
        }
    }

    // Título y episodio para la memoria de fuentes: la película o la serie, y el episodio aparte
    private fun showKey() = req.optString("path")
    private fun itemKey() = showKey() + (if (req.has("season")) ":${req.optInt("season")}:${req.optInt("episode")}" else "")

    // ¿La opción elegida puede ir en la carrera? Sí las que saca el teléfono sin cuenta y los enlaces directos
    // 1.9.203: NasriPlay y videoapi.la ya pueden ir (se sacan en la carrera); Nuve+, torrents y TONPlayer, no
    private fun raceable(r: JSONObject) = r.optJSONObject("tonplayer") == null &&
        (r.optJSONObject("extract") == null || r.optJSONObject("videoapi") != null)

    // CineCalidad: la película en el sitio, su Filemoon y el video (~6 s la 1.ª vez; 2 h de memoria). null = no sirve
    private fun resolveCineCalidad(cc: JSONObject, onFound: (() -> Unit)? = null): Link? = try {
        val v = CineCalidad.resolve(this, cc, onFound)
        v.code?.let { noteEmb("filemoon", it) }
        Link(v.url, true, v.headers, CineCalidad.UA, latino = v.latino)
    } catch (x: CineCalidad.NotFound) {
        ccError = "CineCalidad ${x.message}"; playErrors.add(ccError!!); SourceMemory.notHave(this, itemKey(), "cinecalidad"); null
    } catch (x: Exception) {
        ccError = "CineCalidad falló: " + (x.message ?: x.javaClass.simpleName); playErrors.add(ccError!!); unsure = true
        // 05-12: al registro en el momento (aunque otra fuente gane la carrera y no haya otro play que lo lleve): así se
        // sabe en qué equipos Filemoon no entrega el video y con qué navegador. 1 aviso por falla
        dev.tvchile.app.tv.LiveSearch.diagPublic(this, "cinecalidad", "${itemKey()} ${ccError} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
        null
    }

    // ---------- REGLA 6 (02-12, pedido del usuario: «usar el link directo de los videos o el embed, si cae [el sitio]
    // siguen los videos») ----------
    // Los códigos de los servidores (Filemoon de CineCalidad; Vidara y Savefiles de GnulaHD) se avisan a la API, que los
    // guarda para siempre; al reproducir vuelven como opciones que se abren directo en el servidor, sin pasar por el sitio
    private val embFound = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val embDead = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private fun noteEmb(host: String, code: String) { if (code.isNotBlank()) embFound.add("$host:$code") }
    /** «&emb=…&embdead=…» para el aviso a la API (y se vacían). */
    private fun embParams(): String {
        val f = synchronized(embFound) { embFound.toList().also { embFound.clear() } }
        val d = synchronized(embDead) { embDead.toList().also { embDead.clear() } }
        return (if (f.isNotEmpty()) "&emb=" + URLEncoder.encode(f.take(8).joinToString(","), "UTF-8") else "") +
            (if (d.isNotEmpty()) "&embdead=" + URLEncoder.encode(d.take(6).joinToString(","), "UTF-8") else "")
    }
    /** GnulaHD con sus servidores comprobados uno por uno y Filemoon con ventana de último recurso (13-12). Sus códigos se
     *  avisan a la API apenas se conocen (REGLA 6), aunque ninguno dé el video */
    private fun gnulaResolve(gn: JSONObject, onFound: (() -> Unit)? = null): Gnula.Video = Gnula.resolve(gn,
        // 01-01: «vidsst:none» = ya se miró GnulaHD y no está en vids.st (la API sabe que no hace falta pasar por el sitio la próxima vez)
        onServers = { list -> onFound?.invoke(); list.forEach { noteEmb(it.host, it.code) }; if (list.none { it.host == "vidsst" }) noteEmb("vidsst", "none") },
        check = { v -> probe(v.url, v.headers, v.ua) },
        lastResort = { s -> CineCalidad.resolveCode(this, s.code).let { c -> Gnula.Video(c.url, c.headers, CineCalidad.UA, latino = c.latino) } })

    private fun resolveHoster(h: JSONObject): Link? {
        val host = h.optString("host"); val code = h.optString("code")
        return try {
            when (host) {
                "filemoon" -> CineCalidad.resolveCode(this, code).let { v -> Link(v.url, true, v.headers, CineCalidad.UA, latino = v.latino) }
                "vidara", "savefiles" -> {
                    val v = Gnula.byCode(host, code) ?: return null
                    val ok = probe(v.url, v.headers, v.ua) ?: run { playErrors.add("$host guardado: el video no respondió"); return null }
                    Link(ok, true, v.headers, v.ua)
                }
                // 15-12 (PlayLatinSRC): el enlace va atado a quien lo saca: se saca aquí, con el mismo User-Agent con que se ve
                "dropload", "supervideo" -> {
                    val v = Dropload.resolve(host, code, UA) ?: run { playErrors.add("$host: la página no trae el video"); return null }
                    val ok = probe(v.url, v.headers, UA) ?: run { playErrors.add("$host: el video no respondió"); return null }
                    Link(ok, true, v.headers, UA)
                }
                // 15-12 (embed69): StreamWish por HTTP; Voe por HTTP o la ventana escondida; Vidhide con la ventana
                "streamwish" -> {
                    val v = EmbedHosts.streamwish(code, UA) ?: run { playErrors.add("streamwish: la página no trae el video"); return null }
                    // 15-12 (Watchmen): todas sus listas a la vez y con más paciencia (antes solo hls2 con 5 s); el porqué
                    // de cada una va al aviso y al registro
                    val (ok, why) = EmbedHosts.firstWorking(v.alts.ifEmpty { listOf(v.url) }, v.headers, v.ua)
                    if (ok == null) { playErrors.add("streamwish: el video no respondió ($why)"); return null }
                    Link(ok, true, v.headers, v.ua)
                }
                // 23-12 (RetroTVE): ok.ru por HTTP; su lista HLS trae varias calidades
                // 26-12: y mp4upload, Uqload, Sendvid, YourUpload, Mixdrop y Vidsonic (hs=2). Que uno no responda no prueba que
                // el título no exista (unsure): nunca se oculta por eso
                "okru", "mp4upload", "uqload", "sendvid", "yourupload", "mixdrop", "vidsonic", "vidsst" -> {
                    val v = EmbedHosts.page(host, code, UA) ?: run { playErrors.add("$host: la página no trae el video"); unsure = true; return null }
                    val ok = probe(v.url, v.headers, UA) ?: run { playErrors.add("$host: el video no respondió"); unsure = true; return null }
                    Link(ok, v.hls, v.headers, UA)
                }
                "voe", "vidhide" -> {
                    val v = (if (host == "voe") EmbedHosts.voe(this, code) else EmbedHosts.vidhide(this, code))
                        ?: run { playErrors.add("$host: no entregó el video"); return null }
                    Link(v.url, !v.url.contains(".mp4"), v.headers, v.ua)
                }
                "vimeos" -> {
                    val player = "https://vimeos.net/embed-$code.html"
                    // 15-12: sin video (borrado o «procesando») es «no lo tiene», no una falla de red: antes marcaba
                    // `unsure` y un título que nadie tenía («Valor sentimental») nunca se ocultaba (REGLA 2)
                    val url = Videoapi.extract(player) ?: run { playErrors.add("vimeos guardado: sin video"); return null }
                    Link(url, true, emptyMap(), DESKTOP_UA, player)
                }
                else -> null
            }
        } catch (x: Gnula.NotFound) {
            embDead.add("$host:$code"); playErrors.add("$host guardado: ya no está"); null
        } catch (x: Videoapi.NotFound) {
            embDead.add("$host:$code"); playErrors.add("$host guardado: ya no está"); null
        } catch (x: Exception) {
            playErrors.add("$host guardado: " + (x.message ?: x.javaClass.simpleName).take(80)); unsure = true; null
        }
    }

    // Tope para sacar el enlace de una opción (Nuve+ y los torrents tienen el suyo). 26-12: Mi fuente, 25 s como en la LG
    // («Mr. Bean» 1x7, en archive.org: tardó más de 8 s en contestar y la app la dio por mala; nadie más lo tenía)
    /** ¿Esta opción puede estar esperando a la ventana escondida (Filemoon)? */
    private fun usesWindow(e: JSONObject) = e.optJSONObject("cinecalidad") != null || e.optJSONObject("gnula") != null ||
        e.optJSONObject("hoster")?.optString("host") == "filemoon"

    private fun raceLimit(e: JSONObject): Long = when {
        e.optJSONObject("cinecalidad") != null -> 30_000L
        e.optString("sourceId") == "mifuente" -> 25_000L
        e.optJSONObject("gnula") != null || e.optJSONObject("hoster")?.optString("host").let { it == "streamwish" || it == "filemoon" } -> GNULA_TIMEOUT_MS
        else -> RACE_TIMEOUT_MS
    }

    private fun startRun(e: JSONObject): RaceRun {
        // 31-12: ya partió con lo que adelantó la API (el número de intento es el de la respuesta entera)
        if (e.has("attempt")) earlyKey(e)?.let { earlyRuns.remove(it) }?.let { r -> r.entry.put("attempt", e.optInt("attempt")); return r }
        val run = RaceRun(e)
        BgThread {
            run.link = try { resolveEntry(e, run) } catch (_: Throwable) { unsure = true; extractFailed = true; null }
            run.done = true
        }.start()
        return run
    }

    // Saca el enlace de UNA opción de la carrera (en su hilo). null = no sirve (no lo tiene, sin latino o falló)
    private fun resolveEntry(e: JSONObject, run: RaceRun? = null): Link? {
        val item = itemKey()
        // 1.9.203: Nuve+ y los torrents también van en la carrera (ver runRace: cuándo parten)
        e.optJSONObject("nuve")?.let { nv -> return resolveNuve(nv) }
        e.optJSONObject("telegram")?.let { return resolveTelegram(it) }
        if (e.optJSONObject("peerflix") != null || e.optJSONObject("lamovie") != null) return resolveTorrent(e)
        e.optJSONObject("netmirror")?.let { nm ->
            return try {
                val v = NetMirror.video(nm)
                Link(v.url, true, v.headers, NetMirror.UA, latino = v.latinoName)
            } catch (x: NetMirror.Busy) {
                nmBusy = true; null
            } catch (x: NetMirror.NotFound) {
                nmError = x.message; SourceMemory.notHave(this, item, "netmirror"); null
            } catch (x: Exception) {
                nmError = x.message ?: x.javaClass.simpleName; unsure = true; extractFailed = true; null
            }
        }
        e.optJSONObject("gnula")?.let { gn ->
            return try {
                // Su servidor a veces da 404 o tarda mucho: se comprueba antes de darlo por bueno (1.9.173); 13-12: si no
                // responde, el siguiente servidor de GnulaHD y, al final, Filemoon con la ventana escondida
                val v = gnulaResolve(gn) { run?.found = true }
                Link(v.url, v.hls, v.headers, v.ua, latino = v.latino)
            } catch (x: Gnula.NotFound) {
                gnError = "GnulaHD ${x.message}"; SourceMemory.notHave(this, item, "gnula"); null
            } catch (x: Exception) {
                gnError = "GnulaHD falló: " + (x.message ?: x.javaClass.simpleName); unsure = true; extractFailed = true; null
            }
        }
        e.optJSONObject("cinecalidad")?.let { cc -> return resolveCineCalidad(cc) { run?.found = true } }
        e.optJSONObject("hoster")?.let { h -> return resolveHoster(h) }
        // NasriPlay (1.9.203): también en la carrera (1 pedido; enlace directo de vimeos)
        e.optJSONObject("nasriplay")?.let { np ->
            return try { Link(NasriPlay.resolve(np), true, emptyMap(), UA) }
            catch (x: NasriPlay.NotFound) { null }
            catch (x: Exception) { unsure = true; extractFailed = true; null }
        }
        // videoapi.la (1.9.203): su reproductor se abre aquí, a la vez que las demás; con su agente de PC (enlaces atados)
        e.optJSONObject("videoapi")?.let { va ->
            return try {
                val v = Videoapi.resolve(va)
                Link(v.url, true, emptyMap(), DESKTOP_UA, v.player)
            } catch (x: Videoapi.NotFound) {
                playErrors.add(x.message ?: "videoapi.la no lo tiene"); null
            } catch (x: Exception) {
                // Sin red o su página falló: al llegar a esta opción se le pide a la API (ella también sabe sacarlo)
                vaRetry.add(e.optInt("attempt")); playErrors.add("videoapi.la: ${x.javaClass.simpleName} ${x.message?.take(60)}"); null
            }
        }
        // MovieDays (1.9.272): el MP4 se saca aquí, a la vez que las demás (2 pedidos chicos)
        e.optJSONObject("moviedays")?.let { md ->
            return try { Link(MovieDays.resolve(md), false, emptyMap(), MovieDays.UA) }
            catch (x: Exception) { playErrors.add("MovieDays: ${x.message?.take(60)}"); null }
        }
        e.optJSONObject("vidrift")?.let { vr ->
            return try {
                val v = VidRift.resolve(vr)
                Link(v.url, true, v.headers, VidRift.UA)
            } catch (x: VidRift.NotFound) {
                vrError = "VidRift ${x.message}"; SourceMemory.notHave(this, item, "vidrift"); null
            } catch (x: Exception) {
                vrError = "VidRift falló: " + (x.message ?: x.javaClass.simpleName); unsure = true; extractFailed = true; null
            }
        }
        val url = e.optString("url").ifEmpty { null } ?: return null
        val h = mutableMapOf<String, String>()
        e.optJSONObject("headers")?.let { o -> o.keys().forEach { k -> h[k] = o.getString(k) } }
        val hls = e.optString("contentType").contains("mpegurl", true) || url.contains(".m3u8")
        // Enlace directo de una fuente: puede no estar revisado por la API; se prueba con un pedido chico (1.9.173)
        // 02-12: si no responde desde la casa se anota (antes era una falla muda y no se sabía qué fuente no servía) y, si
        // la falla es de la fuente (404, caída; no la red), se avisa a la API para suspenderla si se repite (srchealth.js)
        val (ok, real) = Prep.probeEx(url, h, UA, patient = e.optString("sourceId") == "mifuente")
        if (ok == null) {
            playErrors.add("${e.optString("source").ifEmpty { "enlace" }} (${runCatching { URL(url).host }.getOrNull()}): ${if (real) "no funciona" else "no respondió"}")
            if (real) noteBroken(e.optString("sourceId"))
            return null
        }
        return Link(ok, hls, h, UA)
    }

    // Mi fuente en Telegram (01-12, Telegram.kt): se ubica el video del mensaje con la sesión propia de este equipo
    private fun resolveTelegram(t: JSONObject): Link? {
        tgJson = t
        extractFailed = false
        // Ya se probó Telegram en este título y no mostró imagen: no se vuelve a intentar (se pasa a otra fuente)
        if (tgGaveUp) { playErrors.add("Telegram: descartado (no mostró imagen)"); unsure = true; return null }
        ui.post { showStatus(dbg("Conectando con Telegram…")) }
        return try {
            Telegram.newPlay()
            val f = Telegram.open(this, t, req.optString("api"), req.optString("key"))
            Telegram.note("ubicado: ${f.parts.size} parte(s), ${f.size / 1_000_000} MB")
            Link("tg://${f.chat}/${f.msg}", false, emptyMap(), UA, telegram = f)
        } catch (x: Telegram.NotFound) {
            playErrors.add("Telegram: ${x.message?.take(80)}"); null
        } catch (x: Throwable) {
            playErrors.add("Telegram: ${x.message?.take(80)}"); unsure = true; extractFailed = true; null
        }
    }

    // Nuve+ en la carrera: lo mismo que al pedirla sola (lista + redirección desde la casa, REGLA 4)
    @Volatile private var nuveMiss = false // Nuve+ no lo tiene: tampoco su cuenta de respaldo (mismo catálogo)
    // 05-12: Nuve+ dijo «no lo tengo» en este título/episodio (no una falla del equipo): va en el aviso /dead para que la
    // API oculte también un título del catálogo de Nuve+ que ninguna fuente puede reproducir (REGLA 2)
    @Volatile private var nuveSaidNo = false
    @Volatile private var nuveLimited = false // la principal avisó límite o rechazo: entra la de respaldo
    private fun resolveNuve(nv: JSONObject): Link? {
        val base = nv.getString("base")
        if (Nuve.paused(prefs, base)) { playErrors.add("Nuve+: la cuenta descansa"); nuveLimited = true; return null }
        val maxq = maxQuality()
        return try {
            nuveCached = Nuve.cached(nv)
            nuveInfo = nv
            val v = Nuve.video(nv, Nuve.Device(maxq, has(MimeTypes.VIDEO_H265), av1Ok(),
                has(MimeTypes.VIDEO_DOLBY_VISION), uhdCodecs().contains("h265")))
            Link(v.url, v.hls, v.headers, Nuve.UA, nuve = base)
        } catch (x: Nuve.NotFound) {
            playErrors.add("Nuve+: no lo tiene (${x.message?.take(60)})"); nuveMiss = true; nuveSaidNo = true; null
        } catch (x: Exception) {
            playErrors.add("Nuve+: ${x.javaClass.simpleName} ${x.message?.take(60)}")
            if (x is Nuve.Limited || x is Nuve.Rejected) {
                Nuve.pause(prefs, base, x is Nuve.Rejected)
                reportNuve(nv.optInt("slot", 0), if (x is Nuve.Rejected) "rejected" else "limit")
                nuveLimited = true
            }
            unsure = true; extractFailed = true; null
        }
    }

    // Torrents en la carrera: de a uno (comparten el motor), y se cortan solos si otra fuente gana
    private val torrentLock = Any()
    @Volatile private var raceGen = 0
    @Volatile private var raceStopped = 0 // carreras ya decididas: sus torrents se cortan
    @Volatile private var torrentAlone = false // solo queda el torrent: se muestra «Conectando… N personas»
    private fun resolveTorrent(e: JSONObject): Link? {
        val gen = raceGen
        val alive = { !isFinishing && !isDestroyed && gen > raceStopped }
        synchronized(torrentLock) {
            if (!alive()) return null
            val stream = try {
                val cands = e.optJSONObject("lamovie")?.let { lm ->
                    val m = try { LaMovie.resolve(lm) } catch (x: LaMovie.NotFound) { lmError = x.message; return null }
                    Torrent.candidatesFromMagnet(m.uri, m.title)
                } ?: Torrent.candidates(this, e.getJSONObject("peerflix"), Torrent.Device(maxQuality(), has(MimeTypes.VIDEO_H265), av1Ok()))
                Torrent.open(this, cands, alive) { t -> if (torrentAlone) ui.post { showStatus(t) } }
            } catch (x: Torrent.NotFound) { return null
            } catch (x: Throwable) { if (alive()) { extractFailed = true; unsure = true }; return null }
            return Link("torrent://${stream.hash}/${stream.fileIdx}", false, emptyMap(), UA, torrent = stream)
        }
    }

    // ¿El enlace responde con video de verdad? Un pedido de 4 KB (la lista m3u8 o el comienzo del archivo), con poca
    // espera: así un enlace caído o lento pierde la carrera en vez de trabar el reproductor 8–15 s
    // Devuelve la dirección FINAL (tras los saltos) para que el reproductor no repita el salto, o null si no sirve
    private fun probe(url: String, h: Map<String, String>, ua: String): String? = Prep.probe(url, h, ua)

    // La carrera: todas a la vez; gana la de más arriba que esté lista, pero las de abajo solo pueden ganar pasado
    // RACE_GRACE_MS (así una fuente mejor y rápida no pierde contra un enlace de menos calidad). Cada opción tiene
    // RACE_TIMEOUT_MS: si no responde, se da por fallida (antes una fuente caída trababa 15–20 s por pedido)
    // Enlace directo de la carrera que la API todavía no revisó: si falla en el teléfono, se le pide a la API
    private fun apiCanRetry(e: JSONObject) = (e.optJSONObject("videoapi") != null && e.optInt("attempt") in vaRetry) ||
        e.optString("url").startsWith("http") && !e.optBoolean("verified", true) &&
        listOf("netmirror", "gnula", "cinecalidad", "vidrift", "nuve", "videoapi", "nasriplay", "moviedays", "telegram").none { e.optJSONObject(it) != null }
    private val vaRetry = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>() // videoapi.la falló por red en la carrera

    // 1.9.203 (pedido del usuario 18-11: «deben en paralelo buscarse fuentes, nada debe frenar a nada»): TODAS las
    // opciones del play parten a la vez, desde el primer instante: NetMirror, GnulaHD, VidRift, NasriPlay, videoapi.la y
    // los enlaces directos. Solo dos esperan un poco, y únicamente si a esa altura NINGUNA está lista:
    //  · Nuve+ (si no es la primera opción): 1,5 s (REGLA 4: no gastar sus reproducciones si otra ya lo tiene);
    //  · los torrents: 2,5 s (bajan video; si GnulaHD ya está lista, no se conecta a nadie).
    // Gana la de más arriba que esté lista, pero pasados RACE_GRACE_MS gana la primera que esté lista. Lo que termina de
    // fondo queda guardado (`runs`): si la elegida falla, la siguiente sale al instante, sin volver a la API.
    private fun runRace(r: JSONObject, race: org.json.JSONArray): Link? {
        val tR = SystemClock.elapsedRealtime()
        try { return runRaceInner(r, race) } finally { tRaceMs += SystemClock.elapsedRealtime() - tR }
    }

    private fun runRaceInner(r: JSONObject, race: org.json.JSONArray): Link? {
        extractFailed = false
        nuveMiss = false; nuveLimited = false; torrentAlone = false
        val gen = ++raceGen
        val entries = ArrayList<JSONObject>()
        entries.add(r.put("attempt", attempt))
        for (i in 0 until race.length()) race.optJSONObject(i)?.let { if (it.optInt("attempt", -1) >= 0) entries.add(it) }
        // Nuve+ (sus datos ya vinieron en `standby`): la principal y la de respaldo
        standby.values.forEach { sb -> if (entries.none { it.optInt("attempt") == sb.optInt("attempt") }) entries.add(sb) }
        val open = entries.filter { it.optInt("attempt") !in tried || it.optInt("attempt") == attempt }.sortedBy { it.optInt("attempt") }
        // 27-12 (el usuario: «si selecciono manualmente NetMirror tampoco abre con ella»): con una fuente elegida a mano corre
        // SOLO ella (antes corrían también las que la app aún no conocía y podían ganarle)
        val list = forcedSource?.let { f -> open.filter { it.optString("sourceId") == f }.ifEmpty { null } } ?: open
        // 1.9.343: el enlace ya preparado al abrir la ficha entra como opción YA RESUELTA de su fuente. Así la carrera
        // respeta la prioridad (CineCalidad por encima de GnulaHD): si CineCalidad tiene la película, la deja ganar; si
        // no, este enlace gana al instante, sin volver a sacarlo. Si su fuente ya no está en la carrera, no se usa.
        preparedForRace?.let { pr ->
            list.firstOrNull { it.optString("sourceId").isNotEmpty() && it.optString("sourceId") == pr.sourceId }?.let { e ->
                val run = RaceRun(e)
                run.link = Link(pr.url, pr.hls, pr.headers, pr.ua, pr.player, latino = pr.latino)
                run.done = true
                runs[e.optInt("attempt")] = run
            }
            preparedForRace = null
        }
        val isNuve = { e: JSONObject -> e.optJSONObject("nuve") != null }
        val isBackup = { e: JSONObject -> isNuve(e) && e.getJSONObject("nuve").optInt("slot", 0) > 0 }
        val isTorrent = { e: JSONObject -> e.optJSONObject("peerflix") != null || e.optJSONObject("lamovie") != null }
        // Fuentes de prioridad alta que el teléfono tarda unos segundos en sacar (NetMirror/GnulaHD desde la casa,
        // CineCalidad abre una ventana): deben GANAR si tienen el título, aunque videoapi.la (más abajo) responda antes
        val isNm = { e: JSONObject -> e.optJSONObject("netmirror") != null }
        val isGn = { e: JSONObject -> e.optJSONObject("gnula") != null }
        val isCc = { e: JSONObject -> e.optJSONObject("cinecalidad") != null }
        // 1.9.289: si hay torrents entre las opciones, el motor se enciende YA (DHT armándose) aunque parta a los 2,5 s
        if (Torrent.supported && list.any(isTorrent)) Torrent.warm(this)
        // CineCalidad (02-12): buscar + abrir el reproductor de Filemoon escondido tarda ~6–10 s; hasta 30 s
        val timeout = { e: JSONObject -> if (isTorrent(e)) Long.MAX_VALUE else if (isNuve(e)) 15_000L else raceLimit(e) }
        val t0 = SystemClock.elapsedRealtime()
        // ¿Ya está lista alguna? (entonces Nuve+ y los torrents no hacen falta todavía)
        // 11-12: un enlace de un servidor que hace poco no arrancó (SlowHosts) no cuenta como «lista»
        val anyReady = { list.any { runs[it.optInt("attempt")]?.link?.let { l -> !SlowHosts.isSlowUrl(l.url) } == true } }
        // ¿Puede partir ahora esta opción?
        fun canStart(e: JSONObject, now: Long): Boolean {
            val a = e.optInt("attempt")
            if (a == attempt && !isBackup(e)) return true // la primera opción parte siempre al tiro (también Nuve+ o un torrent)
            return when {
                isBackup(e) -> nuveLimited && !nuveMiss // la de respaldo, solo si la principal avisó límite
                isNuve(e) -> !nuveMiss && now - t0 >= NUVE_RACE_DELAY_MS && !anyReady()
                isTorrent(e) -> now - t0 >= TORRENT_RACE_DELAY_MS && !anyReady()
                else -> true
            }
        }
        // ¿Va a partir más adelante? (sigue contando como «por llegar»)
        fun willStart(e: JSONObject) = when { isBackup(e) -> false; isNuve(e) -> !nuveMiss; isTorrent(e) -> true; else -> true }
        val prefWait = if (sessionPrefer != null && r.optString("sourceId") == sessionPrefer) Prep.PREFERRED_GRACE_MS else RACE_GRACE_MS
        var winner: RaceRun? = null
        // 11-12 (Amenaza explosiva): un enlace de un servidor que hace poco no arrancó o arrancó lentísimo (SlowHosts)
        // solo gana si no queda otra por llegar, o pasados Prep.SLOW_WAIT_MS desde que quedó listo
        var slowCand: RaceRun? = null
        var slowSince = 0L
        val startedHere = HashSet<Int>() // cada opción parte UNA vez por carrera
        while (!isFinishing && !isDestroyed) {
            val now = SystemClock.elapsedRealtime()
            for (e in list) {
                val a = e.optInt("attempt")
                if (a in tried && a != attempt || a in startedHere) continue
                val old = runs[a]
                // La elegida se saca de nuevo si ya había terminado (puede ser un enlace vencido); las demás se reusan
                if ((old == null || (a == attempt && old.done && old.link == null && !isNuve(e) && !isTorrent(e))) && canStart(e, now)) { runs[a] = startRun(e); startedHere.add(a) }
            }
            var waiting = false
            var othersLeft = false
            for (e in list) {
                val a = e.optInt("attempt")
                if (a in tried && a != attempt) continue
                if (isNuve(e) && nuveMiss) continue
                val run = runs[a]
                val grace = if (a == attempt) prefWait else RACE_GRACE_MS
                if (run == null) {
                    // Nuve+ y los torrents no parten si otra ya está lista: no hacen esperar a nadie
                    if (!willStart(e) || ((isNuve(e) || isTorrent(e)) && a != attempt && anyReady())) continue
                    waiting = true; if (!isTorrent(e)) othersLeft = true
                    if (now - t0 < grace) break else continue
                }
                if (!run.done) {
                    if (now - run.at > timeout(e)) { // no respondió a tiempo: se da por fallida
                        // 29-12: salvo que su ventana escondida siga avanzando (TV box lenta: 27 s) y no haya nada más listo;
                        // no frena a ninguna otra (las de abajo ganan apenas estén)
                        if (usesWindow(e) && CineCalidad.windowAlive() && now - run.at < WINDOW_MAX_MS) waiting = true
                        continue
                    }
                    waiting = true; if (!isTorrent(e)) othersLeft = true
                    // Respeta la prioridad (pedido del usuario 03-12: «ir directo a la fuente de más prioridad que TIENE el
                    // título»): mientras una fuente de prioridad alta sigue sacando su enlace, las de menor prioridad
                    // (videoapi.la) esperan a que confirme. NetMirror/GnulaHD tardan 3–5 s desde el teléfono; antes, con
                    // solo RACE_GRACE_MS (2,5 s), videoapi.la (enlace directo, ~1 s) les ganaba aunque ellas tuvieran el
                    // título, y encima quedaba recordada. Si dicen «no lo tengo» (run.done sin enlace) la carrera pasa
                    // enseguida. CineCalidad confirma la película (run.found) antes de abrir Filemoon
                    val hold = when {
                        // 25-12: GnulaHD con el título encontrado se espera hasta su tope, como siempre; mientras solo lo
                        // está buscando en su sitio (no se sabe si lo tiene), como mucho 6 s (igual que CineCalidad)
                        isGn(e) -> maxOf(grace, if (run.found) timeout(e) else GN_SEARCH_GRACE_MS)
                        isCc(e) && CineCalidad.windowUnlikely() -> grace    // en este equipo Filemoon no viene entregando el video
                        run.found -> maxOf(grace, CC_GRACE_MS)              // CineCalidad con la película confirmada
                        isCc(e) -> maxOf(grace, CC_SEARCH_GRACE_MS)         // CineCalidad buscando en el sitio
                        isNm(e) -> maxOf(grace, timeout(e))                 // NetMirror sacando el enlace (hasta su tope)
                        else -> grace
                    }
                    if (now - t0 < hold) break // la de más prioridad aún puede ganar
                    continue
                }
                val lk = run.link
                if (lk != null && SlowHosts.isSlowUrl(lk.url)) { if (slowCand == null) { slowCand = run; slowSince = now }; continue }
                if (lk != null) { winner = run; break }
            }
            torrentAlone = !othersLeft
            if (winner == null && slowCand != null && (!waiting || now - slowSince >= Prep.SLOW_WAIT_MS)) winner = slowCand
            if (winner != null || !waiting) break
            Thread.sleep(40)
        }
        val w = winner
        if (w != null) {
            val a = w.entry.optInt("attempt")
            // Decidida: los demás torrents se cortan (no bajan video de más ni le quitan el motor al que ganó) y quedan
            // sin probar (si hacen falta después, se piden de nuevo)
            raceStopped = gen
            for (e in list) { val b = e.optInt("attempt"); if (isTorrent(e) && b != a) runs.remove(b) }
            // Las de más arriba que ya fallaron quedan probadas; la ganadora pasa a ser la actual
            for (e in list) { val b = e.optInt("attempt"); val run = runs[b]; if (b != a && run != null && run.done && run.link == null) tried.add(b) }
            if (nuveMiss) list.filter(isNuve).forEach { tried.add(it.optInt("attempt")) }
            attempt = a
            pendingSource = w.source
            pendingSourceId = w.sourceId
            latinoHint = w.link?.latino
            return w.link
        }
        // Ninguna sirvió: todas quedan probadas. 1.9.194: un enlace directo que la API aún no había revisado NO se da por
        // perdido: al pedir ese intento, la API lo resuelve y entrega el video final (DeepFlix)
        raceStopped = gen
        for (e in list) {
            val a = e.optInt("attempt")
            if (isBackup(e) && runs[a] == null && !nuveMiss) continue // la de respaldo no se probó: queda para next()
            if (!apiCanRetry(e) || a == attempt) tried.add(a) else runs.remove(a)
        }
        return null
    }

    // 06-12 (2.º cambio de Vimeos): ya no se miden otros servidores de videoapi.la (scoutVideoapi, 1.9.193) ni se salta
    // a otro cuando se muere (videoapiOtherServer): ahora cada video vive en UN servidor fijo (comprobado: 3 intentos,
    // siempre el mismo; el mismo video en otro servidor da 403). Solo pedían credenciales de más.

    private fun extractVideoapi(playerUrl: String): String? = runCatching { Videoapi.extract(playerUrl) }.getOrNull()

    // 1.9.287 (optimización extrema): directo por OkHttp (el mismo cliente de la app), sin la capa de HttpURLConnection +
    // OkUrlFactory: es el pedido del play, el que el usuario espera al tocar Reproducir. Mismos tiempos y respuestas
    private val httpClient by lazy { Net.client.newBuilder().connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS).readTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build() }
    private fun httpGet(url: String, desktop: Boolean = false): Pair<Int, String> {
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", if (desktop) DESKTOP_UA else UA).build()
        httpClient.newCall(req).execute().use { r -> return r.code() to (r.body()?.string()?.takeIf { it.isNotEmpty() || r.isSuccessful } ?: "{}") }
    }

    // ---------- Reproducir ----------

    /** [aside]: se arma de fondo desde ese punto, sin tocar lo que se está viendo (el relevo de la imagen, mixAside). */
    private fun play(l: Link, aside: Long? = null) {
        if (isFinishing || isDestroyed) return // un enlace que llega con la pantalla ya cerrada: nada se arma ni suena por detrás
        if (aside == null) { sideDrop(null) }
        val at = aside ?: position
        if (aside == null && deadHost(l)) { playErrors.add("${runCatching { URL(l.url).host }.getOrNull()}: no partió antes, se salta"); link = l; next(); return }
        val again = aside == null && l === link // el mismo enlace otra vez (al volver a la app): sigue siendo de la misma fuente
        val hooks = ArrayList<Player.Listener>()
        if (aside == null) link = l
        // 29-12 (el usuario con «Bob Esponja», NetMirror: «al volver continúa, luego se pausa y la precarga aparece y desaparece»): el
        // MISMO enlace se abre con la lista principal que ya se leyó. Antes se pedía de nuevo: si ya venció (403), nada partía aunque
        // la película entera estuviera en el disco, y cada reintento vaciaba la barra. 0 pedidos
        if (l.nuve == null) keptMaster?.takeIf { again && it.first == l.url }?.let { MasterMemo.put(it.first, it.second) }
        val wasReady = if (again) readAhead?.readyMs ?: 0L else 0L
        if (aside == null) {
        tLinks++
        armStartWatch(l)
        fillBytes0 = ParallelHttpDataSource.received.get()
        startNeedMs = if (l.hls && l.player != null) 3_000 else if (l.torrent != null) 2_500 else 1_500
        startRate.clear(); startBase = null
        if (!loaded) { fillBase = maxOf(fillBase, 0.35f); setFill(fillBase) }
        if (tLinkMs < 0) tLinkMs = TimingReport.since(tOpen)
        if (!again || pendingSource != null) source = pendingSource
        pendingSource = null
        if (!again || pendingSourceId != null) sourceId = pendingSourceId
        pendingSourceId = null
        sourceShown = false
        // 02-12: fuera de la app (salió mientras cargaba o llegó un reintento) se prepara igual, SIN sonar: al volver ya
        // está listo (antes esperaba a volver para empezar a cargar)
        if (!started) bgKept = true
        audioPicked = false
        subsPicked = false
        subs.setCues(emptyList())
        ext.onLinkClosed(); extLink = null
        ensureSkip()
        noteHostSpeed() // 16-12: lo que entregó el servidor anterior queda recordado (HostSpeed)
        player?.release()
        prefetcher.shutdown(); mixPrefetcher?.shutdown(); mixPrefetcher = null
        }
        prefetcher = HlsPrefetcher()
        // Comienzo guardado al preparar (VideoStart): el adelantador de trozos conoce ya las listas m3u8
        val vod = !req.optBoolean("live") && l.torrent == null && l.nuve == null && l.telegram == null
        speedUrl = if (vod && l.url.startsWith("http")) l.url else null
        abrState = FastAbr.State().also { it.startFirst = !(again && keptBps > 0) }
        // 1.9.195: minutos por adelantado al disco mientras se ve (nunca torrents ni En vivo; Nuve+ en modo tranquilo)
        if (aside == null) { readAhead?.stop(); FileParts.clearAll(l.url) } // lo que venía en camino del video anterior no le quita internet a este
        if (aside == null) VideoStart.stopPrecache() // 1.9.272: lo que se bajaba del comienzo se corta; el reproductor tiene todo el internet
        // 1.9.208: Nuve+ también, en modo tranquilo (3 min, una conexión, solo cuando el reproductor no baja: ReadAhead)
        val disk = !req.optBoolean("live") && l.torrent == null && l.drm == null && l.url.startsWith("http")
        val pf = prefetcher
        // 06-12 (el usuario: «LaMovie anda súper lento y en la web me anda mejor»): Vimeos (videoapi.la, LaMovie, «Vimeos
        // guardado») también va en modo TRANQUILO, como lo pide un navegador: el video por UNA conexión, sin partes en
        // paralelo ni pedidos de respaldo, y el adelanto al disco de a uno solo cuando el reproductor no baja. Su
        // servidor (con la credencial por video) se ponía lentísimo con varias conexiones a la vez: trozos de 130 KB en
        // 20–36 s con 2–4 bajando; en la web (hls.js, de a un trozo) andaba mejor en la misma casa
        // 26-12 («Dulce Destino se pega mucho»: 1–3 Mb/s con la casa a 27): eso era lo que daba UNA conexión de Chile a
        // Europa, no un castigo. Medido desde la sesión con ese mismo servidor (p4.vimeos.zip, 1080p, trozos de 4 MB): 4
        // conexiones a la vez entregan igual o más que una y acepta pedir por partes.
        // 26-12, 1.9.511 («siguen fuentes pegándose»: con 3 conexiones igual se detuvo 27 s): Vimeos deja el modo tranquilo y va
        // en modo ancho (ParallelHttpDataSource.isWide: 10 conexiones, con adelanto en memoria y al disco como las demás).
        // El modo tranquilo queda solo para Nuve+ (REGLA 4)
        val quiet = l.nuve != null
        readAhead = if (disk) ReadAhead(this, l.url, l.hls, l.headers, l.ua, gentle = quiet, busy = { pf.has(it) }).also { ra ->
            if (l.nuve == null) {
                prefetcher.listener = { u, t -> ra.onPlaylist(u, t) }
                // 1.9.248: lo que ya está entero en el disco no se vuelve a bajar en memoria
                prefetcher.skip = { VideoStart.fullyCached(this, it) }
            }
            ra.seed(wasReady) // la barra no se vacía mientras se vuelve a contar
            if (aside == null) ra.start()
        } else null
        if (vod) VideoStart.playlists(l.url).forEach { (u, t) -> prefetcher.onPlaylist(u, t) }
        // 22-11 (pedidos en paralelo): listas, clave y primer trozo se piden juntos apenas hay enlace (VideoStart.kickstart);
        // el reproductor espera lo que ya viene en camino y lo lee del disco. Nunca Nuve+, torrents, DRM ni En vivo
        // 07-12: NetMirror con dos «Spanish» que todavía se están escuchando (SpaPick): al saberse cuál es la latina,
        // se cambia sola a esa (salvo que se haya elegido otra a mano). 0 peticiones aquí: solo espera
        if (SpaPick.isPending(l.url)) {
            val u = l.url
            lifecycleScope.launch {
                val name = withContext(Dispatchers.IO) { SpaPick.await(u, 120_000) } ?: return@launch
                if (link?.url != u || userAudio != null || isFinishing) return@launch
                latinoHint = name
                audioPicked = false
                player?.let { pickAudio(it.currentTracks) }
            }
        }
        if (vod && l.hls && l.drm == null && l.url.startsWith("http"))
            VideoStart.kickstart(this, l.url, l.headers, l.ua, at / 1000.0, SpaPick.known(l.url) ?: l.latino ?: latinoHint, maxQuality())
        // Se pasó a otra fuente: el torrent anterior se borra (no sigue bajando de fondo)
        if (l.torrent == null) BgThread { Torrent.release() }.start()
        if (l.telegram == null) Telegram.release() // otra fuente: lo bajado de Telegram se borra
        val torrent = l.torrent
        // 31-12: un archivo sigue con las partes que ya bajó la ficha, ahora a toda marcha; retomando a mitad, del comienzo solo la cabecera
        if (aside == null && vod && !l.hls && !quiet && l.drm == null && ParallelFileDataSource.shares(l.url, l.headers))
            FileParts.of(l.url, l.ua, l.headers).go(at > 1_000, VideoStart.headOnDisk(this, l.url))
        val http = OkDataSource.Factory()
            .setUserAgent(l.ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8000) // 1.9.172: un servidor caído ya no traba 15 s antes de pasar a otro
            .setReadTimeoutMs(20000)
            .setDefaultRequestProperties(l.headers)
            .setGate(if (vod && l.nuve == null && l.drm == null) 0 else -1)
        // Audio: primero el decodificador del equipo (en la TV deja pasar Dolby al receptor) y, si no lo tiene, FFmpeg
        // Canal en vivo con volumen propio (puesto en /tv, 09-11): el sonido pasa por LiveGain para bajarlo o amplificarlo
        val tap = if (aside == null) voiceTap else VoiceTap().also { sideTap = it }
        val liveVol = if (req.optBoolean("live")) req.optInt("volume", 100) else 100
        val renderers = (if (liveVol != 100) dev.tvchile.app.tv.LiveRenderersFactory(this, dev.tvchile.app.tv.LiveGain(meter = false).apply { setChannel(liveVol) })
            // 1.9.263 (el usuario: «no deja subir volumen» con Nuve+): el sonido Dolby ya no pasa directo a la tele (en ese
            // modo Android deja el volumen del equipo fijo): se decodifica en el equipo y el volumen funciona siempre
            else object : DefaultRenderersFactory(this) {
                override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                    tap.sink(@Suppress("DEPRECATION") androidx.media3.exoplayer.audio.DefaultAudioSink.Builder()
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        // «Omitir intro» (02-12): en un capítulo de serie el sonido pasa por el paso que saca su huella
                        // (no lo cambia; solo trabaja en los primeros 12 min y los últimos 5)
                        .setAudioProcessors(if (skipIntro != null && skipIntro?.movie != true && aside == null /* uno solo escucha */) arrayOf<androidx.media3.common.audio.AudioProcessor>(skipTap, tap) else arrayOf<androidx.media3.common.audio.AudioProcessor>(tap))
                        .build())
                // 22-11: FFmpeg solo si el equipo no sabe decodificar ese sonido (FfmpegGate)
                override fun buildAudioRenderers(context: android.content.Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                    enableDecoderFallback: Boolean, audioSink: androidx.media3.exoplayer.audio.AudioSink, eventHandler: android.os.Handler,
                    eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>) {
                    super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
                    FfmpegGate.wrap(out)
                }
                // El que se arma de fondo no abre su decodificador hasta que se lo digan (hay TV con uno solo)
                override fun buildVideoRenderers(context: android.content.Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                    enableDecoderFallback: Boolean, eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener, allowedVideoJoiningTimeMs: Long, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>) {
                    super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
                    if (aside == null) return
                    val i = out.indexOfFirst { it is androidx.media3.exoplayer.video.MediaCodecVideoRenderer }; if (i < 0) return
                    out[i] = HeldVideoRenderer(context, codecAdapterFactory, mediaCodecSelector, allowedVideoJoiningTimeMs, enableDecoderFallback, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY).also { sideHold = it }
                }
            })
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        lateinit var sourceFactory: DefaultMediaSourceFactory
        val p = ExoPlayer.Builder(this, renderers)
            // 1.9.182: el motor solo despierta cuando tiene algo que hacer (antes cada ~10 ms, aunque no hubiera nada)
            .experimentalSetDynamicSchedulingEnabled(true)
            // HLS (videoapi.la y otros): cada trozo por 6 conexiones a la vez y los 3 siguientes por adelantado
            // 25-12: MKV sin índice (o cortado): se puede adelantar y atrasar igual (MkvSeek; antes volvía al comienzo)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this, MkvSeek.factory()).setDataSourceFactory(
                when {
                    torrent != null -> DataSource.Factory { Torrent.DataSource(torrent) }
                    l.telegram != null -> DataSource.Factory { Telegram.DataSource(l.telegram) }
                    // Nuve+: una sola conexión, sin trozos por adelantado (como un reproductor normal: cuida la cuenta)
                    l.hls && !quiet -> DataSource.Factory { ParallelHttpDataSource(l.ua, l.headers, downloads, pf, http.createDataSource()) }
                    // 15-12 (REGLA 8): archivos directos (MP4/MKV) por varias conexiones en una ventana que avanza
                    // (ParallelFileDataSource); vuelve sola a una conexión si el servidor no lo acepta. Nunca Nuve+ ni En vivo
                    !l.hls && !quiet && l.drm == null && !req.optBoolean("live") && l.url.startsWith("http") ->
                        DataSource.Factory { ParallelFileDataSource(l.ua, l.headers, downloads, http.createDataSource()) }
                    else -> http
                }.let { up -> if (l.telegram != null) up else if (vod) VideoStart.wrap(this, MasterMemo.wrap(up)) else if (disk) VideoStart.wrap(this, up) else dev.tvchile.app.tv.SimMaster.wrap(up) } // películas y series: primero el comienzo guardado (y la lista que ya bajó la carrera)
                    // 05-12: la lista principal llega arreglada (solo audio latino + original, primero la calidad con que
                    // parte): el reproductor ya no baja una lista y un trozo de cada uno de los ~10 audios de NetMirror
                    .let { up -> if ((vod || disk) && l.hls && !req.optBoolean("live")) MasterTrim.wrap(up, l.url, SpaPick.known(l.url) ?: l.latino ?: latinoHint, maxQuality()) else up }
                    // 06-12 (GnulaHD se pegaba): las listas que el reproductor lee del DISCO (las dejó ahí el arranque en
                    // paralelo) también se avisan al adelanto (HlsPrefetcher → ReadAhead); antes solo las de internet y el
                    // adelanto quedaba sin nada que bajar. Nuve+ no (su adelanto usa la lista del reproductor: REGLA 4)
                    .let { up -> if ((vod || disk) && l.hls && l.nuve == null && !req.optBoolean("live")) PlaylistTap.wrap(up) { u, t -> if (t.contains("#EXT-X-STREAM-INF")) { if (u == l.url) { if (aside == null || link === l) keptMaster = u to t else sideMaster = u to t } } else pf.onPlaylist(u, t) } else up }
                    // 15-12 (REGLA 8): las listas de trozos de películas y series llevan la marca de trozos independientes
                    // (saltos al trozo de adelante o de atrás y sin bajar un trozo de más al cambiar de calidad; HlsVodFix)
                    .let { up -> if ((vod || disk) && l.hls && !req.optBoolean("live")) { HlsVodFix.init(this); HlsVodFix.wrap(up) } else up }
                    .let { up -> if (!req.optBoolean("live")) SideSubs.wrap(up, http, l.url) else up }, // subtítulos aparte (28-12)
            ).setDrmSessionManagerProvider(dev.tvchile.app.tv.LiveDrm.provider(http)).also { sourceFactory = it as DefaultMediaSourceFactory }) // canales en vivo con DRM (1.9.85)
            .setSeekBackIncrementMs(SKIP_MS)
            .setSeekForwardIncrementMs(SKIP_MS)
            // Arranca con 1,5 s de video listo. Tras trabarse espera 5 s (con 2 s volvía a trabarse enseguida en
            // servidores lentos como videoapi.la) y guarda hasta 2 min por delante para aguantar baches de la red
            // HLS (videoapi.la): empieza con 5 s listos; con 1,5 s se trababa el primer minuto
            // 1.9.172: los demás HLS empiezan con 2,5 s (arrancan antes); videoapi.la sigue con 5 s
            // Tras trabarse junta 12 s (no 5): se traba menos veces en servidores lentos como videoapi.la
            // Torrent: empieza con 2,5 s y, tras trabarse, junta 10 s (las piezas llegan a tirones, no de corrido)
            // 1.9.174 (pedido del usuario: «optimizar el uso de RAM»): el búfer tiene además un TOPE DE MEMORIA (48 MB;
            // 32 MB en equipos de poca RAM). Antes podía llegar a ~140 MB (2 min de un 1080p de 10 Mb/s). Con 48 MB quedan
            // ~1,5 min de un video de 4 Mb/s y ~40 s de uno de 10 Mb/s: igual sobra para los baches de la red
            // 1.9.249: RebufferLoadControl: tras trabarse junta lo normal (6 s) y, si se traba seguido, más (15 s → 30 s)
            .setLoadControl(RebufferLoadControl(50_000, 120_000,
                if (l.hls && l.player != null) 3_000 /* 1.9.193: 3 s (antes 5): si se traba, salta al servidor más rápido */ else if (l.hls) 1_500 else if (torrent != null) 2_500 else 1_500, /* 1.9.189: HLS parte con 1,5 s (antes 2,5) */ if (l.hls && l.player != null) 6_000 else if (l.hls) 6_000 /* 1.9.193: tras trabarse espera 6 s (antes 12: «hay que esperar mucho»); si se repite baja la calidad o cambia de fuente */ else if (torrent != null) 10_000 else 5_000,
                // 05-12: Telegram ya guarda en el disco lo que viene (TDLib baja varios minutos por delante), así que en
                // memoria basta poco: 16 MB (menos RAM en TV box chinos; leer del disco es instantáneo)
                if (l.telegram != null) 16 * 1024 * 1024 else if (dev.tvchile.app.tv.LiveLight.weakDevice(this)) 32 * 1024 * 1024 else 48 * 1024 * 1024,
                // 1.9.202: se guardan los últimos 20 s ya vistos: atrasar 10 s es instantáneo (antes se volvía a bajar)
                if (req.optBoolean("live")) 0 else BACK_MS.toInt(),
                // 18-12: si una pista (el sonido) se queda sin nada, se sigue bajando hasta este tope (ver RebufferLoadControl)
                if (dev.tvchile.app.tv.LiveLight.weakDevice(this)) 64 * 1024 * 1024 else 96 * 1024 * 1024).also { loadCtl = it; applyRebufferGoal(); if (vod && !loaded) it.startGoalUs = START_UNSURE_MS * 1000 })
            // Empieza en la mejor calidad (la estimación inicial es de 10 Mbps, no la baja por defecto) y, si
            // bajó por la red, sube de nuevo apenas hay 5 s cargados (no 10 s)
            // 1.9.206 (pedido del usuario 18-11: «que reproduzca extremadamente rápido»; eligió «partir en calidad
            // media»): películas y series parten suponiendo 4 Mb/s (≈720p: el primer trozo pesa ~3 veces menos y la
            // imagen sale antes) y suben solas a la mejor apenas hay 5 s cargados. Solo bajan si quedan menos de 8 s
            // de video (internet de verdad lento), así en una conexión buena se quedan en la mejor. En vivo, como siempre
            // 16-12 (como YouTube): si este servidor ya se midió, se parte con lo que de verdad entregó (HostSpeed; nunca
            // más de 4 Mb/s): la calidad con que parte es una que alcanza (antes 1080p y se pegaba a los 2 s)
            .setBandwidthMeter(DefaultBandwidthMeter.Builder(this).setInitialBitrateEstimate(if (l.mix?.reversed == false) maxOf(MIX_START_BPS, (MasterTrim.startAt[l.url] ?: 0L) * 3 / 2).also { startEstimate = it } else if (vod) (if (again && keptBps > 0) (keptBps / 0.7 * 1.03).toLong() else MasterTrim.startAt[l.url]?.let { it * 3 / 2 } ?: HostSpeed.startBps(l.url, START_BPS)).also { startEstimate = it } else 10_000_000).build().also { bwMeter = it })
            // 26-12: películas y series con FastAbr: la calidad sube, nunca baja mientras se ve
            .setTrackSelector(DefaultTrackSelector(this, if (vod) FastAbr.Factory(abrState)
                else AdaptiveTrackSelection.Factory(5_000, 25_000, 25_000, 0.7f)))
            .build()
        // Español primero (audio y subtítulos forzados); los demás subtítulos, solo si se eligen
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages("es-419", "es", "spa")
            // Siempre la mejor calidad del enlace (HLS con varias): no baja a una peor para ahorrar datos
            .setForceHighestSupportedBitrate(!vod) // películas y series: parten en calidad media y suben (1.9.206)
            // Subtítulos: empiezan desactivados (pedido del usuario, 28-10); si se activaron a mano, pickSubs pone
            // los del mismo idioma en este y en los próximos videos
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, trackPref("subs") != "on")
            .build()
        // Imagen de otra copia: parte en 1080p
        if (l.mix?.reversed == false) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setMinVideoSize(minOf(1900, l.mix.height * 16 / 9 - 20), 0).setMaxVideoSize(1936, Int.MAX_VALUE).build()
        dev.tvchile.app.tv.Tunnel.apply(this, p) // modo túnel (de fábrica en la TV desde la 1.9.185)
        // Las escuchas del que se arma de fondo se ponen recién cuando toma el relevo (mixSwap)
        val watchers = ArrayList<androidx.media3.exoplayer.analytics.AnalyticsListener>()
        fun hook(x: Player.Listener) { if (aside == null) p.addListener(x) else hooks += x }
        fun watch(x: androidx.media3.exoplayer.analytics.AnalyticsListener) { if (aside == null) p.addAnalyticsListener(x) else watchers += x }
        // 1.9.272: el adelanto al disco parte recién con la primera imagen (no le quita internet al arranque)
        readAhead?.let { ra -> hook(object : Player.Listener { override fun onRenderedFirstFrame() { ra.onFirstFrame() } }) }
        // 1.9.289 (pedido del usuario: «que la pantalla de carga no espere al primer trozo completo para mostrar imagen»):
        // en películas y series el fondo de carga se va apenas el video tiene su PRIMERA imagen (antes, recién cuando el
        // reproductor juntaba ~1,5 s de video). Mientras termina de juntar, la imagen queda quieta con la carga encima
        if (!req.optBoolean("live")) hook(object : Player.Listener { override fun onRenderedFirstFrame() { if (player === p) { startFramed = true; if (loaded) ui.removeCallbacks(startWatch); revealFrame() } } })
        // Telegram que no muestra imagen en 20 s: se manda el reporte (qué se pidió y qué bajó Telegram)
        l.telegram?.let { tf ->
            var tgFramed = false
            hook(object : Player.Listener {
                override fun onRenderedFirstFrame() { tgFramed = true }
                override fun onPlayerError(error: PlaybackException) {
                    Telegram.note("error ${error.errorCodeName}: ${error.cause?.message?.take(80)}")
                    // 23-12 («Los padrinos mágicos» de Mi fuente: «No valid varint length mask» y NullPointerException
                    // al leer el MKV): el error entero con dónde pasó, para encontrar la causa (1 reporte por video)
                    Telegram.playerInfo = runCatching {
                        val tr = org.json.JSONArray()
                        var c: Throwable? = error
                        var depth = 0
                        while (c != null && depth < 4) {
                            tr.put("${c.javaClass.name}: ${c.message?.take(300)}")
                            c.stackTrace.take(12).forEach { tr.put("  at $it") }
                            c = c.cause; depth++
                        }
                        org.json.JSONObject().put("estado", p.playbackState).put("pos", p.currentPosition)
                            .put("cargadoMs", p.bufferedPosition).put("duracion", p.duration).put("visto", tgFramed)
                            .put("parches", tf.patches.size).put("traza", tr)
                    }.getOrNull()
                    Telegram.report(this@PlayerActivity, "error ${error.errorCodeName}", tf)
                }
            })
            // 05-12 (TV box lentos, internet lento): a los 20 s sin imagen se deja Telegram solo si está DETENIDO (nada
            // leído en los últimos 8 s); si sigue avanzando se le da tiempo, revisando cada 5 s, hasta 60 s en total
            val tgStart = android.os.SystemClock.elapsedRealtime()
            lateinit var tgCheck: Runnable
            tgCheck = Runnable {
                if (player !== p || tgFramed) return@Runnable
                val moving = System.currentTimeMillis() - Telegram.lastReadAt < 8_000
                if (moving && android.os.SystemClock.elapsedRealtime() - tgStart < 60_000) {
                    Telegram.note("sin imagen aún, pero sigue avanzando (${Telegram.readTotal / 1024} KB leídos): se espera")
                    ui.postDelayed(tgCheck, 5_000); return@Runnable
                }
                run {
                    // Lo que sabe el reproductor: posición, cuánto cargó, si sigue cargando y qué pistas trae (formato y códec)
                    Telegram.playerInfo = runCatching {
                        val info = org.json.JSONObject().put("estado", p.playbackState).put("pos", p.currentPosition)
                            .put("cargadoMs", p.bufferedPosition).put("cargando", p.isLoading).put("duracion", p.duration)
                        val tracks = org.json.JSONArray()
                        for (g in p.currentTracks.groups) for (i in 0 until g.length) {
                            val fm = g.getTrackFormat(i)
                            tracks.put("${fm.sampleMimeType} ${fm.codecs ?: ""} ${fm.width}x${fm.height} ${fm.bitrate / 1000}kb ${fm.language ?: ""}" +
                                (if (g.isTrackSelected(i)) " [elegida]" else "") + (if (!g.isTrackSupported(i)) " [NO soportada]" else ""))
                        }
                        info.put("pistas", tracks)
                    }.getOrNull()
                    Telegram.report(this, "sin imagen (${(android.os.SystemClock.elapsedRealtime() - tgStart) / 1000} s, estado ${p.playbackState})", tf)
                    // 04-12: además de avisar, se deja Telegram y se pasa a otra fuente (REGLA 6): el video ya no se
                    // queda congelado para siempre cuando Telegram no arranca (poco espacio, internet/servidor lento)
                    videoNotShown(p, if (moving) "Telegram sin imagen en 60 s" else "Telegram detenido sin imagen")
                }
            }
            ui.postDelayed(tgCheck, 20_000)
            // 18-12: con la imagen a la vista pero el video quieto (sin avanzar 12 s queriendo sonar), se manda el reporte
            // con lo que sabe el reproductor: cuánto cargó, si sigue cargando y qué pistas trae (antes no llegaba nada)
            var tgPos = -1L; var tgSince = 0L
            lateinit var tgStuck: Runnable
            tgStuck = Runnable {
                if (player !== p || isFinishing) return@Runnable
                val now = android.os.SystemClock.elapsedRealtime()
                val pos = p.currentPosition
                if (!tgFramed || !p.playWhenReady || p.playbackState == Player.STATE_ENDED || pos != tgPos) { tgPos = pos; tgSince = now }
                else if (now - tgSince > 12_000) {
                    Telegram.playerInfo = runCatching {
                        val info = org.json.JSONObject().put("estado", p.playbackState).put("pos", pos)
                            .put("cargadoMs", p.bufferedPosition).put("cargando", p.isLoading).put("duracion", p.duration)
                            .put("memoriaMb", (loadCtl?.allocator?.totalBytesAllocated ?: 0) / 1048576)
                        val tracks = org.json.JSONArray()
                        for (g in p.currentTracks.groups) for (i in 0 until g.length) {
                            val fm = g.getTrackFormat(i)
                            tracks.put("${fm.sampleMimeType} ${fm.codecs ?: ""} ${fm.width}x${fm.height} ${fm.bitrate / 1000}kb ${fm.language ?: ""}" +
                                (if (g.isTrackSelected(i)) " [elegida]" else "") + (if (!g.isTrackSupported(i)) " [NO soportada]" else ""))
                        }
                        info.put("pistas", tracks)
                    }.getOrNull()
                    Telegram.report(this, "imagen quieta ${(now - tgSince) / 1000} s (estado ${p.playbackState}, cargando ${p.isLoading})", tf)
                    return@Runnable
                }
                ui.postDelayed(tgStuck, 2_000)
            }
            ui.postDelayed(tgStuck, 2_000)
        }
        // Protección (1.9.185): si con túnel el video suena pero no muestra imagen en 5 s, se sigue sin túnel
        if (dev.tvchile.app.tv.Tunnel.active(p)) hook(object : Player.Listener {
            var framed = false
            val check = Runnable {
                if (!framed && dev.tvchile.app.tv.Tunnel.active(p) && p.playbackState == Player.STATE_READY && p.currentTracks.containsType(C.TRACK_TYPE_VIDEO))
                    dev.tvchile.app.tv.Tunnel.setFor(p, false)
            }
            override fun onRenderedFirstFrame() { framed = true }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && !framed) { window.decorView.removeCallbacks(check); window.decorView.postDelayed(check, 5000) }
            }
        })
        // 21-11 (el usuario: «Hermanos de Sangre en la TV solo reproduce audio y se ve todo en negro»): si suena pero en
        // 6 s no aparece NINGUNA imagen, es que el video no se puede mostrar en este equipo: primero sin túnel y, si sigue
        // igual, otra fuente (o la pantalla de error); nunca quedarse en negro con sonido. No en En vivo ni en torrents
        if (!req.optBoolean("live") && l.torrent == null) hook(object : Player.Listener {
            var framed = false
            var retriedTunnel = false
            val check = object : Runnable {
                override fun run() {
                    if (framed || player !== p || isFinishing) return
                    if (!p.isPlaying || !p.currentTracks.containsType(C.TRACK_TYPE_VIDEO)) { window.decorView.postDelayed(this, 2000); return }
                    if (dev.tvchile.app.tv.Tunnel.active(p) && !retriedTunnel) {
                        retriedTunnel = true; dev.tvchile.app.tv.Tunnel.setFor(p, false); window.decorView.postDelayed(this, 6000); return
                    }
                    videoNotShown(p, "sin imagen en 6 s")
                }
            }
            override fun onRenderedFirstFrame() { framed = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && !framed) { window.decorView.removeCallbacks(check); window.decorView.postDelayed(check, 6000) }
            }
        })
        watch(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onLoadCompleted(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, info: androidx.media3.exoplayer.source.LoadEventInfo, data: androidx.media3.exoplayer.source.MediaLoadData) {
                if (data.dataType == C.DATA_TYPE_MANIFEST && tListAt < 0 && !tDone) { tListAt = TimingReport.since(tOpen); tListMs = info.loadDurationMs }
                if (data.dataType == C.DATA_TYPE_MANIFEST && player === p && !loaded) { fillBase = maxOf(fillBase, 0.45f); setFill(fillBase) }
                if (data.dataType != C.DATA_TYPE_MEDIA) return
                if (SideSubs.isSubUrl(info.dataSpec.uri.toString())) return // un subtítulo aparte no es video
                nuveDeniedN = 0 // solo cuentan los 403 seguidos (13-12)
                if (tChunkAt < 0 && !tDone) { tChunkAt = TimingReport.since(tOpen); tChunkKb = info.bytesLoaded / 1024; tChunkMs = info.loadDurationMs }
                synchronized(recentLoads) { recentLoads.addLast(longArrayOf(info.bytesLoaded, info.loadDurationMs, (data.mediaEndTimeMs - data.mediaStartTimeMs).coerceAtLeast(0))); while (recentLoads.size > 6) recentLoads.removeFirst() }
                // 26-12: lo que pesa de verdad el video (sin el sonido, que va en trozos aparte), por calidad
                if (data.trackType != C.TRACK_TYPE_AUDIO && data.trackType != C.TRACK_TYPE_TEXT) noteWeight(data.trackFormat?.bitrate ?: 0, info.bytesLoaded, data.mediaEndTimeMs - data.mediaStartTimeMs)
            }
            override fun onPlaybackStateChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, state: Int) {
                if (state == Player.STATE_READY && tReadyAt < 0 && !tDone) { tReadyAt = TimingReport.since(tOpen); tDiskKb = VideoStart.diskRead.get() / 1024 }
            }
            override fun onLoadError(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, info: androidx.media3.exoplayer.source.LoadEventInfo, data: androidx.media3.exoplayer.source.MediaLoadData, error: java.io.IOException, wasCanceled: Boolean) {
                if (!wasCanceled) { loadErrors++; lastLoadError = error.javaClass.simpleName + ": " + (error.message ?: "").take(80); nuveDenied(error) }
            }
            // 1.9.264: qué decodificador de video se usa (para el reporte de rendimiento del AV1 por software)
            override fun onVideoDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                videoDecoder = decoderName
                decStats = null
                if (tDecAt < 0 && !tDone) { tDecAt = TimingReport.since(tOpen); tDecMs = initializationDurationMs }
                window.decorView.removeCallbacks(decReport); window.decorView.postDelayed(decReport, 30_000)
            }
        })
        hook(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        stallWatchDone(p)
                        stallEnd(false)
                        seekReady() // 15-12: cuánto tardó el salto (reporte «saltos»)
                        hideArt()
                        showStatus(null)
                        netFails = 0
                        resumed = false
                        if (p.currentPosition > 3000) reconnects = 0
                        link?.nuve?.let { Nuve.recovered(prefs, it) }
                        // Al empezar a verse: de qué fuente sale (una vez por enlace; no en los canales en vivo)
                        if (!sourceShown) {
                            // 11-12: partió bien (en menos de 8 s desde que tuvo el enlace): su servidor ya no es «lento»
                            if (startAt > 0 && SystemClock.elapsedRealtime() - startAt < 8_000) SlowHosts.forget(SlowHosts.hostOf(link?.url))
                            timing(true, null)
                            playedUrl = link?.url; playedItem = itemKey() // 17-12: este enlace sí da video
                            sourceShown = true; source?.takeIf { showSources }?.let { toast("Fuente: $it") }
                            // Se recuerda la fuente que funcionó: la próxima vez de este título va directo a ella
                            // 1.9.262: si Nuve+ falló solo porque ESTE equipo no sabía mostrar su video, la otra fuente no
                            // queda recordada (si no, el título se quedaba pegado en ella aunque Nuve+ sí lo tenga)
                            val keep = !req.optBoolean("live") && !(nuveDeviceFail && link?.nuve == null) && !altOn // el inglés de otra fuente no reemplaza a la del título
                            if (keep) { if (forcedSource != null) SourceMemory.pin(this@PlayerActivity, showKey(), sourceId) else SourceMemory.worked(this@PlayerActivity, showKey(), itemKey(), sourceId) }
                            // REGLA 6: el código de Vimeos (servidor de videoapi.la) queda guardado para siempre
                            val kept = link?.let { k -> k.mix?.let { x -> if (x.reversed) k.copy(mix = null) else x.latino } ?: k } // con la mejor imagen, la fuente del título es la del sonido latino
                            if (keep) link?.player?.let { Videoapi.codeOf(it) }?.let { noteEmb("vimeos", it) }
                            if (keep) reportSeen(sourceId)
                            // 1.9.189: el enlace que se está viendo queda guardado 3 h para volver a abrirlo al instante
                            // (nunca Nuve+, torrents, DRM ni En vivo; videoapi.la sí desde la 1.9.333, con su reproductor)
                            kept?.let { lk -> if (keep && lk.nuve == null && lk.torrent == null && lk.telegram == null && lk.drm == null)
                                Prep.remember(this@PlayerActivity, itemKey(), lk.url, lk.hls, lk.headers, lk.ua, source, sourceId, lk.latino, lk.player) }
                            // 05-12: Mi fuente en Telegram: dónde está el video queda guardado (la próxima vez, sin la API)
                            link?.let { lk -> if (keep && lk.telegram != null) tgJson?.let { Prep.rememberTelegram(this@PlayerActivity, itemKey(), it, source, sourceId) } }
                            // El plan solo se guarda si lo que se ve salió de él (no de Nuve+ ni de un torrent)
                            link?.let { lk -> if (keep && lk.nuve == null && lk.torrent == null && lk.telegram == null) planCandidate?.let { Prep.savePlan(this@PlayerActivity, itemKey(), it) } }
                            planCandidate = null
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        showStatus("")
                        armStallWatch()
                        stallBegin(p)
                        onStall()
                    }
                    // Series: cuenta atrás y el siguiente episodio; si no hay más, sale
                    Player.STATE_ENDED -> if (run { skipIntro?.finish(p.duration); nextEp() == null }) finish() else if (nextCard.shown && !nextDismissed && countdown <= 0) { nextCard.setFill(1f); ui.post(countdownTick) } else startCountdown()
                    else -> Unit
                }
                updateProgress()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                if (isPlaying) scheduleHide() else ui.removeCallbacks(hideControls)
                if (isPlaying) hidePauseScreen() else armPauseScreen()
                if (inPip) updatePip() // el botón de la ventanita cambia entre pausar y seguir
            }

            // Texto: sin altura ni posición fijas del archivo (quedan abajo, crecen hacia arriba). Imágenes (PGS): tal cual
            override fun onCues(cueGroup: CueGroup) {
                if (ext.on) return // se está viendo (o preparando) uno de afuera
                subs.setCues(SubLines.join(cueGroup.cues))
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (loaded) lastTracksAt = SystemClock.elapsedRealtime()
                checkVideo(p, tracks)
                pickAudio(tracks)
                pickSubs(tracks)
                autoEnglish(tracks)
                if (panel.visibility == View.VISIBLE) buildPanel()
            }

            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) lastSeekAt = SystemClock.elapsedRealtime()
                // 15-12 (REGLA 8): Media3 no encontró imagen completa a menos de la tolerancia y dejó el salto en
                // «pedido − tolerancia» (un +10 s quedaba en +5 s): se salta al punto exacto
                if (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) snapFallback?.let { f ->
                    snapFallback = null
                    if (kotlin.math.abs(new.positionMs - f[1]) <= 40 && f[0] != f[1]) { p.setSeekParameters(SeekParameters.EXACT); p.seekTo(f[0]) }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                onError(error)
            }
        })
        // .mpd (DASH) y/o con DRM: lo arma LiveDrm (1.9.85); lo demás, como siempre
        val item = if (l.drm != null || l.url.contains(".mpd", true)) dev.tvchile.app.tv.LiveDrm.mediaItem(l.url, l.drm)
            else MediaItem.Builder().setUri(l.url).apply { if (l.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }
                // 28-12: los subtítulos que la fuente entrega aparte del video (se baja solo el que se elige)
                .setSubtitleConfigurations(if (!req.optBoolean("live")) if (l.mix?.reversed == false) emptyList() else SideSubs.configs(l.url) else emptyList()).build()
        // En vivo: empezar en la primera imagen completa del trozo (1.9.94, ver LiveKeyStart)
        if (req.optBoolean("live")) dev.tvchile.app.tv.LiveKeyStart(p).arm()
        // 1.9.206 (pedido del usuario 18-11: «que reproduzca extremadamente rápido»; eligió «Continuar viendo al
        // instante»): al reanudar se parte en la imagen completa anterior más cercana (como mucho 10 s antes de donde
        // quedó) en vez del segundo exacto, que obligaba a bajar el trozo y decodificar a escondidas hasta ese punto
        // (en una TV lenta, 1–4 s más). El ajuste solo se puede hacer cuando el video ya se abrió (se conocen sus
        // trozos o imágenes clave): ahí se repite el salto una vez, con la tolerancia. 0 peticiones
        if (aside == null && !req.optBoolean("live") && position > 3_000) {
            p.setSeekParameters(SeekParameters(10_000_000L, 0L))
            val target = position
            p.addListener(object : Player.Listener {
                var done = false
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    if (done || tracks.isEmpty) return
                    done = true
                    p.removeListener(this)
                    if (kotlin.math.abs(p.currentPosition - target) < 1_000) p.seekTo(target)
                }
            })
        }
        if (l.mix != null) { mixFirst(p, l.mix); if (aside == null) mixOriginal = l.mix.english }
        if (l.mix != null) p.setMediaSource(mixSource(sourceFactory.createMediaSource(item), l.mix), at) else p.setMediaItem(item, at)
        p.prepare()
        if (aside != null) { sideBuilt = Triple(p, hooks, watchers); return }
        p.playWhenReady = started
        video.player = p
        player = p
        if (speed != 1f) applySpeed() // la velocidad elegida sigue al reconectar o pasar de episodio
    }

    // ---------- Vigilante de arranque (05-12) ----------
    // El usuario: «En mi celular intenté reproducir VisionQuest, esperé y esperé y no pasó nada, tuve que salir y volver».
    // El reporte: el enlace preparado de GnulaHD (Vidara) entregó la lista a los 9,7 s y después NINGÚN trozo; el
    // reproductor siguió esperando 105 s sin pasar a otra fuente. Las revisiones que cambian de fuente solo miraban un
    // video YA empezado (stallWatch) o uno que suena sin imagen; antes de la primera imagen nada se daba cuenta, y
    // el reproductor reintenta el mismo trozo varias veces con esperas de hasta ~50 s cada una (se ve como «para siempre»).
    // Ahora, mientras no hay imagen: lenta ≠ muda. Si a los 20 s no llegó nada de la red en los últimos 10 s (muda), o a
    // los 45 s todavía no parte (lo normal es < 20 s; medido en los reportes: máx. 18 s), ese enlace se deja y se pasa a
    // la siguiente fuente (la que ya dejó lista la carrera: al instante). Sin internet no cuenta (no es la fuente) y no se
    // da el título por caído (una demora no prueba que no exista). No En vivo, torrents (esperan gente) ni Telegram
    // (tiene su propia revisión). 0 peticiones
    private var startAt = 0L
    @Volatile private var startFramed = false
    private var netSeen = 0L
    private var netMovedAt = 0L
    // Fuente del enlace PREPARADO que no partió: no se vuelve a probar en este título (la API aún no se consultó, así que
    // sacarla no cambia el número de las demás opciones)
    private var prepDead: Pair<String, String>? = null
    // Servidores que no partieron en este título: no se vuelven a probar (p. ej. el «Vidara guardado» de la API apunta
    // al MISMO video del mismo servidor que acaba de quedarse mudo)
    private var deadHosts: Pair<String, MutableSet<String>>? = null

    /** El enlace es de un servidor que ya no partió en este título (y el video aún no empezó): se salta. */
    private fun deadHost(l: Link): Boolean {
        if (l.torrent != null || l.telegram != null) return false
        val h = runCatching { URL(l.url).authority }.getOrNull() ?: return false
        if (goneHosts?.takeIf { it.first == itemKey() }?.second?.contains(h) == true) return true // 17-12: sin datos a mitad
        if (loaded) return false
        return deadHosts?.takeIf { it.first == itemKey() }?.second?.contains(h) == true
    }

    private fun armStartWatch(l: Link) {
        ui.removeCallbacks(startWatch)
        startFramed = false
        if (req.optBoolean("live") || l.torrent != null || l.telegram != null) return
        startAt = SystemClock.elapsedRealtime()
        netSeen = ParallelHttpDataSource.received.get()
        netMovedAt = startAt
        rateSamples.clear(); rateSamples.addLast(longArrayOf(startAt, netSeen))
        ui.postDelayed(startWatch, START_CHECK_MS)
    }

    // ---------- Rescate rápido al partir (11-12) ----------
    // El usuario: «se demora igual harto en reproducir una película, Amenaza explosiva se demora harto, mucho; la idea que
    // ninguno tarde tanto». El reporte (85 s): CineCalidad no la tenía, GnulaHD entregó a los 14 s un Vidara en un servidor
    // lentísimo (s14-s1001604.97bf1.com, ya visto con trozos de 1,4 MB en 28 s) y la app lo esperó 45 s antes de pasar a
    // Nuve+, que YA estaba lista desde la carrera. Ahora, si hay otra opción de la carrera ya lista (sin pedirle nada a
    // nadie: ya está sacada), el enlace que no termina de partir se deja antes: desde los 9 s si baja a menos del 70 % de lo
    // que pide el video, y a los 18 s igual. Vale también con la 1.ª imagen a la vista pero sin estar listo para seguir
    // (Nuve+ a 261 kb/s mostró una imagen y quedó 18 s cargando). El enlace lento no se pierde: si todo lo demás falla,
    // se vuelve a él (slowFallbacks). Su servidor queda anotado 3 h (SlowHosts) para no elegirlo primero la próxima vez.
    // Nunca con la fuente elegida a mano (modo prueba) ni con Mi fuente (REGLA 5). 0 peticiones
    private val rateSamples = ArrayDeque<LongArray>() // [cuándo, bytes recibidos]
    private class SlowLink(val item: String, val link: Link, val attempt: Int, val source: String?, val sourceId: String?, val kbps: Long)
    private val slowFallbacks = ArrayList<SlowLink>()
    private var rescues = 0

    /** Otra opción de la carrera ya sacada, que no es de un servidor lento ni de uno que no partió. */
    private fun readyRescue(cur: Link): Map.Entry<Int, RaceRun>? = runs.entries.filter { (a, r) ->
        val lk = r.link
        a != attempt && a !in tried && r.done && lk != null && lk.torrent == null && lk.url != cur.url && !deadHost(lk) && !SlowHosts.isSlowUrl(lk.url)
    }.minByOrNull { it.key }

    /** Lo que pide el video por segundo (bits): el formato que suena o la calidad elegida de la lista; si no se sabe, ~2,5 Mb/s. */
    private fun neededBps(p: ExoPlayer): Int = p.videoFormat?.bitrate?.takeIf { it > 0 } ?: tracksBps(p).takeIf { it > 0 } ?: RESCUE_DEFAULT_BPS

    /** El peso de la calidad elegida según la lista (0 = no lo dice). */
    private fun tracksBps(p: ExoPlayer): Int {
        for (g in p.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until g.length) if (g.isTrackSelected(i)) g.getTrackFormat(i).bitrate.takeIf { it > 0 }?.let { return it }
        }
        return 0
    }

    private fun rescueTo(p: ExoPlayer, l: Link, now: Long, waited: Long): Boolean {
        if (waited < RESCUE_CHECK_MS || forcedSource != null || sourceId == "mifuente") return false
        val first = rateSamples.firstOrNull() ?: return false
        val last = rateSamples.last()
        val span = last[0] - first[0]
        val bps = if (span >= 2_000) (last[1] - first[1]).coerceAtLeast(0) * 8_000 / span else -1L
        val kbps = if (bps >= 0) bps / 1000 else -1L
        val alt = readyRescue(l)
        if (alt == null) {
            // Enlace preparado al abrir la ficha (o guardado): no hubo carrera, así que no se sabe qué más hay. Si a los
            // 18 s baja a menos de la mitad de lo que pide el video, se le pide otra fuente a la API (sin esta) en vez de
            // esperar hasta 45 s; si nada más sirve, se vuelve a esta (slowFallbacks)
            val drip = waited >= DRIP_MS && bps >= 0 && bps < neededBps(p) / 6
            if (startFramed || (!drip && (!fromPrep || waited < RESCUE_MAX_MS || bps <= 0 || bps >= neededBps(p) / 2))) return false
            slowFallbacks.add(SlowLink(itemKey(), l, attempt, source, sourceId, kbps))
            rescues++
            ui.removeCallbacks(startWatch)
            startDead(p, l, waited, now - netMovedAt)
            return true
        }
        // 29-12: si llega bien y ya está juntando video, está por partir: no se bota (Volver al Futuro: 8,5 Mb/s para un video
        // de 2,1 y se cambió a otra peor)
        val coming = bps >= neededBps(p) && p.totalBufferedDuration > 0 && waited < START_MAX_MS
        val slow = (waited >= RESCUE_MAX_MS && !coming) || (bps >= 0 && bps < neededBps(p) * 7L / 10)
        if (!slow) return false
        val host = runCatching { URL(l.url).host }.getOrNull() ?: "?"

        playErrors.add("${source ?: host} ($host): lenta al partir (${if (kbps >= 0) "$kbps kb/s" else "?"} en ${waited / 1000} s), se pasó a otra ya lista")
        unsure = true // lenta ≠ que no exista
        SlowHosts.mark(SlowHosts.hostOf(l.url))
        if (kbps > 0) slowFallbacks.add(SlowLink(itemKey(), l, attempt, source, sourceId, kbps)) // muda del todo: no se vuelve
        rescues++
        dev.tvchile.app.tv.LiveSearch.diagPublic(this, "no-parte", "${itemKey()} ${source ?: ""} $host: lenta (${if (kbps >= 0) "$kbps kb/s" else "?"}, pide ${neededBps(p) / 1000} kb/s) en ${waited / 1000} s → ${alt.value.source ?: "otra"} · via $tVia · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        if (p.currentPosition > 0 && startFramed) position = p.currentPosition
        ui.removeCallbacks(startWatch)
        p.stop() // que el enlace viejo no siga bajando ni avise errores
        tried.add(attempt)
        attempt = alt.key
        pendingSource = alt.value.source
        pendingSourceId = alt.value.sourceId
        latinoHint = alt.value.link?.latino
        showStatus(dbg("Probando otra fuente…"))
        play(alt.value.link!!)
        return true
    }

    private val startWatch: Runnable = object : Runnable {
        override fun run() {
            val p = player ?: return
            val l = link ?: return
            if (isFinishing || isDestroyed || failed) return
            // Ya mostró la 1.ª imagen: si ya se veía (reconexión) se acabó; al abrir sigue solo el rescate rápido hasta que esté listo
            if (startFramed && loaded) return
            // Ya tiene video listo (en pausa de fondo puede no dibujar la imagen): partió
            if (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_ENDED) return
            val now = SystemClock.elapsedRealtime()
            val got = ParallelHttpDataSource.received.get()
            if (got != netSeen) { netSeen = got; netMovedAt = now }
            rateSamples.addLast(longArrayOf(now, got))
            while (rateSamples.size > 2 && now - rateSamples.first()[0] > RESCUE_WINDOW_MS) rateSamples.removeFirst()
            // Sin internet no es culpa de la fuente: se espera (al volver se cuenta de nuevo)
            if (!dev.tvchile.app.tv.NetWatch.online(this@PlayerActivity)) { startAt = now; netMovedAt = now; rateSamples.clear(); rateSamples.addLast(longArrayOf(now, got)); ui.postDelayed(this, START_CHECK_MS); return }
            val waited = now - startAt
            val quiet = now - netMovedAt
            // 11-12: otra opción ya lista y esta no termina de partir → se cambia ya (rescate rápido)
            if (!loaded && rescueTo(p, l, now, waited)) return
            // Ya se veía (se reconecta a mitad): solo si está muda (lenta ≠ muerta, 1.9.250); al abrir, además el tope
            // 27-12 («Pulentos», Mi fuente en archive.org a gotas): el video propio casi nunca está en otra fuente: se le
            // espera más (25 s sin llegar nada, 90 s en total) antes de dejarlo
            val mine = sourceId == "mifuente"
            if (!startFramed && ((waited >= START_QUIET_MS && quiet >= (if (mine) 25_000L else START_QUIET_GAP_MS)) || (!loaded && waited >= (if (mine) 90_000L else START_MAX_MS)))) { startDead(p, l, waited, quiet); return }
            ui.postDelayed(this, START_CHECK_MS)
        }
    }

    private fun startDead(p: ExoPlayer, l: Link, waited: Long, quiet: Long) {
        if (mixBack("no partió en ${waited / 1000} s")) return
        val host = runCatching { URL(l.url).host }.getOrNull() ?: "?"
        val why = if (quiet >= START_QUIET_GAP_MS) "no llegó nada en ${quiet / 1000} s" else "sin imagen en ${waited / 1000} s"
        playErrors.add("${source ?: host} ($host): no partió, $why")
        // Una demora no prueba que el título no exista (puede ser la red de la casa): si nada reproduce, no se oculta
        unsure = true
        if (fromPrep) sourceId?.let { prepDead = itemKey() to it }
        val item = itemKey()
        if (deadHosts?.first != item) deadHosts = item to HashSet()
        runCatching { URL(l.url).authority }.getOrNull()?.let { deadHosts!!.second.add(it) }
        SlowHosts.mark(SlowHosts.hostOf(l.url)) // 11-12: la próxima vez (otro título) queda para después
        dev.tvchile.app.tv.LiveSearch.diagPublic(this, "no-parte", "${itemKey()} ${source ?: ""} $host: $why · via $tVia · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        if (p.currentPosition > 0) position = p.currentPosition
        p.stop() // que el enlace viejo no siga bajando ni avise errores (eso llamaría a next() otra vez)
        showStatus(dbg("Probando otra fuente…"))
        next()
    }

    // ---------- Reporte de trabadas (1.9.241, StallReport) ----------
    private var bwMeter: DefaultBandwidthMeter? = null
    private val recentLoads = ArrayDeque<LongArray>() // [bytes, ms que tardó, ms de video] de los últimos trozos
    private var loadErrors = 0
    private var lastLoadError: String? = null
    private var stallAt = 0L
    private var lastTracksAt = 0L
    private var startedAt = 0L
    private var stallSnap: JSONObject? = null

    // Se quedó sin video viendo (no al abrir, ni justo después de adelantar/atrasar, ni en En vivo): foto del momento
    private fun         stallBegin(p: ExoPlayer) {
        if (!loaded || req.optBoolean("live") || stallAt > 0 || !p.playWhenReady) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastSeekAt < 3000) return
        stallAt = now
        stallSnap = runCatching { stallSnapshot(p) }.getOrNull()
        stallFixes.clear()
        recentStalls.addLast(now)
        applyRebufferGoal()
        // 26-12: el servidor no alcanza (o aún no se sabe): desde el próximo trozo, conexiones separadas (Net.splits)
        link?.takeIf { it.nuve == null && it.torrent == null && it.telegram == null }?.let { if (paceRatio() < 1.5) Net.split(HostSpeed.hostOf(it.url)) }
        probeHome()
    }

    // 1.9.250 (el usuario preguntó si un caché en Cloudflare o en R2 ayudaría): ¿lo lento es el internet de la casa o el
    // servidor del video? Con la primera trabada de cada video se mide la bajada desde Cloudflare Pages (2 MB de la APK,
    // que está en la red de Cloudflare cerca de la casa) y va en el reporte (`casa`, kb/s). Si la casa baja mucho más
    // rápido que el video, un caché en Cloudflare ayudaría; si no, el freno es la conexión. 0 Worker/D1
    @Volatile private var homeKbps = -1L
    private var homeProbed = false
    private fun probeHome() {
        if (homeProbed || android.os.Build.FINGERPRINT == "robolectric") return
        homeProbed = true
        BgThread({
            runCatching {
                val c = URL("https://tvchile.pages.dev/apk/app.apk?v=${BuildConfig.VERSION_NAME}").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 15000
                c.setRequestProperty("Range", "bytes=0-2097151")
                val t0 = SystemClock.elapsedRealtime()
                var n = 0L
                // Pages no respeta el Range (manda los 15 MB): se corta a los 2 MB
                c.inputStream.use { ins -> val buf = ByteArray(65536); while (n < 2_097_152) { val r = ins.read(buf); if (r < 0) break; n += r } }
                val ms = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1)
                if (n > 500_000) homeKbps = n * 8 / ms // bits/ms = kb/s
                c.disconnect()
            }
        }, "medir-casa").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    // 1.9.249 (el usuario: «sigue pegándose un montón»): cuánto juntar tras una trabada según las de los últimos 3 min:
    // 1 → lo normal (6 s), 2 → 15 s, 3 o más → 30 s. Con un servidor que da un poco menos de lo que pide el video, antes
    // se trababa cada 4–5 s; así se traba pocas veces y sigue de corrido entre medio. Vale para el video que sigue
    // (también al cambiar de fuente o servidor: lo pasado en el mismo título cuenta)
    private var loadCtl: RebufferLoadControl? = null
    private val recentStalls = ArrayDeque<Long>()
    private fun applyRebufferGoal() {
        val now = SystemClock.elapsedRealtime()
        while (recentStalls.isNotEmpty() && now - recentStalls.first() > 180_000) recentStalls.removeFirst()
        val r = paceRatio()
        val cap = if (r in 0.0..1.25) (STALL_MAX_WAIT_MS * r).toLong().coerceAtLeast(6_000L) else 30_000L
        val goal = maxOf(when (recentStalls.size) { 0, 1 -> 0L; 2 -> 15_000L; else -> 30_000L }.coerceAtMost(cap), paceGoalMs())
        loadCtl?.let { it.rebufferGoalUs = maxOf(goal * 1000, 0L).coerceAtLeast(1) }
    }

    // ---------- Colchón según el ritmo del servidor (15-12, como YouTube) ----------
    // El usuario: «algunos videos se pegan mucho, la idea es que se precarguen por delante harto, como un video de
    // YouTube». Los reportes: casi siempre el servidor entrega apenas lo que pide el video (Vidara 1,1–1,8 Mb/s con un
    // 1080p de 3 Mb/s; Vimeos 0,9 Mb/s con uno de 0,7) y lo adelantado estaba en 0: tras juntar 6 s se volvía a trabar al
    // rato. Ahora se mide cuánto entrega el servidor MIENTRAS el reproductor baja (no cuenta el rato en que ya tiene la
    // memoria llena) y se compara con lo que pide el video: si no alcanza holgado, tras una trabada se junta lo necesario
    // para ver el resto sin cortes (lo que falta × lo que no alcanza), entre 6 s y 2 min, y hasta llenar la memoria del
    // reproductor. Al partir pasa lo mismo, con tope de 20 s (ver startGate). Solo películas y series. 0 peticiones
    private var paceLastAt = 0L
    private var paceLastBytes = 0L
    // 16-12: a qué servidor corresponde lo medido (HostSpeed) y lo de FastAbr del reproductor actual
    private var speedUrl: String? = null
    private var abrState = FastAbr.State()
    private var startEstimate = START_BPS

    /** Lo que entregó el servidor del enlace actual (si se midió 8 s o más bajando) queda recordado; se empieza de cero. */
    private fun noteHostSpeed() {
        speedUrl?.let { u -> if (paceMs >= 8_000) HostSpeed.record(u, (paceBytes / paceMs * 8_000).toLong()) }
        speedUrl = null
        synchronized(weights) { weights.clear() }
        paceBytes = 0.0; paceMs = 0.0; paceLastAt = 0L
    }
    private var paceBytes = 0.0 // bytes recibidos mientras el reproductor bajaba (con olvido: ~últimos 40 s de bajada)
    private var paceMs = 0.0

    private fun paceSample(p: ExoPlayer) {
        val now = SystemClock.elapsedRealtime()
        val got = ParallelHttpDataSource.received.get()
        val dt = now - paceLastAt
        if (paceLastAt > 0 && dt in 1..3000 && p.isLoading) {
            val k = Math.pow(0.5, dt / 40_000.0)
            paceBytes = paceBytes * k + (got - paceLastBytes).coerceAtLeast(0)
            paceMs = paceMs * k + dt
        }
        paceLastAt = now; paceLastBytes = got
    }

    // 26-12: la lista dice el promedio de la película (3 Mb/s) y las escenas de ese momento pesaban 4,8 (o la lista no dice
    // nada y se suponía por el tamaño de la imagen): la cuenta decía «alcanza» con el video detenido y juntaba poco. Se usa
    // el peso real de los últimos ~8 trozos: tras una trabada se junta lo que de verdad hace falta
    private val weights = ArrayDeque<LongArray>() // [bytes, ms de video] de los últimos trozos de video de esta calidad
    private var weightFmt = 0
    private fun noteWeight(fmt: Int, bytes: Long, ms: Long) = synchronized(weights) {
        if (fmt != weightFmt) { weights.clear(); weightFmt = fmt }
        if (ms > 0 && bytes > 0) weights.addLast(longArrayOf(bytes, ms))
        while (weights.size > 8) weights.removeFirst()
    }
    private fun realBps(): Long = synchronized(weights) {
        val ms = weights.sumOf { it[1] }
        if (weights.size < 3 || ms < 6_000) 0 else weights.sumOf { it[0] } * 8_000 / ms
    }

    /** Lo que entrega el servidor dividido por lo que pide el video (1 = justo). -1 = aún no se sabe. */
    private fun paceRatio(): Double {
        val bps = maxOf(videoBps(), realBps())
        if (bps <= 0 || paceMs < 8_000) return -1.0
        val need = (bps + 128_000) / 8.0 / 1000 * maxOf(1f, speed) // (a 2x se gasta el doble) bytes por ms de video (+ el sonido)
        return paceBytes / paceMs / need
    }

    private fun paceGoalMs(): Long {
        val p = player ?: return 0
        if (req.optBoolean("live") || link?.torrent != null || link?.telegram != null) return 0
        val r = paceRatio()
        if (r < 0 || r >= 1.25) return 0
        val left = (p.duration - p.currentPosition).takeIf { p.duration > 0 } ?: 30 * 60_000L
        // 25-12 (reportes: «Capitán América» y «El Chavo» en Vidara, 28–107 s parados juntando hasta 2 min de video): lo que
        // se junta tiene además un tope de ESPERA: nunca más de lo que llega en ~25 s
        return (left * (1.25 - r)).toLong().coerceAtMost((STALL_MAX_WAIT_MS * r).toLong()).coerceIn(6_000L, 120_000L)
    }

    // ---------- Sin datos a mitad del video (17-12) ----------
    // El usuario con «Your Honor» (AllCalidad, servidor de Vimeos): partió bien y a los 14 s el servidor dejó de mandar
    // video SIN dar ningún error; 2 minutos cargando «para siempre». Antes solo se hacía algo a los 30 s sin trozos y
    // únicamente si la carrera había dejado otra fuente lista; partiendo con el enlace preparado al abrir la ficha no hay
    // carrera, así que nada. Ahora se mira al segundo si llega algo (cualquier byte de video, de internet o del disco):
    // 1) sin llegar NADA en 6 s (o a gotas: menos de 1/4 de lo que pide el video), se REABRE EL MISMO enlace en el mismo
    //    punto con una conexión nueva (lo mismo que salir y volver a entrar, pero solo: casi siempre la conexión quedó
    //    colgada, la fuente sirve); hasta 2 veces, con 10 s de espera tras reabrir;
    // 2) si su servidor sigue sin mandar nada, como último recurso otra fuente en el mismo punto: la que dejó lista la
    //    carrera o, si no hay, la siguiente opción de la API, nunca en el mismo servidor (videoapi.la, AllCalidad y
    //    LaMovie entregan el MISMO video de Vimeos). Si nada más sirve, se vuelve a este (mejor lento que nada).
    // Vale para cualquier espera a mitad del video, también tras adelantar o atrasar (un salto a un punto donde el
    // servidor se colgó quedaba igual: con 10 s, lo que tarda en contestar un pedido nuevo a un servidor lejano). Las
    // reaperturas se olvidan tras 30 s de video bien. Lento pero llegando no se toca (lo junta el colchón según el ritmo).
    // Sin internet, en pausa o con la app atrás no cuenta. Nunca torrents (esperan gente), Telegram (tiene su revisión) ni En vivo; con Mi fuente o la fuente elegida a
    // mano solo se reabre (no se cambia). 0 peticiones a la API salvo, en el último recurso, el play de la otra opción
    private var watchOn = false // vigilando una espera a mitad del video (cualquiera: trabada o salto)
    private var watchFrom = 0L
    private var watchTick = 0L // última vuelta de la vigilancia (si se cortó sola, se vuelve a armar)
    private var reopenPos = 0L // dónde se reabrió por última vez (las reaperturas se olvidan tras 30 s de video bien)
    private var stallNetSeen = 0L
    private var stallNetAt = 0L // última vez que llegó algo (o que se reabrió el enlace)
    private var stallReopens = 0 // reaperturas del enlace actual en esta trabada
    private var stallUrl: String? = null
    private var stallOpenedAt = 0L // cuándo se (re)abrió el enlace que suena, dentro de esta trabada (0 = el de antes)
    private val stallFixes = ArrayList<String>() // qué se hizo (va en el reporte de trabadas)
    private val stallRate = ArrayDeque<LongArray>() // [cuándo, bytes]: lo que llegó en los últimos ~8 s
    // Servidores que se quedaron sin mandar nada a mitad en este título: no se vuelven a probar (salvo como último recurso)
    private var goneHosts: Pair<String, MutableSet<String>>? = null

    private fun stallBytes() = ParallelHttpDataSource.received.get() + VideoStart.diskRead.get()

    /** Empieza a vigilar una espera a mitad del video (también tras un salto: adelantar a un punto donde el servidor se colgó). */
    private fun armStallWatch() {
        if (!loaded || req.optBoolean("live")) return
        val now = SystemClock.elapsedRealtime()
        if (watchOn && now - watchTick < 3_000) return // ya vigila (sigue tras reabrir o cambiar de fuente)
        watchOn = true; watchFrom = now; watchTick = now
        stallNetSeen = stallBytes(); stallNetAt = now
        stallRate.clear(); stallRate.addLast(longArrayOf(now, stallNetSeen))
        // Tras un salto el pedido es nuevo (conectar y la 1.ª respuesta de un servidor lejano): la espera larga
        stallOpenedAt = if (now - lastSeekAt < 3_000) now else 0L
        if (link?.url != stallUrl) { stallUrl = link?.url; stallReopens = 0 }
        ui.removeCallbacks(stallWatch)
        ui.postDelayed(stallWatch, 1000)
    }

    /** Volvió el video: termina la vigilancia. Las reaperturas se olvidan recién con 30 s de video bien (si vuelve a
     *  trabarse enseguida en el mismo punto, sigue la cuenta y se pasa a otra fuente en vez de reabrir para siempre). */
    private fun stallWatchDone(p: ExoPlayer) {
        watchOn = false
        ui.removeCallbacks(stallWatch)
        if (stallReopens > 0 && p.currentPosition - reopenPos > 30_000) stallReopens = 0
    }

    private val stallWatch: Runnable = object : Runnable {
        override fun run() {
            if (!watchOn || isFinishing || isDestroyed || failed) { watchOn = false; return }
            val p = player
            val l = link
            val now = SystemClock.elapsedRealtime()
            watchTick = now
            val got = stallBytes()
            if (got != stallNetSeen) { stallNetSeen = got; stallNetAt = now }
            stallRate.addLast(longArrayOf(now, got))
            while (stallRate.size > 2 && now - stallRate.first()[0] > 8_000) stallRate.removeFirst()
            // Otra fuente (cambió el enlace): cuenta propia desde que se abrió
            if (l != null && l.url != stallUrl) { stallUrl = l.url; stallReopens = 0; stallOpenedAt = now; stallNetAt = now }
            if (p != null && p.playbackState == Player.STATE_ENDED) { watchOn = false; return }
            // No es culpa de este servidor: en pausa, la app atrás, sin internet (o un tipo que tiene su propia revisión)
            val waiting = p == null || l == null || !p.playWhenReady || !started ||
                l.torrent != null || l.telegram != null || req.optBoolean("live") || !dev.tvchile.app.tv.NetWatch.online(this@PlayerActivity)
            if (waiting) {
                stallNetAt = now
                stallRate.clear(); stallRate.addLast(longArrayOf(now, got))
                ui.postDelayed(this, 1000); return
            }
            p!!; l!!
            // Reabriendo (tras un error del reproductor, lo de siempre): se sigue contando, pero no se hace nada todavía
            if (p.playbackState != Player.STATE_BUFFERING) { ui.postDelayed(this, 1000); return }
            val silent = now - stallNetAt
            val limit = if (stallOpenedAt > 0) STALL_SILENT_AFTER_MS else STALL_SILENT_MS
            val first = stallRate.first()
            val span = now - first[0]
            val bps = if (span >= 6_000) (got - first[1]).coerceAtLeast(0) * 8_000 / span else -1L
            val since = now - (if (stallOpenedAt > 0) stallOpenedAt else watchFrom)
            val trickle = since >= STALL_SLOW_MS && bps >= 0 && bps < (neededBps(p) + 128_000L) / 4
            // 26-12 (pedido del usuario: «que no cambie de fuente ni de calidad»): se quitó el cambio de fuente a los 40 s
            // parado con un servidor lento (25-12). Lento pero llegando, se queda en la misma fuente, que ahora va por
            // conexiones separadas (Net.splits). Solo se cambia si dejó de mandar video (después de reabrirla 2 veces)
            if (silent < limit && !trickle) { ui.postDelayed(this, 1000); return }
            val why = if (silent >= limit) "no llegó nada en ${silent / 1000} s" else "llega a gotas (${bps / 1000} kb/s)"
            // 27-12 («Como si fuera la primera vez», NetMirror a gotas al saltar al minuto 15): a gotas NO se cambia de fuente
            // (regla del usuario; se cambiaba tras 2 reaperturas): se reabre con muchas conexiones a la vez y se espera ahí
            // (migajas, menos de 1/20 de lo que pide el video = dejó de mandar: sigue la regla de abajo)
            if (silent < limit && bps >= neededBps(p) / 20) {
                if (l.nuve == null) ParallelHttpDataSource.forceWide(ParallelHttpDataSource.lastHost)
                if (stallReopens < STALL_REOPENS) stallReopen(p, l, why) else ui.postDelayed(this, 1000)
                return
            }
            if (stallReopens < (if (sourceId == "mifuente") STALL_REOPENS_MINE else STALL_REOPENS) || forcedSource != null) stallReopen(p, l, why) else stallSwitch(p, l, why)
        }
    }

    /** El mismo enlace, en el mismo punto, con una conexión nueva (la colgada se corta y las libres se cierran). */
    private fun stallReopen(p: ExoPlayer, l: Link, why: String) {
        stallReopens++
        stallFixes.add("reabre: $why")
        val host = runCatching { URL(l.url).host }.getOrNull() ?: "?"
        playErrors.add("${source ?: host} ($host): sin datos a mitad ($why), se reabre")
        if (p.currentPosition > 0) position = p.currentPosition
        reopenPos = position
        p.stop() // el reproductor corta el pedido colgado
        Net.videoFresh() // y las conexiones que quedaron libres se cierran: la reapertura abre una nueva
        val now = SystemClock.elapsedRealtime()
        stallOpenedAt = now; stallNetAt = now
        stallRate.clear(); stallRate.addLast(longArrayOf(now, stallBytes()))
        ui.postDelayed({
            if (isFinishing || failed || link !== l || !watchOn) return@postDelayed
            play(l)
            ui.removeCallbacks(startWatch) // esta vigilancia (stallWatch) se encarga mientras dure la trabada
        }, 300)
        ui.postDelayed(stallWatch, 1000)
    }

    /** Último recurso: otra fuente en el mismo punto (la lista de la carrera o la siguiente opción), nunca este servidor. */
    private fun stallSwitch(p: ExoPlayer, l: Link, why: String) {
        if (mixBack("se trabó: $why")) { ui.postDelayed(stallWatch, 1000); return }
        stallFixes.add("otra fuente: $why")
        ui.postDelayed(stallWatch, 1000) // la vigilancia sigue con la otra fuente (cuenta propia: stallUrl)
        val host = runCatching { URL(l.url).host }.getOrNull() ?: "?"
        playErrors.add("${source ?: host} ($host): sin datos a mitad ($why) tras reabrir $stallReopens veces, se pasa a otra")
        unsure = true // una demora no prueba que el título no exista
        SlowHosts.mark(SlowHosts.hostOf(l.url))
        dev.tvchile.app.tv.LiveSearch.diagPublic(this, "sin-datos", "${itemKey()} ${source ?: ""} $host: $why, reabierto $stallReopens · via $tVia · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        val item = itemKey()
        if (goneHosts?.first != item) goneHosts = item to HashSet()
        runCatching { URL(l.url).authority }.getOrNull()?.let { goneHosts!!.second.add(it) }
        slowFallbacks.add(SlowLink(item, l, attempt, source, sourceId, 1)) // si nada más sirve, se vuelve a este
        if (p.currentPosition > 0) position = p.currentPosition
        if (switchToReadyAlt(p)) return
        p.stop()
        if (fromPrep) sourceId?.let { prepDead = item to it } // la API no la vuelve a ofrecer primero
        showStatus(dbg("Probando otra fuente…"))
        next()
    }

    private fun stallEnd(exited: Boolean) {
        val at = stallAt; if (at <= 0) return
        stallAt = 0
        val ev = stallSnap ?: return
        stallSnap = null
        ev.put("ms", SystemClock.elapsedRealtime() - at)
        if (stallFixes.isNotEmpty()) ev.put("arreglos", org.json.JSONArray(stallFixes)) // 17-12: reabrió / otra fuente
        if (homeKbps > 0) ev.put("casa", homeKbps) // internet de la casa medido contra Cloudflare (kb/s)
        if (exited) ev.put("salio", true) // se salió del reproductor sin que volviera el video
        // 25-12: una trabada larga por un servidor que no alcanza: queda anotado como lento 3 h y su enlace ya no es «el
        // último bueno» (antes, salir y volver a entrar abría otra vez el mismo enlace lento)
        val l = link
        if (l != null && l.nuve == null && l.torrent == null && l.telegram == null && ev.optLong("ms") >= 10_000 && forcedSource == null && sourceId != "mifuente") {
            SlowHosts.mark(SlowHosts.hostOf(l.url))
            Prep.forget(this, itemKey())
        }
        StallReport.add(this, ev)
    }

    private fun stallSnapshot(p: ExoPlayer): JSONObject {
        val l = link
        val pos = p.currentPosition
        val fmt = p.videoFormat
        val ev = JSONObject()
            .put("t", req.optString("title").take(60))
            .put("src", source ?: sourceId ?: "?").put("srcId", sourceId ?: "")
            .put("host", runCatching { URL(l?.url).host }.getOrNull() ?: "")
            .put("tipo", when { l == null -> "?"; l.torrent != null -> "torrent"; l.nuve != null -> "nuve"; l.player != null -> "videoapi"; l.hls -> "hls"; else -> "archivo" })
            .put("pos", pos / 1000).put("dur", p.duration.takeIf { it > 0 }?.div(1000) ?: 0)
            .put("cargado", (p.bufferedPosition - pos).coerceAtLeast(0)) // ms de video listos en memoria
            .put("disco", (maxOf(readAhead?.readyMs ?: 0L, tgReadyMs(p, p.duration.coerceAtLeast(0))) - maxOf(pos, p.bufferedPosition)).coerceAtLeast(0)) // ms listos en el disco después de lo que hay en memoria (1.9.254)
            .put("libreMb", VideoStart.freeBytes(this) / 1048576).put("bajando", readAhead?.inflightCount ?: 0) // 1.9.254: trozos que el adelanto al disco baja en ese momento
            .put("calidad", fmt?.let { "${it.width}x${it.height} ${it.bitrate / 1000} kb/s" } ?: "")
            .put("calidades", p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.sumOf { it.length })
            .put("vel", (bwMeter?.bitrateEstimate ?: 0L) / 1000) // velocidad medida por el reproductor (kb/s)
            .put("juntar", (loadCtl?.rebufferGoalUs ?: 0L) / 1000) // 1.9.249: cuánto se junta tras esta trabada (ms; 0 = lo normal)
            .put("ritmo", paceRatio().let { if (it < 0) -1.0 else Math.round(it * 100) / 100.0 }) // 15-12: lo que entrega el servidor / lo que pide el video
            .put("parteCon", startEstimate / 1000) // 16-12: con qué velocidad supuesta partió (kb/s; 4000 = sin recordar)
            .put("ancho", l != null && ParallelHttpDataSource.isWide(runCatching { URL(l.url).host }.getOrNull(), l.headers)) // 1.9.511: modo ancho
            .put("tope", HostGate.limit(ParallelHttpDataSource.lastHost ?: HostSpeed.hostOf(l?.url ?: "")).let { if (it >= HostGate.FREE) 0 else it }) // 29-12: conexiones que acepta ese servidor (0 = sin tope)
            .put("pista", if (lastTracksAt > 0) SystemClock.elapsedRealtime() - lastTracksAt else -1L) // 29-12: ms desde que se cambió de audio, subtítulo o calidad
            .put("salto", if (lastSeekAt > 0) SystemClock.elapsedRealtime() - lastSeekAt else -1L)
            .put("vuelta", if (startedAt > 0) SystemClock.elapsedRealtime() - startedAt else -1L) // desde que la pantalla volvió a verse
            .put("separadas", l != null && Net.splits(runCatching { URL(l.url).host }.getOrNull(), l.headers)) // 26-12: conexiones separadas (Net.splits)
            .put("red", netKind())
            .put("trabadas90s", stalls.size)
            .put("erroresBajada", loadErrors)
            .put("minuto", (pos / 60000).toInt())
        lastLoadError?.let { ev.put("ultimoError", it) }
        // Los últimos trozos: cuánto pesaban, cuánto tardaron y cuánto video traían (si tardan más que el video que traen, se traba)
        synchronized(recentLoads) {
            ev.put("trozos", org.json.JSONArray().apply { recentLoads.forEach { (b, ms, v) -> put("${b / 1024} KB en ${ms} ms (${v / 1000} s de video)") } })
        }
        return ev
    }

    private fun netKind(): String = runCatching {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching "sin red"
        when {
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "cable"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "móvil"
            else -> "otra"
        } + (caps.linkDownstreamBandwidthKbps.takeIf { it > 0 }?.let { " ~${it / 1000} Mb/s" } ?: "")
    }.getOrDefault("?")

    // Se cortó: si ya se estaba viendo, el MISMO enlace en el mismo punto (hasta RECONNECTS veces); si no, el siguiente
    // videoapi.la: si se traba 2 veces en 90 s (sin contar las de un salto), se le pide otro enlace en OTRO de sus
    // servidores (p4, p5, p6, s10…: van a velocidades distintas) y se sigue en el mismo punto. Directo a su
    // reproductor, sin pasar por la API. Hasta 3 cambios por video
    private fun onStall() {
        val l = link ?: return
        // 1.9.250 (el usuario: «cambiar de fuentes es tonto, debe ser la última opción»): una trabada ya no cambia de
        // fuente ni de servidor (eso recargaba el video y casi nunca era mejor). Con 2 trabadas seguidas se baja la calidad
        // si el video trae varias (stallFix); cambiar queda solo para una fuente MUERTA (stallWatch, 17-12: antes se reabre)
        stallFix(l)
    }

    // Solo se cuentan (reporte de trabadas). 26-12 (pedido del usuario: «la idea es que no cambie de fuente ni de calidad;
    // haz que la fuente no se pegue»): una trabada ya no baja la calidad (antes, a las 2 en 90 s) ni cambia de fuente
    private fun stallFix(l: Link) {
        if (!loaded || l.torrent != null || req.optBoolean("live")) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastSeekAt < 3000) return
        stalls.addLast(now)
        while (stalls.isNotEmpty() && now - stalls.first() > 90_000) stalls.removeFirst()
    }

    // 13-12 (el usuario: «Futurama, Nuve+ se pega constantemente»; reporte: Nuve+ andando bien y en el minuto 8 su servidor
    // de video respondió 403 a cada trozo, 32 errores y 70 s parado, hasta que se cambió de fuente): el enlace de Nuve+
    // venció a mitad del capítulo. El reproductor reintenta un 403 de un trozo sin avisar error, así que nunca se llegaba
    // a pedir uno nuevo. Ahora, con el video ya empezado, 2 respuestas 401/403/410 seguidas del servidor de Nuve+ piden
    // el enlace de nuevo UNA vez a la misma cuenta (REGLA 4: «si ese enlace vence, se pide de nuevo una vez») y se sigue
    // en el mismo punto. Si vuelve a pasar, la regla de siempre (otra fuente ya lista). 2 pedidos a Nuve+ como mucho
    private var nuveDeniedN = 0
    private var nuveRenewed = false
    private fun nuveDenied(error: java.io.IOException) {
        val l = link ?: return
        if (l.nuve == null || !loaded || nuveRenewed) return
        val code = (error as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode ?: return
        if (code != 401 && code != 403 && code != 410) return
        if (++nuveDeniedN < 2) return
        nuveRenewed = true
        ui.post {
            val p = player ?: return@post
            if (link !== l || isFinishing) return@post
            playErrors.add("Nuve+: el enlace venció a mitad (HTTP $code), se pidió uno nuevo")
            position = p.currentPosition
            Nuve.forget()
            refetched = true
            reconnects = 0
            showStatus("Reconectando…")
            load()
        }
    }

    /** Pasa a otra fuente ya sacada en la carrera (lista para usar), que no sea la actual ni Nuve+. */
    private fun switchToReadyAlt(p: ExoPlayer): Boolean {
        val ready = runs.entries.filter { (a, r) -> a != attempt && a !in tried && r.done && r.link != null && r.link?.nuve == null && !deadHost(r.link!!) }
        // 13-12: primero las que no están en un servidor lento (Futurama: al morir Nuve+ pasó a «Filemoon guardado», el
        // mismo video del mismo servidor que GnulaHD, rescatado por lento al partir, y se trabó igual). Si solo quedan
        // lentas, la lenta (mejor lenta que nada)
        val alt = ready.firstOrNull { !SlowHosts.isSlowUrl(it.value.link?.url) } ?: ready.firstOrNull()
        if (alt == null) return false
        Prep.forget(this, itemKey()) // este enlace se traba: no se vuelve a usar al reabrir
        if (p.currentPosition > 0) position = p.currentPosition
        tried.add(attempt)
        attempt = alt.key
        pendingSource = alt.value.source
        pendingSourceId = alt.value.sourceId
        latinoHint = alt.value.link?.latino
        showStatus(dbg("Cambiando de fuente…"))
        play(alt.value.link!!)
        return true
    }

    // Se cortó. Sin red: se reintenta con espera creciente (nunca cambia de servidor ni da el título por caído).
    // Si ya se estaba viendo: el MISMO enlace en el mismo punto (hasta RECONNECTS veces) y, si sigue fallando
    // (el enlace venció), un enlace nuevo del MISMO servidor. Solo después, el siguiente servidor.
    // ---------- Video que no se puede mostrar (21-11, «solo reproduce audio y se ve todo en negro») ----------
    private var videoFailHandled: Link? = null
    @Volatile private var nuveInfo: JSONObject? = null // los datos de Nuve+ del enlace que suena (para pedir otro de su lista)
    // 04-12 (el usuario: «El Príncipe de Egipto se sigue pegando ferozmente»): si un video de Mi fuente por Telegram no
    // muestra imagen (equipo con poco espacio, internet/servidor lento), se descarta por este título y no se vuelve a
    // probar en este play (REGLA 6: no quedarse colgado en una sola fuente). Se reinicia por título/episodio.
    @Volatile private var tgGaveUp = false
    @Volatile private var tgJson: JSONObject? = null // los datos de Telegram del video que suena (se guardan al verse: Prep.rememberTelegram)

    /** El video trae imagen, pero este equipo no sabe mostrarla (Dolby Vision perfil 5, AV1 sin decodificador…). */
    private fun checkVideo(p: ExoPlayer, tracks: Tracks) {
        if (req.optBoolean("live")) return
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        if (groups.isEmpty() || groups.any { g -> (0 until g.length).any { g.isTrackSupported(it) } }) return
        videoNotShown(p, "video no compatible")
    }

    private fun videoNotShown(p: ExoPlayer, why: String) {
        val l = link ?: return
        if (videoFailHandled === l || player !== p) return
        videoFailHandled = l
        val fmt = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }
            .joinToString("; ") { f -> "${f.sampleMimeType ?: "?"} ${f.codecs ?: ""} ${f.width}x${f.height}".trim() }
        val host = runCatching { URL(l.url).host }.getOrNull() ?: "?"
        playErrors.add("$host: $why ($fmt)")
        // 1.9.261: el video existe pero ESTE equipo no lo sabe mostrar: si nada más reproduce, el título NO se da por caído
        // (antes se avisaba /dead y la API escondía «Hermanos de Sangre» para todos)
        unsure = true
        if (l.nuve != null) nuveDeviceFail = true
        if (l.telegram != null) { tgGaveUp = true; Telegram.release(); Prep.forgetTelegram(this, itemKey()) } // no reintentar Telegram en este título; soltar lo bajado
        // Al registro siempre (aunque otra fuente lo arregle): así se sabe qué formatos no se ven en qué equipos
        dev.tvchile.app.tv.LiveSearch.diagPublic(this, "sin-imagen", "${itemKey()} ${source ?: ""} $host: $why · $fmt · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        if (p.currentPosition > 0) position = p.currentPosition
        p.stop()
        // 21-11 (el usuario: «lo quiero ver en Nuve+, pero salta a otro servidor»): en Nuve+, primero OTRO enlace de la
        // misma lista (que sí se vea en este equipo); recién si no hay, otra fuente
        val nv = nuveInfo
        if (l.nuve != null && nv != null) {
            val src = source; val sid = sourceId
            lifecycleScope.launch {
                val alt = withContext(Dispatchers.IO) { Nuve.markUnplayable(nv); runCatching { Nuve.alternative(nv) }.getOrNull() }
                if (isFinishing || isDestroyed) return@launch
                if (alt != null) {
                    playErrors.add("Nuve+: otro enlace de su lista")
                    pendingSource = src; pendingSourceId = sid
                    play(Link(alt.url, alt.hls, alt.headers, Nuve.UA, nuve = l.nuve))
                } else next()
            }
            return
        }
        next() // otra fuente (o la pantalla de error si no queda ninguna)
    }

    private fun onError(error: PlaybackException) {
        if (mixBack("${error.errorCodeName} ${error.cause?.message?.take(80) ?: ""}")) return
        // 02-12: falla DE LA FUENTE antes de verse (403/404/410/5xx, una página en vez de video): cuenta para suspenderla
        // sola si se repite en varios títulos (srchealth.js). La red de la casa, los decodificadores y los cortes a mitad
        // de película (enlaces que vencen) no cuentan
        if (!loaded && sourceFault(error)) noteBroken(sourceId)
        // 1.9.199: para el registro (si al final nada reproduce): qué fuente y qué error
        playErrors.add("${pendingSource ?: link?.let { runCatching { URL(it.url).host }.getOrNull() } ?: "?"}: ${error.errorCodeName} ${error.cause?.javaClass?.simpleName ?: ""} ${error.cause?.message?.take(60) ?: ""}".trim())
        val p = player ?: return
        if (p.currentPosition > 0) position = p.currentPosition
        // 29-12: con la app atrás y el video ya visto (otra app le quitó el decodificador, la red se durmió): no es culpa de la
        // fuente. Se suelta y al volver se abre el mismo enlace en el mismo punto
        if (!started && loaded && bgKept) { ui.post { releaseInBg() }; return }
        val l = link
        // 12-12 (el usuario con «Animal»: «queda cargando y da error de sin internet»): un servidor de VIDEO que no
        // contesta (conexión rechazada o sin respuesta) se tomaba como «sin internet»: se reintentaba el MISMO enlace 6
        // veces con esperas crecientes (más de 1 min cargando) y al final salía «Sin conexión a internet», sin probar
        // las demás fuentes. Ahora, si el video aún no partió y el equipo SÍ tiene internet, es la fuente: 1 reintento
        // y la siguiente fuente (la que ya dejó lista la carrera sale al instante). Sin internet de verdad, lo de siempre
        if (isNetwork(error) && !loaded && !req.optBoolean("live") && l != null && l.torrent == null && homeOnline()) {
            val host = runCatching { URL(l.url).host }.getOrNull() ?: "?"
            if (srcNetUrl != l.url) { srcNetUrl = l.url; srcNetFails = 0 }
            if (srcNetFails < 1) {
                srcNetFails++
                showStatus("")
                lifecycleScope.launch { delay(1_000); if (!isFinishing && player === p && link === l) play(l) }
                return
            }
            srcNetFails = 0
            playErrors.add("${source ?: host} ($host): el servidor del video no respondió (${error.errorCodeName})")
            unsure = true // la casa tiene internet, pero una demora no prueba que el título no exista
            // 13-12: el servidor que de verdad no conectó (en NetMirror, el de los trozos: s27.makhi21…), no el de la lista
            // (tv.imgcdn.kim es el de TODAS las listas de NetMirror: anotarlo apartaba NetMirror en todos los títulos 3 h)
            SlowHosts.mark(FAILED_HOST.find(error.cause?.message ?: "")?.groupValues?.get(1)?.lowercase() ?: SlowHosts.hostOf(l.url))
            p.stop()
            showStatus(dbg("Probando otra fuente…"))
            next()
            return
        }
        if (isNetwork(error)) {
            // 17-12: con internet en la casa, un enlace que ya se veía y no conecta 2 veces se pide de nuevo (otro token u
            // otro servidor) en vez de insistir 45 s con el mismo y terminar en «Sin conexión»
            if (l != null && netFails >= 2 && !refetched && homeOnline() && !req.optBoolean("live") && l.torrent == null) {
                refetched = true
                refetchedAt = SystemClock.elapsedRealtime()
                netFails = 0
                reconnects = 0
                Net.videoFresh()
                load()
                return
            }
            if (netFails < NET_RETRIES) {
                netFails++
                showStatus("Reconectando…")
                Net.videoFresh() // 17-12: las conexiones libres del video se cierran: el reintento abre una nueva
                lifecycleScope.launch {
                    delay(backoff())
                    if (!isFinishing && player === p) { if (l != null) play(l) else load() }
                }
            } else {
                netFails = 0
                player?.release()
                player = null
                fail("Sin conexión a internet. Pulsa OK para reintentar.")
            }
            return
        }
        // Mega / page: el enlace en vivo pudo vencer o cambiar de servidor: se saca uno nuevo (hasta 3 veces/10 min)
        if ((Mega.isMega(req.optString("directUrl")) || LiveResolve.isPage(req.optString("directUrl"))) && megaRetry()) {
            megaFresh = true
            showStatus("Reconectando…")
            load()
            return
        }
        // Nuve+: el video guardado (reutilizado) pudo vencer: se pide de nuevo UNA vez a la misma cuenta antes de pasar
        // a otra opción (si no, un enlace vencido mandaría a la cuenta de respaldo sin necesidad)
        if (l?.nuve != null) {
            val wasCached = nuveCached
            Nuve.forget()
            if (wasCached && !refetched) {
                refetched = true
                reconnects = 0
                load()
                return
            }
        }
        // Torrent: una pieza no llegó (nadie la tiene) o el archivo no se puede reproducir. Un reintento y, si no, la
        // siguiente opción (esperar más solo deja al usuario mirando la carga)
        if (l?.torrent != null) {
            if (position > 3000 && reconnects < 1) {
                reconnects++
                showStatus("Reconectando…")
                play(l)
            } else next()
            return
        }
        // 17-12: también si ESTE enlace ya mostró video en este título aunque vaya en los primeros 3 s (antes saltaba
        // directo a otra fuente y, sin otra, al error; One Piece de AnimeNeon partió, falló al segundo y con Reintentar,
        // el mismo enlace, se vio bien). Una pausa corta: el servidor de Filemoon a veces da un 404 que se pasa solo
        // 23-12: un video de Telegram que el reproductor no puede leer (error del archivo, no de la red) no se reabre:
        // salía igual y tras ~30 s quedaba la pantalla de error sin probar las demás fuentes. Se pasa a la siguiente
        // 25-12: si ya se estaba viendo y lo que falló fue el archivo en el disco (Android o TDLib lo borró), se reabre en el
        // mismo punto (hasta 2 veces): el video está bien
        val tgGone = l?.telegram != null && loaded && reconnects < 2 && generateSequence(error.cause) { it.cause }.take(5).any { it is java.io.FileNotFoundException }
        if (l?.telegram != null && !tgGone && (error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED || error.errorCode in 3000..3999)) {
            playErrors.add("Telegram: el archivo no se pudo leer (${error.cause?.javaClass?.simpleName ?: error.errorCodeName})")
            tgGaveUp = true; Telegram.release(); Prep.forgetTelegram(this, itemKey())
            next(); return
        }
        val shown = tgGone || (l != null && l.url == playedUrl && playedItem == itemKey())
        // 29-12: el servidor rechaza este enlace (venció): reabrirlo otra vez da lo mismo, se pide uno nuevo al tiro
        val gone = generateSequence(error.cause) { it.cause }.take(5).filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode in setOf<Int?>(401, 403, 410) && reconnects >= 1
        if (loaded || resumed) dev.tvchile.app.tv.LiveSearch.diagPublic(this, "reabre-visto", "${itemKey()} ${source ?: "?"}: ${error.errorCodeName} ${error.cause?.message?.take(90) ?: ""} · vez ${reconnects + 1} · fuera ${if (leftAt > 0) (startedAt - leftAt) / 1000 else -1} s, volvió hace ${(SystemClock.elapsedRealtime() - startedAt) / 1000} s · disco ${(readAhead?.readyMs ?: 0) / 1000} s · ${android.os.Build.MODEL}")
        if (l != null && (position > 3000 || resumed || shown) && !gone && reconnects < RECONNECTS) {
            reconnects++
            showStatus("Reconectando…")
            playErrors.add("${source ?: "?"}: se cortó ya visto (${error.errorCodeName}); se reabre")
            lifecycleScope.launch { delay(if (reconnects > 1) 1_500L else 500L); if (!isFinishing && link === l && !failed) play(l) }
            return
        }
        if (l != null && (position > 3000 || resumed || shown) && (!refetched || SystemClock.elapsedRealtime() - refetchedAt > 10 * 60_000L)) {
            refetched = true
            refetchedAt = SystemClock.elapsedRealtime()
            reconnects = 0
            load()
            return
        }
        next()
    }

    private fun megaRetry(): Boolean {
        val now = SystemClock.elapsedRealtime()
        while (megaRetries.isNotEmpty() && now - megaRetries.first() > 10 * 60_000L) megaRetries.removeFirst()
        if (megaRetries.size >= 3) return false
        megaRetries.addLast(now)
        return true
    }

    private fun isNetwork(e: PlaybackException) = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT

    // 12-12: ¿la casa tiene internet? (Android ve una red con internet y la app no lleva rato sin recibir nada)
    private var srcNetFails = 0
    private var srcNetUrl: String? = null
    private fun homeOnline() = dev.tvchile.app.tv.NetWatch.online(this) && !dev.tvchile.app.tv.OfflineBadge.offlineNow()

    // Qué falló en este título (fuente: motivo), para el registro de la API (1.9.199)
    private val playErrors = ArrayList<String>()

    // 02-12: fuentes que fallaron DE VERDAD en este título (solo si el equipo tiene internet: nunca por la red de la casa)
    private val broken = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private fun noteBroken(id: String?) {
        if (id.isNullOrEmpty() || id == "mifuente" || id == "telegram") return
        if (dev.tvchile.app.tv.NetWatch.online(this)) broken.add(id)
    }
    private fun sourceFault(e: PlaybackException): Boolean = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            (e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode?.let { it != 429 } ?: true
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> true
        else -> false
    }
    /** Avisa a la API las fuentes que fallaron de verdad (sin una que haya funcionado). 1 pedido, solo si hubo alguna */
    private fun reportBroken() {
        if ((broken.isEmpty() && embFound.isEmpty() && embDead.isEmpty()) || !req.has("path")) return
        val ids = synchronized(broken) { broken.toList().also { broken.clear() } }
        val url = apiUrl("seen") + keyParam().ifEmpty { "?" } + (if (ids.isNotEmpty()) "&broken=" + URLEncoder.encode(ids.joinToString(","), "UTF-8") else "") + embParams()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { httpGet(url) } }
    }
    private fun noteSourceErrors() {
        listOfNotNull(nmError?.let { "NetMirror: $it" }, gnError, vrError?.let { "VidRift: $it" }, lmError?.let { "LaMovie: $it" })
            .forEach { if (it !in playErrors) playErrors.add(it.take(120)) }
    }

    private fun next() {
        if (mixBack("no se pudo mostrar")) return
        noteSourceErrors()
        // 14-12 (el usuario: «elijo Pro Flixs a mano y no da error, pasa a Vimeos guardado»): la fuente elegida a mano
        // (modo prueba) que falla ya no salta callada a otra: se avisa por qué (aviso en pantalla y al registro de la API,
        // «fuente-elegida» en /v1/diag) y se muestra el error. 0 peticiones salvo ese aviso
        forcedSource?.takeIf { !fromPrep }?.let { f ->
            val name = knownSources[f] ?: f
            val why = playErrors.distinct().takeLast(3).joinToString(" | ").ifEmpty { "sin detalle" }
            dev.tvchile.app.tv.LiveSearch.diagPublic(this, "fuente-elegida", "${itemKey()} $name: $why · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            Toast.makeText(this, "$name no funcionó: ${why.take(200)}", Toast.LENGTH_LONG).show()
            player?.release(); player = null
            fail("No se pudo reproducir este título")
            return
        }
        // Falló el enlace preparado al abrir la ficha: se empieza como siempre, con la API desde la opción 0
        if (fromPrep) {
            fromPrep = false
            Prep.forget(this, itemKey()) // ese enlace ya no sirve: no se vuelve a usar (1.9.189)
            if (tVia == "plan") Prep.forgetPlan(this, itemKey()) // 05-12: el plan tampoco (si no, la próxima vez lo mismo)
            skip = 0
            attempt = 0
            reconnects = 0
            refetched = false
            load()
            return
        }
        val jump = skip.coerceAtLeast(0)
        skip = 0
        tried.add(attempt)
        for (k in 1..jump) tried.add(attempt + k)
        // La siguiente opción que no se probó (con la carrera puede ser una de más arriba, como Nuve+)
        val n = (0 until total).firstOrNull { it !in tried }
        if (n != null) {
            attempt = n
            reconnects = 0
            refetched = false
            // Ya sacada de fondo en la carrera: se reproduce al instante, sin volver a la API
            val run = runs[n]
            val l = run?.link
            if (run != null && run.done && l != null) {
                pendingSource = run.source
                pendingSourceId = run.sourceId
                latinoHint = l.latino
                play(l)
                return
            }
            // 1.9.203: se está sacando de fondo (p. ej. videoapi.la, debajo de Nuve+): se espera eso (máx. 8 s) en vez de
            // volver a la API a pedir lo mismo
            if (run != null && !run.done) {
                lifecycleScope.launch {
                    val lim = raceLimit(run.entry) // CineCalidad: no abrir otra ventana
                    withContext(Dispatchers.IO) { while (!run.done && (SystemClock.elapsedRealtime() - run.at).let { it < lim || (it < WINDOW_MAX_MS && usesWindow(run.entry) && CineCalidad.windowAlive()) } && !isFinishing) Thread.sleep(40) }
                    if (isFinishing || attempt != n) return@launch
                    val got = run.link
                    if (got != null) { pendingSource = run.source; pendingSourceId = run.sourceId; latinoHint = got.latino; play(got) }
                    else if (run.done && n !in vaRetry) next() // no lo tiene: la siguiente
                    else { runs.remove(n); load() } // falló por red o no terminó: se le pide a la API
                }
                return
            }
            load()
            return
        }
        // 11-12: no queda nada más: se vuelve a la que arrancaba lenta (funcionaba; mejor lenta que nada)
        slowFallbacks.filter { it.item == itemKey() }.maxByOrNull { it.kbps }?.let { sf ->
            slowFallbacks.clear()
            runCatching { URL(sf.link.url).authority }.getOrNull()?.let { deadHosts?.second?.remove(it); goneHosts?.second?.remove(it) } // esta vez sí se usa
            attempt = sf.attempt
            pendingSource = sf.source
            pendingSourceId = sf.sourceId
            latinoHint = sf.link.latino
            reconnects = 0
            refetched = false
            showStatus(dbg("Volviendo a la fuente lenta…"))
            play(sf.link)
            return
        }
        // 1.9.204: última pasada con las fuentes que la memoria había saltado
        if (!freshPass && (sessionSkip.isNotEmpty() || apiSkipped > 0)) {
            freshPass = true
            sessionSkip = emptyList(); sessionPrefer = null
            tried.clear(); runs.clear(); standby.clear(); total = 0; attempt = 0; skip = 0
            showStatus(dbg("Buscando en todas las fuentes…"))
            load()
            return
        }
        player?.release()
        player = null
        // 17-12: definitivo = todas dijeron que no lo tienen y nada mostró video en este título. Solo ahí se avisa /dead y
        // se muestra el error de una; si no, primero un «Reintentar» solo (autoRestart)
        val definitive = !extractFailed && !unsure && playedItem != itemKey()
        // 1.9.199: al registro de la API, qué fuentes se probaron y por qué fallaron (sin esto no se ve qué pasa en la casa)
        dev.tvchile.app.tv.LiveSearch.diagPublic(this, "reproducir", "${itemKey()}: ${playErrors.distinct().joinToString(" | ").take(1400)}")
        reportBroken()
        // NetMirror ocupado (bloqueo temporal) y no hubo otra fuente: no es que el título esté caído, solo hay que
        // esperar. Se avisa "servidores saturados" y NO se marca /dead.
        if (nmBusy) {
            fail("Servidores saturados, espera un momento…")
            return
        }
        fail("No se pudo reproducir este título", definitive)
        // Ningún enlace reprodujo: la API lo oculta al instante (REGLA 2). Si solo falló sacar el enlace de
        // videoapi.la (red), no: el título puede estar bien
        if (definitive) {
            // 27-12 («Thomas y sus amigos»: solo figuraba por el catálogo de Nuve+ y sus cuentas descansaban): si Nuve+ no
            // puede darlo y las demás dijeron que no lo tienen, tampoco se muestra (REGLA 2); vuelve solo a los 7 días
            val nvNo = nuveSaidNo || nuveLimited
            lifecycleScope.launch(Dispatchers.IO) { runCatching { httpGet(apiUrl("dead") + keyParam().let { k -> if (nvNo) (if (k.isEmpty()) "?nv=miss" else "$k&nv=miss") else k }) } }
        }
    }

    // ---------- Elegir la fuente a mano (modo prueba, 1.9.233) ----------

    // Las fuentes que trae un play (la elegida, la carrera y las de respaldo de Nuve+)
    private fun noteSources(j: JSONObject) {
        fun add(o: JSONObject?) { val id = o?.optString("sourceId").orEmpty(); if (id.isNotEmpty() && !knownSources.containsKey(id)) knownSources[id] = o!!.optString("source").ifEmpty { id } }
        add(j)
        for (k in listOf("race", "standby")) j.optJSONArray(k)?.let { a -> for (i in 0 until a.length()) add(a.optJSONObject(i)) }
    }

    private fun pickSource() {
        ui.removeCallbacks(hideControls)
        lifecycleScope.launch {
            // Si el video salió de un atajo (preparado o guardado) aún no se sabe qué fuentes hay: se pregunta una vez a la
            // API (1 pedido; a Nuve+ no se le pide nada: solo vienen sus datos)
            if (knownSources.size < 2) withContext(Dispatchers.IO) {
                runCatching {
                    val q = "?attempt=0&nm=1&np=1&nv=1&vr=1&gn=1&cc=1&lm=1&va=1&tg=2&hs=3" + (if (Torrent.supported) "&pf=1" else "") +
                        (req.optString("key").takeIf { it.isNotEmpty() }?.let { "&key=" + URLEncoder.encode(it, "UTF-8") } ?: "")
                    val (code, body) = httpGet(apiUrl("play") + q)
                    if (code == 200) noteSources(JSONObject(body))
                }
            }
            sourceId?.let { id -> if (!knownSources.containsKey(id)) knownSources[id] = source ?: id }
            val ids = knownSources.keys.toList()
            if (ids.isEmpty()) { Toast.makeText(this@PlayerActivity, "No se encontraron otras fuentes", Toast.LENGTH_SHORT).show(); return@launch }
            val x = link?.mix
            val names = ids.map { id -> knownSources[id].orEmpty() + if (id == sourceId) (if (x == null) "  · sonido y video" else if (x.reversed) "  · video" else "  · sonido") else "" }
            // 29-12 (el usuario: «no sé si lo hace o no… debería decir cuál sonando y cuál video»)
            val now = player?.videoSize?.let { f -> if (f.height > 0) " ${LatinMix.tall(f.width, f.height)}p" else "" }.orEmpty() // lo que se ve de verdad, no lo que declara la lista
            val mine = source ?: sourceId ?: "?"
            val sound = if (x != null && mixOriginal) x.name else mine
            val state = "Video: ${if (x == null || x.reversed) mine else x.name}$now\nSonido: $sound (${if (mixOriginal || altOn) "inglés" else "latino"})" + (langWhy?.takeIf { altOn }?.let { "\nImagen latina con sonido en inglés: $it" } ?: "")
            NvDialog.build(this@PlayerActivity, "Fuente").message(state.take(400)).options(names, ids.indexOf(sourceId).coerceAtLeast(0)) { i ->
                if (ids[i] != sourceId) switchSource(ids[i])
            }.button("Cerrar").show()
        }
    }

    // Vuelve a abrir el video desde la fuente elegida, en el mismo minuto
    private fun switchSource(id: String) {
        forcedSource = id
        // 02-12 (el usuario: «cambié de fuente en una película y siguió recordando la anterior»): lo guardado de la fuente
        // anterior (el enlace bueno de 3 h y el plan de 24 h) se olvida; la elegida queda recordada al empezar a verse
        // (SourceMemory.worked) y, si se puede guardar, su enlace (Prep.remember). Los demás equipos se enteran (seen)
        Prep.forget(this, itemKey())
        Prep.forgetPlan(this, itemKey())
        seenSent = null
        player?.let { if (it.currentPosition > 0) position = it.currentPosition }
        player?.release(); player = null; video.player = null
        link = null; attempt = 0; alternatives = 0
        sessionItem = null
        prepTried = true; fromPrep = false
        tried.clear(); runs.clear(); total = 0; standby.clear()
        failed = false; extractFailed = false; unsure = false; apiRetries = 0; serverSwitches = 0
        // 27-12: elegida a mano se prueba de nuevo de verdad, aunque su servidor haya fallado antes en este título (antes
        // quedaba vetado y se saltaba sin abrirla)
        goneHosts = null; deadHosts = null; stallReopens = 0
        controls.visibility = View.GONE
        showStatus(if (showSources) "Cambiando a ${knownSources[id] ?: id}…" else "")
        load()
    }

    // 1.9.191: qué fuente reprodujo este título y cuáles no lo tenían, para los DEMÁS equipos de la casa (la API lo
    // recuerda: el próximo play de cualquier equipo salta las que no lo tienen). 1 pedido por título/episodio visto
    private fun reportSeen(won: String?) {
        val item = itemKey()
        if (won.isNullOrEmpty() || seenSent == item || !req.has("path")) return
        seenSent = item
        val miss = SourceMemory.skipped(this, item).filter { it != won }
        val bad = synchronized(broken) { broken.filter { it != won }.also { broken.clear() } }
        val url = apiUrl("seen") + keyParam().ifEmpty { "?" } +
            "&won=" + URLEncoder.encode(won, "UTF-8") + (if (miss.isNotEmpty()) "&miss=" + URLEncoder.encode(miss.joinToString(","), "UTF-8") else "") +
            (if (bad.isNotEmpty()) "&broken=" + URLEncoder.encode(bad.joinToString(","), "UTF-8") else "") + embParams()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { httpGet(url) } }
    }

    // Una cuenta de Nuve+ avisó límite o rechazo: la API deja de mandarla mientras descansa (1 escritura, solo entonces)
    private fun reportNuve(slot: Int, state: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val c = URL("${req.getString("api").trimEnd('/')}/v1/nuve" + keyParam()).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(JSONObject().put("action", "report").put("slot", slot).put("state", state).toString().toByteArray()) }
                c.responseCode
                c.disconnect()
            }
        }
    }

    // ---------- Descargar el video entero (pedido del usuario, 04-11) ----------
    // Reusa el enlace que YA está reproduciendo (para Nuve+ no se le pide nada nuevo). De Nuve+, solo de a uno.
    private fun offerDownload() {
        setControls(true)
        val l = link
        if (l == null) { toast("Espera a que empiece el video para descargarlo."); return }
        if (l.torrent != null) { toast(dbg("Los torrents (Peerflix) no se pueden descargar.", "Este video no se puede descargar.")); return }
        val isNuve = l.nuve != null
        if (isNuve && !DownloadService.canQueueNuve()) {
            toast(dbg("Para cuidar la cuenta, Nuve+ se descarga de a uno: espera a que termine la descarga actual.", "Este video se descarga de a uno: espera a que termine la descarga actual."))
            return
        }
        // Tipo e id del título (del path "/movies/ttXXX" o "/series/ttXXX")
        val path = req.optString("path")
        val type = if (path.contains("/series/")) "series" else "movie"
        val id = path.substringAfterLast('/')
        if (!Regex("^tt\\d{5,}$").matches(id)) { toast("No puedo identificar el título para descargarlo."); return }
        val season = req.optInt("season", 0)
        val episode = req.optInt("episode", 0)
        val show = req.optString("show").ifEmpty { req.optString("name") }.ifEmpty { req.optString("title") }
        val fileBase = if (type == "series") "$show T${season}E$episode" else req.optString("name").ifEmpty { req.optString("title") }
        val label = req.optString("title").ifEmpty { fileBase }

        val opts = listOf("Guardar en el teléfono", "Subir a tu fuente (bucket)", "Las dos cosas")
        NvDialog.build(this, "Descargar «$label»")
            .options(opts) { which ->
                val toPhone = which == 0 || which == 2
                val toBucket = which == 1 || which == 2
                startDownload(DownloadJob(
                    jobId = System.currentTimeMillis().toString(),
                    url = l.url, hls = l.hls, headers = l.headers, ua = l.ua,
                    fileBase = fileBase, label = label,
                    toPhone = toPhone, toBucket = toBucket, isNuve = isNuve,
                    api = req.optString("api"), key = req.optString("key"),
                    type = type, id = id, title = show, season = season, episode = episode,
                ))
            }
            .button("Cancelar")
            .show()
    }

    private fun startDownload(job: DownloadJob) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        DownloadService.enqueue(this, job)
        toast(if (job.toBucket && !job.toPhone) "Descargando para subir a tu fuente… mira el aviso de arriba." else "Descargando… mira el aviso de arriba.")
    }

    // VidRift no dio el video: se dice en pantalla (y a la API en el pedido siguiente) y se prueba la otra fuente
    private fun vidriftFailed(why: String) {
        vrError = why
        if (showSources) ui.post { toast("$why. Probando otra fuente…") }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun keyParam() = req.optString("key").takeIf { it.isNotEmpty() }?.let { "?key=" + URLEncoder.encode(it, "UTF-8") } ?: ""

    // null: sin aviso; "": solo el círculo de carga
    // ---------- Al abrir: fondo y logo (como Stremio) ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    // 1.9.188 (pedido del usuario con fotos: al abrir salía negro con la ruedita, después el fondo con la ruedita y al
    // final el logo): el fondo y el logo salen del caché de imágenes que ya usó la ficha (Glide, sin internet: casi al
    // instante) y, si la película tiene logo, la ruedita sola no aparece mientras llega (hasta 1,5 s): sale todo junto
    private var openedAt = 0L
    private var logoExpected = false
    private var pendingStatus: String? = null
    private val spinnerFallback = Runnable { logoExpected = false; pendingStatus?.let { if (!loaded && !failed) showStatus(it) } }
    private fun cachedBitmap(url: String, maxW: Int): Bitmap? = runCatching {
        com.bumptech.glide.Glide.with(applicationContext).asBitmap().load(url)
            .submit(maxW, com.bumptech.glide.request.target.Target.SIZE_ORIGINAL).get(10, java.util.concurrent.TimeUnit.SECONDS)
    }.getOrNull() ?: loadBitmap(url, maxW)

    // 1.9.247: un logo que la API marcó oscuro se aclara (como en la ficha)
    private fun toneLogo(b: Bitmap): Bitmap = if (req.optBoolean("logoDark")) runCatching { dev.tvchile.app.tv.LogoTone.whiten(b) }.getOrDefault(b) else b

    // 29-11 (pedido del usuario): si la imagen del capítulo no existe, el fondo de la serie
    private fun showBack(): Bitmap? = req.optString("showBackdrop").takeIf { it.isNotEmpty() && it != req.optString("backdrop") }?.let { cachedBitmap(it, 1280) }

    private fun showArt() {
        resetFill() // el logo empieza tenue y se llena con el avance (05-12)
        val backdrop = req.optString("backdrop")
        val logo = req.optString("logo")
        openedAt = android.os.SystemClock.elapsedRealtime()
        logoExpected = logo.isNotEmpty()
        if (backdrop.isNotEmpty()) artBg.visibility = View.VISIBLE
        lifecycleScope.launch {
            val bg = async(Dispatchers.IO) { backdrop.takeIf { it.isNotEmpty() }?.let { cachedBitmap(it, 1280) } ?: showBack() }
            val lg = async(Dispatchers.IO) { logo.takeIf { it.isNotEmpty() }?.let { cachedBitmap(it, 600) }?.let(::toneLogo) }
            bg.await()?.let { if (!loaded) artBg.setImageBitmap(it) }
            val lgb = lg.await()
            if (lgb != null) {
                sizeLoadLogo(lgb)
                bufLogo.setImageBitmap(lgb)
                bufLogoBack.setImageBitmap(lgb)
                logoReady = true
                ui.removeCallbacks(spinnerFallback)
                if (!loaded && !failed && (loading.visibility == View.VISIBLE || pendingStatus != null)) showStatus(pendingStatus ?: status.text.toString()) // pasa del círculo (o de nada) al logo
            } else { logoExpected = false; ui.removeCallbacks(spinnerFallback); pendingStatus?.let { if (!loaded && !failed) showStatus(it) } }
        }
    }

    // 14-12 (el usuario con foto de «La guerra de los últimos»: «los logos como cuadrados altos se ven muy grandes, los
    // anchos se ven bien»): antes el logo cabía en un cuadro de 240x240 dp, así un logo cuadrado ocupaba 240 de alto y
    // uno ancho solo ~80. Ahora todos ocupan más o menos la misma superficie (la de un logo ancho de 240x80): un logo
    // cuadrado queda de ~139 dp por lado y nunca pasa de 150 de alto ni de 240 de ancho. 0 peticiones
    private fun sizeLoadLogo(b: Bitmap) {
        if (b.width <= 0 || b.height <= 0) return
        val r = b.width.toFloat() / b.height
        var w = minOf(240f, kotlin.math.sqrt(LOGO_AREA_DP * r))
        if (w / r > 150f) w = 150f * r
        val wp = dp(w.toInt().coerceAtLeast(1)); val hp = dp((w / r).toInt().coerceAtLeast(1))
        for (v in listOf(bufLogo, bufLogoBack)) v.layoutParams = v.layoutParams.apply { width = wp; height = hp }
    }

    // ---------- El logo se llena mientras carga (05-12, pedido del usuario: «la espera da miedo por la incertidumbre si va a
    // cargar o no»; eligió la demo «E · el logo se llena de izquierda a derecha», como Stremio con los torrents) ----------
    // El logo tenue (30 %) se va pintando en blanco de izquierda a derecha con el avance REAL: respondió la API (15 %),
    // hay enlace (35 %), llegó la lista del video (45 %) y después lo que de verdad llegó: lo cargado en el reproductor
    // frente a lo que necesita para partir, o los bytes que llegan frente a ~6 s de video (lo que sea mayor), hasta 97 %.
    // 15-12: además avanza solo, cada vez más lento, sin pasar del 92 % hasta que el video parte (fakeFill, pedido del
    // usuario: «que dé la ilusión que va rápido»). Al abrir nunca retrocede (aunque cambie de fuente). En
    // una trabada a mitad de película parte de cero y se llena con lo que falta para seguir. Reemplaza al latido de
    // Stremio de la 1.9.x. 0 peticiones; un recorte de la imagen por cuadro solo mientras se mueve
    private var fillShown = 0f
    private var fillTarget = 0f
    private var fillAnim: ValueAnimator? = null
    private var fillBase = 0f // piso de la etapa actual (antes del avance del video)
    private var fillBytes0 = 0L // bytes recibidos cuando hubo enlace (para medir lo que llega de este video)
    private var startNeedMs = 1_500L // lo que el reproductor junta antes de partir (según la fuente)
    private var fillStartAt = 0L
    private var fillCompleting = false

    // 15-12 (el usuario: «que el logo siempre avance, que sea como rápido, pero obvio que espere al video, que dé la
    // ilusión que va rápido; además muchas veces cuando carga antes no acaba de completar el logo»): además del avance
    // real, un avance que nunca se detiene: rápido al principio y cada vez más lento (≈ 45 % a los 2 s, 70 % a los 4 s,
    // 85 % a los 7 s), sin pasar del 92 % hasta que el video parte; se muestra lo mayor de los dos. Al partir, el logo
    // termina de llenarse (0,2 s) y recién ahí se va
    private fun fakeFill(): Float {
        if (fillStartAt == 0L) return 0f
        val t = (SystemClock.elapsedRealtime() - fillStartAt) / 1000.0
        // 19-12 (el usuario: «el logo carga hasta casi al final y se queda completando el último cachito por muchos
        // segundos»): antes se acercaba al 92 % en ~7 s y ahí quedaba quieto. Ahora nunca se queda quieto ni llega cerca
        // del final: va cada vez más lento sin detenerse (≈ 36 % a los 2 s, 50 % a los 4 s, 62 % a los 8 s, 73 % a los
        // 20 s) y el último cuarto se llena de una vez cuando el video parte (completeFill)
        return (FILL_MAX * (1 - 1 / (1 + t / 2.5))).toFloat()
    }

    // Hasta dónde llega el avance antes de que el video parta: lo real y lo que avanza solo. El resto se llena al partir
    private val FILL_REAL = 0.78f
    private val FILL_MAX = 0.82

    private fun completeFill(done: () -> Unit) {
        fillCompleting = true
        ui.removeCallbacks(fillTick); fillAnim?.cancel()
        fillTarget = 1f
        fillAnim = ValueAnimator.ofFloat(fillShown, 1f).apply {
            duration = 280 // 19-12: el último cuarto de una vez, rápido
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { fillShown = it.animatedValue as Float; applyFill() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(a: android.animation.Animator) { canceled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (canceled || !fillCompleting) return
                    buffering.animate().alpha(0f).setDuration(150).withEndAction {
                        if (fillCompleting) { fillCompleting = false; buffering.visibility = View.GONE; buffering.alpha = 1f; done() }
                    }.start()
                }
            })
            start()
        }
    }

    private fun cancelComplete() {
        if (!fillCompleting) return
        fillCompleting = false; fillAnim?.cancel(); buffering.animate().cancel(); buffering.alpha = 1f
    }

    /** Una etapa del arranque llegó: el llenado sube al menos hasta ahí (nunca baja). Desde cualquier hilo. */
    private fun fillStage(p: Float) = ui.post { if (!loaded) { fillBase = maxOf(fillBase, p); setFill(fillBase) } }

    private fun setFill(target: Float) {
        val t = target.coerceIn(0f, 1f)
        if (t <= fillTarget + 0.002f) return
        fillTarget = t
        fillAnim?.cancel()
        fillAnim = ValueAnimator.ofFloat(fillShown, t).apply {
            duration = 300
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { fillShown = it.animatedValue as Float; applyFill() }
            start()
        }
    }

    private fun applyFill() {
        val w = bufLogo.width; val h = bufLogo.height // sin medir aún: recorte vacío (solo se ve el logo tenue)
        bufLogo.clipBounds = android.graphics.Rect(0, 0, (w * fillShown).toInt(), h)
    }

    private fun resetFill() {
        cancelComplete()
        fillAnim?.cancel(); fillShown = 0f; fillTarget = 0f; fillBase = 0f; fillStartAt = SystemClock.elapsedRealtime(); applyFill()
    }

    // ---------- Nuve+: partir con colchón si llega lento (12-12) ----------
    // El usuario: «Nuve+ se pega mucho». Los reportes: el video parte con 1,5 s y a los 1–3 s se pega 13–47 s (su
    // servidor entrega lento al principio: 89–261 kb/s). Mientras se carga se compara lo que llega (últimos ~3 s) con lo
    // que pide el video (bytes por segundo de video, medido con lo que ya se cargó, sin la cabecera): si llega menos de
    // 1,1 veces lo que pide, se junta START_SLOW_MS antes de partir (el logo se sigue llenando con el avance real), en vez
    // de partir y pegarse al segundo. Con internet que alcanza no cambia nada. Desde el 15-12 vale para todas las fuentes (salvo En vivo, torrents y Telegram). 0 peticiones
    private val startRate = ArrayDeque<LongArray>() // [cuándo, bytes recibidos]
    private var startBase: LongArray? = null // [bytes, ms de video] la 1.ª vez que hubo video cargado

    private fun nuveStartGate(p: ExoPlayer, ahead: Long) {
        val ctl = loadCtl ?: return
        val now = SystemClock.elapsedRealtime()
        val got = ParallelHttpDataSource.received.get()
        startRate.addLast(longArrayOf(now, got))
        while (startRate.size > 2 && now - startRate.first()[0] > 3_000) startRate.removeFirst()
        if (ahead <= 0) return
        val base = startBase ?: longArrayOf(got, ahead).also { startBase = it }
        val videoMs = ahead - base[1]
        val first = startRate.first()
        val span = now - first[0]
        val rate = if (span > 0) (got - first[1]).toDouble() / span else 0.0 // bytes por ms que llegan
        // 29-12: cuánto pide el video sale de la lista o del archivo si lo dicen. Antes se calculaba con TODO lo que llegaba,
        // también lo del adelanto (que no está en lo cargado): parecía pedir 2 o 3 veces más, «llega justo», y esperaba a
        // juntar 20 s sin motivo (LaMovie: 8,5 Mb/s para un video de 2,1, 20 s sin partir y se cambió de fuente)
        val told = (p.videoFormat?.bitrate?.takeIf { it > 0 } ?: tracksBps(p)).takeIf { it > 0 }
        val need = if (told != null) (told + 128_000) / 8_000.0 * maxOf(1f, speed) else if (videoMs >= 800) (got - base[0]).toDouble() / videoMs else 0.0
        // Alcanza de sobra: parte ya
        if (need > 0 && span >= 400 && rate >= need * 2) { setStartGoal(ctl, 0L); return }
        // Todavía no se puede medir: no se parte con 1,5 s (casi todas las trabadas de los reportes eran a los 2–9 s de
        // partir: Wallace y Gromit 15 s, Volver al Futuro 5,5 s, Bambi 2,4 s): se espera a tener 4 s o a poder medir
        if (need <= 0 || span < 1_200) { if (ctl.startGoalUs == 0L) setStartGoal(ctl, START_UNSURE_MS); priorGate(ctl); return }
        val measured = when { rate < need * 0.85 -> START_SLOW_MAX_MS; rate < need * 1.25 -> START_SLOW_MS; rate < need * 2 -> START_UNSURE_MS; else -> 0L }
        // Nunca más de lo que llega en 25 s; y con un servidor que demora en EMPEZAR a mandar cada pedido, dos de esas esperas
        val cap = (STALL_MAX_WAIT_MS * rate / need).toLong().coerceAtLeast(START_UNSURE_MS)
        val waits = (ParallelHttpDataSource.waitOf(ParallelHttpDataSource.lastHost).takeIf { it >= 1_500 && link?.hls == true } ?: 0L) * 2
        setStartGoal(ctl, maxOf(minOf(measured, cap), minOf(waits, START_SLOW_MS)))
    }

    // 01-01 (el usuario con Los Simpson T38:E1: «Gnula está ultramega pegado»; 50 y 42 s parado a los 10 s de película): en Vidara
    // cada trozo viene por SU conexión y ese servidor da ~1 Mb/s a cada una: sumando todas parecía alcanzar de sobra («ritmo 4»), pero
    // el trozo que sigue llegaba tarde. Ahora se parte (o se sigue tras una trabada) recién cuando, al ritmo que va CADA trozo en
    // camino, todos llegan antes de que les toque; como mucho 25 s de espera. Con un servidor normal no se espera nada
    private fun wholeGate(p: ExoPlayer, ahead: Long): Boolean {
        val ctl = loadCtl ?: return false
        val l = link ?: return false
        if (!l.hls || !ParallelHttpDataSource.isCrowdShy(l.headers)) return false
        ParallelHttpDataSource.behind = true
        val mp = (p.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist ?: return false
        val pos = p.currentPosition
        val hold = (WholeStream.holdMs(mp.segments.mapNotNull { s ->
            val from = s.relativeStartTimeUs / 1000 - pos; val dur = s.durationUs / 1000
            if (from + dur <= 0 || from > 60_000) null else Triple(androidx.media3.common.util.UriUtil.resolve(mp.baseUri, s.url), from, dur)
        }) * maxOf(1f, speed)).toLong()
        val now = SystemClock.elapsedRealtime()
        val since = now - (if (loaded) stallAt else fillStartAt)
        val wait = hold > 700 && since < STALL_MAX_WAIT_MS
        if (loaded) ctl.rebufferGoalUs = (if (wait) maxOf(ahead + 2_000, 6_000L) else 6_000L) * 1000
        else setStartGoal(ctl, if (wait) maxOf(ahead + 2_000, START_UNSURE_MS) else 2_500L)
        return true
    }

    private fun setStartGoal(ctl: RebufferLoadControl, ms: Long) {
        if (ctl.startGoalUs == ms * 1000) return
        ctl.startGoalUs = ms * 1000; startNeedMs = maxOf(ms, 1_500L)
    }

    // 16-12: sin medición todavía (un video parte antes de alcanzar a medir: el primer trozo llega de golpe), lo que este
    // servidor entregó la vez anterior (HostSpeed). Si no alcanza holgado para la calidad elegida (una sola calidad:
    // nada que bajar), se juntan START_SLOW_MS antes de partir en vez de partir y pegarse al segundo. La medición de
    // verdad (más arriba) lo corrige apenas puede
    private fun priorGate(ctl: RebufferLoadControl) {
        val u = speedUrl ?: return
        val known = HostSpeed.known(u) ?: return
        val bps = videoBps().takeIf { it > 0 } ?: return
        if (known >= (bps + 128_000) * 1.1 || ctl.startGoalUs >= START_SLOW_MS * 1000) return
        ctl.startGoalUs = START_SLOW_MS * 1000; startNeedMs = START_SLOW_MS
    }

    // Mira lo que va llegando 4 veces por segundo mientras se ve el logo
    private val fillTick = object : Runnable {
        override fun run() {
            if (buffering.visibility != View.VISIBLE || isFinishing) return
            val p = player
            if (p != null && link != null) {
                val ahead = p.totalBufferedDuration.coerceAtLeast(0)
                if (!loaded && !req.optBoolean("live") && link?.torrent == null && link?.telegram == null) { if (!wholeGate(p, ahead)) nuveStartGate(p, ahead) } else if (stallAt > 0) wholeGate(p, ahead)
                if (!loaded) {
                    val need = startNeedMs.coerceAtLeast(500)
                    val bytes = (ParallelHttpDataSource.received.get() - fillBytes0).coerceAtLeast(0)
                    val bps = (p.videoFormat?.bitrate?.takeIf { it > 0 } ?: START_BPS.toInt()).toDouble()
                    val expect = (bps / 8 * 6).coerceAtLeast(400_000.0)
                    val frac = maxOf(ahead.toFloat() / need, (bytes / expect).toFloat() * 0.9f).coerceIn(0f, 1f)
                    setFill(maxOf(fillBase + (FILL_REAL - fillBase) * frac, fakeFill()))
                } else {
                    val goal = maxOf(6_000L, (loadCtl?.rebufferGoalUs ?: 0L) / 1000)
                    setFill(maxOf((ahead.toFloat() / goal).coerceIn(0f, FILL_REAL), fakeFill()))
                }
            } else setFill(fakeFill()) // sin enlace todavía: igual avanza
            ui.postDelayed(this, 120) // 15-12: más seguido, así el avance se ve parejo
        }
    }

    private fun startFill() {
        cancelComplete()
        fillStartAt = SystemClock.elapsedRealtime()
        bufLogoBack.alpha = 0.3f
        bufLogo.alpha = 1f
        buffering.scaleX = 1f; buffering.scaleY = 1f
        if (loaded) resetFill() // trabada a mitad: parte de cero
        else applyFill()
        bufLogo.post { applyFill() } // el logo recién medido
        ui.removeCallbacks(fillTick); ui.post(fillTick)
    }

    private fun stopFill() { ui.removeCallbacks(fillTick); fillAnim?.cancel() }

    // Empezó a reproducirse: el fondo se va (solo se muestra al abrir)
    // 1.9.289: deja ver la primera imagen (sin marcar el video como empezado: eso lo hace STATE_READY con hideArt)
    // 1.9.333 (el usuario con fotos de Los Simpson: «pasa a negro y todavía no carga el video»): muchos videos parten con
    // un cuadro NEGRO (fundido de entrada) y con un servidor lento quedaba negro con el logo hasta 14 s (T6:E3, videoapi.la:
    // 1.ª imagen a los 28 s, listo a los 42 s). Ahora se mira la 1.ª imagen en chico (32x18, PixelCopy, Android 7+): si
    // es casi negra, el fondo se queda hasta que el video de verdad esté listo (hideArt, como antes de la 1.9.289). Si no
    // se puede mirar (Android 6, túnel, error), también espera a hideArt. 0 peticiones.
    private fun revealFrame() {
        if (artBg.visibility != View.VISIBLE || loaded) return
        if (Build.VERSION.SDK_INT < 24) return
        val sv = video.videoSurfaceView as? android.view.SurfaceView ?: return
        if (!sv.holder.surface.isValid) return
        val bmp = runCatching { Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
        runCatching {
            android.view.PixelCopy.request(sv, bmp, { r ->
                val show = r == android.view.PixelCopy.SUCCESS && !darkFrame(bmp)
                bmp.recycle()
                if (show && !loaded && artBg.visibility == View.VISIBLE && !isDestroyed)
                    artBg.animate().alpha(0f).setDuration(200).withEndAction { artBg.visibility = View.GONE; artBg.setImageDrawable(null) }.start()
            }, ui)
        }
    }

    /** Casi negra: menos del 4 % de los puntos con algo de luz (un logo chico o un subtítulo no la hacen «con imagen»). */
    private fun darkFrame(b: Bitmap): Boolean {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        var lit = 0
        for (c in px) {
            val l = (((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10
            if (l > 40) lit++
        }
        return lit * 25 < px.size
    }

    private fun hideArt() {
        loaded = true
        loadCtl?.startGoalUs = 0 // el colchón de partida de Nuve+ (12-12) vale solo para partir, no tras un salto
        if (artBg.visibility != View.VISIBLE) return
        artBg.animate().alpha(0f).setDuration(300).withEndAction { artBg.visibility = View.GONE; artBg.setImageDrawable(null) }.start()
    }

    // Imagen de internet, reducida a como mucho maxW de ancho (para no gastar memoria)
    private fun loadBitmap(url: String, maxW: Int): Bitmap? = runCatching {
        val bytes = (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 8000
            readTimeout = 10000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            try { inputStream.use { it.readBytes() } } finally { disconnect() }
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= maxW) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    // null: sin aviso; "": solo la carga (logo o círculo); texto: además el aviso (abajo si está el logo)
    private fun showStatus(text: String?, logo: Boolean = true) {
        // Todavía esperando el logo (1.9.188): nada de ruedita sola; se muestra todo junto cuando llegue (o a los 1,5 s)
        if (logo && text != null && text.isEmpty() && !logoReady && logoExpected) {
            val wait = 1500 - (android.os.SystemClock.elapsedRealtime() - openedAt)
            if (wait > 0) {
                pendingStatus = text
                loading.visibility = View.GONE
                ui.removeCallbacks(spinnerFallback); ui.postDelayed(spinnerFallback, wait)
                return
            }
        }
        pendingStatus = null
        val withLogo = logo && logoReady && text != null
        val wasShown = buffering.visibility == View.VISIBLE && !fillCompleting
        if (withLogo) {
            if (fillCompleting) { cancelComplete(); buffering.visibility = View.VISIBLE; startFill() }
            else { buffering.visibility = View.VISIBLE; if (!wasShown) startFill() }
        } else if (wasShown && text == null && !inPip) {
            completeFill {} // 15-12: el video partió: el logo termina de llenarse y recién se va
        } else if (!fillCompleting) { buffering.visibility = View.GONE; stopFill() }
        spinner.visibility = if (withLogo) View.GONE else View.VISIBLE
        (loading.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = if (withLogo) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
            bottomMargin = if (withLogo) dp(40) else 0
            loading.layoutParams = this
        }
        status.text = text ?: ""
        status.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        loading.visibility = if (text == null || (withLogo && text.isEmpty())) View.GONE else View.VISIBLE
    }

    // 1.9.211 (pedido del usuario 18-11: «como Netflix», demo «Error A»): pantalla de error con el fondo y el logo del
    // título, Reintentar y Volver (ErrorScreen). Nunca nombra ni insinúa fuentes: el detalle técnico solo en modo prueba
    // con «Mostrar fuentes y servidores». En vivo sigue el aviso simple de siempre
    // ---------- Reporte de tiempos (1.9.253, pedido del usuario: «cuánto se demora en reproducir cada título») ----------
    // Una vez por título/episodio: cuánto tardó desde Reproducir hasta verse (o hasta fallar / salir), de dónde salió el
    // enlace y cuánto se fue en cada paso. En vivo no (eso lo anota la pantalla de En vivo)
    private fun timing(ok: Boolean, why: String?) {
        if (tDone || req.optBoolean("live")) return
        tDone = true
        val lk = link
        val tipo = when { lk == null -> null; lk.torrent != null -> "torrent"; lk.nuve != null -> "nuve"; lk.player != null -> "videoapi"; lk.hls -> "hls"; else -> "archivo" }
        val ev = JSONObject().put("ok", ok).put("ms", TimingReport.since(tOpen))
            .put("titulo", req.optString("title").take(80)).put("id", itemKey())
            .put("via", tVia).put("api", tApiMs).put("carrera", tRaceMs).put("enlace", tLinkMs)
            .put("imagen", if (ok && tLinkMs >= 0) TimingReport.since(tOpen) - tLinkMs else JSONObject.NULL)
            .put("fuente", (if (ok) source else source ?: pendingSource) ?: JSONObject.NULL).put("enlaces", tLinks)
            .put("continuar", position > 3000)
        if (rescues > 0) ev.put("rescates", rescues)
        if (tChunkAt >= 0) ev.put("trozo1", tChunkAt).put("trozo1Kb", tChunkKb).put("trozo1Ms", tChunkMs)
        if (tReadyAt >= 0) ev.put("listo", tReadyAt)
        if (tListAt >= 0) ev.put("lista", tListAt).put("listaMs", tListMs)
        if (tDecAt >= 0) ev.put("deco", tDecAt).put("decoMs", tDecMs)
        if (tDiskKb >= 0) ev.put("discoKb", tDiskKb)
        // 05-12 (Nuve+ tardó 30 s en un Xiaomi TV): formato del video y decodificador usado, para saber si un equipo lento
        // sufre por el procesador (decodificador por software, AV1, 10 bits) o por la red
        runCatching { player?.videoFormat }.getOrNull()?.let { f ->
            ev.put("video", "${f.sampleMimeType ?: "?"} ${f.codecs ?: ""} ${f.width}x${f.height} ${if (f.bitrate > 0) "${f.bitrate / 1000}kb" else ""}".replace(Regex(" +"), " ").trim())
        }
        videoDecoder?.let { ev.put("decoNombre", it) }
        tipo?.let { ev.put("tipo", it) }
        lk?.url?.let { u -> runCatching { android.net.Uri.parse(u).host }.getOrNull()?.let { ev.put("host", it) } }
        why?.let { ev.put("motivo", it) }
        intent.getStringExtra(EXTRA_AUTO_RETRY)?.let { ev.put("reintentoSolo", it.take(300)) } // 17-12: lo que falló la 1.ª vez
        // 14-12: lo que falló antes de la que se vio (o de todas). Antes solo iba al registro si NADA se veía, y una
        // fuente que fallaba en la casa pero tenía otra detrás no dejaba rastro (Pro Flixs)
        if (playErrors.isNotEmpty()) ev.put("fallas", org.json.JSONArray(playErrors.distinct().take(8).map { it.take(160) }))
        // 12-12: cada pedido por internet mientras partía (conexión, cifrado, respuesta, bajada; NetTrace). Solo si tardó
        // más de 6 s o falló (lo que hay que entender; así el reporte no crece en los arranques normales)
        NetTrace.end().takeIf { it.isNotEmpty() && (!ok || TimingReport.since(tOpen) > 6_000) }?.let { ev.put("redPasos", org.json.JSONArray(it)) }
        TimingReport.add(this, "reproducir", ev)
    }

    private fun timingReset() {
        nuveSaidNo = false
        rescues = 0
        tOpen = SystemClock.elapsedRealtime(); tVia = "api"; tApiMs = 0; tRaceMs = 0; tLinkMs = -1; tLinks = 0; tDone = false
        if (!req.optBoolean("live")) NetTrace.begin(tOpen)
        tChunkAt = -1; tChunkKb = 0; tChunkMs = 0; tReadyAt = -1
        tListAt = -1; tListMs = 0; tDecAt = -1; tDecMs = 0; tDiskKb = -1; VideoStart.diskRead.set(0)
    }

    private fun fail(message: String, definitive: Boolean = false) {
        if (!definitive && autoRestart()) return // 17-12: antes del error, un «Reintentar» solo
        hideArt()
        failed = true
        timing(false, "error")
        if (req.optBoolean("live")) {
            showStatus(nmError?.takeIf { showSources }?.let { "$message\n\n($it)" } ?: message, logo = false)
            spinner.visibility = View.GONE
            setControls(true)
            return
        }
        showStatus(null)
        controls.visibility = View.GONE
        nextCard.hide()
        player?.playWhenReady = false
        val kind = when {
            message.startsWith("Sin conexión") -> ErrorScreen.Kind.OFFLINE
            ExtraTrust.clockWrong -> ErrorScreen.Kind.CLOCK // 1.9.408: hora del equipo corrida
            message.contains("saturados") -> ErrorScreen.Kind.BUSY
            else -> ErrorScreen.Kind.GENERIC
        }
        // 1.9.279 (el usuario: «no añadas eso de NetMirror no tiene el título»): la pantalla de error NUNCA muestra el
        // detalle de fuentes, ni en modo prueba (queda en el registro de /v1/diag)
        val root = findViewById<android.view.ViewGroup>(R.id.root)
        root.findViewWithTag<View>("errorScreen")?.let { root.removeView(it) }
        lifecycleScope.launch {
            val bg = async(Dispatchers.IO) { req.optString("backdrop").takeIf { it.isNotEmpty() }?.let { cachedBitmap(it, 1280) } ?: showBack() }
            val lg = async(Dispatchers.IO) { req.optString("logo").takeIf { it.isNotEmpty() }?.let { cachedBitmap(it, 600) }?.let(::toneLogo) }
            val b = bg.await(); val l = lg.await()
            if (isFinishing || isDestroyed || !failed) return@launch
            ErrorScreen.show(this@PlayerActivity, root, kind, b, l,
                // Reintentar: desde cero, como al tocar Reproducir (misma pantalla, sin animación)
                // 17-12: con el episodio que se estaba viendo (antes volvía al primero que se abrió) y, si lo pide la
                // persona, sin otro «Reintentar» solo detrás (ya eligió reintentar: el error sale a la primera)
                retry = { startActivity(restartIntent(retryStartMs()).apply { removeExtra(EXTRA_AUTO_RETRY); putExtra(EXTRA_USER_RETRY, true) }); finish(); overridePendingTransition(0, 0) },
                back = { finish() })
        }
    }

    // ---------- Reintentar solo (17-12) ----------
    // El usuario: «entré a ver un capítulo de One Piece y me dio error, puse Reintentar y funcionó, pésimo eso, no debe
    // marcar error si funciona». Antes de mostrar la pantalla de error se hace UNA vez, sin preguntar, lo mismo que el
    // botón: abrir el reproductor de nuevo desde cero (pedido a la API, enlaces nuevos, reproductor nuevo), en el mismo
    // minuto si ya se estaba viendo. El usuario solo ve la pantalla de carga un rato más. No se hace si todas las fuentes
    // dijeron que no lo tienen (definitivo), sin internet de verdad, con la fuente elegida a mano, En vivo, en la ventanita
    // ni con la app atrás. El segundo intento lleva la marca (EXTRA_AUTO_RETRY): si también falla, sale el error de siempre.
    // Cada vez va 1 aviso al registro («reintento-solo» en /v1/diag) con lo que falló, para arreglar la causa
    private fun autoRestart(): Boolean {
        if (req.optBoolean("live") || intent.hasExtra(EXTRA_AUTO_RETRY) || intent.getBooleanExtra(EXTRA_USER_RETRY, false) || forcedSource != null || isFinishing || inPip) return false
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) || !homeOnline()) return false
        val seen = playedItem == itemKey()
        val pos = if (seen) (runCatching { player?.currentPosition }.getOrNull()?.takeIf { it > 0 } ?: position) else retryStartMs()
        val why = playErrors.distinct().takeLast(4).joinToString(" | ").ifEmpty { "sin detalle" }.take(400)
        timing(false, "reintento solo")
        dev.tvchile.app.tv.LiveSearch.diagPublic(this, "reintento-solo",
            "${itemKey()} ${if (seen) "ya se veía (seg ${pos / 1000})" else "no partió"} · $why · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        failed = true
        runCatching { player?.release() }; player = null
        startActivity(restartIntent(pos).putExtra(EXTRA_AUTO_RETRY, why))
        finish(); overridePendingTransition(0, 0)
        return true
    }
    /** El mismo pedido de ahora (el episodio que se está viendo, no el primero que se abrió) desde [posMs]. */
    private fun restartIntent(posMs: Long): Intent =
        Intent(intent).putExtra(EXTRA_REQUEST, JSONObject(req.toString()).put("start", posMs.coerceAtLeast(0) / 1000.0).toString())
    /** Desde dónde reintentar: donde iba si este título ya se veía; si no, donde se pidió (o el comienzo, en otro episodio). */
    private fun retryStartMs(): Long {
        if (playedItem == itemKey()) return (runCatching { player?.currentPosition }.getOrNull()?.takeIf { it > 0 } ?: position)
        val first = runCatching { JSONObject(intent.getStringExtra(EXTRA_REQUEST) ?: "{}") }.getOrNull()
        val same = first == null || (first.optInt("season", -1) == req.optInt("season", -1) && first.optInt("episode", -1) == req.optInt("episode", -1))
        return if (same) (req.optDouble("start", 0.0) * 1000).toLong() else 0L
    }

    // ---------- Controles ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        playPause.setOnClickListener { togglePlay() }
        findViewById<View>(R.id.rewind).setOnClickListener { skip(-SKIP_MS, button = it) }
        findViewById<View>(R.id.forward).setOnClickListener { skip(SKIP_MS, button = it) }
        tracksButton.setOnClickListener { openPanel() }
        downloadButton.setOnClickListener { offerDownload() }
        sourceButton.setOnClickListener { pickSource() }
        sourceButton.visibility = if (!req.optBoolean("live") && req.has("path") && prefs.getBoolean("testMode", false) && prefs.getBoolean("pickSource", false)) View.VISIBLE else View.GONE
        // 1.9.210 (pedido del usuario 18-11): «Descargar» solo con Configuración → Modo prueba → «Mostrar Descargar»
        downloadButton.visibility = if (prefs.getBoolean("testMode", false) && prefs.getBoolean("showDownload", false)) View.VISIBLE else View.GONE
        nextButton.setOnClickListener { nextEp()?.let { playEpisode(it) } }
        nextUp.setOnClickListener { autoEpisodes = 0; nextEp()?.let { playEpisode(it) } }
        updateNextButton()
        // Imagen (completa/estirada/recortada): desde el 06-12 se elige en Configuración (pedido del usuario), no aquí
        video.resizeMode = PlayerOptions.resizeMode(this)
        // Velocidad (06-12, pedido del usuario): vale para lo que se está viendo; en vivo no se muestra
        val speedButton = findViewById<View>(R.id.speedButton)
        // Episodios sin salir del video y bloquear la pantalla (celular), 06-12
        findViewById<View>(R.id.epsButton).setOnClickListener { openEpisodes() }
        findViewById<View>(R.id.epsClose).setOnClickListener { closeEpisodes() }
        findViewById<View>(R.id.epsPanel).setOnClickListener { closeEpisodes() }
        findViewById<View?>(R.id.lockButton)?.setOnClickListener { lockScreen() }
        findViewById<View>(R.id.lockIcon).setOnClickListener { lockIconTapped() }
        speedButton.visibility = if (req.optBoolean("live")) View.GONE else View.VISIBLE
        fun speedLabel() { (speedButton as? TextView)?.text = "Velocidad (" + PlayerOptions.speedShort(speed) + ")" }
        speedLabel()
        speedButton.setOnClickListener {
            openSpeed { speedLabel() }
        }
        findViewById<View>(R.id.panelClose).setOnClickListener { closePanel() }
        seek.keyProgressIncrement = (SKIP_MS / 1000).toInt()
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val p = player ?: return
                if (!loaded) { updateProgress(); return }
                showTimes(progress * 1000L, p.duration)
                if (!dragging) { // control de la TV: cada flecha mueve 10 s (las seguidas se juntan en un salto)
                    ui.removeCallbacks(tapSeek)
                    val t = progress * 1000L
                    if (tapTarget == null && inMemory(p, t)) fastSeek(t) else { tapTarget = t; ui.postDelayed(tapSeek, TAP_JOIN_MS) }
                }
                scheduleHide()
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
                ui.removeCallbacks(hideControls)
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                if (!loaded) { updateProgress(); return }
                fastSeek(bar.progress * 1000L)
                scheduleHide()
            }
        })
        // Tocar: muestra u oculta los controles. Doble toque a la izquierda o a la derecha: -10 s / +10 s
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                // 02-01-2027 (el usuario: «la tarjeta del siguiente capítulo no se puede ocultar»): un toque fuera de la
                // tarjeta la cierra y sigue el capítulo (como «Ver créditos»)
                if (nextCard.shown && controls.visibility != View.VISIBLE && player?.playbackState != Player.STATE_ENDED) { dismissNext(); return true }
                setControls(controls.visibility != View.VISIBLE)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val third = findViewById<View>(R.id.root).width / 3f
                when {
                    e.x < third -> skip(-SKIP_MS, e.y)
                    e.x > third * 2 -> skip(SKIP_MS, e.y)
                    else -> setControls(controls.visibility != View.VISIBLE)
                }
                return true
            }
        })
        findViewById<View>(R.id.root).setOnTouchListener { _, e ->
            autoEpisodes = 0
            // Pantalla bloqueada (06-12): ningún toque hace nada; solo muestra el candado
            if (locked) { if (e.action == MotionEvent.ACTION_UP) showLockOverlay(); return@setOnTouchListener true }
            // Pantalla de pausa (1.9.211): un toque la quita y muestra los controles
            if (e.action == android.view.MotionEvent.ACTION_DOWN && hidePauseScreen()) { setControls(true); armPauseScreen(); return@setOnTouchListener true }
            gestures.onTouchEvent(e)
        }
        setControls(true)
    }

    private fun togglePlay() {
        if (failed && player == null) return load() // OK tras un error: reintenta en el mismo punto
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        p.playWhenReady = !p.playWhenReady
        setControls(true)
    }

    private fun skip(ms: Long, tapY: Float = -1f, button: View? = null) {
        val p = player ?: return
        if (!loaded) return // 02-12: aún no empieza: no se puede adelantar ni atrasar
        val base = tapTarget ?: p.currentPosition
        val target = (base + ms).coerceIn(0, if (p.duration > 0) p.duration else Long.MAX_VALUE)
        // Dentro de lo cargado (o lo recién visto) salta al tiro; fuera, espera un instante por si vienen más toques
        ui.removeCallbacks(tapSeek)
        if (tapTarget == null && inMemory(p, target)) fastSeek(target)
        else { tapTarget = target; ui.postDelayed(tapSeek, TAP_JOIN_MS) }
        // 15-12 (el usuario: «era también para TV»): la capa al costado también en la TV. Con los botones ±10 del celular
        // no (el usuario: «aparece lo del tap siendo que ese adelantamiento no es con tap»): gira el ícono del botón y
        // sale al lado cuánto se va a saltar
        if (button != null && !tvUi) buttonSkip(button, ms > 0, ms) else sideLayer(ms > 0, ms, tapY)
        updateProgress()
        if (tapTarget != null && p.duration > 0) { seek.progress = (target / 1000).toInt(); showTimes(target, p.duration) }
        if (controls.visibility == View.VISIBLE) scheduleHide()
    }

    // ---------- Capa al costado al adelantar/atrasar en el celular (15-12, como Netflix: «pone como una capa en el
    // lateral donde hice tap») ----------
    // Se aclara la franja del lado del salto (atrás a la izquierda, adelante a la derecha) con el borde curvo, con una
    // onda que sale desde donde se tocó; adentro la flecha y los segundos (los toques seguidos se suman). En la TV, el
    // aviso de siempre. 0 peticiones
    private class SideLayer(c: android.content.Context) : View(c) {
        var right = true
        var rippleY = -1f
        var ripple = 0f // 0..1
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x47FFFFFF }
        private val wave = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val path = android.graphics.Path()
        override fun onDraw(cv: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            path.reset()
            if (right) {
                path.moveTo(w, 0f); path.lineTo(w * L, 0f); path.quadTo(w * (2 * B - L), h / 2, w * L, h); path.lineTo(w, h)
            } else {
                path.moveTo(0f, 0f); path.lineTo(w * (1 - L), 0f); path.quadTo(w * (1 - (2 * B - L)), h / 2, w * (1 - L), h); path.lineTo(0f, h)
            }
            path.close()
            cv.save(); cv.clipPath(path)
            cv.drawPaint(fill)
            if (ripple in 0f..1f && rippleY >= 0) {
                wave.color = android.graphics.Color.argb((60 * (1 - ripple)).toInt(), 255, 255, 255)
                cv.drawCircle(if (right) w * MID else w * (1 - MID), rippleY, w * 0.45f * ripple, wave)
            }
            cv.restore()
        }
        companion object {
            // 15-12 (el usuario con fotos): con ~1/5 del ancho la vio «muy esquinado, chico» y con ~1/3 «muy grande».
            // Queda al medio: el borde curvo va del 78 % arriba y abajo al 70 % al medio (≈ 22 % del ancho en las
            // puntas y 30 % al centro). MID = dónde va la flecha
            const val L = 0.78f // borde arriba y abajo
            const val B = 0.74f // con L, deja el borde al 70 % al medio (control de la curva = 2B − L)
            const val MID = 0.86f
        }
    }
    private var sideBox: FrameLayout? = null
    private var sideSum = 0L
    private var sideFwd = true
    private val sideHide = Runnable {
        sideSum = 0L
        sideBox?.let { b -> b.animate().alpha(0f).setDuration(250).withEndAction { b.visibility = View.GONE }.start() }
    }

    private fun sideLayer(forward: Boolean, stepMs: Long, tapY: Float, total: Long? = null) {
        if (inPip) return // en la ventanita solo el video
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        val big = tvUi // en la TV, ícono y letra más grandes (se ve de lejos)
        val box = sideBox ?: FrameLayout(this).also { b ->
            b.visibility = View.GONE
            b.addView(SideLayer(this).apply { tag = "layer" }, FrameLayout.LayoutParams(-1, -1))
            val col = LinearLayout(this).apply { tag = "col"; orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(ImageView(this).apply { tag = "icon"; imageTintList = android.content.res.ColorStateList.valueOf(-1) }, LinearLayout.LayoutParams(dp(if (big) 52 else 42), dp(if (big) 52 else 42)))
            col.addView(TextView(this).apply {
                tag = "amount"; setTextColor(-1); textSize = if (big) 20f else 15f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                setShadowLayer(6f, 0f, 0f, 0xAA000000.toInt()); setPadding(0, dp(6), 0, 0)
            }, LinearLayout.LayoutParams(-2, -2))
            b.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL))
            (seekHint.parent as android.view.ViewGroup).let { it.addView(b, it.indexOfChild(seekHint) + 1, FrameLayout.LayoutParams(-1, -1)) }
            sideBox = b
        }
        val wasShown = box.visibility == View.VISIBLE && forward == sideFwd
        if (!wasShown) sideSum = 0L
        sideFwd = forward
        sideSum = total ?: (sideSum + kotlin.math.abs(stepMs))
        val w = (box.parent as View).width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = (box.parent as View).height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val layer = box.findViewWithTag<SideLayer>("layer")
        layer.right = forward
        layer.rippleY = if (tapY >= 0) tapY else h / 2f
        val col = box.findViewWithTag<View>("col")
        fun place() { col.translationX = (if (forward) w * SideLayer.MID else w * (1 - SideLayer.MID)) - col.width / 2f }
        place(); col.post { place() }
        val icon = box.findViewWithTag<ImageView>("icon")
        icon.setImageResource(if (forward) R.drawable.ic_forward10 else R.drawable.ic_replay10)
        val secs = sideSum / 1000
        box.findViewWithTag<TextView>("amount").text = when {
            secs < 60 -> "$secs segundos"
            secs % 60 == 0L -> "${secs / 60} min"
            else -> "${secs / 60} min ${secs % 60} s"
        }
        seekHint.visibility = View.GONE
        box.animate().cancel(); box.alpha = 1f; box.visibility = View.VISIBLE
        // Con la flecha mantenida (TV) la onda y el giro solo al empezar: no en cada repetición (más liviano)
        if (total == null || !wasShown) {
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 450
                addUpdateListener { layer.ripple = it.animatedValue as Float; layer.invalidate() }
            }.start()
            icon.animate().cancel(); icon.rotation = 0f
            icon.animate().rotation(if (forward) 30f else -30f).setDuration(130).withEndAction { icon.animate().rotation(0f).setDuration(180).start() }.start()
        }
        ui.removeCallbacks(sideHide); ui.postDelayed(sideHide, 800)
    }

    // Botones ±10 del celular (15-12): el ícono gira y al lado de afuera del botón sale «10 s» (los toques seguidos se
    // suman: «20 s»…); se va a los 0,8 s. Sin la franja del costado (esa es para el doble toque)
    private var btnLabel: TextView? = null
    private var btnSum = 0L
    private var btnFwd = true
    private val btnHide = Runnable { btnSum = 0L; btnLabel?.let { l -> l.animate().alpha(0f).setDuration(200).start() } }
    private fun buttonSkip(button: View, forward: Boolean, stepMs: Long) {
        sideBox?.visibility = View.GONE
        val host = seekHint.parent as android.view.ViewGroup
        val label = btnLabel ?: TextView(this).apply {
            setTextColor(-1); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setShadowLayer(6f, 0f, 0f, 0xAA000000.toInt()); alpha = 0f
            host.addView(this, FrameLayout.LayoutParams(-2, -2))
            btnLabel = this
        }
        if (label.alpha == 0f || forward != btnFwd) btnSum = 0L
        btnFwd = forward
        btnSum += kotlin.math.abs(stepMs)
        val secs = btnSum / 1000
        label.text = (if (forward) "+" else "−") + if (secs < 60) "$secs s" else if (secs % 60 == 0L) "${secs / 60} min" else "${secs / 60} min ${secs % 60} s"
        fun place() {
            val b = IntArray(2); val h = IntArray(2)
            button.getLocationInWindow(b); host.getLocationInWindow(h)
            val gap = 10 * resources.displayMetrics.density
            label.translationX = if (forward) b[0] - h[0] + button.width + gap else b[0] - h[0] - gap - label.width
            label.translationY = b[1] - h[1] + (button.height - label.height) / 2f
        }
        place(); label.post { place() }
        label.animate().cancel(); label.alpha = 1f
        (button as? ImageView)?.let { icon ->
            icon.animate().cancel(); icon.rotation = 0f
            icon.animate().rotation(if (forward) 30f else -30f).setDuration(130).withEndAction { icon.animate().rotation(0f).setDuration(180).start() }.start()
        }
        ui.removeCallbacks(btnHide); ui.postDelayed(btnHide, 800)
    }

    private fun showHint(text: String, ms: Long = 700) {
        seekHint.text = text
        seekHint.visibility = View.VISIBLE
        ui.removeCallbacks(hideHint)
        ui.postDelayed(hideHint, ms)
    }

    // Flecha mantenida (control de la TV): avanza cada vez más rápido (10 s por repetición y, pasado un rato, 30 s)
    // y muestra a qué minuto va; el salto se hace una sola vez, al soltarla
    private fun holdSeek(event: KeyEvent, forward: Boolean) {
        val p = player ?: return
        if (!loaded) return
        val step = if (event.repeatCount > 20) 30_000L else SKIP_MS
        val max = if (p.duration > 0) p.duration else Long.MAX_VALUE
        val target = ((pendingSeek ?: p.currentPosition) + if (forward) step else -step).coerceIn(0, max)
        pendingSeek = target
        // 15-12: la capa al costado con cuánto se va a saltar (se suma mientras se mantiene la flecha)
        sideLayer(forward, step, -1f, total = kotlin.math.abs(target - p.currentPosition))
        if (p.duration > 0) {
            seek.progress = (target / 1000).toInt()
            showTimes(target, p.duration)
        }
    }

    // ¿El punto ya está en memoria? (entre lo recién visto que se guarda y lo cargado por delante)
    private fun inMemory(p: ExoPlayer, target: Long): Boolean =
        target <= p.bufferedPosition && target >= p.currentPosition - BACK_MS + 2_000

    // 1.9.202 (pedido del usuario 18-11: «al adelantar o atrasar, y adelantar mucho, se demora mucho»): un salto
    // fuera de lo cargado va al comienzo de imagen completa más cercano (en HLS, el comienzo del trozo de ~10 s; en
    // MP4/MKV, la imagen clave). Antes iba al segundo exacto: había que bajar el trozo desde su comienzo y
    // decodificar a escondidas hasta ese segundo (en una TV lenta, varios segundos más). Como mucho se corre 5 s y
    // nunca más de la mitad del salto (+10 s nunca queda atrás de donde estaba). Dentro de lo cargado, exacto.
    // También avisa al adelanto al disco que deje lo que bajaba para el punto viejo.
    // 15-12 (REGLA 8, pedido del usuario: «adelantar o atrasar al instante, incluso a puntos muy lejanos»): en HLS el
    // salto va al comienzo de trozo más cercano (SeekSnap: la lista que ya tiene el reproductor) y, si no hay uno a menos
    // de la tolerancia, al punto exacto. Antes Media3 lo resolvía y, sin la marca de trozos independientes (casi ninguna
    // fuente la trae), solo podía ir al trozo de atrás o caía en «pedido − 5 s» (un +10 s terminaba siendo +5 s). En
    // archivos lo resuelve Media3 y, si cae en «pedido − tolerancia», se vuelve a saltar exacto (onPositionDiscontinuity)
    private var snapFallback: LongArray? = null // [pedido, lo que daría si no hay imagen completa cerca]

    private fun fastSeek(target0: Long) {
        val p = player ?: return
        skipIntro?.onSeek()
        val cur = p.currentPosition
        var target = target0
        snapFallback = null
        val mem = req.optBoolean("live") || inMemory(p, target)
        if (mem) p.setSeekParameters(SeekParameters.EXACT)
        else {
            val tol = SeekSnap.tolerance(cur, target)
            val starts = runCatching { SeekSnap.hlsStarts(p) }.getOrNull()
            if (starts != null) {
                target = SeekSnap.boundary(starts, target, tol) ?: target
                p.setSeekParameters(SeekParameters.EXACT)
            } else {
                p.setSeekParameters(SeekParameters(tol * 1000, tol * 1000))
                if (tol > 0) snapFallback = longArrayOf(target, target - tol)
            }
            HostGate.ease = HostGate.FREE
            readAhead?.onSeek(target)
        }
        seekBegin(cur, target, mem)
        p.seekTo(target)
    }

    // ---------- Reporte de saltos (15-12, REGLA 8) ----------
    // Cuánto tarda cada salto fuera de lo cargado hasta volver a verse, de dónde salió (disco o internet) y qué tan lejos.
    // Se junta por título y va en el paquete de tiempos de siempre al salir (`saltos` en /v1/diag?list=1 → tiempos):
    // 0 peticiones nuevas. Sirve para ver qué fuente salta lento y seguir mejorando
    private var seekT0 = 0L
    private var seekDist = 0L
    private var seekNet0 = 0L
    private var seekDisk0 = 0L
    private val seekMs = ArrayList<Long>()
    private val seekFarMs = ArrayList<Long>()
    private var seekMem = 0
    private var seekDisk = 0
    private var seekNet = 0

    private fun seekBegin(cur: Long, target: Long, mem: Boolean) {
        if (req.optBoolean("live") || !loaded) return
        if (mem) { seekMem++; seekT0 = 0; return }
        seekT0 = SystemClock.elapsedRealtime()
        seekDist = target - cur
        seekNet0 = ParallelHttpDataSource.received.get()
        seekDisk0 = VideoStart.diskRead.get()
    }

    private fun seekReady() {
        if (seekT0 <= 0) return
        val ms = SystemClock.elapsedRealtime() - seekT0
        seekT0 = 0
        if (ms > 120_000) return // quedó en pausa o se fue de la app: no es un salto lento
        val net = ParallelHttpDataSource.received.get() - seekNet0
        val disk = VideoStart.diskRead.get() - seekDisk0
        if (net < 64 * 1024 && disk > 0) seekDisk++ else seekNet++
        seekMs.add(ms)
        if (kotlin.math.abs(seekDist) > 60_000) seekFarMs.add(ms)
    }

    private fun seekReport() {
        val n = seekMs.size
        if (n == 0 && seekMem == 0) return
        fun med(l: List<Long>) = l.sorted().let { if (it.isEmpty()) JSONObject.NULL else it[it.size / 2] }
        val s = seekMs.sorted()
        val ev = JSONObject().put("titulo", req.optString("title").take(80)).put("id", itemKey())
            .put("n", n).put("memoria", seekMem).put("disco", seekDisk).put("red", seekNet)
            .put("mediana", med(s)).put("p90", if (n > 0) s[minOf(n - 1, (n * 9) / 10)] else JSONObject.NULL)
            .put("max", s.lastOrNull() ?: JSONObject.NULL)
            .put("lejos", seekFarMs.size).put("lejosMediana", med(seekFarMs))
            .put("fuente", source ?: JSONObject.NULL).put("ui", if (tvUi) "android-tv" else "android-celular")
        link?.let { lk ->
            ev.put("tipo", when { lk.torrent != null -> "torrent"; lk.telegram != null -> "telegram"; lk.nuve != null -> "nuve"; lk.hls -> "hls"; else -> "archivo" })
            runCatching { android.net.Uri.parse(lk.url).host }.getOrNull()?.let { ev.put("host", it) }
        }
        TimingReport.add(this, "saltos", ev)
        seekMs.clear(); seekFarMs.clear(); seekMem = 0; seekDisk = 0; seekNet = 0; seekT0 = 0
    }

    private fun endHoldSeek() {
        val target = pendingSeek ?: return
        pendingSeek = null
        fastSeek(target)
        ui.removeCallbacks(hideHint)
        ui.postDelayed(hideHint, 500)
        updateProgress()
    }

    private fun setControls(show: Boolean) {
        ui.removeCallbacks(hideControls)
        // Mientras abre (fondo y logo) no aparecen los controles: recién cuando empieza el video (o si falla)
        if (show && !loaded && !failed) return
        if (show && inPip) return // en la ventanita (PiP) nunca controles
        if (show && locked && !failed) { showLockOverlay(); return } // pantalla bloqueada (celular): solo el candado
        if (show && locked) unlockScreen(false)
        if (show) {
            if (controls.visibility != View.VISIBLE) {
                controls.alpha = 0f
                controls.visibility = View.VISIBLE
                controls.animate().alpha(1f).setDuration(150).withLayer().start()
                playPause.requestFocus()
                skipIntro?.controlsShown(true)
                warmThumbs()
            }
            updateProgress()
            scheduleHide()
        } else if (controls.visibility == View.VISIBLE && panel.visibility != View.VISIBLE) {
            controls.animate().alpha(0f).setDuration(200).withLayer().withEndAction { controls.visibility = View.GONE }.start()
            skipIntro?.controlsShown(false)
        }
    }

    private fun scheduleHide() {
        ui.removeCallbacks(hideControls)
        if (player?.isPlaying == true && !dragging && panel.visibility != View.VISIBLE) ui.postDelayed(hideControls, HIDE_MS)
    }

    // Lo que pide el video por segundo (bits): del manifiesto si lo trae; si no (FuegoCine/Videro, muchos Mi fuente:
    // «1080p 0 kb/s»), se estima por la resolución, así un video pesado igual se detecta como pesado y abre varias
    // conexiones en servidores lentos (1.9.345). 0 = no se sabe todavía.
    private fun videoBps(): Long {
        val vf = player?.videoFormat ?: return 0
        if (vf.bitrate > 0) return vf.bitrate.toLong()
        val h = vf.height
        return when { h <= 0 -> 0; h >= 1000 -> 4_500_000; h >= 700 -> 3_000_000; h >= 450 -> 1_500_000; else -> 800_000 }
    }

    // 01-01-2027 (el usuario, TV box de Entel: «puse una película y comenzó con tirones, no por internet, ni loading, sino por memoria o
    // procesador»): en un equipo lento, apenas la película anda con algo guardado y el servidor entrega de sobra, se baja con pocas
    // conexiones a la vez (HostGate.ease). Un servidor que da poco por conexión (Vimeos, Vidara) necesita varias: ahí recién con
    // 25 s guardados. Con menos de 6 s, tras un salto o si deja de alcanzar, todas las de siempre
    private fun easeUp(p: ExoPlayer) {
        if (!calmDevice) return
        ParallelHttpDataSource.polite = startFramed
        val ahead = p.bufferedPosition - p.currentPosition; val h = link?.headers.orEmpty()
        val was = HostGate.ease < HostGate.FREE
        HostGate.ease = if (!loaded || !p.isPlaying || ahead < 6_000) HostGate.FREE else {
            val r = (maxOf(videoBps(), realBps())).let { b -> if (b <= 0 || paceMs < 1_500) -1.0 else paceBytes / paceMs / ((b + 128_000) / 8_000.0 * maxOf(1f, speed)) }
            val few = ParallelHttpDataSource.isCrowdShy(h) || ParallelHttpDataSource.isWide(ParallelHttpDataSource.lastHost, h)
            if (!few && r >= (if (was) 1.5 else 2.0)) 4 else if (ahead >= 25_000) 6 else HostGate.FREE
        }
    }
    private fun easeOff() { HostGate.ease = HostGate.FREE; ParallelHttpDataSource.polite = false }

    private var aheadList: Any? = null
    private fun updateProgress() {
        val p = player ?: return
        val duration = p.duration
        // 1.9.345: se le pasa el bitrate que pide el video (del manifiesto): con un stream pesado abre varias conexiones
        // sin esperar a medir (fuentes con servidor lento que no bajan de calidad, como GnulaHD/Vidara)
        readAhead?.progress(p.currentPosition, p.bufferedPosition, duration, p.isLoading, videoBps())
        if (!req.optBoolean("live")) { paceSample(p); easeUp(p) }
        // 25-12: con menos de 8 s por delante, una parte del video que se queda colgada se pide otra vez antes
        ParallelHttpDataSource.behind = !req.optBoolean("live") && p.playWhenReady && p.bufferedPosition - p.currentPosition < 8_000
        ParallelHttpDataSource.urgent = loaded && !req.optBoolean("live") && p.playWhenReady && p.bufferedPosition - p.currentPosition < 8_000
        // Nuve+ en HLS (1.9.208): los trozos de la lista que ya tiene el reproductor, sin pedirla otra vez
        if (link?.nuve != null && link?.hls == true) (p.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist?.takeIf { it !== nuveList }?.let { mp ->
            nuveList = mp
            readAhead?.onSegments(mp.baseUri, mp.segments.mapNotNull { sg ->
                runCatching { java.net.URL(java.net.URL(mp.baseUri), sg.url).toString() }.getOrNull()?.let { Triple(it, sg.relativeStartTimeUs / 1000, sg.durationUs / 1000) }
            })
        }
        // Cuál de las calidades se ve: el adelanto baja solo esa (29-12)
        if (link?.nuve == null && link?.hls == true && !req.optBoolean("live")) (p.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.takeIf { it.mediaPlaylist !== aheadList }?.let { m ->
            if (readAhead?.onVariant(m.mediaPlaylist.baseUri, m.multivariantPlaylist.variants.map { it.url.toString() }) == true) aheadList = m.mediaPlaylist
        }
        if (duration == C.TIME_UNSET || duration <= 0) {
            seek.isEnabled = false
            // «EN VIVO» solo en un canal en vivo (1.9.188: en una película cuyo video no dice su duración salía «EN VIVO»)
            // 29-12: el texto solo se toca si cambia (esto corre cada 0,5 s y cambiar un texto vuelve a medir la pantalla)
            val t = if (req.optBoolean("live")) "EN VIVO" else ""
            if (timeLeft.text.toString() != t) timeLeft.text = t
            timeElapsed?.let { if (it.text.isNotEmpty()) it.text = "" }
            return
        }
        seek.isEnabled = true
        seek.max = (duration / 1000).toInt()
        if (loaded && !req.optBoolean("live")) extTick(p, duration)
        if (loaded) skipIntro?.tick(p.currentPosition, duration, p.isPlaying)
        // Series: en los últimos 40 s aparece "Siguiente episodio" (si se retrocede, se va). 02-12: si se sabe dónde
        // empiezan los créditos (SkipIntro: huella del sonido o bases públicas), aparece ahí, como Netflix
        if (countdown <= 0 && p.playbackState != Player.STATE_ENDED && nextEp() != null && duration >= MIN_EPISODE_MS) {
            val creditsAt = skipIntro?.creditsStart()
            // 30-12: con una escena después de los créditos, la tarjeta espera a que pase (no tapa «Omitir créditos»)
            val near = (duration - p.currentPosition <= NEXT_SHOW_MS || (creditsAt != null && p.currentPosition >= creditsAt)) &&
                skipIntro?.sceneAhead(p.currentPosition) != true
            if (near && !nextDismissed && !nextCard.shown) showNext("Siguiente episodio")
            if (nextCard.shown && countdown <= 0) nextCard.setFill(1f - (duration - p.currentPosition).toFloat() / NEXT_FILL_MS)
            else if (!near && nextCard.shown) { nextCard.hide(); nextDismissed = false }
        }
        // Siguiente episodio listo de fondo (1.9.175, pedido del usuario): a 4 min del final se prepara como al abrir
        // una ficha (Prep: NUNCA Nuve+), así al pasar al siguiente parte al instante
        if (!nextPrepped && duration >= MIN_EPISODE_MS && duration - p.currentPosition <= NEXT_PREP_MS) nextEp()?.let { ep ->
            nextPrepped = true
            // 20-12: `window`: un video de Filemoon del siguiente capítulo también queda listo (su ventana escondida)
            Prep.prepare(this, JSONObject(req.toString()).put("season", ep.season).put("episode", ep.episode).put("start", 0.0).put("window", true))
        }
        // 29-12 (rendimiento): la barra y los tiempos solo con los controles a la vista. Escondidos (casi todo el tiempo
        // mientras se ve), cambiar el texto del tiempo cada segundo obligaba a volver a medir la pantalla del reproductor
        // con el video andando. Al mostrarse los controles se ponen al día en el mismo momento (setControls)
        if (!dragging && pendingSeek == null && tapTarget == null && controls.visibility == View.VISIBLE) {
            seek.progress = (p.currentPosition / 1000).toInt()
            // 1.9.207: la 2.ª barra muestra también lo ya bajado al disco (ReadAhead), como YouTube
            seek.secondaryProgress = (maxOf(p.bufferedPosition, readAhead?.readyMs ?: 0L, tgReadyMs(p, duration)).coerceAtMost(duration) / 1000).toInt()
            showTimes(p.currentPosition, duration)
        }
    }

    // Telegram baja solo (TDLib), fuera de lo que tiene el reproductor: hasta dónde va, según el peso de la película
    private fun tgReadyMs(p: ExoPlayer, duration: Long): Long {
        val f = link?.telegram ?: return 0L; val end = Telegram.readyTo(f); val at = Telegram.readPos
        return if (end <= at || f.size <= 0) 0L else p.bufferedPosition + ((end - at).toDouble() / f.size * duration).toLong()
    }

    // Lo visto (TV) y lo que queda; el texto solo se toca si cambia (corre varias veces por segundo)
    private fun showTimes(pos: Long, dur: Long) {
        val left = clock(dur - pos)
        if (timeLeft.text != left) timeLeft.text = left
        timeElapsed?.let { val e = clock(pos); if (it.text != e) it.text = e }
    }

    private fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000)
        val h = s / 3600
        val m = s % 3600 / 60
        // 1.9.277: armado a mano (String.format leía el formato en cada llamada; esto corre varias veces por segundo)
        val sb = StringBuilder(8)
        if (h > 0) { sb.append(h).append(':'); if (m < 10) sb.append('0') }
        sb.append(m).append(':')
        val ss = s % 60
        if (ss < 10) sb.append('0')
        return sb.append(ss).toString()
    }

    // Control remoto de la TV: con los controles ocultos, izquierda/derecha = ±10 s y OK = pausa;
    // cualquier otra tecla los muestra. Con los controles visibles, la navegación normal entre botones
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        // 1.9.263 (el usuario: «no deja subir volumen»): las teclas de volumen van SIEMPRE al sistema (antes la pantalla
        // de pausa se las quedaba)
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE)
            return super.dispatchKeyEvent(event)
        autoEpisodes = 0 // hay alguien mirando
        if (findViewById<View>(R.id.epsPanel).visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        SpeedPanel.of(findViewById(R.id.root))?.let { if (it.key(event)) return true; if (code == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event) }
        // Pantalla de pausa (1.9.211): cualquier tecla la quita. Play/pausa, Play u OK siguen el video; Atrás y las
        // demás muestran los controles (y si sigue en pausa, a los 5 s vuelve a aparecer)
        if (event.action == KeyEvent.ACTION_DOWN && hidePauseScreen()) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_HEADSETHOOK,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE -> { player?.play(); setControls(true); return true }
                else -> { setControls(true); armPauseScreen(); return true }
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && player?.playWhenReady == false) armPauseScreen() // tocó algo: vuelve a contar
        // Pantalla de error (1.9.211): las flechas y OK son para sus botones (Reintentar / Volver), como en cualquier pantalla
        if (failed && findViewById<View>(R.id.root).findViewWithTag<View>("errorScreen") != null && code != KeyEvent.KEYCODE_BACK)
            return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { togglePlay(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { player?.play(); setControls(true); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { player?.pause(); setControls(true); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { skip(SKIP_MS); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { skip(-SKIP_MS); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { nextEp()?.let { playEpisode(it) }; return true }
                KeyEvent.KEYCODE_MEDIA_STOP -> { finish(); return true }
                KeyEvent.KEYCODE_CAPTIONS -> { toggleSubs(); return true }
            }
            if (panel.visibility != View.VISIBLE) {
                if (controls.visibility != View.VISIBLE) {
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (nextCard.shown) { nextCard.move(code == KeyEvent.KEYCODE_DPAD_RIGHT); return true }
                            val forward = code == KeyEvent.KEYCODE_DPAD_RIGHT
                            if (event.repeatCount == 0 && pendingSeek == null) skip(if (forward) SKIP_MS else -SKIP_MS) else holdSeek(event, forward)
                            return true
                        }
                        // Con el aviso "Siguiente episodio" en pantalla, OK lo empieza ya
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            // «Omitir intro» a la vista (02-12): OK lo aprieta
                            if (skipIntro?.shown == true && !nextCard.shown) { skipIntro?.press(); return true }
                            val ep = nextEp()
                            if (nextCard.shown && nextCard.creditsFocused) dismissNext()
                            else if (nextCard.shown && ep != null) { autoEpisodes = 0; playEpisode(ep) } else togglePlay()
                            return true
                        }
                        // 02-01-2027: abajo con la tarjeta del siguiente capítulo la cierra (también Atrás y «Ver créditos»)
                        KeyEvent.KEYCODE_DPAD_DOWN -> { if (nextCard.shown && player?.playbackState != Player.STATE_ENDED) dismissNext() else setControls(true); return true }
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU -> { setControls(true); return true }
                    }
                } else {
                    scheduleHide()
                }
            }
        }
        if (event.action == KeyEvent.ACTION_UP && pendingSeek != null &&
            (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            endHoldSeek()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------- Título de los controles (06-12) ----------
    // TV (diseño A2): el logo del título (o su nombre, si no hay) y al lado «T1:E1 · Nombre». Celular (como Netflix):
    // arriba al centro «Serie: T1:E1 «Nombre»» o el nombre de la película. 0 peticiones: el logo ya lo bajó la carga
    private var ctlLogoUrl: String? = null
    private fun showTitle() {
        val title = req.optString("title")
        val series = req.has("season") && !req.optBoolean("live")
        val show = req.optString("show").ifEmpty { title.substringBefore(" · ") }
        val s = req.optInt("season"); val e = req.optInt("episode")
        val epName = episodes.firstOrNull { it.season == s && it.episode == e }?.title?.takeIf { it.isNotBlank() }
            ?: title.substringAfter(" · ", "").substringAfter(" ", "").trim()
        if (!tvUi) {
            titleView.text = if (series) "$show: T$s:E$e" + (if (epName.isNotEmpty()) " «$epName»" else "") else title
            return
        }
        val ep = findViewById<TextView>(R.id.ctlEp)
        if (series) { ep.text = "T$s:E$e" + if (epName.isNotEmpty()) " · $epName" else ""; ep.visibility = View.VISIBLE }
        else ep.visibility = View.GONE
        titleView.text = if (series) show else title
        val logo = req.optString("logo").takeIf { it.isNotEmpty() && !req.optBoolean("live") }
        val iv = findViewById<ImageView>(R.id.ctlLogo)
        if (logo == null) { iv.visibility = View.GONE; titleView.visibility = View.VISIBLE; return }
        if (logo == ctlLogoUrl && iv.visibility == View.VISIBLE) return
        ctlLogoUrl = logo
        lifecycleScope.launch {
            val b = withContext(Dispatchers.IO) { cachedBitmap(logo, 600)?.let(::toneLogo)?.let(::trimLogo) }
            if (b != null && !isFinishing) { iv.setImageBitmap(b); iv.visibility = View.VISIBLE; titleView.visibility = View.GONE }
        }
    }

    // Sin el borde transparente del logo (si no, el capítulo quedaba lejos del logo)
    private fun trimLogo(b: Bitmap): Bitmap {
        val w = b.width; val h = b.height
        val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var l = w; var t = h; var r = -1; var bt = -1
        for (y in 0 until h) for (x in 0 until w) if ((px[y * w + x] ushr 24) > 16) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > bt) bt = y }
        if (r < l || bt < t || (l == 0 && t == 0 && r == w - 1 && bt == h - 1)) return b
        return Bitmap.createBitmap(b, l, t, r - l + 1, bt - t + 1)
    }

    // ---------- Episodios sin salir del video (06-12, como Netflix) ----------
    // Lista de los capítulos que trae el play (desde el que suena): imagen, número, nombre y resumen. 0 peticiones
    // (las imágenes son las de la ficha)
    // Controles de la TV en pantallas más bajas (06-12, el usuario con foto de un celular en modo TV: «se debe adaptar
    // mejor a las pantallas»): el diseño es de 540 dp de alto (TvScale); en una pantalla más baja todo (logo, letras,
    // barra, botones y márgenes) se achica en la misma proporción, como se ve en la TV, sin cortar nada
    private fun fitTvControls(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val hDp = h / resources.displayMetrics.density
        val f = (hDp / 540f).coerceIn(0.5f, 1f)
        val lp = controls.layoutParams
        val want = if (f < 1f) (w / f).toInt() to (h / f).toInt() else -1 to -1
        if (lp.width != want.first || lp.height != want.second) { lp.width = want.first; lp.height = want.second; controls.layoutParams = lp }
        controls.pivotX = 0f; controls.pivotY = 0f
        controls.scaleX = f; controls.scaleY = f
    }

    // Panel de episodios (06-12, pedidos del usuario: «no deben aparecer todos los episodios, sino por temporada con un
    // selector de temporadas arriba», «debe cargar rápido las imágenes» y «Omitir intro no debe estar sobre el panel»).
    // Los capítulos salen de la ficha de la serie ya guardada en el equipo (todas las temporadas, también los anteriores
    // al actual; 0 peticiones a la API); si no está, de la lista que trajo el play. Las imágenes van en w300 (~15 KB en
    // vez de ~80 KB) y las de la temporada actual se bajan de antemano al mostrar los controles.
    private var allEps: List<Ep> = emptyList()
    private var thumbsWarmed = -1
    private var epsSeason = 0

    private fun loadAllEpisodes() {
        val id = SkipIntro.seriesId(req.optString("path")) ?: return
        if (allEps.isNotEmpty()) return
        lifecycleScope.launch {
            val d = runCatching { dev.tvchile.app.tv.Api.detailsLocal("series", id) }.getOrNull() ?: return@launch
            allEps = d.seasons.flatMap { s -> s.episodes.map { e ->
                Ep(e.season, e.episode, e.title, e.overview.orEmpty(), e.thumbnail.orEmpty().replace("/t/p/w300/", "/t/p/w780/"), e.rating ?: 0.0)
            } }.sortedWith(compareBy({ it.season }, { it.episode }))
            updateNextButton()
        }
    }

    // Lo que se muestra en el panel: la ficha completa si está; si no, lo que trajo el play
    private fun panelEps(): List<Ep> = allEps.ifEmpty { episodes }

    private fun thumbOf(ep: Ep): String =
        ep.thumb.ifEmpty { req.optString("showBackdrop").ifEmpty { req.optString("backdrop") } }.replace("/t/p/w780/", "/t/p/w300/")

    private fun thumbW() = (128 * resources.displayMetrics.density).toInt()
    private fun thumbH() = (72 * resources.displayMetrics.density).toInt()

    // Las imágenes de la temporada que se ve quedan bajadas (disco + memoria de Glide) antes de abrir el panel
    private fun warmThumbs() {
        val s = req.optInt("season")
        if (thumbsWarmed == s || !req.has("season") || isFinishing || isDestroyed) return
        val list = panelEps().filter { it.season == s }
        if (list.size < 2) return
        thumbsWarmed = s
        for (ep in list) runCatching {
            com.bumptech.glide.Glide.with(this).load(thumbOf(ep))
                .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL).preload(thumbW(), thumbH())
        }
    }

    private fun openEpisodes() {
        val all = panelEps()
        if (all.size < 2) return
        return openEpisodesPhone(all) // 15-12 (el usuario: «era también para TV»): el mismo diseño de Netflix en la TV y el celular
        ui.removeCallbacks(hideControls)
        skipIntro?.suspended = true
        val panelV = findViewById<View>(R.id.epsPanel)
        val sheet = findViewById<LinearLayout>(R.id.epsSheet)
        val dm = resources.displayMetrics
        sheet.layoutParams = (sheet.layoutParams as FrameLayout.LayoutParams).apply { width = (dm.widthPixels * (if (tvUi) 0.46f else 0.58f)).toInt() }
        epsSeason = req.optInt("season")
        findViewById<TextView>(R.id.epsTitle).text = "Episodios"
        buildSeasonChips(sheet, all)
        setControls(false)
        panelV.visibility = View.VISIBLE
        showSeasonEps(all, epsSeason, focusCurrent = true)
    }

    // Selector de temporadas: píldoras arriba (la elegida blanca con letra negra). Solo si hay más de una
    private fun buildSeasonChips(sheet: LinearLayout, all: List<Ep>) {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        sheet.findViewWithTag<View>("epsSeasons")?.let { sheet.removeView(it) }
        val seasons = all.map { it.season }.distinct()
        if (seasons.size < 2) return
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(12)) }
        val scroll = android.widget.HorizontalScrollView(this).apply { tag = "epsSeasons"; isHorizontalScrollBarEnabled = false; addView(row) }
        for (s in seasons) {
            row.addView(TextView(this).apply {
                tag = s
                text = if (s == 0) "Especiales" else "Temporada $s"
                textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(16), 0, dp(16), 0); isFocusable = true; isClickable = true
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                setOnClickListener { pickSeason(row, all, s) }
            }, LinearLayout.LayoutParams(-2, dp(38)).apply { marginEnd = dp(8) })
        }
        sheet.addView(scroll, 1, LinearLayout.LayoutParams(-1, -2))
        paintChips(row)
        scroll.post { row.findViewWithTag<View>(epsSeason)?.let { scroll.scrollTo((it.left - dp(40)).coerceAtLeast(0), 0) } }
    }

    private fun paintChips(row: LinearLayout) {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i) as TextView
            val on = c.tag == epsSeason
            c.setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            c.background = android.graphics.drawable.StateListDrawable().apply {
                fun shape(fill: Int, stroke: Int = 0) = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(19).toFloat(); setColor(fill); if (stroke != 0) setStroke(dp(3), stroke)
                }
                addState(intArrayOf(android.R.attr.state_focused), shape(if (on) 0xFFFFFFFF.toInt() else 0xFF2A2F37.toInt(), 0xFF1E88E5.toInt()))
                addState(intArrayOf(), shape(if (on) 0xFFFFFFFF.toInt() else 0xFF2A2F37.toInt()))
            }
        }
    }

    private fun pickSeason(row: LinearLayout, all: List<Ep>, s: Int) {
        if (s == epsSeason) return
        epsSeason = s
        paintChips(row)
        showSeasonEps(all, s, focusCurrent = false)
    }

    private fun showSeasonEps(all: List<Ep>, season: Int, focusCurrent: Boolean) {
        val list = findViewById<LinearLayout>(R.id.epsList)
        val dm = resources.displayMetrics
        fun dp(v: Int) = (v * dm.density).toInt()
        list.removeAllViews()
        val curS = req.optInt("season"); val curE = req.optInt("episode")
        var current: View? = null
        for (ep in all.filter { it.season == season }) {
            val isCur = ep.season == curS && ep.episode == curE
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8)); isFocusable = true; isClickable = true
                background = android.graphics.drawable.StateListDrawable().apply {
                    fun shape(c: Int, stroke: Int = 0) = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(c); if (stroke != 0) setStroke(dp(3), stroke) }
                    addState(intArrayOf(android.R.attr.state_focused), shape(if (isCur) 0xFF2A2F37.toInt() else 0xFF22262C.toInt(), 0xFFFFFFFF.toInt()))
                    addState(intArrayOf(android.R.attr.state_pressed), shape(0xFF2A2F37.toInt()))
                    addState(intArrayOf(), shape(if (isCur) 0xFF2A2F37.toInt() else 0x00000000))
                }
                setOnClickListener {
                    closeEpisodes()
                    if (!isCur) {
                        autoEpisodes = 0
                        // Elegido de la ficha completa (también uno anterior): la lista de «siguiente» pasa a ser la ficha
                        if (allEps.isNotEmpty()) episodes = allEps
                        playEpisode(ep)
                    }
                }
            }
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF22262C.toInt())
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(6).toFloat()) }
                }; clipToOutline = true
            }
            val thumb = thumbOf(ep)
            if (thumb.isNotEmpty()) com.bumptech.glide.Glide.with(this).load(thumb)
                .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL).override(thumbW(), thumbH()).into(img)
            row.addView(img, LinearLayout.LayoutParams(dp(128), dp(72)))
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
            texts.addView(TextView(this).apply {
                text = "${ep.episode}. " + ep.title.ifBlank { "Episodio ${ep.episode}" }
                setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val sub = if (isCur) "Viendo ahora" else ep.overview
            if (sub.isNotBlank()) texts.addView(TextView(this).apply {
                text = sub; setTextColor(0xFFC2C6D0.toInt()); textSize = 14f; maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0)
            })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            if (isCur) current = row
        }
        val sv = list.parent as? android.widget.ScrollView
        if (focusCurrent) (current ?: list.getChildAt(0))?.let { v -> v.requestFocus(); v.post { sv?.scrollTo(0, (v.top - dp(8)).coerceAtLeast(0)) } }
        else sv?.scrollTo(0, 0)
    }

    // ---------- Episodios en el celular como Netflix (15-12, pedido del usuario: «que sea como Netflix») ----------
    // Toda la pantalla oscura sobre el video: arriba «Temporada 1» con la flecha hacia abajo (toca para elegir otra) y la X; los capítulos en
    // tarjetas que se deslizan a los lados: imagen arriba (el que suena con su barra de avance y borde blanco), «1. Nombre»
    // y el resumen debajo. Tocar una tarjeta pone ese capítulo. 0 peticiones (mismas imágenes de la ficha)
    private fun openEpisodesPhone(all: List<Ep>) {
        ui.removeCallbacks(hideControls)
        skipIntro?.suspended = true
        val panelV = findViewById<FrameLayout>(R.id.epsPanel)
        findViewById<View>(R.id.epsSheet).visibility = View.GONE
        panelV.findViewWithTag<View>("epsPhone")?.let { panelV.removeView(it) }
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        epsSeason = req.optInt("season")
        // En la TV (con el control): todo más grande (se ve de lejos), las tarjetas se recorren con izquierda/derecha y
        // la enfocada lleva el anillo blanco de 4 dp; arriba va a «Temporada»; Atrás cierra (sin X)
        val tv = tvUi
        val box = LinearLayout(this).apply {
            tag = "epsPhone"; orientation = LinearLayout.VERTICAL; isClickable = true
            setBackgroundColor(0xF0000000.toInt())
            if (tv) setPadding(dp(56), dp(40), dp(56), dp(28)) else setPadding(dp(28), dp(18), dp(28), dp(16))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val seasons = all.map { it.season }.distinct()
        fun seasonName(x: Int) = if (x == 0) "Especiales" else "Temporada $x"
        val pick = TextView(this).apply {
            setTextColor(-1); textSize = if (tv) 22f else 17f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            if (tv) {
                // Enfocada: píldora blanca con letra negra (se ve de lejos)
                setPadding(dp(18), dp(8), dp(18), dp(8)); isFocusable = seasons.size > 1
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                setOnFocusChangeListener { v, has ->
                    v.background = if (has) android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(-1) } else null
                    (v as TextView).setTextColor(if (has) 0xFF000000.toInt() else -1)
                }
            } else setPadding(0, dp(6), dp(8), dp(6))
        }
        // 31-12 (el usuario con foto: «el selector de temporadas está muy lejos»): el texto mide lo suyo y la flecha queda
        // pegada a «Temporada 1» (antes ocupaba todo el ancho y la flecha caía al lado de la X)
        top.addView(pick, LinearLayout.LayoutParams(-2, -2))
        if (!tv) top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (!tv) top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_close); background = null; scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10)); contentDescription = "Cerrar"
            setOnClickListener { closeEpisodes() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        box.addView(top, LinearLayout.LayoutParams(-1, -2))
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }
        box.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(if (tv) 24 else 14) })
        fun fill(season: Int, toCurrent: Boolean) {
            epsSeason = season
            pick.text = seasonName(season); pick.chevronDown(seasons.size > 1)
            strip.removeAllViews()
            val curS = req.optInt("season"); val curE = req.optInt("episode")
            val cardW = if (tv) (resources.displayMetrics.widthPixels * 0.25f).toInt() else dp(208); val imgH = cardW * 9 / 16
            var current: View? = null
            for (ep in all.filter { it.season == season }) {
                val isCur = ep.season == curS && ep.episode == curE
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; isClickable = true
                    if (tv) { isFocusable = true; if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false }
                    else background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null,
                        android.graphics.drawable.ColorDrawable(-1))
                    setOnClickListener {
                        closeEpisodes()
                        if (!isCur) { autoEpisodes = 0; if (allEps.isNotEmpty()) episodes = allEps; playEpisode(ep) }
                    }
                }
                val frame = FrameLayout(this).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(6).toFloat(); setColor(0xFF22262C.toInt()); if (isCur) setStroke(dp(2), -1)
                    }
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(6).toFloat()) }
                    }; clipToOutline = true; setPadding(if (isCur) dp(2) else 0, if (isCur) dp(2) else 0, if (isCur) dp(2) else 0, if (isCur) dp(2) else 0)
                }
                val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                frame.addView(img, FrameLayout.LayoutParams(-1, -1))
                val thumb = thumbOf(ep)
                if (thumb.isNotEmpty()) com.bumptech.glide.Glide.with(this).load(thumb)
                    .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL).override(thumbW(), thumbH()).into(img)
                if (isCur) {
                    // Barra de avance del que suena (como Netflix)
                    val p = player
                    val f = if (p != null && p.duration > 0) (p.currentPosition.toFloat() / p.duration).coerceIn(0f, 1f) else 0f
                    val track = FrameLayout(this).apply { setBackgroundColor(0x66FFFFFF) }
                    track.addView(View(this).apply { setBackgroundColor(0xFF1E88E5.toInt()) }, FrameLayout.LayoutParams((cardW * f).toInt().coerceAtLeast(dp(4)), -1))
                    frame.addView(track, FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM))
                } else {
                    frame.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_play); background = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x99000000.toInt()); setStroke(dp(1), 0xCCFFFFFF.toInt())
                        }; setPadding(dp(8), dp(8), dp(8), dp(8))
                    }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
                }
                card.addView(frame, LinearLayout.LayoutParams(cardW, imgH))
                if (tv) {
                    // Anillo blanco de 4 dp por encima de la imagen al enfocar (el del que suena, más fino, sigue debajo)
                    val ring = View(this).apply {
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setStroke(dp(4), -1) }
                        visibility = View.INVISIBLE
                    }
                    frame.addView(ring, FrameLayout.LayoutParams(-1, -1))
                    card.setOnFocusChangeListener { _, has -> ring.visibility = if (has) View.VISIBLE else View.INVISIBLE }
                }
                card.addView(TextView(this).apply {
                    text = "${ep.episode}. " + ep.title.ifBlank { "Episodio ${ep.episode}" }
                    setTextColor(-1); textSize = if (tv) 19f else 14f; setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(if (tv) 12 else 8), 0, 0)
                }, LinearLayout.LayoutParams(cardW, -2))
                if (ep.overview.isNotBlank()) card.addView(TextView(this).apply {
                    text = ep.overview; setTextColor(0xFFC2C6D0.toInt()); textSize = if (tv) 16f else 13f; maxLines = 4
                    setLineSpacing(0f, 1.1f); ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0)
                }, LinearLayout.LayoutParams(cardW, -2))
                strip.addView(card, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(if (tv) 24 else 14) })
                if (isCur) current = card
            }
            scroll.post { scroll.scrollTo(if (toCurrent) ((current?.left ?: 0) - dp(28)).coerceAtLeast(0) else 0, 0) }
            // TV: el foco en el que suena (o el primero de la temporada elegida)
            if (tv) (current ?: strip.getChildAt(0))?.let { c -> scroll.post { c.requestFocus() } }
        }
        if (seasons.size > 1) pick.setOnClickListener {
            // 15-12: en el celular, como Netflix (lista centrada y una X abajo); en la TV, el cuadro de siempre
            if (!tv) { dev.tvchile.app.phone.SeasonPicker.show(this, seasons.map { seasonName(it) }, seasons.indexOf(epsSeason)) { i -> fill(seasons[i], false) }; return@setOnClickListener }
            NvDialog.build(this, "Temporada").options(seasons.map { seasonName(it) }, seasons.indexOf(epsSeason)) { i ->
                if (seasons[i] != epsSeason) fill(seasons[i], false)
            }.button("Cerrar") {}.show()
        }
        fill(epsSeason, true)
        panelV.addView(box, FrameLayout.LayoutParams(-1, -1))
        setControls(false)
        panelV.visibility = View.VISIBLE
    }

    // ---------- Velocidad (1.9.513): SpeedPanel encima del video, celular y TV ----------
    private fun openSpeed(label: () -> Unit) {
        val root = findViewById<android.view.ViewGroup>(R.id.root)
        if (SpeedPanel.of(root) != null) return
        ui.removeCallbacks(hideControls)
        skipIntro?.suspended = true
        setControls(false)
        val v = SpeedPanel(this, tvUi, root.width, root.height, speed, onSpeed = { s -> speed = s; applySpeed(); label() }, onClose = { closeSpeed() })
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        v.elevation = 40f * resources.displayMetrics.density // sobre la tarjeta del siguiente capítulo y los avisos
        v.alpha = 0f; v.animate().alpha(1f).setDuration(150).start()
    }
    private fun closeSpeed(controls: Boolean = true) {
        val root = findViewById<android.view.ViewGroup>(R.id.root)
        root.removeView(SpeedPanel.of(root) ?: return)
        skipIntro?.suspended = false
        if (controls) setControls(true)
        if (player?.playWhenReady == false) armPauseScreen()
    }
    // Con el modo túnel el equipo ignora la velocidad (el sonido va directo al chip): con otra que no sea 1x se apaga
    private fun applySpeed() {
        val p = player ?: return
        if (speed != 1f && dev.tvchile.app.tv.Tunnel.active(p)) dev.tvchile.app.tv.Tunnel.setFor(p, false)
        p.setPlaybackSpeed(speed)
    }

    private fun closeEpisodes(controls: Boolean = true) {
        findViewById<View>(R.id.epsPanel).visibility = View.GONE
        skipIntro?.suspended = false
        if (controls) setControls(true)
    }

    // ---------- Bloquear la pantalla (celular, 06-12, como Netflix) ----------
    // Bloqueada, los toques y Atrás no hacen nada: solo muestran el candado unos segundos. Tocar el candado pide un 2.º
    // toque para desbloquear (así no se desbloquea sin querer). El video sigue como siempre
    private var locked = false
    private val hideLock = Runnable { if (locked) fadeLock() }
    private fun lockScreen() {
        locked = true
        controls.animate().cancel(); controls.visibility = View.GONE
        skipIntro?.controlsShown(false)
        showLockOverlay()
    }
    private fun showLockOverlay() {
        val o = findViewById<View>(R.id.lockOverlay)
        findViewById<View>(R.id.lockIcon).isSelected = false
        findViewById<ImageView>(R.id.lockIcon).setImageResource(R.drawable.ic_lock)
        findViewById<ImageView>(R.id.lockIcon).imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
        findViewById<TextView>(R.id.lockTitle).text = "Pantalla bloqueada"
        findViewById<TextView>(R.id.lockHint).text = "Toca el candado para desbloquear"
        o.animate().cancel(); o.alpha = 1f; o.visibility = View.VISIBLE
        ui.removeCallbacks(hideLock); ui.postDelayed(hideLock, LOCK_SHOW_MS)
    }
    private fun lockIconTapped() {
        val icon = findViewById<ImageView>(R.id.lockIcon)
        if (!icon.isSelected) {
            icon.isSelected = true
            icon.setImageResource(R.drawable.ic_lock_open)
            icon.imageTintList = android.content.res.ColorStateList.valueOf(0xFF000000.toInt())
            findViewById<TextView>(R.id.lockTitle).text = "¿Desbloquear la pantalla?"
            findViewById<TextView>(R.id.lockHint).text = "Toca otra vez para desbloquear"
            ui.removeCallbacks(hideLock); ui.postDelayed(hideLock, LOCK_SHOW_MS)
        } else unlockScreen(true)
    }
    private fun unlockScreen(showControls: Boolean) {
        locked = false
        ui.removeCallbacks(hideLock)
        findViewById<View>(R.id.lockOverlay).visibility = View.GONE
        if (showControls) setControls(true)
    }
    private fun fadeLock() {
        val o = findViewById<View>(R.id.lockOverlay)
        o.animate().alpha(0f).setDuration(200).withEndAction { o.visibility = View.GONE; o.alpha = 1f }.start()
    }

    // ---------- Series: el episodio siguiente ----------

    private fun nextEp(): Ep? {
        if (!req.has("season")) return null
        val i = episodes.indexOfFirst { it.season == req.optInt("season") && it.episode == req.optInt("episode") }
        return if (i >= 0) episodes.getOrNull(i + 1) else null
    }

    // ---------- Pantalla de pausa estilo Netflix (1.9.211) ----------
    // Pausado 5 s sin tocar nada (películas y series, no En vivo): PauseScreen. Cualquier tecla o toque la quita y
    // vuelve a contar; play/pausa u OK además siguen el video.
    private val showPauseScreen = Runnable {
        val p = player ?: return@Runnable
        if (req.optBoolean("live") || failed || !loaded || p.playWhenReady || p.playbackState != Player.STATE_READY ||
            panel.visibility == View.VISIBLE || isFinishing) return@Runnable
        val root = findViewById<android.view.ViewGroup>(R.id.root)
        if (root.findViewWithTag<View>("pauseScreen") != null || SpeedPanel.of(root) != null) return@Runnable
        lifecycleScope.launch {
            val logo = withContext(Dispatchers.IO) { req.optString("logo").takeIf { it.isNotEmpty() }?.let { cachedBitmap(it, 800) }?.let(::toneLogo) }
            val pp = player ?: return@launch
            if (pp.playWhenReady || failed || isFinishing || root.findViewWithTag<View>("pauseScreen") != null || SpeedPanel.of(root) != null) return@launch
            val t = req.optString("title")
            val name = req.optString("show").ifEmpty { req.optString("name") }.ifEmpty { t.substringBefore(" · ") }
            val season = req.optInt("season", 0)
            val epNow = if (season > 0) episodes.firstOrNull { it.season == season && it.episode == req.optInt("episode") } else null
            val overview = epNow?.overview?.takeIf { it.isNotBlank() } ?: req.optString("overview").takeIf { season == 0 || epNow == null }
            val epLine = if (season > 0) t.substringAfter(" · ", "").ifEmpty { null } else null
            val dur = pp.duration
            val pos = pp.currentPosition
            // 21-12 (diseño «A» elegido por el usuario): año  [edad]  duración  [IMDb] nota, y aparte la barra de
            // avance con «Quedan 1 h 36 min» (antes «Quedan 96 min» en la misma línea)
            val minutes = if (dur > 0) (dur / 60_000).toInt() else req.optInt("runtime")
            val r = if (season > 0) epNow?.rating ?: 0.0 else req.optDouble("rating", 0.0)
            val badges = PauseScreen.badges(req.optInt("year"), req.optString("age").takeIf { it.isNotBlank() && it != "null" }, minutes, r)
            val leftMin = if (dur > 0) ((dur - pos).coerceAtLeast(0) / 60_000).toInt() else -1
            val left = leftMin.takeIf { it >= 1 }?.let { "Quedan " + dev.tvchile.app.tv.CatalogUi.runtime(it) }
            val progress = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else -1f
            setControls(false)
            controls.visibility = View.GONE
            PauseScreen.show(this@PlayerActivity, root, PauseScreen.Info(logo, name, epLine, badges, overview, progress, left))
        }
    }

    private fun armPauseScreen() {
        ui.removeCallbacks(showPauseScreen)
        val p = player ?: return
        if (!p.playWhenReady && !req.optBoolean("live") && !inPip) ui.postDelayed(showPauseScreen, 5_000) // en la ventanita, solo el video
    }

    /** Quita la pantalla de pausa (si estaba); true si la quitó. */
    private fun hidePauseScreen(): Boolean {
        ui.removeCallbacks(showPauseScreen)
        val root = findViewById<android.view.ViewGroup>(R.id.root)
        val v = root.findViewWithTag<View>("pauseScreen") ?: return false
        v.tag = null
        v.animate().alpha(0f).setDuration(200).withLayer().withEndAction { root.removeView(v) }.start()
        return true
    }

    private fun episodeLabel(ep: Ep): String {
        val show = req.optString("show").ifEmpty { req.optString("title").substringBefore(" · ") }
        return "$show · T${ep.season}:E${ep.episode}" + if (ep.title.isNotBlank()) " ${ep.title}" else ""
    }

    private fun updateNextButton() {
        nextButton.visibility = if (nextEp() != null) View.VISIBLE else View.GONE
        findViewById<View>(R.id.epsButton).visibility = if (req.has("season") && panelEps().size > 1) View.VISIBLE else View.GONE
    }

    private fun showNext(text: String) {
        val ep = nextEp()
        if (!nextCard.shown && ep != null) {
            val sameSeason = ep.season == req.optInt("season")
            val num = if (sameSeason) "E${ep.episode}" else "T${ep.season}:E${ep.episode}"
            nextCard.resetLabel()
            nextCard.show(ep.thumb.ifEmpty { null } ?: req.optString("showBackdrop").ifEmpty { null }, if (ep.title.isNotBlank()) "$num · ${ep.title}" else "Episodio ${ep.episode}" + if (sameSeason) "" else " · Temporada ${ep.season}", fallback = req.optString("showBackdrop").ifEmpty { null })
        }
        nextCard.setPlayText(text)
        if (controls.visibility != View.VISIBLE || !controls.hasFocus()) nextCard.focusPlay()
    }

    private fun dismissNext() {
        ui.removeCallbacks(countdownTick)
        countdown = 0
        nextDismissed = true
        nextCard.hide()
    }

    // Terminó el episodio: "Siguiente episodio en 5…" y empieza solo (OK, ya; atrás, sale)
    private fun startCountdown() {
        ui.removeCallbacks(countdownTick)
        countdown = NEXT_COUNTDOWN
        showNext("Siguiente episodio en $countdown")
        ui.post(countdownTick)
    }

    // ---------- «Omitir intro» (02-12) ----------
    // Un control por capítulo de serie (con id de IMDb; no En vivo ni películas). Si cambia el capítulo, el anterior
    // manda lo aprendido y se quita su botón
    private fun ensureSkip() {
        // 30-12: también películas («Omitir créditos» con escena después de los créditos; intro si una base la conoce)
        val movieId = SkipIntro.movieId(req.optString("path"))
        val id = SkipIntro.seriesId(req.optString("path")) ?: movieId
        val movie = id != null && id == movieId
        val s = if (movie) 0 else req.optInt("season", -1); val e = if (movie) 0 else req.optInt("episode", -1)
        val cur = skipIntro
        if (cur != null && cur.id == id && cur.season == s && cur.episode == e) return
        cur?.finish(player?.currentPosition ?: 0L); cur?.detach()
        skipIntro = if (id == null || req.optBoolean("live") || (!movie && (s < 0 || e < 1))) null
            else SkipIntro(this, findViewById(R.id.root), skipTap, req.optString("api").ifEmpty { dev.tvchile.app.tv.Api.base() },
                req.optString("key").ifEmpty { dev.tvchile.app.tv.Api.key() }, id, s, e, movie) { t -> skipTo(t) }
    }

    // Saltar la intro: al segundo exacto (con la tolerancia de fastSeek podía quedar antes y oírse el final de la intro)
    private fun skipTo(t: Long) {
        val p = player ?: return
        skipIntro?.onSeek()
        HostGate.ease = HostGate.FREE
        readAhead?.onSeek(t)
        p.setSeekParameters(SeekParameters.EXACT)
        p.seekTo(t)
        updateProgress()
    }

    // Mismo reproductor, otro episodio: se pide su enlace a la API como al abrir (desde el principio)
    private fun playEpisode(ep: Ep) {
        skipIntro?.finish(player?.currentPosition ?: 0L)
        seekReport() // 15-12: los saltos del capítulo que termina
        ui.removeCallbacks(countdownTick)
        countdown = 0
        nextDismissed = false
        nextCard.hide()
        req.put("season", ep.season).put("episode", ep.episode).put("title", episodeLabel(ep))
        showTitle()
        updateNextButton()
        player?.release()
        player = null
        video.player = null
        link = null
        attempt = 0
        alternatives = 0
        sessionItem = null // otro episodio: memoria de fuentes y carrera de nuevo
        timingReset()
        alt = null; altBack = null; langWhy = null; altOn = false; altAsked = null; hidePill()
        knownSources.clear(); forcedSource = null; mixOriginal = false; autoEn = null
        prepTried = false; fromPrep = false; nextPrepped = false
        tried.clear(); runs.clear(); total = 0
        position = 0
        reconnects = 0
        refetched = false
        nuveDeniedN = 0; nuveRenewed = false
        netFails = 0
        failed = false
        extractFailed = false
        unsure = false
        nmBusy = false
        nmError = null
        apiRetries = 0
        serverSwitches = 0
        stalls.clear()
        resumed = false
        pendingSeek = null
        tapTarget = null; ui.removeCallbacks(tapSeek)
        controls.visibility = View.GONE
        // 1.9.226: al pasar al siguiente, la carga muestra la imagen de ese capítulo (si la tiene)
        if (ep.thumb.isNotEmpty()) {
            req.put("backdrop", ep.thumb)
            loaded = false
            artBg.animate().cancel(); artBg.alpha = ART_ALPHA
            showArt()
        }
        showStatus(episodeLabel(ep).substringAfter(" · "))
        load()
    }

    // ---------- Panel "Audio y subtítulos": todas las pistas del video ----------

    private fun openPanel() {
        ui.removeCallbacks(hideControls)
        buildPanel()
        panel.visibility = View.VISIBLE
        lookOutside()
        if (!req.optBoolean("live") && !calmDevice) pairAhead()
        (firstSelected(audioList) ?: firstSelected(subsList) ?: findViewById(R.id.panelClose)).requestFocus()
    }

    private fun closePanel() {
        panel.visibility = View.GONE
        tracksButton.requestFocus()
        setControls(true)
    }

    private fun firstSelected(list: LinearLayout): View? =
        (0 until list.childCount).map { list.getChildAt(it) }.firstOrNull { it.isSelected }

    private fun buildPanel() {
        val p = player
        val focus = listOf(audioList, subsList).firstOrNull { it.focusedChild != null }?.let { it to it.indexOfChild(it.focusedChild) }
        audioList.removeAllViews()
        subsList.removeAllViews()
        val groups = p?.currentTracks?.groups.orEmpty()
        val audio = groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val text = groups.filter(TrackNames::isText)
        val params = p?.trackSelectionParameters

        val audioNames = Uniq()
        var n = 0
        // 1.9.194 (pedido del usuario: «eso de Audio 1, no; todo tiene que tener idioma»): una pista sin idioma ni nombre
        // se llama por lo que es. Todas las fuentes de películas y series entregan solo títulos con audio latino, así que
        // la 1.ª sin nombre es el latino y la siguiente, el idioma original; en los canales en vivo, español
        var unnamed = 0
        val original = dev.tvchile.app.tv.OriginalAudio.label(showKey()) // títulos sin doblaje (Mr. Bean)
        fun guess(): String = when {
            req.optBoolean("live") -> if (unnamed++ == 0) "Español" else "Otro idioma"
            original != null -> original
            link?.spoken == "en" -> "Inglés"
            // 02-12: anime en japonés con subtítulos en español (AnimeAV1, la API la llama «AnimeAV1 (japonés)»)
            source?.contains("japonés", ignoreCase = true) == true -> "Japonés (idioma original)"
            unnamed++ == 0 -> "Español (Latinoamérica)"
            else -> "Idioma original"
        }
        // 31-12 (el usuario con Hora de aventura: «al cambiar a Inglés apareció una pista Hindi»): de la copia que se abre para
        // el inglés solo se muestra el inglés; sus otros idiomas no son de la fuente del título
        for (g in audio) for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            if ((altOn && !g.isTrackSelected(i) || link?.mix != null && !isLatinMix(g)) && trackName(f)?.let { !it.startsWith("Inglés") && !it.startsWith("Español") } == true) continue
            val ok = g.isTrackSupported(i)
            n++
            // En un título sin doblaje, aunque la fuente marque la pista como español, es el idioma original
            val name = audioNames.of(if (original != null && audio.sumOf { it.length } == 1) original else trackName(f) ?: if (link?.mix != null) (if (isLatinMix(g)) "Español (Latinoamérica)" else if (link?.mix?.reversed == true) "Inglés" else originalName()) else guess())
            addRow(audioList, name, if (ok) channelBadge(f) else "No compatible", g.isTrackSelected(i), ok) {
                userAudio = f; mixOriginal = link?.mix != null && !isLatinMix(g)
                if (link?.mix != null && f.language == null) saveTrackPrefs("audioAlt" to if (mixOriginal) "1" else "0", "audioLang" to if (mixOriginal) "en" else "es-419", "audioName" to if (mixOriginal) "Inglés" else "Español (Latinoamérica)") else saveAudio(f)
                select(g, i)
            }
        }
        if (n == 0) addRow(audioList, "Sin pistas de audio", null, false, false) {}
        // 28-12: el inglés (o la vuelta al latino) que no viene en este video, sin decir de dónde sale
        if (alt?.item == itemKey() && n > 0) {
            if (altOn && audio.none { g -> (0 until g.length).any { spanishScore(g.getTrackFormat(it)) > 0 } }) addRow(audioList, "Español (Latinoamérica)", null, false, true) { switchAudioLang(false) }
            else if (!altOn && !hasEnglish(audio)) addRow(audioList, "Inglés", null, false, true) { Toast.makeText(this, "Cambiando a inglés…", Toast.LENGTH_SHORT).show(); switchAudioLang(true) }
        }

        // Los forzados (solo carteles y frases en otro idioma: casi vacíos) no se listan; el reproductor los pone
        // solo cuando corresponden al idioma del audio, como Netflix
        val subsOff = params?.disabledTrackTypes?.contains(C.TRACK_TYPE_TEXT) == true ||
            text.none { g -> (0 until g.length).any { g.isTrackSelected(it) && !isForced(g.getTrackFormat(it)) } }
        addRow(subsList, "Desactivados", null, subsOff && !ext.on, true) { subsOff() }
        for ((l, name) in extLangs(text)) addRow(subsList, name, null, ext.lang == l, true) { extOn(l); closePanel() }
        // 28-12: con ~35 subtítulos (NetMirror), primero español (latino, España), después inglés y el resto por orden alfabético
        val rows = text.flatMap { g -> (0 until g.length).map { g to it } }
            .filterNot { (g, i) -> isForced(g.getTrackFormat(i)) }
            .map { (g, i) -> Triple(g, i, trackName(g.getTrackFormat(i), text)) }
            .sortedWith(compareBy({ (_, _, name) -> TrackNames.order(name) }, { (_, _, name) -> TrackNames.sortKey(name) }))
        val subNames = Uniq()
        n = 0
        for ((g, i, title) in rows) {
            n++
            val ok = g.isTrackSupported(i)
            val name = subNames.of(title ?: "Subtítulos $n")
            addRow(subsList, name, if (ok) null else "No compatible", !subsOff && !ext.on && g.isTrackSelected(i), ok) { subsOn(g, i) }
        }
        focus?.let { (l, i) -> l.getChildAt(i.coerceIn(0, l.childCount - 1))?.requestFocus() }
    }

    // ---------- Subtítulos de afuera e inglés de otra fuente (28-12) ----------
    // Pedidos del usuario: subtítulos en español e inglés para los videos que no los traen, calzados solos («la idea es que lo
    // calce automáticamente siempre»), y audio en inglés para los que no lo tienen. En pantalla van solo los idiomas:
    // nunca se dice de dónde salen («Otra fuente suena poco profesional»). Los subtítulos: NetSubs, SubSync, VoiceScout, ExtSubs.
    private lateinit var ext: ExtSubs
    private var extLink: Link? = null
    private var extAuto: String? = null // se activan solos porque quedaron activados la última vez
    private var extSilent = false
    private var extAskedAt = 0L
    @Volatile private var extCalm = true // al video que se ve le sobra lo guardado: el que escucha aparte puede bajar
    @Volatile private var extSome = true // le sobra algo: alcanza para bajar solo el sonido, que pesa poquito
    @Volatile private var extFair = true
    private fun extKey() = NetSubs.key(req.optString("path"), req.optInt("season", -1), req.optInt("episode", -1))
    private fun hasSub(text: List<Tracks.Group>, l: String) = text.any { g -> (0 until g.length).any { i -> val f = g.getTrackFormat(i); !isForced(f) && g.isTrackSupported(i) && trackName(f, text)?.startsWith(if (l == "es") "Español" else "Inglés") == true } }
    private fun extLangs(text: List<Tracks.Group>): List<Pair<String, String>> {
        val have = extKey()?.let { NetSubs.known(it) } ?: return emptyList()
        val tr = have["es"].isNullOrEmpty() && !have["en"].isNullOrEmpty() && spanishOk() // sin español, el inglés traducido
        return listOf("es" to "Español", "en" to "Inglés").filter { (l, _) -> (!have[l].isNullOrEmpty() || l == "es" && tr) && !hasSub(text, l) && extId(l) !in extNo }
    }
    // 29-12 (el usuario con «Timón y Pumba»: «si no está disponible, no debería siquiera aparecer»): lo que ya se intentó y no
    // sirvió en esta copia del video no se ofrece más, y el español traducido, solo si la API dice que lo puede entregar hoy
    private val extNo = HashSet<String>()
    private fun extId(l: String) = "${extKey()}|${sourceId ?: link?.url}|$l"
    @Volatile private var trItem: String? = null
    @Volatile private var trOk = false
    private fun spanishOk(): Boolean {
        val k = extKey() ?: return false; val sec = (player?.duration ?: 0L) / 1000.0
        if (trItem == k) return trOk
        if (sec <= 0) return false
        trItem = k; trOk = false
        lifecycleScope.launch {
            val on = withContext(Dispatchers.IO) { runCatching {
                fun ask(t: List<String>?) = subsApi("subtr", "", JSONObject().put("check", true).apply { if (t != null) put("texts", JSONArray(t)) }, 6_000)?.optBoolean("on") == true
                ask(null) || ext.english(k, sec).let { it.isNotEmpty() && ask(it) }
            }.getOrDefault(false) }
            if (extKey() == k && on) { trOk = true; if (panel.visibility == View.VISIBLE) buildPanel() }
        }
        return false
    }
    // Los calces ya hechos por otro equipo con esta misma copia (1 pedido; con cuerpo, guarda uno). Bloquea
    private fun subfit(k: String?, body: JSONObject?): JSONObject? = subsApi("subfit", "v=3" + (k?.let { "&k=" + URLEncoder.encode(it, "UTF-8") } ?: ""), body, 4_000)?.optJSONObject("fits")
    private fun subsApi(path: String, q: String, body: JSONObject?, wait: Int): JSONObject? {
        val base = req.optString("api").trimEnd('/').ifEmpty { return null }; val key = req.optString("key")
        val all = listOfNotNull(q.takeIf { it.isNotEmpty() }, key.takeIf { it.isNotEmpty() }?.let { "key=" + URLEncoder.encode(it, "UTF-8") }).joinToString("&")
        val c = URL("$base/v1/$path?$all").openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = wait
        return try {
            if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toString().toByteArray()) } }
            if (c.responseCode == 200) JSONObject(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)) else null
        } finally { c.disconnect() }
    }

    private fun extOn(l: String, silent: Boolean = false) {
        if (!silent) saveTrackPrefs("subs" to "on", "subsLang" to l, "subsName" to if (l == "es") "Español" else "Inglés")
        extSilent = silent; extAskedAt = SystemClock.elapsedRealtime()
        player?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
        ext.choose(l)
    }

    private fun extCopy(l: Link) = (sourceId ?: runCatching { URL(l.url).host }.getOrNull().orEmpty()) + (l.mix?.takeIf { !it.reversed }?.let { "+" + it.name } ?: "")
    private fun extTick(p: ExoPlayer, duration: Long) {
        extCalm = p.bufferedPosition - p.currentPosition > 8_000 || p.bufferedPosition >= duration - 2_000
        extSome = extCalm || p.bufferedPosition - p.currentPosition > 3_000
        extFair = extCalm || p.bufferedPosition - p.currentPosition > 5_000
        val l = link ?: return
        if (extLink !== l) {
            extLink = l
            // Con la imagen de otra copia la hora es la de esa copia: su calce va aparte
            ext.onVideo(extKey(), extCopy(l), duration) { skip, w, e -> scoutFor(l, p, duration, skip, w, e) }
        }
        extAuto?.let { extAuto = null; extOn(it, silent = true) }
        if (p.isPlaying) ext.tick()
        // Con el video andando y harto guardado, los idiomas de afuera se buscan solos: al abrir el panel ya están (solo listas, nada de video)
        if (extCalm && p.isPlaying && panelReady != itemKey() && kotlin.math.abs(p.currentPosition - position) > (if (calmDevice) 25_000 else 8_000)) { panelReady = itemKey(); lookOutside(warm = false) }
    }

    // ---------- Video de una copia y sonido de otra ----------
    // Al elegir Inglés, si las dos copias calzan (MixPrep.pair) queda el video que se ve mejor con el sonido elegido. La búsqueda
    // automática de una copia con mejor imagen se quitó el 30-12 (pedido del usuario)
    private var mixPrefetcher: HlsPrefetcher? = null

    // Las pistas de la mezcla: «0:…» son las de la copia que pone la imagen y «1:…», las de la que pone el otro idioma. Elegir otra
    // es cambiar de pista en el mismo video, no abrirlo de nuevo
    private var mixOriginal = false // se eligió el idioma original
    private fun isLatinMix(g: Tracks.Group, m: Mix? = link?.mix) = g.mediaTrackGroup.id.startsWith("1:") != (m?.reversed == true)
    private fun mixPick(tracks: Tracks, m: Mix, english: Boolean): Pair<Tracks.Group, Int>? {
        val hint = SpaPick.known(m.latino.url) ?: m.latino.latino
        return tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && isLatinMix(it, m) != english }.flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g to it } }
            .maxByOrNull { (g, i) -> val f = g.getTrackFormat(i); if (english) (if (trackName(f)?.startsWith("Inglés") == true) 100 else 0) else if (hint != null && f.label?.endsWith(hint) == true) 500 else spanishScore(f) }
    }
    private fun mixFirst(p: ExoPlayer, m: Mix) = p.addListener(object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            val (g, i) = mixPick(tracks, m, m.english) ?: return
            p.removeListener(this)
            if (!g.isTrackSelected(i)) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
        }
    })
    private fun originalName(): String = req.optString("lang").let { if (it.isEmpty() || it.startsWith("Ingl")) "Inglés" else "$it (idioma original)" }

    /** El video y el sonido de [en] y el sonido de la copia latina corrido lo que se calculó. */
    private fun mixSource(en: androidx.media3.exoplayer.source.MediaSource, m: Mix): androidx.media3.exoplayer.source.MediaSource {
        val lat = m.latino; val pf = HlsPrefetcher().also { mixPrefetcher = it }
        val http = OkDataSource.Factory().setUserAgent(lat.ua).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8000).setReadTimeoutMs(20000).setDefaultRequestProperties(lat.headers).setGate(0)
        HlsVodFix.init(this)
        val up = VideoStart.wrap(this, DataSource.Factory { ParallelHttpDataSource(lat.ua, lat.headers, downloads, pf, http.createDataSource()) })
            // Del latino solo se usa el sonido: si trae varias calidades, la liviana
            .let { MasterTrim.wrap(it, lat.url, SpaPick.known(lat.url) ?: lat.latino ?: latinoHint, 480) }.let { u -> PlaylistTap.wrap(u) { a, t -> if (!t.contains("#EXT-X-STREAM-INF")) pf.onPlaylist(a, t) } }.let { HlsVodFix.wrap(it) }
        val src = DefaultMediaSourceFactory(this).setDataSourceFactory(up).createMediaSource(MediaItem.Builder().setUri(lat.url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
        return androidx.media3.exoplayer.source.MergingMediaSource(false, false,
            androidx.media3.exoplayer.source.FilteringMediaSource(en, if (m.reversed) setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT) else setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)),
            androidx.media3.exoplayer.source.ShiftedMediaSource(androidx.media3.exoplayer.source.FilteringMediaSource(src, C.TRACK_TYPE_AUDIO), m.offMs * 1000))
    }

    // ---------- El relevo (29-12, el usuario: «es horrible que al mejorar la calidad te corte la película con una carga») ----------
    // Antes se cerraba la película y se abría la otra copia: varios segundos de carga. Ahora la copia mejor se arma de FONDO, en pausa
    // y unos segundos más adelante (el comienzo de un trozo), mientras la película sigue; recién cuando ya tiene harto guardado y la
    // película llega a ese punto, una pasa la pantalla y el sonido a la otra. Si no alcanza a estar lista se corre el punto; si falla,
    // se bota y la película sigue como si nada. Los subtítulos de afuera siguen puestos, en la hora de la copia nueva.
    private class Side(val l: Link, val from: Link, val item: String?, val old: ExoPlayer, val p: ExoPlayer, val hooks: List<Player.Listener>, val watchers: List<androidx.media3.exoplayer.analytics.AnalyticsListener>,
        val gear: Gear, val tap: VoiceTap?, val held: HeldVideoRenderer?, var at: Long, var warm: Boolean, val lang: Alt?, val english: Boolean, val altWas: Boolean, val quick: Boolean, val off: Long) { val lead = if (quick) 1_500L else SIDE_LEAD_MS; val enough = if (quick) 1_500L else SIDE_FULL_MS; val t0 = SystemClock.elapsedRealtime(); var snapped = false; var moves = 0; var guard: Player.Listener? = null }
    private class Gear(val pf: HlsPrefetcher, val mixPf: HlsPrefetcher?, val ra: ReadAhead?, val ctl: RebufferLoadControl?, val bw: DefaultBandwidthMeter?, val abr: FastAbr.State, val est: Long, val url: String?)
    private var side: Side? = null
    private var swapLate: Long? = null
    private var sideLateMs = 150L // un poco tarde se nota menos que esperar otro punto
    private var sideTap: VoiceTap? = null
    @Volatile private var sideMaster: Pair<String, String>? = null
    private var sideHold: HeldVideoRenderer? = null
    private var sideBuilt: Triple<ExoPlayer, List<Player.Listener>, List<androidx.media3.exoplayer.analytics.AnalyticsListener>>? = null
    private fun gear() = Gear(prefetcher, mixPrefetcher, readAhead, loadCtl, bwMeter, abrState, startEstimate, speedUrl)
    private fun wear(g: Gear) { prefetcher = g.pf; mixPrefetcher = g.mixPf; readAhead = g.ra; loadCtl = g.ctl; bwMeter = g.bw; abrState = g.abr; startEstimate = g.est; speedUrl = g.url }

    private fun mixAside(m: Link, lang: Alt? = null, english: Boolean = false, quick: Boolean = lang != null, shift: Long = m.mix?.shift ?: 0L) {
        val old = player ?: return; val from = link ?: return
        sideDrop(null)
        val at = (old.currentPosition + shift + if (quick) 1_500L else SIDE_LEAD_MS).coerceAtLeast(0)
        val mine = gear(); mixPrefetcher = null; readAhead = null; sideTap = null; sideHold = null; sideBuilt = null
        val got = runCatching { play(m, at) }; val theirs = gear(); wear(mine)
        val b = sideBuilt; sideBuilt = null
        if (got.isFailure || b == null) { theirs.pf.takeIf { it !== mine.pf }?.shutdown(); theirs.mixPf?.shutdown(); theirs.ra?.stop(); b?.first?.release(); return }
        val s = Side(m, from, itemKey(), old, b.first, b.second, b.third, theirs, sideTap, sideHold, at,
            // Con equipo de sobra el decodificador se abre un poco antes (el cambio no se nota); en los débiles o con túnel, al cambiar
            warm = !dev.tvchile.app.tv.LiveLight.weakDevice(this) && !dev.tvchile.app.tv.Tunnel.active(b.first), lang, english, altOn, quick, shift)
        s.guard = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (side !== s) return
                // No se pudo abrir un segundo decodificador: se abre recién al cambiar
                if (s.warm && s.held?.hold == false && error.errorCode in 4000..4999) { s.warm = false; s.held.hold = true; ui.post { if (side === s) { s.p.prepare(); s.p.seekTo(s.at) } }; return }
                ui.post { if (side === s) sideDrop("${error.errorCodeName} ${error.cause?.message?.take(80) ?: ""}") }
            }
        }.also { s.p.addListener(it) }
        side = s
        ui.postDelayed(sideTick, 250)
    }

    private fun sideDrop(why: String?) {
        val s = side ?: return
        side = null; ui.removeCallbacks(sideTick)
        if (s.quick && player === s.old) s.old.volume = 1f // no se pudo: vuelve a sonar el de antes
        s.p.release(); s.gear.pf.shutdown(); s.gear.mixPf?.shutdown(); s.gear.ra?.stop(); s.tap?.release()
        if (why != null) { TimingReport.add(this, "mezcla", JSONObject().put("ok", false).put("relevo", true).put("audio", s.quick).put("de", s.l.mix?.name).put("porque", why.take(160)).put("ms", TimingReport.since(s.t0)).put("corridas", s.moves)); if (altOn && !s.quick) langWhy = "no se pudo poner la imagen latina ($why)" else if (s.quick && player === s.old && !isFinishing) switchAudioLang(s.english, hard = true) }
    }

    // El punto del cambio: el comienzo de un trozo (empieza con imagen completa: no hay nada que decodificar a escondidas)
    private fun sideAim(s: Side, cur: Long) {
        val want = cur + s.lead
        // Cambio de idioma: justo ahí (esperar el próximo trozo eran hasta 10 s más con el sonido viejo)
        s.at = if (s.quick) want else runCatching { SeekSnap.hlsStarts(s.p) }.getOrNull()?.firstOrNull { it >= want } ?: want
        s.moves++; s.held?.hold = true
        s.p.seekTo(s.at)
    }

    private val sideTick: Runnable = object : Runnable {
        override fun run() {
            val s = side ?: return
            if (isFinishing || failed || player !== s.old || link !== s.from || itemKey() != s.item || altOn != s.altWas) { sideDrop(null); return }
            val cur = s.old.currentPosition + s.off
            val left = ((s.at - cur) / speed).toLong()
            val full = s.p.duration.let { d -> s.p.playbackState == Player.STATE_READY && s.p.bufferedPosition - s.at >= if (d > 0) minOf(s.enough, d - s.at - 1_000) else s.enough }
            var wait = 250L
            when {
                SystemClock.elapsedRealtime() - s.t0 > (if (s.quick) 20_000L else SIDE_MAX_MS) && s.old.isPlaying && !full -> { sideDrop("no alcanzó a cargar"); return }
                s.p.duration in 1..(cur + s.lead * 2) -> { sideDrop("ya termina"); return }
                !s.snapped && s.p.currentManifest != null -> { s.snapped = true; s.moves--; sideAim(s, cur) }
                left > s.lead + 30_000 || left < -sideLateMs -> sideAim(s, cur) // se adelantó o atrasó
                !full || !s.old.isPlaying -> if (left < 400 && s.old.isPlaying) sideAim(s, cur) else if (left < 1_500) wait = 60
                // Los subtítulos de afuera que todavía se están calzando terminan primero (como mucho 1 min)
                left < 600 && !s.quick && ext.pending && SystemClock.elapsedRealtime() - s.t0 < 60_000 -> sideAim(s, cur)
                left <= 25 -> { mixSwap(s, left); return }
                else -> {
                    if (s.warm && s.held?.hold == true && left < 4_000) { s.held.hold = false; s.p.seekTo(s.at) }
                    wait = if (left < 500) (left - 20).coerceIn(8, 100) else 250
                }
            }
            ui.postDelayed(this, wait)
        }
    }

    private fun mixSwap(s: Side, late: Long) {
        side = null; ui.removeCallbacks(sideTick)
        swapLate = -late
        val old = s.old; val p = s.p; val cold = s.held?.hold == true
        s.guard?.let { p.removeListener(it) }
        noteHostSpeed()
        prefetcher.shutdown(); mixPrefetcher?.shutdown(); readAhead?.stop()
        wear(s.gear)
        s.tap?.let { voiceTap = it }
        sideMaster?.takeIf { it.first == s.l.url }?.let { keptMaster = it }
        playedUrl = s.l.url; playedItem = itemKey()
        link = s.l; position = s.at; userAudio = null; audioPicked = false; tLinks++
        s.lang?.let { altOn = s.english; source = it.source; sourceId = it.sourceId }
        mixOriginal = s.l.mix?.english == true
        ext.moved(extCopy(s.l), p.duration, s.off / 1000.0, voiceTap, fresh = s.lang != null) { skip, w, e -> scoutFor(s.l, p, p.duration, skip, w, e) }
        extLink = s.l
        if (!ext.on) subsPicked = false // los que traía el video latino: se buscan de nuevo
        armStartWatch(s.l)
        val t = SystemClock.elapsedRealtime()
        p.addListener(object : Player.Listener { override fun onRenderedFirstFrame() { p.removeListener(this)
            TimingReport.add(this@PlayerActivity, "mezcla", JSONObject().put("ok", true).put("relevo", true).put("audio", s.quick).put("alReves", s.l.mix?.reversed == true).put("de", s.l.mix?.name).put("ms", TimingReport.since(s.t0)).put("imagen", TimingReport.since(t)).put("atraso", -late).put("frio", cold).put("corridas", s.moves)) } })
        s.watchers.forEach { p.addAnalyticsListener(it) }; s.hooks.forEach { p.addListener(it) }
        player = p
        video.setKeepContentOnPlayerReset(true) // la última imagen se queda hasta que llegue la nueva: sin negro
        video.player = p
        video.setKeepContentOnPlayerReset(false)
        if (speed != 1f) applySpeed()
        old.volume = 0f
        if (cold) { old.release(); s.held?.hold = false }
        p.playWhenReady = started
        if (!cold) old.release()
        s.hooks.forEach { it.onTracksChanged(p.currentTracks); it.onPlaybackStateChanged(p.playbackState) }
        readAhead?.start()
    }

    /** Si lo que suena es la mezcla, se vuelve a la copia latina en el mismo punto. */
    private fun mixBack(why: String): Boolean {
        val m = link?.mix ?: return false
        player?.let { if (it.currentPosition > 0) position = it.currentPosition; it.stop() }
        position = (position - m.offMs).coerceAtLeast(0)
        TimingReport.add(this, "mezcla", JSONObject().put("ok", false).put("volvio", true).put("de", m.name).put("porque", why.take(160)).put("minuto", position / 60_000).put("titulo", req.optString("title").take(80)))
        playErrors.add("mezcla ${m.name}: $why")
        getSharedPreferences("mezcla", MODE_PRIVATE).edit().clear().apply() // la próxima vez se calzan de nuevo
        if (m.reversed) { altOn = true; pendingSource = alt?.source; pendingSourceId = alt?.sourceId } else { pendingSource = source; pendingSourceId = sourceId }
        userAudio = null; mixOriginal = false
        play(m.latino)
        return true
    }
    private var panelReady: String? = null

    // Quién escucha el video por adelantado. Nunca en Nuve+ (REGLA 4), torrents ni Telegram: ahí basta con lo que va sonando.
    // Con el sonido en lista aparte o una calidad liviana, pedazos de ~15 s repartidos por la película (2–20 MB, una vez por copia).
    // Una sola calidad pesada o un archivo (28-12, el usuario con Bambi, 1,4 Mb/s: «queda preparando, no avanza, luego se cierra
    // solo»: esperaba que el adelanto dejara en el disco 8 tramos seguidos, varios minutos). Con wifi o cable se escuchan
    // igual pedazos repartidos (~100 s en total: 30 MB en Bambi, ~125 en uno de 10 Mb/s), por varias conexiones y dejándolos en el disco: el adelanto igual iba a
    // bajar la película entera, así que no se baja nada dos veces. Con datos móviles o poco espacio, lo del disco como antes
    private fun scoutFor(l: Link, p: ExoPlayer, duration: Long, skip: Int, w: (SubSync.Win) -> Unit, e: () -> Unit): VoiceScout? {
        if (l.nuve != null || l.torrent != null || l.telegram != null || l.drm != null || !l.url.startsWith("http")) return null
        val http = OkDataSource.Factory().setUserAgent(l.ua).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8000).setReadTimeoutMs(20000).setDefaultRequestProperties(l.headers).setGate(if (l.nuve == null) 1 else -1)
        fun sources(up: DataSource.Factory, ok: () -> Boolean) = DefaultMediaSourceFactory(this, MkvSeek.factory()).setDataSourceFactory(VoiceScout.gate(VideoStart.wrap(this, up), ok))
        // Directo de los trozos (29-12), sin otro reproductor
        fun direct(u: android.net.Uri, up: DataSource.Factory, ok: () -> Boolean) = if (duration < 300_000 || skip >= VoiceScout.PLACES.size) null
            else VoiceDirect(u, VoiceScout.gate(up, ok), VoiceScout.PLACES.drop(skip), if (dev.tvchile.app.tv.LiveLight.weakDevice(this)) 1 else 2)
        val m = (p.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.multivariantPlaylist
        val playing = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
        val segs = (p.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist?.segments.orEmpty().map { it.relativeStartTimeUs / 1000 to it.durationUs / 1000 }
        val aside = m?.audios?.filter { it.url != null }?.let { a -> a.firstOrNull { it.format.label == playing?.label && it.format.language == playing?.language } ?: a.firstOrNull() }?.url
        val low = m?.variants?.filter { it.format.bitrate > 0 }?.minByOrNull { it.format.bitrate }
        val light = aside ?: low?.takeIf { it.format.bitrate <= 1_300_000 }?.url
        if (light != null) {
            val item = MediaItem.Builder().setUri(light).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            val ok = { if (aside != null) extSome else extFair }
            return VoiceScout(this, item, sources(http, ok), VoiceScout.spread(duration, segs).drop(skip), false, w, e, direct(light, VideoStart.wrap(this, http), ok))
        }
        if (VideoStart.unmetered(this) && VideoStart.freeBytes(this) > 1_000_000_000L) {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(4, Bg.factory("subs-baja")); val pf = HlsPrefetcher().apply { this.skip = { true } }
            val up = if (l.hls) DataSource.Factory { ParallelHttpDataSource(l.ua, l.headers, pool, pf, http.createDataSource(), prio = 1) } else http
            val keep = androidx.media3.datasource.cache.CacheDataSource.Factory().setCache(VideoStart.cache(this)).setUpstreamDataSourceFactory(up)
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            val item = MediaItem.Builder().setUri((if (l.hls) low?.url else null) ?: android.net.Uri.parse(l.url)).apply { if (l.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
            return VoiceScout(this, item, DefaultMediaSourceFactory(this, MkvSeek.factory()).setDataSourceFactory(VoiceScout.gate(keep) { extCalm }),
                VoiceScout.spread(duration, segs).drop(skip), false, w, e, if (l.hls) direct(low?.url ?: android.net.Uri.parse(l.url), keep) { extCalm } else null) { pool.shutdownNow(); pf.shutdown() }
        }
        val ra = readAhead ?: return null
        val from = p.currentPosition + 5_000 + skip * 75_000L
        val plan = (0 until 8 - skip).map { from + it * 75_000L to 75_000L }.filter { it.first + it.second < duration }
        if (plan.isEmpty()) return null
        val item = MediaItem.Builder().setUri(l.url).apply { if (l.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        var heard = 0
        return VoiceScout(this, item, sources(http) { extCalm && ra.readyMs >= plan[heard.coerceAtMost(plan.size - 1)].let { it.first + it.second + 15_000 }.coerceAtMost(duration - 1_000) }, plan, false, { x -> heard++; w(x) }, e)
    }

    private var pill: LinearLayout? = null
    private val pillHide = Runnable { hidePill() }
    private fun hidePill() { ui.removeCallbacks(pillHide); pill?.visibility = View.GONE }
    private fun extStatus(s: ExtSubs.Status, pct: Int) {
        when (s) {
            // Sin aviso mientras llegan (29-12, el usuario: «no me gusta ese mensaje de Preparando subtítulos»): aparecen y ya
            ExtSubs.Status.WORKING -> Unit
            ExtSubs.Status.READY, ExtSubs.Status.NONE -> {
                if (s == ExtSubs.Status.NONE) extNo += extId(if (pct == 1) "en" else "es")
                if (s == ExtSubs.Status.READY || extSilent) hidePill() else { showPill("Subtítulos no disponibles para este video", -1); ui.removeCallbacks(pillHide); ui.postDelayed(pillHide, 5_000) }
                TimingReport.add(this, "subtitulos", JSONObject().put("ok", s == ExtSubs.Status.READY).put("lang", ext.lang ?: if (pct == 1) "en" else "es").put("ms", TimingReport.since(extAskedAt))
                    .put("solos", extSilent).put("fuente", source).put("titulo", req.optString("title").take(80)))
            }
        }
        if (panel.visibility == View.VISIBLE && s != ExtSubs.Status.WORKING) buildPanel()
    }
    private fun showPill(text: String, pct: Int) {
        val box = pill ?: LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(13), dp(22), dp(14))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xEB0F1014.toInt()); cornerRadius = dp(16).toFloat() }
            addView(TextView(context).apply { textSize = if (tvUi) 19f else 16f; setTextColor(0xFFFFFFFF.toInt()) })
            addView(android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                progressDrawable = getDrawable(R.drawable.subs_progress); max = 100
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(10) })
            this@PlayerActivity.findViewById<FrameLayout>(R.id.root).addView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(28) })
            pill = this
        }
        (box.getChildAt(0) as TextView).text = text
        (box.getChildAt(1) as android.widget.ProgressBar).apply { visibility = if (pct < 0) View.GONE else View.VISIBLE; progress = pct.coerceAtLeast(4) }
        box.visibility = if (inPip) View.GONE else View.VISIBLE
    }

    // El inglés que tiene otra fuente: se busca al abrir el panel (o solo, si se venía viendo la serie en inglés). Nunca se le
    // pregunta a Nuve+. Elegirlo abre ese video en el mismo minuto; volver al español abre de nuevo el de antes
    private class Alt(val item: String, val link: Link, val source: String?, val sourceId: String?)
    private var alt: Alt? = null
    private var altBack: Alt? = null
    private var altOn = false
    private var altAsked: String? = null
    private fun hasEnglish(audio: List<Tracks.Group>) = audio.any { g -> (0 until g.length).any { trackName(g.getTrackFormat(it))?.startsWith("Inglés") == true } } || link?.spoken == "en" || link?.mix?.let { it.reversed || originalName() == "Inglés" } == true

    private fun lookOutside(warm: Boolean = true) {
        if (req.optBoolean("live")) return
        val k = extKey()
        if (k != null && warm) Bg.thread("subs-pronto") { runCatching { NetSubs.warm(k) } } // al elegir, salen al tiro
        if (k != null && NetSubs.known(k) == null) lifecycleScope.launch {
            withContext(Dispatchers.IO) { NetSubs.list(k) }
            if (extKey() == k) extLangs(player?.currentTracks?.groups.orEmpty().filter { it.type == C.TRACK_TYPE_TEXT }) // deja preguntado si hay español traducido
            if (panel.visibility == View.VISIBLE && extKey() == k) buildPanel()
        }
        lifecycleScope.launch { findEnglish() }
    }

    private suspend fun findEnglish(): Boolean {
        val item = itemKey()
        val audio = player?.currentTracks?.groups.orEmpty().filter { it.type == C.TRACK_TYPE_AUDIO }
        if (altOn || altAsked == item || audio.isEmpty() || hasEnglish(audio) || dev.tvchile.app.tv.OriginalAudio.label(showKey()) != null) return false
        altAsked = item
        val t0 = SystemClock.elapsedRealtime(); val now = sourceId
        val dur = (player?.duration ?: 0L) / 1000.0; val from = link
        val found = withContext(Dispatchers.IO) {
            // 31-12 (el usuario con Hora de aventura: «al cambiar a Inglés solo quedó el subtítulo Inglés»): NetMirror junta dos
            // capítulos en un video, así que era OTRO capítulo y los subtítulos en español no calzaban. Tiene que durar parecido
            fun same(l: Link) = dur <= 0 || !l.hls || runCatching { MixPrep.length(this@PlayerActivity, MixPrep.Latin(l.url, l.headers, l.ua, null, null, null)) }.getOrDefault(0.0) in dur * 0.8..dur * 1.25
            // 29-12 (el usuario: «tardan demasiado en aparecer las otras pistas»: 7,8 s): primero con lo que la API ya entregó de este
            // título (el plan, 0 peticiones) y las dos fuentes a la vez; se le pregunta de nuevo solo si ahí no estaba
            val tried = java.util.Collections.synchronizedSet(HashSet<String>())
            suspend fun search(all: List<JSONObject>): Alt? {
                val lang = all.firstNotNullOfOrNull { it.optJSONObject("gnula") }?.optString("lang")
                fun one(id: String, get: (JSONObject) -> Link?) = all.firstOrNull { it.optString("sourceId") == id && id != now && (id == "vercine" || tried.add(id)) }?.let { o -> runCatching { get(o) }.getOrNull()?.takeIf(::same)?.let { Alt(item, it, o.optString("source").ifEmpty { id }, id) } }
                // 29-12 (el usuario: «tampoco aparece la nueva fuente como pista de inglés»): VidNest, solo películas (una vez por título)
                fun nest(l: List<JSONObject>) = (if (calmDevice) null else VidNest.id(l))?.takeIf { tried.add("vidnest") }?.let { id -> runCatching { VidNest.video(this@PlayerActivity, id) }.getOrNull() }
                    ?.let { Alt(item, Link(it.url, true, it.headers, CineCalidad.UA, spoken = "en"), "VidNest", "vidnest") }?.takeIf { same(it.link) }
                val got = kotlinx.coroutines.channels.Channel<Alt?>(2)
                lifecycleScope.launch(Dispatchers.IO) { got.send(one("netmirror") { o -> o.optJSONObject("netmirror")?.let { NetMirror.video(it, any = true) }?.takeIf { it.master?.let(EN_AUDIO::containsMatchIn) == true }?.let { Link(it.url, true, it.headers, NetMirror.UA, latino = it.latinoName) } }) }
                lifecycleScope.launch(Dispatchers.IO) { got.send(one("vercine") { o -> o.optString("url").takeIf { it.startsWith("http") }?.takeIf { u -> httpGet(u).let { (c, b) -> c == 200 && EN_AUDIO.containsMatchIn(b) } }?.let { Link(it, true, emptyMap()) } }) }
                val ep = VidNest.episode(all) // con la numeración de TMDB; si no se sabe, no se arriesga otro capítulo
                val rock = if (lang == "en" && (!req.has("season") || ep != null) && tried.add("vidrock")) runCatching { val id = showKey().substringAfterLast('/'); VidRock.master(id, ep)?.let { Alt(item, Link(VidRock.url(id, ep), true, emptyMap(), VidRock.UA, spoken = "en"), "VidRock", "vidrock") } }.getOrNull()?.takeIf { same(it.link) } else null
                return got.receive() ?: got.receive() ?: rock ?: nest(all) ?: one("vidrift") { o -> o.optJSONObject("vidrift")?.let { VidRift.resolve(it, "en", lang) }?.let { Link(it.url, true, it.headers, VidRift.UA, spoken = "en") } }
            }
            fun list(j: JSONObject) = listOf(j) + (j.optJSONArray("race")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList())
            Prep.plan(this@PlayerActivity, item)?.let { search(it) }?.let { return@withContext it }
            val q = "?attempt=0&nm=1&np=1&vr=1&gn=1&va=1&md=1&hs=3&fresh=1" + (req.optString("key").takeIf { it.isNotEmpty() }?.let { "&key=" + URLEncoder.encode(it, "UTF-8") } ?: "")
            runCatching { httpGet(apiUrl("play") + q).let { (c, b) -> if (c == 200) JSONObject(b) else null } }.getOrNull()?.let { search(list(it)) }
        }
        // Para saber cuánto falta: ¿se encontró el inglés?, ¿quién lo tenía?
        TimingReport.add(this, "ingles", JSONObject().put("ok", found != null).put("de", found?.sourceId).put("fuente", now).put("ms", TimingReport.since(t0)).put("titulo", req.optString("title").take(80)))
        if (itemKey() != item || found == null) return false
        alt = found
        // Los subtítulos que la fuente del título trae aparte sirven también con la copia en inglés (se calzan solos)
        extKey()?.let { k -> if (from != null) withContext(Dispatchers.IO) { if (NetSubs.list(k) != null) NetSubs.add(k, SideSubs.of(from.url), from.headers + ("User-Agent" to from.ua)) } }
        if (panel.visibility == View.VISIBLE) { buildPanel(); if (!calmDevice) pairAhead() } // se abrió mientras se buscaba
        return true
    }

    // La mejor imagen de las dos copias con el sonido en inglés: se calzan (al instante si ya se hizo; si no, unos segundos) y se
    // sigue con el video que se ve mejor. Si no calzan (otra versión), queda la copia en inglés entera
    // 30-12 (el usuario: «tarda mucho en cambiar de idioma, se escucha el idioma anterior por un tiempo»): se calzan desde que se abre el
    // panel (no recién al elegir), el idioma anterior se calla en el acto y se espera como mucho 2,5 s más
    private var langAsking = false
    // 30-12: en un equipo lento, nada de esto por adelantado (calzar las copias, la página escondida de VidNest): solo al elegir el idioma
    private val calmDevice by lazy { dev.tvchile.app.tv.LiveLight.weakDevice(this) || FrameWatch.slowUi(this) }
    private var langWhy: String? = null // con la copia en inglés entera: por qué no se usa la imagen latina
    private var pairJob: Triple<Alt, Link, kotlinx.coroutines.Deferred<Pair<Long, Boolean>?>>? = null
    private fun pairAhead(): kotlinx.coroutines.Deferred<Pair<Long, Boolean>?>? {
        val to = alt?.takeIf { it.item == itemKey() && !altOn } ?: return null; val l = link ?: return null
        pairJob?.let { if (it.first === to && it.second === l) return it.third else it.third.cancel() }
        if (l.mix != null || !l.hls || !to.link.hls || l.nuve != null || l.torrent != null || l.telegram != null || l.drm != null || !l.url.startsWith("http") || !VideoStart.unmetered(this)) return null
        val lat = MixPrep.Latin(l.url, l.headers, l.ua, l.latino ?: latinoHint, source, sourceId)
        return lifecycleScope.async(Dispatchers.IO) { runCatching { kotlinx.coroutines.runInterruptible { MixPrep.pair(this@PlayerActivity, req, lat, MixPrep.Latin(to.link.url, to.link.headers, to.link.ua, null, to.source, to.sourceId)) { extSome || langAsking } } }.getOrNull() }
            .also { pairJob = Triple(to, l, it) }
    }
    private fun langAsk(to: Alt, p: ExoPlayer) {
        if (langAsking) return
        val l = link ?: return; val item = itemKey(); val job = pairAhead(); val was = Alt(item, l, source, sourceId)
        langAsking = true; langWhy = null
        lifecycleScope.launch {
            val got = kotlinx.coroutines.withTimeoutOrNull(2_500) { job?.await() }
            langAsking = false
            if (isFinishing || itemKey() != item || link !== l || player !== p || altOn) return@launch
            val name = to.source ?: "otra"
            val m = if (got == null) null else if (got.second) to.link.copy(mix = Mix(l, got.first, name, 1080, english = true))
                else l.copy(mix = Mix(to.link, -got.first, name, 0, reversed = true, english = true))
            if (m != null) { mixAside(m, english = true, quick = true); if (side != null) return@launch }
            MixPrep.high(to.link.url)
            mixAside(to.link, to, true); if (side == null) switchAudioLang(true, hard = true)
            if (m == null && job != null) langBetter(to, was, job)
        }
    }
    /** 30-12 (el usuario con La Bella y la Bestia: «usa toda la fuente en inglés siendo que la calidad es de 360p»): si calzar las copias
     *  tardaba más de 2,5 s, ese trabajo se botaba y quedaba la inglesa entera. Ahora se sigue esperando y, si la imagen latina es la
     *  buena, vuelve con el sonido en inglés: directo si la inglesa aún no entraba; si ya suena, con el relevo sin corte. */
    private suspend fun langBetter(to: Alt, was: Alt, job: kotlinx.coroutines.Deferred<Pair<Long, Boolean>?>) {
        langWhy = "comparando la copia en inglés con la latina…"
        val got = job.await()
        if (isFinishing || itemKey() != was.item) return
        if (got == null) { langWhy = "no: las dos copias no calzan, suena la inglesa entera"; return }
        if (got.second) { langWhy = "la copia en inglés se ve mejor que la latina"; return }
        val m = was.link.copy(mix = Mix(to.link, -got.first, to.source ?: "otra", 0, reversed = true, english = true))
        if (side?.lang === to && link === was.link) {
            mixAside(m, english = true, quick = true)
            if (side != null) player?.volume = 0f else switchAudioLang(true, hard = true)
            return
        }
        langWhy = "la latina se ve mejor: se pone apenas haya video guardado"
        val end = SystemClock.elapsedRealtime() + 120_000
        while (!(altOn && link === to.link && side == null && loaded && extSome && player?.isPlaying == true)) {
            if (isFinishing || itemKey() != was.item || SystemClock.elapsedRealtime() > end || (!altOn && side == null)) return
            delay(300)
        }
        mixAside(m, was, english = false, quick = false, shift = -got.first)
    }

    private fun switchAudioLang(english: Boolean, hard: Boolean = false) {
        val to = (if (english) alt else altBack)?.takeIf { it.item == itemKey() } ?: return
        val p = player ?: return
        saveTrackPrefs("audioLang" to if (english) "en" else "es-419", "audioName" to if (english) "Inglés" else "Español (Latinoamérica)", "audioAlt" to if (english) "1" else "0")
        if (english) altBack = link?.let { Alt(itemKey(), it, source, sourceId) }
        if (panel.visibility == View.VISIBLE) panel.visibility = View.GONE
        userAudio = null
        // 29-12 (el usuario: «al cambiar de pista de audio carga como de nuevo el video»): la otra copia se arma de fondo y toma el
        // relevo a los pocos segundos, sin cortar (como la mejor imagen); si no se puede, se abre como antes
        if (!hard && to.link.let { it.torrent == null && it.nuve == null && it.telegram == null && it.drm == null && it.url.startsWith("http") }) {
            p.volume = 0f // el idioma anterior se calla ya; el nuevo entra apenas está
            ui.postDelayed({ if (side == null && !langAsking && player === p) p.volume = 1f }, 25_000)
            if (!english || p !== player || link?.mix != null) { mixAside(to.link, to, english); if (side != null) return }
            else { langAsk(to, p); return }
        }
        altOn = english
        position = p.currentPosition
        controls.visibility = View.GONE
        loaded = false; showArt(); showStatus("")
        pendingSource = to.source; pendingSourceId = to.sourceId
        play(to.link)
    }

    // La serie se venía viendo en inglés traído así: el capítulo siguiente también
    private var autoEn: String? = null
    private fun autoEnglish(tracks: Tracks) {
        if (altOn || tracks.isEmpty || req.optBoolean("live") || trackPref("audioAlt") != "1" || !savedNotSpanish() || altAsked == itemKey()) return
        if (autoEn == itemKey()) return
        val item = itemKey(); autoEn = item
        lifecycleScope.launch {
            // 29-12 (el usuario con «Fantasía»: «se pegó»): se buscaba mientras la película partía y le quitaba el internet (9,9 s
            // detenida en el segundo 4). Ahora, recién con harto guardado
            suspend fun hold(ms: Long, go: () -> Boolean): Boolean { val end = SystemClock.elapsedRealtime() + ms; while (!go()) { if (isFinishing || itemKey() != item || SystemClock.elapsedRealtime() > end) return false; delay(400) }; return true }
            if (!hold(300_000) { startedAt > 0 && extCalm && player?.isPlaying == true && SystemClock.elapsedRealtime() - startedAt > 3_000 }) return@launch
            if (itemKey() != item || link?.mix != null || !savedNotSpanish()) return@launch
            if (findEnglish()) switchAudioLang(true)
        }
    }

    private fun isForced(f: Format) = (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 || FORCED.containsMatchIn(f.label.orEmpty())

    // Nombres repetidos: "Inglés", "Inglés 2"…
    private class Uniq {
        private val seen = mutableMapOf<String, Int>()
        fun of(name: String): String {
            val k = (seen[name] ?: 0) + 1
            seen[name] = k
            return if (k == 1) name else "$name $k"
        }
    }

    // Nombre limpio de una pista: "Español (Latinoamérica)", "Inglés · CC"… Del código de idioma del archivo (o, si
    // no lo trae, de su nombre) y solo lo que el nombre dice de verdad (región, CC, comentarios); nunca las
    // etiquetas de la fuente ("[LatinoStreams]", "Track 1"…)
    // 1.9.287 (optimización extrema): expresiones armadas UNA vez (antes se armaban de nuevo en cada llamada)
    private val RX_PT = Regex("portugu|brasil")
    private val RX_FR = Regex("fran[cç]|french")
    private val RX_IT = Regex("italian")
    private val RX_JA = Regex("japon|japanese")
    private val RX_BR = Regex("""\bbr\b|brasil|brazil|pt-br""")
    private val RX_CC = Regex("""\b(cc|sdh)\b""")
    private val RX_COMM = Regex("comentario|commentary")
    private val RX_AD = Regex("descrip|audio description")
    // subs: los grupos de subtítulos del video si [f] es un subtítulo (para saber si el «Spanish» a secas es el latino)
    private fun trackName(f: Format, subs: List<Tracks.Group>? = null): String? {
        val label = f.label.orEmpty().replace(BRACKETS, " ").replace(SOURCE_TAGS, " ").lowercase(Locale.ROOT)
        val all = f.label.orEmpty().lowercase(Locale.ROOT)
        val lang = (f.language?.lowercase(Locale.ROOT)?.takeUnless { it.isBlank() || it == "und" || it == C.LANGUAGE_UNDETERMINED }
            ?: when {
                SPANISH.containsMatchIn(label) -> "es"
                ENGLISH.containsMatchIn(label) -> "en"
                RX_PT.containsMatchIn(label) -> "pt"
                RX_FR.containsMatchIn(label) -> "fr"
                RX_IT.containsMatchIn(label) -> "it"
                RX_JA.containsMatchIn(label) -> "ja"
                else -> null
            })?.let(TrackNames::code) ?: return null
        val iso = Locale.forLanguageTag(lang).language.ifEmpty { lang.substringBefore('-') }
        val base = Locale(iso).getDisplayLanguage(ES)
            .takeIf { it.isNotBlank() && !it.equals(iso, true) && !it.equals(lang, true) }
            ?.replaceFirstChar { it.titlecase(ES) } ?: return null
        val code = "$lang $label"
        // NetMirror dijo cuál es la latina: esa es Latinoamérica y la otra "Spanish" sin más datos, España
        val hint = latHint()
        val region = if (subs != null) TrackNames.subRegion(iso, code, subs.any { g -> (0 until g.length).any { TrackNames.isEuropean(g.getTrackFormat(it)) } }) else when {
            iso == "es" && hint != null && (f.label == hint || f.label?.endsWith(hint) == true) -> "Latinoamérica"
            iso == "es" && hint != null && !LATINO.containsMatchIn(code) -> "España"
            iso == "es" && CASTILIAN.containsMatchIn(code) -> "España"
            iso == "es" && LATINO.containsMatchIn(code) -> "Latinoamérica"
            iso == "pt" && RX_BR.containsMatchIn(code) -> "Brasil"
            else -> null
        }
        val extras = listOfNotNull(
            "CC".takeIf { RX_CC.containsMatchIn(all) },
            "Comentarios".takeIf { RX_COMM.containsMatchIn(label) },
            "Audiodescripción".takeIf { RX_AD.containsMatchIn(label) },
        )
        return (if (region != null) "$base ($region)" else base) + extras.joinToString("") { " · $it" }
    }

    // Etiqueta de canales: solo lo que suma (5.1, 7.1, Atmos); estéreo y mono no llevan
    private fun channelBadge(f: Format): String? = when {
        f.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC -> "Atmos"
        f.channelCount >= 8 -> "7.1"
        f.channelCount >= 6 -> "5.1"
        else -> null
    }

    // Audio por defecto: Español Latino; si no hay, español; si no, castellano. El elegido a mano tiene prioridad
    private fun pickAudio(tracks: Tracks) {
        if (audioPicked) return
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audio.isEmpty()) return
        audioPicked = true
        link?.mix?.let { m -> mixPick(tracks, m, mixOriginal)?.let { (g, i) -> if (!g.isTrackSelected(i)) select(g, i) }; return }
        // 09-12 (el usuario: «veo Dexter en inglés y al cambiar de capítulo vuelve al latino»): si lo elegido a mano en
        // la serie (o en general) NO es español, eso manda también sobre la latina que señaló la fuente (NetMirror /
        // SpaPick); antes la pista «latina» sacaba 500 y le ganaba al inglés recordado (20–30)
        val savedOther = savedNotSpanish()
        var best: Pair<Tracks.Group, Int>? = null
        var bestScore = 0
        for (g in audio) for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            val mine = userAudio?.let { u -> u.language == f.language && u.label == f.label } == true
            // La pista que la fuente dijo que es la latina (NetMirror): le gana a lo recordado, no a lo elegido aquí
            val hinted = latHint()?.let { h -> f.label == h || f.label?.endsWith(h) == true } == true
            // El elegido en este video; si no, el que se eligió antes en el equipo; si no, el español latino
            val saved = savedScore(f, "audio")
            val score = if (mine) 1000 else if (savedOther && saved > 0) 700 + saved else if (hinted) 500 else saved * 10 + spanishScore(f)
            if (score > bestScore) { bestScore = score; best = g to i }
        }
        val (g, i) = best ?: return
        if (!g.isTrackSelected(i)) select(g, i)
    }

    // ---------- Audio y subtítulos recordados (los últimos elegidos a mano, para todo lo que se vea) ----------

    private fun saveAudio(f: Format) {
        saveTrackPrefs("audioAlt" to "0", "audioLang" to f.language.orEmpty(), "audioName" to (trackName(f) ?: f.label.orEmpty()))
    }

    // El audio recordado es de otro idioma (inglés, japonés…): elegido a mano a propósito, manda sobre el latino
    private fun savedNotSpanish(): Boolean {
        val lang = trackPref("audioLang").orEmpty().lowercase(Locale.ROOT)
        val name = trackPref("audioName", "").orEmpty()
        if (lang.isEmpty() || lang == "und") return name.isNotEmpty() && !SPANISH.containsMatchIn(name.lowercase(Locale.ROOT))
        return !(lang.startsWith("es") || lang.startsWith("spa"))
    }

    // Qué tanto se parece una pista a la recordada: 3 mismo nombre ("Español (Latinoamérica)"), 2 mismo código
    // de idioma, 1 mismo idioma (otra región), 0 nada o nunca se eligió
    private fun savedScore(f: Format, kind: String): Int {
        val lang = trackPref("${kind}Lang") ?: return 0
        var name = trackPref("${kind}Name", "").orEmpty()
        val subs = if (kind == "subs") textGroups() else null
        // Hasta la 1.9.531 el subtítulo latino de NetMirror («es» a secas) se guardaba con el nombre «Español (España)»
        if (subs != null && lang.equals("es", true) && name == "Español (España)") name = "Español (Latinoamérica)"
        val fl = f.language.orEmpty()
        return when {
            name.isNotEmpty() && (trackName(f, subs) ?: f.label.orEmpty()) == name -> 3
            lang.isNotEmpty() && fl.equals(lang, true) -> 2
            lang.isNotEmpty() && fl.substringBefore('-').equals(lang.substringBefore('-'), true) -> 1
            else -> 0
        }
    }

    private fun textGroups(): List<Tracks.Group> = player?.currentTracks?.groups.orEmpty().filter(TrackNames::isText)

    private fun subsOff() {
        saveTrackPrefs("subs" to "off")
        ext.off(); hidePill()
        player?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
    }

    private fun subsOn(g: Tracks.Group, i: Int) {
        val f = g.getTrackFormat(i)
        ext.off(); hidePill()
        saveTrackPrefs("subs" to "on", "subsLang" to f.language.orEmpty(), "subsName" to (trackName(f, textGroups()) ?: f.label.orEmpty()))
        select(g, i)
    }

    // Subtítulos activados antes: los del mismo idioma en este video (si no los trae, como venga)
    private fun pickSubs(tracks: Tracks) {
        if (subsPicked || trackPref("subs") != "on") return
        if (tracks.isEmpty) return
        val text = tracks.groups.filter(TrackNames::isText)
        // 28-12: este video no trae el idioma que se dejó activado (español o inglés): el de afuera, calzado solo
        val want = trackPref("subsLang").orEmpty().lowercase(Locale.ROOT).let { if (it.isEmpty() && trackPref("subsName", "").isNullOrEmpty() /* quedó elegida la pista vacía */ || it.startsWith("es") || it.startsWith("spa")) "es" else if (it.startsWith("en")) "en" else null }
        if (want != null && !req.optBoolean("live") && !hasSub(text, want)) {
            subsPicked = true; extAuto = want
            extKey()?.let { k -> Bg.thread("subs-pronto") { runCatching { NetSubs.warm(k) } } } // listos para cuando parta la imagen
            return
        }
        if (text.isEmpty()) return
        subsPicked = true
        bestSub(text)?.let { (g, i) -> if (!g.isTrackSelected(i)) select(g, i) }
    }

    private fun bestSub(text: List<Tracks.Group>, any: Boolean = false): Pair<Tracks.Group, Int>? {
        var best: Pair<Tracks.Group, Int>? = null
        var bestScore = if (any) -1 else 0
        for (g in text) for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            if (!g.isTrackSupported(i) || isForced(f)) continue
            val score = savedScore(f, "subs") * 10 + spanishScore(f)
            if (score > bestScore) { bestScore = score; best = g to i }
        }
        return best
    }

    // Botón de subtítulos del control (CC): activa (los recordados o en español) o desactiva
    private fun toggleSubs() {
        val p = player ?: return
        val text = p.currentTracks.groups.filter(TrackNames::isText)
        val on = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT).not() &&
            text.any { g -> (0 until g.length).any { g.isTrackSelected(it) && !isForced(g.getTrackFormat(it)) } }
        if (on || ext.on) {
            subsOff()
            showHint("Subtítulos: no", 1200)
            return
        }
        val pick = bestSub(text, any = true)
        if (pick == null && !req.optBoolean("live")) { extOn(trackPref("subsLang")?.takeIf { it.startsWith("en") } ?.let { "en" } ?: "es"); return }
        val (g, i) = pick ?: return showHint("Sin subtítulos", 1200)
        subsOn(g, i)
        showHint("Subtítulos: " + (trackName(g.getTrackFormat(i), text) ?: "sí"), 1200)
    }

    // 3 Latino, 2 español sin más datos, 1 castellano (España), 0 otro idioma
    private fun spanishScore(f: Format): Int {
        val lang = f.language.orEmpty().lowercase(Locale.ROOT).takeUnless { it == "und" || it == C.LANGUAGE_UNDETERMINED }.orEmpty()
        // Sin lo que va entre corchetes: es la etiqueta de la fuente ("[LatinoStreams]" en TODAS sus pistas, también
        // en la de inglés), no el idioma
        val label = f.label.orEmpty().replace(BRACKETS, " ").replace(SOURCE_TAGS, " ").lowercase(Locale.ROOT)
        // El código de idioma del archivo manda; el nombre solo si no lo trae
        val spanish = if (lang.isNotEmpty()) lang.startsWith("es") || lang.startsWith("spa") else SPANISH.containsMatchIn(label)
        if (!spanish) return 0
        if (CASTILIAN.containsMatchIn("$lang $label")) return 1
        if (LATINO.containsMatchIn("$lang $label")) return 3
        return 2
    }

    private fun select(g: Tracks.Group, i: Int) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(g.type, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
            .build()
    }

    private fun addRow(list: LinearLayout, title: String, badge: String?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(12), dp(12), dp(14), dp(12))
            background = getDrawable(R.drawable.pill_bg)
            isFocusable = true
            isClickable = true
            isSelected = selected
            alpha = if (enabled) 1f else 0.45f
            setOnClickListener {
                onClick()
                ui.postDelayed({ if (panel.visibility == View.VISIBLE) buildPanel() }, 150)
            }
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_check)
            visibility = if (selected) View.VISIBLE else View.INVISIBLE
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) })
        row.addView(TextView(this).apply {
            text = title
            textSize = 17f
            setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xFFC4C4C4.toInt())
            if (selected) setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (badge != null) row.addView(TextView(this).apply {
            text = badge
            textSize = 11f
            letterSpacing = 0.04f
            setTextColor(0xD9FFFFFF.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = getDrawable(R.drawable.badge_bg)
            setPadding(dp(6), dp(1), dp(6), dp(2))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
    }




    // ---------- Lo que este equipo reproduce (la API elige un enlace compatible) ----------

    // AV1: por hardware o, desde la 1.9.260, por software con dav1d (va dentro de la app; Media3 lo usa solo si el equipo
    // no tiene uno propio). Así los videos AV1 de Nuve+ se ven también en equipos sin AV1 (el SDMC DECO ENTEL de la casa)
    private fun av1Ok() = has(MimeTypes.VIDEO_AV1) || runCatching { androidx.media3.decoder.av1.Dav1dLibrary.isAvailable() }.getOrDefault(false)

    private fun has(mime: String) = Codecs.has(mime) // 1.9.287: leído una vez (Codecs)

    // Códecs con un decodificador que soporta 3840×2160 a 30 cuadros (1.9.287: calculado una vez, Codecs.uhd)
    private fun uhdCodecs(): String = Codecs.uhd

    private fun codecs(): String = listOfNotNull(
        "h264".takeIf { has(MimeTypes.VIDEO_H264) },
        "h265".takeIf { has(MimeTypes.VIDEO_H265) },
        "av1".takeIf { av1Ok() },
    ).joinToString(",")

    // 4K solo en pantallas 4K (TV); si no, 1080p
    private fun maxQuality(): Int {
        // Algunos contextos no tienen pantalla asociada (lanza error): se supone 1080p
        val mode = runCatching { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.mode else @Suppress("DEPRECATION") windowManager.defaultDisplay.mode }.getOrNull()
        val short = mode?.let { minOf(it.physicalHeight, it.physicalWidth) } ?: 1080
        return if (short >= 2160) 2160 else 1080
    }

    // ---------- Imagen sobre otras apps (PiP) ----------
    // 06-12 (pedido del usuario): con Configuración → «Al salir con Home» en «Seguir viendo en una ventana», Home deja
    // el video en una ventanita encima de las otras apps. Solo con el video ya andando. 0 peticiones.
    private var inPip = false

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!PlayerOptions.pip(this) || inPip || isFinishing) return
        val p = player ?: return
        if (!loaded || failed || !p.playWhenReady || p.playbackState == Player.STATE_ENDED) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        onlyVideo() // antes de achicarse, así la animación ya muestra el video
        listenPip()
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    // En la ventanita solo va el video: cierra todo lo que esté abierto encima (audio y subtítulos, episodios, velocidad,
    // cuadros de opciones, candado) y esconde controles y avisos. 31-12 (el usuario con foto: «en PiP se ve lo para
    // seleccionar capítulos y no el video»)
    private fun onlyVideo() {
        dismissOpenDialogs(this)
        panel.visibility = View.GONE
        closeEpisodes(controls = false)
        closeSpeed(controls = false)
        ui.removeCallbacks(hideControls)
        controls.animate().cancel(); controls.visibility = View.GONE
        ui.removeCallbacks(hideLock); findViewById<View>(R.id.lockOverlay).visibility = View.GONE
        nextCard.hide()
        skipIntro?.controlsShown(false)
        hidePauseScreen(); ui.removeCallbacks(showPauseScreen)
        sideBox?.visibility = View.GONE; seekHint.visibility = View.GONE
    }

    // 15-12 (el usuario con foto de la ventanita: «no debe aparecer [Omitir intro] y sí deben aparecer los controles de
    // pausar, atrasar y adelantar»): botones de Android en la ventanita: −10 s, pausar/seguir y +10 s. Llegan a esta
    // pantalla como un aviso interno (solo de esta app). 0 peticiones
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun pipParams(): PictureInPictureParams {
        val vs = player?.videoSize
        val ratio = if (vs != null && vs.width > 0 && vs.height > 0) {
            // Android solo acepta entre 1:2,39 y 2,39:1
            val r = vs.width * vs.pixelWidthHeightRatio / vs.height
            Rational((r.coerceIn(0.42f, 2.38f) * 1000).toInt(), 1000)
        } else Rational(16, 9)
        val playing = player?.playWhenReady == true
        fun action(code: Int, icon: Int, label: String) = android.app.RemoteAction(
            android.graphics.drawable.Icon.createWithResource(this, icon), label, label,
            android.app.PendingIntent.getBroadcast(this, code, android.content.Intent(PIP_ACTION).setPackage(packageName).putExtra("a", code),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
        return PictureInPictureParams.Builder().setAspectRatio(ratio).setActions(listOf(
            action(1, R.drawable.ic_replay10, "Atrasar 10 segundos"),
            if (playing) action(2, R.drawable.ic_pause, "Pausar") else action(2, R.drawable.ic_play, "Seguir"),
            action(3, R.drawable.ic_forward10, "Adelantar 10 segundos"),
        )).build()
    }
    private fun updatePip() { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && inPip) runCatching { setPictureInPictureParams(pipParams()) } }
    private var pipReceiver: android.content.BroadcastReceiver? = null
    private fun listenPip() {
        if (pipReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                val p = player ?: return
                when (i.getIntExtra("a", 0)) {
                    1 -> skip(-SKIP_MS)
                    2 -> { if (p.playbackState == Player.STATE_ENDED) p.seekTo(0); p.playWhenReady = !p.playWhenReady }
                    3 -> skip(SKIP_MS)
                }
                updatePip()
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(this, r, android.content.IntentFilter(PIP_ACTION), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        pipReceiver = r
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) {
            onlyVideo()
            skipIntro?.suspended = true // 15-12: «Omitir intro» no va en la ventanita
            // 15-12 (el usuario: «en PiP no debe aparecer el logo de cargando»): el logo que se llena y la ruedita quedan
            // invisibles en la ventanita (se siguen prendiendo y apagando como siempre; al volver se ven de nuevo)
            for (id in intArrayOf(R.id.buffering, R.id.loading)) findViewById<View>(id)?.alpha = 0f
            updatePip()
        } else if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            for (id in intArrayOf(R.id.buffering, R.id.loading)) findViewById<View>(id)?.alpha = 1f
            // vuelve a pantalla completa: «Omitir intro» otra vez (salvo con el panel de episodios abierto)
            skipIntro?.suspended = findViewById<View>(R.id.epsPanel).visibility == View.VISIBLE
            player?.let { if (!it.playWhenReady) armPauseScreen() }
        } else if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            finish() // se cerró la ventanita: se sale del reproductor (el punto ya quedó guardado en onPause)
        }
    }

    // 15-12: lo que se está viendo, para el panel /familias (conectado / viendo e historial). Solo con el video andando
    // (en pausa o cargando no cuenta). En vivo a pantalla completa: el canal
    override fun watching(): dev.tvchile.app.tv.Presence.Item? {
        if (!::req.isInitialized) return null
        val p = player ?: return null
        if (!p.playWhenReady || p.playbackState == Player.STATE_ENDED || p.playbackState == Player.STATE_IDLE || !loaded) return null
        if (req.optBoolean("live")) {
            val n = req.optString("name").ifEmpty { req.optString("title") }.ifEmpty { return null }
            return dev.tvchile.app.tv.Presence.Item("l", "canal:$n", n)
        }
        val m = Regex("^/(movies|series)/([^/?]+)").find(req.optString("path")) ?: return null
        val series = m.groupValues[1] == "series"
        val name = req.optString("name").ifEmpty { req.optString("show") }.ifEmpty { req.optString("title") }.ifEmpty { return null }
        var ep = ""
        if (series && req.has("season")) {
            val s = req.optInt("season"); val e = req.optInt("episode")
            ep = "T$s:E$e" + (episodes.firstOrNull { it.season == s && it.episode == e }?.title?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        }
        return dev.tvchile.app.tv.Presence.Item("v", "${if (series) "series" else "movie"}:${m.groupValues[2]}", name, ep)
    }

    // Al salir del reproductor (atrás, terminar o pasar a otra app): el punto exacto donde quedó
    override fun onPause() {
        super.onPause()
        if (isFinishing) skipIntro?.finish(player?.currentPosition ?: position) // «Omitir intro»: lo aprendido
        stallEnd(true); StallReport.flush(this) // lo pendiente del reporte de trabadas (1.9.241)
        if (isFinishing) { timing(false, "salió antes de empezar"); seekReport(); TimingReport.flush(this) } // 1.9.253; 15-12: saltos
        val p = player ?: return
        val dur = p.duration.takeIf { it > 0 } ?: 0L
        val pos = if (p.playbackState == Player.STATE_ENDED && dur > 0) dur else p.currentPosition.takeIf { it > 0 } ?: position
        pendingProgress = JSONObject()
            .put("pos", pos / 1000.0)
            .put("dur", dur / 1000.0)
            .put("path", req.optString("path"))
            .apply {
                if (req.has("season")) {
                    put("season", req.getInt("season")).put("episode", req.getInt("episode"))
                    // Pasó solo a otro episodio: su nombre, para la fila "Continuar viendo"
                    episodes.firstOrNull { it.season == req.getInt("season") && it.episode == req.getInt("episode") }?.let { put("epTitle", it.title) }
                }
            }
            .toString()
        // App nativa de TV: además de avisar a la web, se guarda el progreso en el equipo para "Continuar viendo"
        if (req.optBoolean("native") && !req.optBoolean("live") && cwPlayed) runCatching { dev.tvchile.app.tv.ContinueWatching.save(this, req, pos, dur) }
    }

    override fun onStart() {
        super.onStart()
        started = true; readAhead?.away = false
        startedAt = SystemClock.elapsedRealtime()
        ui.post(ticker)
        ui.removeCallbacks(bgRelease)
        // 02-12: siguió cargando de fondo: arranca donde quedó, sin volver a pedir nada
        if (bgKept) {
            bgKept = false
            val p = player
            if (p != null && !failed) {
                // Lo que venía bajando murió con la app atrás: se corta y se pide por conexiones nuevas (el reproductor lo esperaba)
                if (SystemClock.elapsedRealtime() - leftAt > 15_000) { readAhead?.wakeUp(); Net.videoFresh() }
                resumeOnStart = false; p.playWhenReady = true; return
            }
            if (p == null && link == null && !resumeOnStart) return // el enlace aún no llega: play() lo empieza
        }
        // Al volver a la app: el mismo enlace en el mismo punto (sin pedir nada a la API); si venció, onError pide
        // uno nuevo del mismo servidor
        if (resumeOnStart) {
            resumeOnStart = false
            reconnects = 0
            refetched = false
            netFails = 0
            resumed = true
            link?.let { showStatus(""); play(it) } ?: load()
        }
    }

    // Al salir de la app se suelta el video (la conexión vencería mientras tanto) y se recuerda el punto
    override fun onStop() {
        super.onStop()
        if (inPip) { inPip = false; player?.pause(); finish() } // se cerró la ventanita (PiP)
        started = false; easeOff()
        ui.removeCallbacks(ticker)
        // Fuera de la app no pasa solo al siguiente episodio: al volver, OK lo empieza
        if (countdown > 0) {
            ui.removeCallbacks(countdownTick)
            countdown = 0
            nextCard.setPlayText("Siguiente episodio"); nextCard.setFill(0f)
        }
        // 02-12 (el usuario: «abro un título, aún no arranca, aprieto Home… al volver debe ya haber arrancado»): si
        // todavía no empezaba, sigue cargando en pausa (sin sonido); se suelta como antes si pasan 10 min fuera
        // 29-12 (el usuario con «X-Men»: «ya había precargado toda la película, pero al salirme de la app y volver se perdió
        // esa precarga… fue por menos de 1 minuto»): también con el video ya empezado se queda en pausa, con todo lo cargado
        // (antes se soltaba siempre y al volver se abría de nuevo). Un canal en vivo no: vuelve al vivo
        val ended = player?.playbackState == Player.STATE_ENDED
        if (!failed && !isFinishing && (!loaded || (player != null && !ended && !req.optBoolean("live")))) {
            bgKept = true; leftAt = SystemClock.elapsedRealtime()
            readAhead?.away = true // primero lo que solo está en la memoria: si Android suelta el reproductor, queda en el disco
            player?.let { if (it.currentPosition > 0) position = it.currentPosition; it.playWhenReady = false }
            ui.removeCallbacks(bgRelease)
            ui.postDelayed(bgRelease, bgKeepMs())
            setControls(true)
            return
        }
        player?.let {
            if (it.currentPosition > 0) position = it.currentPosition
            if (!isFinishing && it.playbackState != Player.STATE_ENDED) {
                it.release()
                player = null
                video.player = null
                resumeOnStart = true
            } else it.pause()
        }
        setControls(true)

    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("position", player?.currentPosition?.takeIf { it > 0 } ?: position)
        outState.putInt("attempt", attempt)
        if (req.has("season")) {
            outState.putInt("season", req.getInt("season"))
            outState.putInt("episode", req.getInt("episode"))
            outState.putString("title", req.optString("title"))
        }
    }

    override fun onDestroy() {
        pipReceiver?.let { r -> runCatching { unregisterReceiver(r) } }; pipReceiver = null
        // REGLA 6: los códigos de video que se encontraron después del aviso de «empezó a verse» (1 pedido, solo si hay)
        if (embFound.isNotEmpty() || embDead.isNotEmpty()) runCatching {
            if (req.has("path")) { val u = apiUrl("seen") + keyParam().ifEmpty { "?" } + embParams(); BgThread { runCatching { httpGet(u) } }.start() }
        }
        ui.removeCallbacksAndMessages(null)
        easeOff()
        window.decorView.removeCallbacks(decReport)
        ext.release()
        noteHostSpeed()
        sideDrop(null)
        player?.release()
        player = null
        prefetcher.shutdown(); mixPrefetcher?.shutdown()
        readAhead?.stop(); readAhead = null; FileParts.clearAll()
        downloads.shutdownNow()
        // Peerflix: se borra lo bajado y se apaga el torrent (nada queda conectado al salir)
        if (isFinishing) BgThread { Torrent.release() }.start()
        if (isFinishing) Telegram.release()
        super.onDestroy()
    }
}
