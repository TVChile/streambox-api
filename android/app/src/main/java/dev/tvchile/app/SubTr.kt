package dev.tvchile.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * El texto en inglés pasado al español latino, cuando nadie lo tiene en español (29-12, el usuario con «Mr. Bean»: «¿Y los subt
 * Español?»). Lo traduce la API de a [PIECE] frases y queda guardado para todos los equipos; aquí solo se pide lo que se está
 * viendo y los próximos [AHEAD] s, de a dos pedazos: salir a la mitad no gasta la película entera.
 */
class SubTr(val cues: List<SubSync.Cue>, private val ask: (List<String>) -> JSONObject?) {
    private val out = arrayOfNulls<String>(cues.size)
    private val state = IntArray(cues.size / PIECE + 1) // 0 falta, 1 pidiéndose, 2 listo
    private val fails = IntArray(state.size)
    private val again = LongArray(state.size)
    private var going = 0
    /** Se acabó lo gratis del día en la API: hoy no hay más. */
    @Volatile var off = false; private set

    fun text(i: Int): String? = out[i]
    /** ¿Ya está lo que toca en [t] (hora del texto)? Null = no se pudo. */
    @Synchronized fun ready(t: Double): Boolean? { val p = at(t); return if (state[p] == 2) true else if (off || fails[p] >= 3) null else false }
    private fun at(t: Double): Int { var lo = 0; var hi = cues.size; while (lo < hi) { val m = (lo + hi) ushr 1; if (cues[m].e <= t) lo = m + 1 else hi = m }; return minOf(lo, cues.size - 1).coerceAtLeast(0) / PIECE }

    @Synchronized fun want(t: Double) {
        var p = at(t); val now = android.os.SystemClock.elapsedRealtime()
        while (!off && going < 2 && p * PIECE < cues.size && (p == at(t) || cues[p * PIECE].s < t + AHEAD)) {
            if (state[p] == 0 && fails[p] < 3 && now >= again[p]) { state[p] = 1; going++; load(p) }
            p++
        }
    }
    private fun load(p: Int) = Bg.thread("subs-traduce") {
        val from = p * PIECE; val part = cues.subList(from, minOf(from + PIECE, cues.size))
        val r = runCatching { ask(part.map { it.text }) }.getOrNull(); val a: JSONArray? = r?.optJSONArray("t")
        synchronized(this) {
            going--
            if (a != null && a.length() == part.size) { for (i in part.indices) out[from + i] = a.optString(i).replace(Regex(" *// *"), "\n"); state[p] = 2 }
            else { state[p] = 0; fails[p]++; again[p] = android.os.SystemClock.elapsedRealtime() + 2000; if (r?.optBoolean("off") == true) off = true }
        }
    }
    companion object { const val PIECE = 24; const val AHEAD = 300.0 }
}
