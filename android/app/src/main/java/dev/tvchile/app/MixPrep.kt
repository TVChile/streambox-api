package dev.tvchile.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import dev.tvchile.app.tv.LiveLight
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * Calza dos copias del mismo título (la latina que suena y otra en inglés) para que, al elegir Inglés, quede el video que se ve
 * mejor con ese sonido (PlayerActivity.langAsk). Solo a pedido. La búsqueda automática de una copia con mejor imagen (1.9.556–1.9.576)
 * se quitó el 30-12 (pedido del usuario: «pega mucho la tv y casi siempre no mejora nada»): no volver a ponerla sin que lo pida.
 */
@OptIn(UnstableApi::class)
object MixPrep {
    /** La copia latina de la que sale el sonido. */
    class Latin(val url: String, val headers: Map<String, String>, val ua: String, val audio: String?, val source: String?, val sourceId: String?)
    private const val NO = "no2: "
    // Cuántos ms más tarde va [y] que [x]: lo ya calzado (aquí o en otro equipo) o se calza ahora. Lanza [LatinMix.No] si no calzan
    private fun shift(a: Context, req: JSONObject, lat: Latin, x: LatinMix.Opened, y: LatinMix.Opened, name: String, key: String, weak: Boolean, steps: MutableList<String>, shared: () -> JSONObject?): Long {
        val id = "${name.filter { it in 'A'..'Z' || it in 'a'..'z' }.ifEmpty { "otra" }.take(20).lowercase()}:${y.dur.toInt()}"; val saved = a.getSharedPreferences("mezcla", Context.MODE_PRIVATE); val local = "3|${shareKey(req, lat, x)}|$id"
        val known = saved.getString(local, null) ?: shared()?.optString(id)?.takeIf { it.toLongOrNull() != null || it.startsWith(NO) } // los «no» de antes pedían demasiado: no valen
        if (known != null) return known.toLongOrNull()?.also { steps += "ya calzada $it ms" } ?: throw LatinMix.No(known.removePrefix(NO))
        return try { (LatinMix.offset(x, y, if (weak) 1 else 3) { steps += it } * 1000).toLong().also { keep(saved, req, lat, x, local, id, it.toString(), key) } }
        catch (e: LatinMix.No) { if (e.final) keep(saved, req, lat, x, local, id, NO + (e.message ?: "no calza"), key); throw e }
    }

    /** Dos copias ya conocidas del mismo título (la latina que suena y otra en inglés): cuánto va corrida la inglesa (ms) y si se ve mejor. */
    /** Cuánto dura una copia en inglés (segundos). Bloquea; lanza si no se puede leer o no trae inglés. */
    fun length(a: Activity, en: Latin): Double = LatinMix.open(LatinMix.Copy(en.url, OkDataSource.Factory().setUserAgent(en.ua).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8000).setReadTimeoutMs(15000).setDefaultRequestProperties(en.headers).setGate(1), null, true)).dur
    fun pair(a: Activity, req: JSONObject, lat: Latin, en: Latin, ok: () -> Boolean): Pair<Long, Boolean> {
        val weak = LiveLight.weakDevice(a)
        fun copy(l: Latin, english: Boolean) = LatinMix.Copy(l.url, VoiceScout.gate(VideoStart.wrap(a, OkDataSource.Factory().setUserAgent(l.ua).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8000).setReadTimeoutMs(20000).setDefaultRequestProperties(l.headers).setGate(1)), ok), if (english) null else SpaPick.known(l.url) ?: l.audio, english)
        val key = req.optString("key").takeIf { it.isNotEmpty() }?.let { "&key=" + URLEncoder.encode(it, "UTF-8") } ?: ""
        val e = copy(en, true); val other = FutureTask(Callable { LatinMix.open(e) }).also { t -> Bg.thread("mejor-imagen") { t.run() } }
        val x = LatinMix.open(copy(lat, false)); val y = try { other.get() } catch (z: ExecutionException) { throw z.cause ?: z }
        // Se miden mientras se calzan, no después: al elegir el idioma se espera poco (30-12)
        val had = FutureTask(Callable { LatinMix.real(copy(lat, false), 2160, if (weak) 1 else 3) }); val its = FutureTask(Callable { LatinMix.real(e, 1080, if (weak) 1 else 3) })
        if (!weak) for (t in listOf(had, its)) Bg.thread("mejor-imagen") { t.run() }
        val off = shift(a, req, lat, x, y, en.sourceId ?: en.source ?: "otra", key, weak, ArrayList()) { runCatching { call(req, "/v1/mixfit?k=" + URLEncoder.encode(shareKey(req, lat, x), "UTF-8") + key, null)?.optJSONObject("fits") }.getOrNull() }
        if (weak) { had.run(); its.run() }
        val best = runCatching { its.get() }.getOrNull(); val mine = runCatching { had.get() }.getOrNull()
        val win = best != null && mine != null && LatinMix.better(mine, best)
        if (win) startHigh(en.url, LatinMix.sizes(LatinMix.master(e)))
        return off to win
    }

    /** Parte en 1080p aunque la lista declare de más (El Exorcista decía 6,0 Mb/s y partía en 720p). */
    private fun startHigh(url: String, declared: List<Pair<Int, Int>>) { MasterTrim.startAt[url] = maxOf(6_500_000L, (declared.filter { it.first <= 1088 }.maxOfOrNull { it.second } ?: 0) + 1L) }
    /** La copia en inglés entera también parte en 1080p, salvo que su servidor aquí ya se haya visto lento (30-12: partía en 360p). */
    fun high(url: String) { if ((HostSpeed.known(url) ?: Long.MAX_VALUE) >= 5_000_000L) startHigh(url, emptyList()) }
    private fun mb(bps: Int) = "%.1f Mb/s".format(java.util.Locale.ROOT, bps / 1e6)
    private fun shareKey(req: JSONObject, lat: Latin, x: LatinMix.Opened) = "${if (req.has("season")) "series" else "movie"}/${req.optString("path").substringAfterLast('/')}${if (req.has("season")) ":${req.optInt("season")}:${req.optInt("episode")}" else ""}|${lat.sourceId ?: Uri.parse(lat.url).host}|${x.dur.toInt()}"
    private fun keep(p: android.content.SharedPreferences, req: JSONObject, lat: Latin, x: LatinMix.Opened, local: String, id: String, v: String, key: String) {
        p.edit().putString(local, v).apply()
        Bg.thread("mejor-imagen-api") { runCatching { call(req, "/v1/mixfit?$key".replace("?&", "?"), JSONObject().put("k", shareKey(req, lat, x)).put("id", id).put("v", v)) } }
    }
    private fun call(req: JSONObject, path: String, body: JSONObject?): JSONObject? {
        val c = URL(req.optString("api").trimEnd('/').ifEmpty { return null } + path).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", Prep.UA)
        return try {
            if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toString().toByteArray()) } }
            if (c.responseCode == 200) JSONObject(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)) else null
        } finally { c.disconnect() }
    }
}
