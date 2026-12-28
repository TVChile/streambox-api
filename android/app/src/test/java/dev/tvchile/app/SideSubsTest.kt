package dev.tvchile.app

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

/** Subtítulos que la fuente entrega aparte del video (28-12, «todas las fuentes, todos sus subtítulos»). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SideSubsTest {
    @Test fun paginaDeVimeos() {
        // Como los trae Vimeos (El club de la pelea, 28-12): dos de verdad y el «Upload captions» vacío
        val html = """jwplayer("vplayer").setup({tracks:[{file:"https://s10.vimeos.net/vtt/02/00006/abc_spa.vtt",label:"Spanish",kind:"captions","default":true},{file:"https://s10.vimeos.net/vtt/02/00006/abc_eng.vtt",label:"English",kind:"captions"},{file:"/srt/empty.srt",label:"Upload captions",kind:"captions"},{file:"https://x/vtt/abc_sli.vtt",kind:"thumbnails"}],captions:{userFontScale:1,color:\'#FFFFFF\'}})"""
        val s = SideSubs.inPage(html, "https://vimeos.net/embed-abc.html")
        assertEquals(listOf("es" to "Spanish", "en" to "English"), s.map { it.lang to it.label })
        assertTrue(s[0].url.endsWith("abc_spa.vtt"))
    }

    @Test fun otrasFormas() {
        assertEquals(listOf("https://h.x/s/uno.srt"), SideSubs.inPage("""<video><track kind="subtitles" src="/s/uno.srt" srclang="pt" label="Português"></video>""", "https://h.x/e/1").map { it.url })
        val j = SideSubs.fromJson(JSONObject("""{"sources":[{"url":"https://a/v.m3u8"}],"subtitles":[{"url":"https://a/sub?id=1","language":"es-419"},{"file":"https://a/en.vtt","label":"English"}],"meta":{"thumbnails":"https://a/thumbs.vtt"}}"""), null)
        assertEquals(listOf("es-419", "en"), j.map { it.lang })
        // Addons de Stremio (la lista suelta) y un mapa idioma → dirección
        assertEquals("fr", SideSubs.fromJson(JSONArray("""[{"id":"1","url":"https://a/x","lang":"fre"}]"""), null).single().lang)
        assertEquals("ja", SideSubs.fromJson(JSONObject("""{"captions":{"jpn":"https://a/j.vtt"}}"""), null).single().lang)
        assertTrue(SideSubs.inPage("""tracks:[{file:"/dl?op=get_slides&length=9133",kind:"thumbnails"}]""", "https://h.x/").isEmpty())
        assertTrue(SideSubs.fromJson(JSONObject("""{"sources":[{"url":"https://a/v.mp4","label":"1080p"}],"tracks":[]}"""), null).isEmpty())
    }

    @Test fun srtYCodificacionAntigua() {
        val v = String(SideSubs.toVtt("1\r\n00:00:01,500 --> 00:00:03,000\r\n¿Qué pasó, señor?\r\n".toByteArray(charset("windows-1252"))))
        assertTrue(v, v.startsWith("WEBVTT\n\n1\n00:00:01.500 --> 00:00:03.000\n¿Qué pasó, señor?"))
        assertEquals("WEBVTT\n\n", String(SideSubs.toVtt("<html>404</html>".toByteArray())))
    }

    // Con un reproductor de verdad: los dos salen en el panel, no se bajan hasta elegirlos y uno caído no corta el video
    @Test fun enElReproductor() {
        val res = { n: String -> javaClass.classLoader!!.getResourceAsStream("trim/$n")!!.readBytes() }
        val paths = Collections.synchronizedList(ArrayList<String>())
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val so = runCatching { srv.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { so.use { s ->
                    val path = s.getInputStream().bufferedReader().readLine().orEmpty().split(' ')[1]
                    paths += path
                    val body = when {
                        path == "/v.m3u8" -> ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n" + (0..2).joinToString("") { "#EXTINF:2.0,\nv$it.ts\n" } + "#EXT-X-ENDLIST\n").toByteArray()
                        path == "/es.vtt" -> "WEBVTT\n\n00:00.000 --> 00:05.000\nHola\n".toByteArray()
                        path.startsWith("/v") -> res(path.drop(1))
                        else -> null
                    }
                    s.getOutputStream().write("HTTP/1.1 ${if (body == null) "404 No" else "200 OK"}\r\nContent-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray() + (body ?: ByteArray(0))) } } }
            }
        }
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val base = "http://127.0.0.1:${srv.localPort}"
            val url = "$base/v.m3u8"
            SideSubs.put(url, listOf(SideSubs.Sub("$base/es.vtt", "es", "Spanish"), SideSubs.Sub("$base/caido.vtt", "en", "English")))
            val http: DataSource.Factory = DefaultHttpDataSource.Factory()
            val p = ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(ctx, MkvSeek.factory()).setDataSourceFactory(SideSubs.wrap(http, http, url))).build()
            var err: PlaybackException? = null
            val cues = ArrayList<String>()
            p.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) { err = e }
                override fun onCues(g: androidx.media3.common.text.CueGroup) { g.cues.forEach { cues += it.text.toString() } }
            })
            p.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).setSubtitleConfigurations(SideSubs.configs(url)).build())
            p.prepare()
            val loop = shadowOf(Looper.getMainLooper())
            fun until(ok: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!ok() && err == null && System.currentTimeMillis() < end) { loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(20) } }
            until { p.playbackState == Player.STATE_READY }
            assertNull("error: ${err?.message}", err)
            assertEquals(Player.STATE_READY, p.playbackState)
            // (el primero sin idioma es el de los TS sin declarar, CEA-608: lo pone Media3 siempre)
            fun side() = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).language != null }
            val text = side()
            assertEquals(listOf("es/Spanish", "en/English"), text.map { g -> g.getTrackFormat(0).let { "${it.language}/${it.label}" } })
            assertTrue(text.all { it.isTrackSupported(0) && !it.isSelected })
            assertTrue("se bajó sin elegirlo: $paths", paths.none { it.endsWith(".vtt") })
            fun pick(i: Int) { p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(side()[i].mediaTrackGroup, 0)).build() }
            pick(0)
            until { cues.isNotEmpty() }
            assertEquals("Hola", cues.firstOrNull())
            pick(1)
            until { paths.any { it == "/caido.vtt" } }
            repeat(20) { loop.idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(10) }
            assertNull("un subtítulo caído cortó el video: ${err?.message}", err)
            assertEquals(Player.STATE_READY, p.playbackState)
            p.release()
        } finally { srv.close() }
    }
}
