package dev.tvchile.app.tv

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.log10
import kotlin.math.pow

// Volumen parejo entre canales (pedido del usuario, 11-11: «que no se escuchen unos más fuertes que otros»).
// La mayoría de los canales solo se ven desde Chile (Claro, mundogo, Mega…), así que no se pueden medir desde un
// servidor: los mide la app mientras suenan. LiveGain le pasa a `add` la energía de cada trozo de 0,4 s del sonido
// ANTES del volumen (con el filtro K de la norma de volumen percibido BS.1770, el mismo que usa ffmpeg para los LUFS)
// y aquí se lleva el promedio de cada canal (y de cada enlace de respaldo, que puede sonar distinto) de los últimos
// ~10 min escuchados. Con 10 s medidos ya se usa: el canal se lleva a TARGET LUFS, de −12 a +9,5 dB (25–300 %).
// Se guarda en el equipo (SharedPreferences `liveLoud`) y, además, SE COMPARTE (pedido del usuario: «no debe solo
// guardarse en el equipo»): con 60 s medidos la app manda la medida a la API (`POST /v1/tv` `loud`, que la promedia con
// la de otros equipos) y `/v1/live` la entrega a todos en `loud`. Así un canal medido en una TV suena parejo en todas
// desde el primer segundo. Mientras este equipo no tenga 60 s propios, manda la medida compartida.
// Consumo: 1 petición por enlace a lo más cada 6 h y solo si difiere 1 LU o más de la compartida (0–1 escritura en D1).
object LiveLevel {
    const val TARGET = -18.0      // LUFS al que se llevan todos los canales
    const val MAX_UP = 9.542      // dB (300 %, el mismo tope que el volumen de /tv)
    const val MAX_DOWN = -12.0    // dB (25 %)
    const val MIN_BLOCKS = 25     // 10 s de sonido antes de empezar a corregir
    const val WINDOW = 1500       // promedio de los últimos ~10 min (bloques de 0,4 s)
    private const val GATE_ABS = -60.0   // más bajo que esto es silencio: no cuenta
    private const val GATE_REL = -20.0   // un bloque 20 LU bajo el promedio (pausa, silencio) no cuenta
    private const val MAX_KEYS = 400
    const val REPORT_BLOCKS = 150                 // 60 s propios: desde ahí manda la medida del equipo y se comparte
    private const val REPORT_EVERY_MS = 6 * 3600_000L
    private const val REPORT_DIFF = 1.0           // solo si difiere 1 LU o más de la compartida

    // Medidas compartidas (de /v1/live), por clave "id:hex"
    private val server = HashMap<String, Double>()
    private val reported = HashMap<String, Long>()
    // Quién manda la medida al servidor (se cambia en las pruebas). Corre en un hilo aparte
    @Volatile var reporter: (Int, String, Double) -> Double? = { id, hex, l -> Api.reportLoud(id, hex, l) }

    private class Stat(var e: Double, var n: Int, var chk: Int = 0)
    private val map = LinkedHashMap<String, Stat>(64, 0.75f, true)
    private var prefs: SharedPreferences? = null
    private var unsaved = 0

    // Se puede apagar en Configuración (SharedPreferences `player`, `levelOn`); sin eso, encendido
    @Volatile var enabled = true

    fun init(ctx: Context) {
        val p = ctx.getSharedPreferences("liveLoud", Context.MODE_PRIVATE)
        enabled = ctx.getSharedPreferences("player", Context.MODE_PRIVATE).getBoolean("levelOn", true)
        synchronized(this) {
            prefs = p
            map.clear()
            for (it in (p.getString("v", "") ?: "").split(';')) {
                val kv = it.split('='); if (kv.size != 2) continue
                val en = kv[1].split(','); if (en.size != 2) continue
                val e = en[0].toDoubleOrNull() ?: continue; val n = en[1].toIntOrNull() ?: continue
                if (e > 0 && n > 0) map[kv[0]] = Stat(e, n)
            }
            server.clear()
            for (it in (p.getString("s", "") ?: "").split(';')) {
                val kv = it.split('='); if (kv.size != 2) continue
                kv[1].toDoubleOrNull()?.let { v -> server[kv[0]] = v }
            }
            reported.clear()
            for (it in (p.getString("r", "") ?: "").split(';')) {
                val kv = it.split('='); if (kv.size != 2) continue
                kv[1].toLongOrNull()?.let { v -> reported[kv[0]] = v }
            }
        }
    }

    // Un canal se recuerda por su número y su enlace configurado (mega:…, page:… o la dirección): un respaldo es otro
    fun key(id: Int, url: String): String = "$id:" + Integer.toHexString(url.hashCode())
    fun key(ch: Api.Channel): String = key(ch.id, ch.url)

    fun lufs(meanSquare: Double): Double = -0.691 + 10 * log10(meanSquare)

    // Factor para el canal: la medida propia con 60 s, si no la compartida, si no la propia con 10 s
    // (null = nada todavía: se usa el volumen de /tv)
    @Synchronized fun factor(key: String): Float? {
        val s = map[key]
        if (s != null && s.n >= REPORT_BLOCKS) return gainFor(lufs(s.e))
        server[key]?.let { return gainFor(it) }
        if (s != null && s.n >= MIN_BLOCKS) return gainFor(lufs(s.e))
        return null
    }

    // Llegó la lista de canales: las medidas compartidas de cada enlace ({hex: LUFS}). Se guardan en el equipo
    // (así sirven también al abrir sin red); solo se escribe si cambió algo
    @Synchronized fun seed(id: Int, loud: org.json.JSONObject?) {
        val pre = "$id:"
        var changed = server.keys.removeAll { it.startsWith(pre) && (loud == null || !loud.has(it.substring(pre.length))) }
        if (loud != null) for (hex in loud.keys()) {
            val v = loud.optDouble(hex); if (v.isNaN()) continue
            if (server.put(pre + hex, v) != v) changed = true
        }
        if (changed) saveServer()
    }

    @Synchronized fun shared(key: String): Double? = server[key]

    fun gainFor(loud: Double): Float = 10.0.pow((TARGET - loud).coerceIn(MAX_DOWN, MAX_UP) / 20).toFloat()

    // Un bloque de 0,4 s (energía media con filtro K, sumada entre canales de audio)
    @Synchronized fun add(key: String, meanSquare: Double) {
        if (meanSquare <= 0) return
        val l = lufs(meanSquare)
        if (l < GATE_ABS) return
        val s = map[key]
        if (s == null) { map[key] = Stat(meanSquare, 1); trim(); dirty(); return }
        if (s.n >= MIN_BLOCKS && l < lufs(s.e) + GATE_REL) return
        val w = s.n.coerceAtMost(WINDOW - 1) + 1
        s.e += (meanSquare - s.e) / w
        s.n = w
        dirty()
        // Cada 60 s medidos: ¿hay que compartir la medida? (60 s propios, 6 h desde la última vez y 1 LU de diferencia)
        if (++s.chk >= REPORT_BLOCKS && s.n >= REPORT_BLOCKS) { s.chk = 0; maybeReport(key, lufs(s.e)) }
    }

    private fun maybeReport(key: String, l: Double) {
        val now = System.currentTimeMillis()
        if (now - (reported[key] ?: 0L) < REPORT_EVERY_MS) return
        server[key]?.let { if (kotlin.math.abs(it - l) < REPORT_DIFF) return }
        val i = key.indexOf(':'); if (i <= 0) return
        val id = key.substring(0, i).toIntOrNull() ?: return; val hex = key.substring(i + 1)
        reported[key] = now
        prefs?.edit()?.putString("r", reported.entries.joinToString(";") { "${it.key}=${it.value}" })?.apply()
        val rep = reporter
        Thread {
            val v = rep(id, hex, l) ?: return@Thread
            synchronized(this) { server[key] = v; saveServer() }
        }.apply { isDaemon = true }.start()
    }

    private fun saveServer() {
        prefs?.edit()?.putString("s", server.entries.joinToString(";") { "${it.key}=${it.value}" })?.apply()
    }

    @Synchronized fun clear() { map.clear(); server.clear(); reported.clear(); unsaved = 0; prefs?.edit()?.remove("v")?.remove("s")?.remove("r")?.apply() }

    // Para las pruebas
    @Synchronized fun blocks(key: String): Int = map[key]?.n ?: 0

    private fun trim() { while (map.size > MAX_KEYS) map.remove(map.keys.first()) }

    // Se guarda cada ~12 s de sonido medido (apply(): escribe en otro hilo)
    private fun dirty() {
        if (++unsaved < 30) return
        unsaved = 0
        val p = prefs ?: return
        val sb = StringBuilder()
        for ((k, s) in map) { if (sb.isNotEmpty()) sb.append(';'); sb.append(k).append('=').append(s.e).append(',').append(s.n) }
        p.edit().putString("v", sb.toString()).apply()
    }
}

// Filtro K de la norma BS.1770 (dos etapas: refuerzo de agudos + corte de graves), para cualquier frecuencia de muestreo.
// Coeficientes como en libebur128.
class KWeight(rate: Int) {
    private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
    private val c1: Double; private val c2: Double
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
    private var z1 = 0.0; private var z2 = 0.0

    init {
        var f0 = 1681.974450955533; val g = 3.999843853973347; var q = 0.7071752369554196
        var k = kotlin.math.tan(Math.PI * f0 / rate)
        val vh = 10.0.pow(g / 20); val vb = vh.pow(0.4996667741545416)
        val a0 = 1 + k / q + k * k
        b0 = (vh + vb * k / q + k * k) / a0; b1 = 2 * (k * k - vh) / a0; b2 = (vh - vb * k / q + k * k) / a0
        a1 = 2 * (k * k - 1) / a0; a2 = (1 - k / q + k * k) / a0
        f0 = 38.13547087602444; q = 0.5003270373238773
        k = kotlin.math.tan(Math.PI * f0 / rate)
        val d0 = 1 + k / q + k * k
        c1 = 2 * (k * k - 1) / d0; c2 = (1 - k / q + k * k) / d0
    }

    fun apply(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        // Segunda etapa (corte de graves, numerador 1, −2, 1), forma directa II
        val w = y - c1 * z1 - c2 * z2
        val out = w - 2 * z1 + z2
        z2 = z1; z1 = w
        return out
    }
}
