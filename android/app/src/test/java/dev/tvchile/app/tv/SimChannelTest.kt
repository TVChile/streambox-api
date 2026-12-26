package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Canal simulado 24/7 (29-11): con el reloj se sabe qué capítulo va y en qué segundo; la vuelta se repite; cualquier
// equipo calcula lo mismo
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SimChannelTest {
    private val json = """{"epoch":1000000,"items":[
        {"s":1,"e":1,"t":"Uno","dur":60000,"url":"https://x/1.m3u8"},
        {"s":1,"e":2,"t":"Dos","dur":30000,"play":"/v1/series/tt1/play/1/2"},
        {"s":1,"e":3,"t":"Tres","dur":90000,"url":"https://x/3.m3u8"}]}"""

    @Test fun capituloYSegundoSegunElReloj() {
        val s = assertNotNullAndGet(SimChannel.parse(json))
        assertEquals(180000L, s.total)
        assertEquals(0 to 0L, SimChannel.locate(s, 1000000))
        assertEquals(0 to 59999L, SimChannel.locate(s, 1000000 + 59999))
        assertEquals(1 to 0L, SimChannel.locate(s, 1000000 + 60000))
        assertEquals(2 to 5000L, SimChannel.locate(s, 1000000 + 95000))
        // da la vuelta y también funciona antes del comienzo
        assertEquals(0 to 10000L, SimChannel.locate(s, 1000000 + 180000 + 10000))
        assertEquals(2 to 80000L, SimChannel.locate(s, 1000000 - 10000))
    }

    @Test fun direcciones() {
        assert(SimChannel.isSim("sim:heidi")); assert(SimChannel.isSim("SIM:Heidi"))
        assert(!SimChannel.isSim("https://x/sim:heidi.m3u8"))
        assertEquals("heidi", SimChannel.nameOf("sim:Heidi"))
    }

    // Mundo Natural (29-11): capítulos de NetMirror en la grilla y su lista con solo el audio latino
    @Test fun capitulosDeNetMirror() {
        val s = assertNotNullAndGet(SimChannel.parse("""{"epoch":0,"items":[{"t":"Uno","dur":1000,"nm":"80988075"}]}"""))
        assertEquals("80988075", s.items[0].nm)
        val master = "#EXTM3U\r\n" +
            "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"Spanish\",LANGUAGE=\"es\",URI=\"https://s/es.m3u8\"\n" +
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"2. English\",DEFAULT=YES,URI=\"https://a/1.m3u8\"\n" +
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"spa\",NAME=\"3. Spanish\",DEFAULT=NO,URI=\"https://a/2.m3u8\"\n" +
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"spa\",NAME=\"4. Spanish\",DEFAULT=NO,URI=\"https://a/3.m3u8\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=600000,AUDIO=\"aac\",RESOLUTION=1280x720,SUBTITLES=\"subs\",CLOSED-CAPTIONS=NONE\n" +
            "https://v/720p.m3u8\n"
        val out = SimMaster.onlyLatino(master, "3. Spanish")
        assertEquals(1, Regex("TYPE=AUDIO").findAll(out).count())
        assert(out.contains("NAME=\"3. Spanish\",DEFAULT=YES")) { out }
        assert(!out.contains("SUBTITLES")) { out }
        assert(out.contains("https://v/720p.m3u8"))
        // Sin la pista pedida, la lista queda tal cual
        assertEquals(master, SimMaster.onlyLatino(master, "9. Nada"))
        // Solo la calidad más alta (30-11)
        val two = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=854x480\nhttps://v/480.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=900000,AVERAGE-BANDWIDTH=1,RESOLUTION=1920x1080\nhttps://v/1080.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=1280x720\nhttps://v/720.m3u8\n"
        val best = SimMaster.bestOnly(two)
        assert(best.contains("https://v/1080.m3u8") && !best.contains("480.m3u8") && !best.contains("720.m3u8")) { best }
    }

    // 26-12 (Candy Candy se cortaba): el capítulo en archivo va por la fuente de varias conexiones; lo demás, por la normal
    @Test fun capituloEnArchivoVaPorPartes() {
        val used = ArrayList<String>()
        fun src(name: String) = androidx.media3.datasource.DataSource.Factory { object : androidx.media3.datasource.BaseDataSource(true) {
            private var u: android.net.Uri? = null
            override fun open(d: androidx.media3.datasource.DataSpec): Long { used.add(name + " " + d.uri.lastPathSegment); u = d.uri; return 0 }
            override fun read(b: ByteArray, o: Int, l: Int) = -1
            override fun getUri() = u
            override fun close() {}
        } }
        SimMaster.file("https://archive.test/CDY-010.mp4"); SimMaster.file("https://video.test/main.m3u8")
        val ds = SimMaster.wrap(src("normal"), src("partes")).createDataSource()
        for (u in listOf("https://archive.test/CDY-010.mp4", "https://video.test/main.m3u8", "https://otro.test/x.mp4")) {
            ds.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse(u))); ds.close()
        }
        assertEquals(listOf("partes CDY-010.mp4", "normal main.m3u8", "normal x.mp4"), used)
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }
}
