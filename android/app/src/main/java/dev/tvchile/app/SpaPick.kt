package dev.tvchile.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import dev.tvchile.app.tv.Api
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ¿Cuál «Spanish» de NetMirror es la latina? (07-12, el usuario con Shrek Tercero: «en NetMirror no es español
 * latino, sino España»).
 *
 * NetMirror a veces trae DOS pistas «Spanish» (mismo idioma `spa`, nombres «24. Spanish» y «25. Spanish») y la lista
 * no dice cuál es de España; el orden cambia de un título a otro (Shrek Tercero: la 2.ª es la latina; Shrek 2: la 1.ª).
 * Se resuelve escuchándolas, una vez por título para todos los equipos:
 *  1. lo ya sabido en el equipo (prefs `spapick`);
 *  2. si no, se le pregunta a la API (`GET /v1/spapick`, lo que decidió otro equipo);
 *  3. si nadie sabe, de fondo se bajan ~90 s de cada pista (3 trozos en 3 puntos del título; el audio del .ts se pasa
 *     a AAC suelto) y se mandan a la API (`POST /v1/spapick`), que los pasa a texto con Workers AI y cuenta palabras de
 *     España («vosotros», «os», «queréis»…) y latinas («ustedes», «les presento», «papás»…). Mientras tanto se usa la
 *     1.ª y, apenas llega la respuesta, el reproductor cambia solo a la buena (si no se eligió otra a mano).
 * Las pistas se reconocen por su número en la dirección (`/a/<n>/`), no por el nombre.
 * Consumo: 1 GET a la API por título la 1.ª vez en el equipo; la 1.ª vez en toda la casa además ~1,5 MB bajados de
 * NetMirror (sus trozos de audio, del CDN, no de su API) y 1 POST. Nada a la cuenta de nadie.
 */
object SpaPick {
    private const val TAG = "SpaPick"
    private val TRACK = Regex("""/a/(\d+)/""")
    private val FILES = Regex("""/files/([^/]+)/""")
    private var prefs: SharedPreferences? = null
    private val mem = ConcurrentHashMap<String, String>() // id del título → número de la pista latina
    private val pending = ConcurrentHashMap<String, CountDownLatch>()

    /** Una pista «Spanish» candidata: su nombre en la lista y su dirección. */
    class Cand(val name: String, val uri: String) { val num: String? = TRACK.find(uri)?.groupValues?.get(1) }

    fun init(ctx: Context) {
        if (prefs == null) prefs = ctx.applicationContext.getSharedPreferences("spapick", Context.MODE_PRIVATE)
    }

    fun idOf(url: String?): String? = url?.let { FILES.find(it)?.groupValues?.get(1) }

    private fun saved(id: String): String? = mem[id] ?: prefs?.getString("lat:$id", null)?.also { mem[id] = it }

    private fun save(id: String, num: String, name: String?) {
        mem[id] = num
        if (name != null) names[id] = name
        val e = prefs?.edit() ?: return
        e.putString("lat:$id", num)
        if (name != null) e.putString("name:$id", name)
        e.apply()
    }
    private val names = ConcurrentHashMap<String, String>()

    /** Nombre (en la lista) de la latina ya sabida para el video [url], o null si no se sabe todavía. */
    fun known(url: String?): String? {
        val id = idOf(url) ?: return null
        if (saved(id) == null) return null
        return names[id] ?: prefs?.getString("name:$id", null)?.also { names[id] = it }
    }

    fun isPending(url: String?): Boolean = idOf(url)?.let { pending.containsKey(it) } == true

    /** Espera (desde un hilo de fondo) a que se decida la latina de [url]; su nombre en la lista, o null. */
    fun await(url: String?, ms: Long): String? {
        val id = idOf(url) ?: return null
        pending[id]?.await(ms, TimeUnit.MILLISECONDS)
        return known(url)
    }

    /**
     * Elige la latina entre varias [cands]. Devuelve el nombre si ya se sabe (equipo o API); si no, deja la revisión
     * andando de fondo y devuelve null (el que llama usa la primera mientras tanto).
     */
    fun choose(ott: String, url: String, cands: List<Cand>, headers: Map<String, String>): String? {
        val id = idOf(url) ?: return null
        if (cands.size < 2 || cands.any { it.num == null }) return null
        saved(id)?.let { n -> cands.firstOrNull { it.num == n }?.let { save(id, n, it.name); return it.name } }
        // Lo que ya decidió otro equipo (respuesta chica, en memoria de la API)
        val api = runCatching { apiGet("$ott:$id") }.getOrNull()
        if (api != null) {
            val lat = api.optString("lat").takeIf { it.isNotEmpty() && it != "null" }
            if (lat != null) {
                val name = cands.firstOrNull { it.num == lat }?.name
                save(id, lat, name)
                return name
            }
            // La API ya lo escuchó y no pudo decidir: no se repite (vuelve a intentarlo a los 7 días)
            if (api.optBoolean("known")) return null
        }
        if (pending.containsKey(id)) return null
        val latch = CountDownLatch(1)
        if (pending.putIfAbsent(id, latch) != null) return null
        BgThread {
            try {
                val tracks = JSONObject()
                for (c in cands) {
                    val audio = sample(c.uri, headers)
                    if (audio.size < 20_000) return@BgThread
                    tracks.put(c.num!!, Base64.encodeToString(audio, Base64.NO_WRAP))
                }
                val r = apiPost(JSONObject().put("k", "$ott:$id").put("tracks", tracks).toString())
                val lat = r.optString("lat").takeIf { r.optBoolean("ok") && it.isNotEmpty() && it != "null" }
                if (lat != null) save(id, lat, cands.firstOrNull { it.num == lat }?.name)
            } catch (e: Throwable) {
                android.util.Log.w(TAG, "no se pudo revisar: ${e.message}")
            } finally {
                pending.remove(id)
                latch.countDown()
            }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
        return null
    }

    // ~90 s de audio: 3 trozos seguidos en el 25 %, el 50 % y el 75 % del título
    private fun sample(listUrl: String, headers: Map<String, String>): ByteArray {
        val list = String(get(listUrl, headers), Charsets.UTF_8)
        val segs = list.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        if (segs.size < 6) return ByteArray(0)
        val out = ByteArrayOutputStream()
        val picks = LinkedHashSet<Int>()
        for (f in listOf(0.25, 0.5, 0.75)) { val s = (segs.size * f).toInt(); for (k in 0 until 3) if (s + k < segs.size) picks += s + k }
        for (i in picks) {
            val b = get(URL(URL(listUrl), segs[i]).toString(), headers)
            out.write(if (b.isNotEmpty() && b[0] == 0x47.toByte()) tsToAdts(b) else b)
        }
        return out.toByteArray()
    }

    /** El audio que va dentro de un .ts (paquetes de 188 bytes con PES), sacado tal cual: AAC con cabeceras ADTS. */
    fun tsToAdts(ts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(ts.size)
        val audioPids = HashSet<Int>()
        var i = 0
        while (i + 188 <= ts.size) {
            if (ts[i] != 0x47.toByte()) { i++; continue }
            val pusi = ts[i + 1].toInt() and 0x40 != 0
            val pid = ((ts[i + 1].toInt() and 0x1F) shl 8) or (ts[i + 2].toInt() and 0xFF)
            val afc = (ts[i + 3].toInt() shr 4) and 3
            var p = i + 4
            if (afc == 2 || afc == 0) { i += 188; continue }
            if (afc == 3) p += 1 + (ts[p].toInt() and 0xFF)
            val end = i + 188
            if (p < end) {
                if (pusi && p + 9 <= end && ts[p] == 0.toByte() && ts[p + 1] == 0.toByte() && ts[p + 2] == 1.toByte()) {
                    val sid = ts[p + 3].toInt() and 0xFF
                    if (sid in 0xC0..0xDF) {
                        audioPids += pid
                        val hl = ts[p + 8].toInt() and 0xFF
                        val start = p + 9 + hl
                        if (start < end) out.write(ts, start, end - start)
                    } else audioPids -= pid
                } else if (pid in audioPids) out.write(ts, p, end - p)
            }
            i += 188
        }
        return out.toByteArray()
    }

    private fun get(u: String, headers: Map<String, String>): ByteArray {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 20000
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    private fun apiUrl(extra: String): String {
        val key = Api.key()
        return Api.base().trimEnd('/') + "/v1/spapick?" + (if (key.isNotEmpty()) "key=" + URLEncoder.encode(key, "UTF-8") + "&" else "") + extra
    }

    private fun apiGet(k: String): JSONObject? {
        if (Api.base().isEmpty()) return null
        val c = URL(apiUrl("k=" + URLEncoder.encode(k, "UTF-8"))).openConnection() as HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 3000
        return try {
            if (c.responseCode != 200) null else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }

    private fun apiPost(body: String): JSONObject {
        val c = URL(apiUrl("")).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 15000; c.readTimeout = 90000
        c.setRequestProperty("Content-Type", "application/json")
        return try {
            c.outputStream.use { it.write(body.toByteArray()) }
            val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            JSONObject(text.ifEmpty { "{}" })
        } finally { c.disconnect() }
    }
}
