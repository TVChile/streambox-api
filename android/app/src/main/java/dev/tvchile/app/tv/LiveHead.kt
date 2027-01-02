package dev.tvchile.app.tv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

// Comienzo de un canal listo en la memoria (02-01-2027, el usuario: «busca la forma a full de que carguen prácticamente
// instantáneo los canales tipo Mega 2, Mega Tiempo y Meganoticias, que se sacan de la web»).
//
// Los reportes: con el enlace ya guardado (0,02–0,1 s) Mega 2 tardaba igual 0,7–3,8 s. Lo que faltaba iba en fila y cada
// paso es un viaje a los servidores de mdstrm.com: la lista principal (con cada permiso nuevo es otra dirección, así que
// la recordada no servía; 0,3–1,2 s), la lista de la PRIMERA calidad, la de la calidad que de verdad se ve y recién ahí el
// primer trozo (1,2–2 s más). Y los canales mega: y page: quedaban fuera de la precarga liviana (LivePreheat).
//
// Aquí se baja antes lo mismo que va a pedir el reproductor, en otro hilo: la lista principal, la lista de la calidad con
// que va a partir y el comienzo del trozo por el que empieza un vivo (~2 s de video; el resto lo pide el reproductor
// mientras ya se ve). Al abrir el canal todo eso sale de la memoria y solo queda encender el decodificador. Si algo no
// calza (otra calidad, lista vieja) simplemente no se usa y se pide como siempre.
//
// Consumo: 0 API. Al servidor del canal, los mismos pedidos que al abrirlo; el trozo (≤ 1,5 MB) solo del canal que se está
// marcando o del siguiente, y como mucho 1 minuto (LivePreheat). En memoria, 3 trozos como mucho (≤ 4,5 MB).
@OptIn(UnstableApi::class)
object LiveHead {
    const val LIST_MS = 24_000L // una lista guardada sirve hasta esto (o menos, si el canal guarda poco: [ttl])
    private const val SEG_SECONDS = 2.2
    private const val SEG_MIN = 256 * 1024
    private const val SEG_MAX = 1536 * 1024

    class L(val text: ByteArray, val final: String, val at: Long, val ttl: Long)
    /** Comienzo de un trozo; [total] = largo del trozo entero, o -1 si el servidor no lo dijo. */
    class S(val bytes: ByteArray, val total: Long, val at: Long)
    private val lists = LinkedHashMap<String, L>()
    private val segs = LinkedHashMap<String, S>()
    private val now get() = System.nanoTime() / 1_000_000

    @Synchronized fun clear() { lists.clear(); segs.clear() }

    // ---------- Leer las listas ----------
    class Variant(val info: String, val uri: String, val bw: Long, val height: Int, val fps: Double)
    private val BW = Regex("[:,]BANDWIDTH=(\\d+)")
    private val RES = Regex("RESOLUTION=\\d+x(\\d+)")
    private val FPS = Regex("FRAME-RATE=([\\d.]+)")
    fun variants(master: String): List<Variant> {
        val lines = master.lines()
        return lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }.mapNotNull { i ->
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: return@mapNotNull null
            Variant(lines[i], uri, BW.find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L,
                RES.find(lines[i])?.groupValues?.get(1)?.toIntOrNull() ?: 0, FPS.find(lines[i])?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0)
        }
    }

    /**
     * La calidad con que va a partir el reproductor: la misma cuenta de Media3 (la más alta que quepa en el 75 % de lo que se
     * mide de internet; si ninguna cabe, la más baja) con los topes de En vivo (nunca bajo 480p; [light] = 720p y 30 fps).
     */
    fun startVariant(master: String, bps: Long, light: Boolean): Variant? {
        val all = variants(master)
        val max = all.filter { !light || (it.height <= 720 && it.fps <= 30.0) }.ifEmpty { all }
        val ok = max.filter { it.height == 0 || it.height >= 480 }.ifEmpty { max }
        return ok.filter { it.bw <= bps * 0.75 }.maxByOrNull { it.bw } ?: ok.minByOrNull { it.bw }
    }

    private val URI_ATTR = Regex("URI=\"([^\"]*)\"")
    /** La lista con todas sus direcciones completas (así vale aunque el servidor haya redirigido). */
    fun absolute(text: String, base: String): String = text.lines().joinToString("\n") { l ->
        when {
            l.isBlank() -> l
            l.startsWith("#") -> if (l.contains("URI=\"")) l.replace(URI_ATTR) { "URI=\"" + UriUtil.resolve(base, it.groupValues[1]) + "\"" } else l
            else -> UriUtil.resolve(base, l.trim())
        }
    }

    /**
     * La lista principal con la calidad de partida PRIMERO: el reproductor siempre baja la lista de la primera y, si después
     * elige otra, baja otra más (un viaje de más al servidor en cada apertura). No se quita ninguna calidad.
     */
    fun startFirst(master: String, bps: Long, light: Boolean): String {
        val v = startVariant(master, bps, light) ?: return master
        val lines = master.lines().toMutableList()
        val first = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
        val i = lines.indices.firstOrNull { k -> lines[k] == v.info && lines.drop(k + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() == v.uri } ?: return master
        if (i <= first) return master
        val u = (i + 1 until lines.size).first { lines[it].isNotBlank() && !lines[it].startsWith("#") }
        val uri = lines.removeAt(u); val info = lines.removeAt(i)
        lines.add(first, uri); lines.add(first, info)
        return lines.joinToString("\n")
    }

    class Media(val segs: List<Pair<String, Double>>, val target: Double, val hold: Double?, val live: Boolean, val plain: Boolean)
    private val HOLD = Regex("[:,]HOLD-BACK=([\\d.]+)")
    fun media(text: String, base: String): Media? {
        if (!text.startsWith("#EXTM3U") || text.contains("#EXT-X-STREAM-INF")) return null
        val out = ArrayList<Pair<String, Double>>(); var d = 0.0; var target = 0.0; var hold: Double? = null
        for (l in text.lineSequence()) {
            if (l.startsWith("#EXTINF:")) d = l.substring(8).substringBefore(',').trim().toDoubleOrNull() ?: 0.0
            else if (l.startsWith("#EXT-X-TARGETDURATION:")) target = l.substring(22).trim().toDoubleOrNull() ?: 0.0
            else if (l.startsWith("#EXT-X-SERVER-CONTROL")) hold = HOLD.find(l)?.groupValues?.get(1)?.toDoubleOrNull()
            else if (l.isNotBlank() && !l.startsWith("#")) { out += UriUtil.resolve(base, l.trim()) to d; d = 0.0 }
        }
        // Trozos por rango o listas de baja latencia: no se adelantan
        val plain = !text.contains("#EXT-X-BYTERANGE") && !text.contains("#EXT-X-PART") && !text.contains("#EXT-X-MAP") && !text.contains("#EXT-X-START")
        return Media(out, target, hold, !text.contains("#EXT-X-ENDLIST"), plain)
    }

    /** El trozo por el que parte un vivo: el que contiene «final de la lista menos 3 veces la duración de un trozo». */
    fun startSegment(m: Media): Int {
        val total = m.segs.sumOf { it.second }
        val at = (total - (m.hold ?: (m.target * 3))).coerceAtLeast(0.0)
        var t = 0.0; var i = 0
        for ((k, s) in m.segs.withIndex()) { if (t <= at + 0.0005) i = k; t += s.second }
        return i
    }
    /** Hasta cuándo sirve esa lista: el trozo por el que parte no puede estar por salir de lo que guarda el servidor. */
    fun ttl(m: Media): Long {
        val before = m.segs.sumOf { it.second } - (m.hold ?: (m.target * 3))
        return (before * 600).toLong().coerceIn(1_500L, LIST_MS)
    }

    // ---------- Guardar y entregar ----------
    /** [fetch] baja una dirección: (dirección, máximo de bytes o 0 = entera) → contenido, dirección final y largo total (-1 si no se sabe) */
    class Got(val bytes: ByteArray, val final: String, val total: Long)

    /** Guarda la lista [text] de [url]; devuelve lo leído, o null si no es la lista de un vivo que se pueda adelantar. */
    fun putList(url: String, text: String, final: String): Media? {
        val m = media(text, final) ?: return null
        if (!m.live || !m.plain || m.segs.isEmpty()) return null
        synchronized(this) {
            lists.remove(url); lists[url] = L(absolute(text, final).toByteArray(), final, now, ttl(m))
            while (lists.size > 5) lists.remove(lists.keys.first())
        }
        return m
    }

    /** Baja la lista de [variantUrl] y, con [withSeg], el comienzo del trozo por el que parte ([bw] = lo que pide esa calidad). */
    fun prepare(variantUrl: String, bw: Long, withSeg: Boolean, fetch: (String, Int) -> Got) {
        val g = fetch(variantUrl, 0)
        val m = media(String(g.bytes), g.final) ?: return
        if (!m.live || !m.plain || m.segs.isEmpty()) return
        // La lista se entrega recién con su trozo listo: las dos cosas van juntas
        if (withSeg) {
            val u = m.segs[startSegment(m)].first
            if (synchronized(this) { segs[u] } == null) runCatching {
                val s = fetch(u, (bw / 8 * SEG_SECONDS).toInt().coerceIn(SEG_MIN, SEG_MAX))
                if (s.bytes.isNotEmpty()) synchronized(this) {
                    segs[u] = S(s.bytes, s.total, now)
                    while (segs.size > 3) segs.remove(segs.keys.first())
                }
            }
        }
        putList(variantUrl, String(g.bytes), g.final)
    }

    @Synchronized fun hasList(url: String): Boolean = lists[url]?.let { now - it.at < it.ttl } == true
    /** La lista guardada de [url], UNA vez (la siguiente el reproductor la pide al servidor: el canal avanza). */
    @Synchronized fun takeList(url: String): L? = lists.remove(url)?.takeIf { now - it.at < it.ttl }
    @Synchronized fun takeSeg(url: String): S? = segs.remove(url)?.takeIf { now - it.at < 90_000L }
    @Synchronized internal fun segCount() = segs.size

    fun wrap(up: DataSource.Factory): DataSource.Factory = DataSource.Factory { Src(up.createDataSource()) }

    // Entrega lo guardado; cuando se acaba el comienzo del trozo, sigue con el servidor desde ese byte
    private class Src(private val up: DataSource) : DataSource {
        private var mem: ByteArray? = null
        private var pos = 0
        private var uri: Uri? = null
        private var rest: DataSpec? = null // lo que falta del trozo, si falta
        private var upOpen = false
        override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
        override fun open(spec: DataSpec): Long {
            mem = null; rest = null; pos = 0; uri = spec.uri
            if (spec.position == 0L && spec.length == C.LENGTH_UNSET.toLong() && spec.httpBody == null) {
                val u = spec.uri.toString()
                takeList(u)?.let { mem = it.text; uri = Uri.parse(it.final); return it.text.size.toLong() }
                takeSeg(u)?.let { s ->
                    mem = s.bytes
                    if (s.total < 0 || s.total > s.bytes.size) rest = spec.buildUpon().setPosition(s.bytes.size.toLong()).build()
                    return if (s.total >= 0) s.total else C.LENGTH_UNSET.toLong()
                }
            }
            upOpen = true
            return up.open(spec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val m = mem ?: return up.read(buffer, offset, length)
            if (pos < m.size) {
                val n = minOf(length, m.size - pos)
                System.arraycopy(m, pos, buffer, offset, n); pos += n
                return n
            }
            val r = rest ?: return C.RESULT_END_OF_INPUT
            rest = null; upOpen = true
            up.open(r)
            mem = null
            return up.read(buffer, offset, length)
        }
        override fun getUri(): Uri? = if (upOpen) up.uri ?: uri else uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (upOpen) up.responseHeaders else emptyMap()
        override fun close() { mem = null; rest = null; if (upOpen) { upOpen = false; up.close() } }
    }
}
