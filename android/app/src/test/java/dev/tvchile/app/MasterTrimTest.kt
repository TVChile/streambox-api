package dev.tvchile.app

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

// 05-12 (el usuario: «sigue buscando cómo hacer que reproduzca más rápido»): con NetMirror el enlace salía al instante
// pero el decodificador partía a los 4–5 s: sin CODECS en la lista, el reproductor bajaba la lista y el primer trozo de
// CADA audio (~10) antes de empezar, y preparaba con la 1.ª calidad de la lista para después cambiarla. MasterTrim deja
// el latino y el original, los subtítulos en español e inglés, y primero la calidad con que se parte
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MasterTrimTest {
    // Como la de NetMirror: sin CODECS, 6 audios con nombres numerados, muchos subtítulos y la mejor calidad primero
    private fun netmirror(base: String = "", real: Boolean = false) = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-INDEPENDENT-SEGMENTS\n")
        for ((lang, name) in listOf("en" to "English", "es" to "Spanish", "es" to "European Spanish", "fr" to "French", "de" to "German", "ja" to "Japanese", "ko" to "Korean"))
            append("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"$name\",LANGUAGE=\"$lang\",AUTOSELECT=YES,URI=\"${base}s-${name.replace(' ', '_')}.m3u8\"\n")
        val audios = listOf("eng" to "1. English", "spa" to "2. Spanish", "spa" to "3. European Spanish", "fra" to "4. French", "deu" to "5. German", "por" to "6. Portuguese")
        for ((i, a) in audios.withIndex())
            append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"${a.first}\",NAME=\"${a.second}\",DEFAULT=${if (i == 0) "YES" else "NO"},URI=\"${base}${if (real) "files/9/a/${i + 1}/${i + 1}.m3u8" else "a${i + 1}.m3u8"}\"\n")
        append("#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,AUDIO=\"aac\",SUBTITLES=\"subs\",CLOSED-CAPTIONS=NONE\n${base}v1080.m3u8\n")
        append("#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO=\"aac\",SUBTITLES=\"subs\",CLOSED-CAPTIONS=NONE\n${base}v720.m3u8\n")
        append("#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=854x480,AUDIO=\"aac\",SUBTITLES=\"subs\",CLOSED-CAPTIONS=NONE\n${base}v480.m3u8\n")
    }

    @Test fun netmirrorQuedaConLatinoYOriginal() {
        val p = MasterTrim.plan(netmirror(), "https://cdn.x/hls/master.m3u8", "2. Spanish", 1080)
        val audio = p.text.lines().filter { it.contains("TYPE=AUDIO") }
        assertEquals(p.text, 2, audio.size)
        assertTrue(audio.any { it.contains("NAME=\"2. Spanish\"") && it.contains("DEFAULT=YES") })
        assertTrue(audio.any { it.contains("NAME=\"1. English\"") && it.contains("DEFAULT=NO") })
        val subs = p.text.lines().filter { it.contains("TYPE=SUBTITLES") }.map { Regex("NAME=\"([^\"]*)\"").find(it)!!.groupValues[1] }
        assertEquals(listOf("English", "Spanish", "European Spanish", "French", "German", "Japanese", "Korean"), subs) // 28-12: todos
        // Primero la calidad con que parte (≤ 2,8 Mb/s): 720p; las demás siguen ahí
        val variants = p.text.lines().filter { it.endsWith(".m3u8") && it.startsWith("v") }
        assertEquals(listOf("v720.m3u8", "v1080.m3u8", "v480.m3u8"), variants)
        assertTrue(p.text.lines()[p.text.lines().indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") } + 1] == "v720.m3u8")
        assertEquals("https://cdn.x/hls/v720.m3u8", p.variant)
        // Sin CODECS el reproductor prepara los dos audios: los dos quedan en el disco (latino primero)
        assertEquals(listOf("https://cdn.x/hls/a2.m3u8", "https://cdn.x/hls/a1.m3u8"), p.audios)
    }

    @Test fun sinPistaDeLaFuenteBuscaElLatinoPorNombre() {
        val m = netmirror().replace("NAME=\"2. Spanish\"", "NAME=\"Latin American Spanish\"")
        val p = MasterTrim.plan(m, "https://cdn.x/m.m3u8", null, 720)
        assertEquals(listOf("1. English", "Latin American Spanish"),
            p.text.lines().filter { it.contains("TYPE=AUDIO") }.map { Regex("NAME=\"([^\"]*)\"").find(it)!!.groupValues[1] })
        assertEquals("https://cdn.x/v720.m3u8", p.variant)
    }

    @Test fun sinLatinoElAudioQuedaComoVenia() {
        // «Spanish» a secas puede ser castellano (VidRift): sin pista de la fuente no se toca el audio
        val p = MasterTrim.plan(netmirror(), "https://cdn.x/m.m3u8", null, 1080)
        assertEquals(6, p.text.lines().count { it.contains("TYPE=AUDIO") })
        assertTrue(p.text.contains("NAME=\"1. English\",DEFAULT=YES"))
    }

    @Test fun conCodecsNoCambiaNada() {
        val m = javaClass.classLoader!!.getResourceAsStream("cinecalidad/master.m3u8")!!.readBytes().toString(Charsets.UTF_8)
        val p = MasterTrim.plan(m, "https://edge1.example/hls2/x/master.m3u8", "Español", 1080)
        assertEquals(m, p.text)
        assertEquals("https://edge1.example/hls2/x/index-v1-a2.m3u8", p.variant)
        // Con CODECS el reproductor solo baja el audio elegido
        assertEquals(listOf("https://edge1.example/hls2/x/index-a2.m3u8"), p.audios)
    }

    @Test fun listaQueNoEsPrincipalPasaTalCual() {
        val m = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nseg0.ts\n#EXT-X-ENDLIST\n"
        assertEquals(m, MasterTrim.plan(m, "https://x/a.m3u8", "Latino", 1080).text)
    }

    // Con un reproductor de verdad: cuántas listas pide antes de quedar listo
    private fun run(trim: Boolean, real: Boolean = false): Pair<List<String>, String> {
        val res = { n: String -> javaClass.classLoader!!.getResourceAsStream("trim/$n")!!.readBytes() }
        val vSegs = (0..2).map { res("v$it.ts") }
        val aSegs = (0..2).map { res("a$it.ts") }
        val list = { prefix: String -> "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n" +
            (0..2).joinToString("") { "#EXTINF:2.0,\n$prefix$it.ts\n" } + "#EXT-X-ENDLIST\n" }
        val paths = Collections.synchronizedList(ArrayList<String>())
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val path = s.getInputStream().bufferedReader().readLine().orEmpty().split(' ')[1]
                    paths += path
                    val (type, body) = when {
                        path == "/master.m3u8" -> "application/vnd.apple.mpegurl" to netmirror(real = real).toByteArray()
                        path.startsWith("/files/") && path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl" to list("a").toByteArray()
                        path.startsWith("/v") && path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl" to list("v").toByteArray()
                        path.startsWith("/a") && path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl" to list("a").toByteArray()
                        path.startsWith("/s-") -> "application/vnd.apple.mpegurl" to "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nx.vtt\n#EXT-X-ENDLIST\n".toByteArray()
                        path.startsWith("/v") -> "video/mp2t" to vSegs[path.removePrefix("/v").removeSuffix(".ts").toInt()]
                        else -> "video/mp2t" to aSegs[path.substringAfterLast("/a").removeSuffix(".ts").toInt()]
                    }
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val master = "http://127.0.0.1:${srv.localPort}/master.m3u8"
            val up: DataSource.Factory = DefaultHttpDataSource.Factory()
            val p = ExoPlayer.Builder(ctx)
                .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(if (trim) MasterTrim.wrap(up, master, "2. Spanish", 1080) else up))
                .build()
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setPreferredAudioLanguages("es-419", "es", "spa").build()
            var err: PlaybackException? = null
            p.addListener(object : Player.Listener { override fun onPlayerError(e: PlaybackException) { err = e } })
            p.setMediaItem(MediaItem.fromUri(master))
            p.prepare()
            val loop = shadowOf(Looper.getMainLooper())
            val end = System.currentTimeMillis() + 15_000
            while (p.playbackState != Player.STATE_READY && err == null && System.currentTimeMillis() < end) { loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(20) }
            assertNull("error: ${err?.message}", err)
            assertEquals("no quedó listo · pedidos=$paths", Player.STATE_READY, p.playbackState)
            val audio = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.joinToString { g ->
                (0 until g.length).joinToString { i -> g.getTrackFormat(i).let { f -> "${f.label}/${f.language}/def=${f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0}" } } }
            val seen = synchronized(paths) { paths.toList() }
            p.release()
            return seen to audio
        } finally { srv.close() }
    }

    @Test fun reproductorYaNoBajaLosAudiosQueNoSeUsan() {
        // Sin el arreglo (lo de antes): una lista y un trozo de CADA audio antes de partir, y la 1.ª calidad (1080p)
        val (antes, _) = run(trim = false)
        val audiosAntes = antes.filter { Regex("^/a\\d\\.m3u8$").matches(it) }.toSet()
        assertEquals("antes debería pedir los 6 audios · $antes", 6, audiosAntes.size)
        assertTrue("antes preparaba con 1080p · $antes", "/v1080.m3u8" in antes)
        // Con el arreglo: solo el latino y el original, y la calidad con que parte (720p) sin pasar por 1080p
        val (ahora, audio) = run(trim = true)
        val audiosAhora = ahora.filter { Regex("^/a\\d\\.m3u8$").matches(it) }.toSet()
        assertEquals("pidió otros audios · $ahora", setOf("/a1.m3u8", "/a2.m3u8"), audiosAhora)
        assertFalse("preparó con 1080p · $ahora", "/v1080.m3u8" in ahora)
        assertTrue("no usó la calidad de partida · $ahora", "/v720.m3u8" in ahora)
        // (en las pruebas no hay decodificador de audio: se comprueba que queden 2 y el latino marcado por defecto)
        assertEquals("1. English/en/def=false, 2. Spanish/es/def=true", audio)
        assertTrue("pidió más cosas que antes · antes=${antes.size} ahora=${ahora.size}", ahora.size < antes.size)
    }

    // 07-12 (el usuario: «NetMirror debe mostrar todas sus pistas, lo importante es que tengan latino»): con las
    // direcciones reales de NetMirror quedan TODOS los audios y subtítulos, el latino por defecto, y con CODECS
    @Test fun netmirrorDejaTodasLasPistas() {
        val p = MasterTrim.plan(netmirror("https://cdn.x/", real = true), "https://cdn.x/m.m3u8", "2. Spanish", 1080)
        val audio = p.text.lines().filter { it.contains("TYPE=AUDIO") }
        assertEquals(p.text, 6, audio.size)
        assertTrue(audio.any { it.contains("NAME=\"2. Spanish\"") && it.contains("DEFAULT=YES") })
        assertEquals(1, audio.count { it.contains("DEFAULT=YES") })
        assertEquals(7, p.text.lines().count { it.contains("TYPE=SUBTITLES") })
        assertTrue(p.text.lines().filter { it.startsWith("#EXT-X-STREAM-INF") }.all { it.contains("CODECS=") })
        assertEquals(listOf("https://cdn.x/files/9/a/2/2.m3u8"), p.audios)
    }

    // Con un reproductor de verdad: están las 6 pistas pero solo baja la lista del audio latino (sin la demora de antes)
    @Test fun netmirrorConTodasLasPistasNoSePoneLento() {
        val (ahora, audio) = run(trim = true, real = true)
        val audios = ahora.filter { it.startsWith("/files/") && it.endsWith(".m3u8") }.toSet()
        // (sin decodificador de audio en las pruebas el reproductor toca otro; en el equipo, pickAudio deja el latino)
        assertTrue("pidió demasiados audios · $ahora", audios.size <= 1)
        assertFalse("preparó con 1080p · $ahora", "/v1080.m3u8" in ahora)
        assertEquals(audio, 6, audio.split(", ").size)
        assertTrue(audio, audio.contains("2. Spanish/es/def=true"))
    }

    // 28-12 (el usuario: «NetMirror no aparece con todos los subtítulos»): con la lista REAL de Shrek (36 subtítulos, 30
    // audios), un reproductor de verdad debe entregar todas las pistas
    private fun real() = javaClass.classLoader!!.getResourceAsStream("trim/netmirror-shrek.m3u8")!!.readBytes().toString(Charsets.UTF_8)

    private fun formats(master: String, latino: String?): List<androidx.media3.common.Format> {
        val res = { n: String -> javaClass.classLoader!!.getResourceAsStream("trim/$n")!!.readBytes() }
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val path = s.getInputStream().bufferedReader().readLine().orEmpty().split(' ')[1]
                    val k = if (path.contains("/a/")) "a" else "v"
                    val body = when {
                        path == "/master.m3u8" -> master.toByteArray()
                        path.endsWith(".m3u8") -> ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n" + (0..2).joinToString("") { "#EXTINF:2.0,\n$k$it.ts\n" } + "#EXT-X-ENDLIST\n").toByteArray()
                        else -> res(path.substringAfterLast('/'))
                    }
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body) } } }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val url = "http://127.0.0.1:${srv.localPort}/master.m3u8"
        val p = ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(MasterTrim.wrap(DefaultHttpDataSource.Factory(), url, latino, 1080))).build()
        try {
            p.setMediaItem(MediaItem.fromUri(url)); p.prepare()
            val loop = shadowOf(Looper.getMainLooper())
            val end = System.currentTimeMillis() + 15_000
            while (p.currentTracks.groups.isEmpty() && p.playerError == null && System.currentTimeMillis() < end) { loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(20) }
            assertNull("error: ${p.playerError?.cause}", p.playerError)
            return p.currentTracks.groups.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }
        } finally { p.release(); srv.close() }
    }

    @Test fun listaRealDeNetmirrorEntregaTodo() {
        val f = formats(real(), "7. Spanish")
        val text = f.filter { it.sampleMimeType?.startsWith("text/") == true || it.sampleMimeType == "application/x-media3-cues" }
        // Y con el nombre que muestra el panel del reproductor
        val a = org.robolectric.Robolectric.buildActivity(PlayerActivity::class.java).get()
        val groups = text.map { androidx.media3.common.Tracks.Group(androidx.media3.common.TrackGroup(it), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false)) }
        val m = PlayerActivity::class.java.declaredMethods.first { it.name.startsWith("trackName") && it.parameterTypes.size == 2 }.apply { isAccessible = true }
        val names = text.map { it.label to m.invoke(a, it, groups) as String? }.toMap()
        println("SUBS $names")
        assertEquals("Español (Latinoamérica)", names["Spanish"])
        assertEquals("Español (España)", names["European Spanish"])
        assertEquals("Inglés · CC", names["English [CC]"])
        assertEquals("Indonesio", names["Indonesian"])
        assertFalse("sin nombre: $names", names.values.any { it == null })
        assertEquals("nombres repetidos: $names", 36, names.values.toSet().size)
        assertEquals(36, text.size)
        assertEquals(30, f.count { it.sampleMimeType?.startsWith("audio/") == true })
    }

    @Test fun conUnSoloAudioTambienQuedanTodosLosSubtitulos() {
        val lines = real().lines()
        val one = lines.filter { !it.contains("TYPE=AUDIO") || it.contains("NAME=\"7. Spanish\"") }.joinToString("\n")
        assertEquals(36, MasterTrim.plan(one, "https://x/m.m3u8", "7. Spanish", 1080).text.lines().count { it.contains("TYPE=SUBTITLES") })
    }
}
