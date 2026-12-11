package dev.tvchile.app.tv

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody

// 11-12 (el usuario: «sigue pegándose» con la 1.9.425). Los reportes `vivo-trabado` de la TV box de Entel: cuando TVN
// se pega, la caja no logra conectarse con NINGÚN servidor de video de GTD durante 18–40 s (unos no contestan, otros
// responden «no» con 403): es el camino entre la caja y GTD, no un servidor (por eso pedirle a un hermano no sirvió:
// «cambios 0»). Lo único que tapa eso desde la app es tener guardado más video que lo que dura el corte. Lo que se
// puede guardar es lo que hay entre donde va el reproductor y el FINAL de la lista del servidor.
//
// Hasta la 1.9.425 el colchón era «20 s detrás del vivo» (`setTargetOffsetMs`), pero el reproductor cuenta ese «vivo»
// con el reloj (la hora de cada trozo, `#EXT-X-PROGRAM-DATE-TIME`), y el final de la lista ya va ~5–12 s atrasado
// respecto del reloj: en la práctica quedaban guardados ~12 s (reporte: 24,5 s «detrás del vivo» y el video llegó por
// última vez 12 s antes de pegarse). Ahora el colchón se mide desde el final de la lista: a cada lista de un canal de
// GTD se le pone `#EXT-X-SERVER-CONTROL:HOLD-BACK=45` (lo que el estándar HLS llama «distancia mínima al final de la
// lista»; el reproductor parte ahí y, con velocidad fija 1x, se queda a esa distancia), sin pasar de lo que de verdad
// trae la lista (su largo menos 2 trozos, para no partir en un trozo que el servidor ya va a sacar). Así se guardan
// ~45 s de video (≈ 21 MB en TVN; el tope de memoria de En vivo es 32 MB) y un corte de hasta ~45 s no se nota.
// El canal se ve ~50 s detrás de la señal en directo. 0 peticiones: solo se reescribe la lista que ya llegó.
object LiveCushion {
    const val WANT_MS = 45_000L
    private const val MAX_BYTES = 512 * 1024L

    /** Lo último que se vio (para los reportes): largo de la lista, duración de un trozo y el colchón que se puso. */
    @Volatile var lastListMs = -1L; private set
    @Volatile var lastTargetMs = -1L; private set
    @Volatile var lastHoldMs = -1L; private set

    fun applies(host: String) = host.equals("gtd.cl", true) || host.endsWith(".gtd.cl", true)

    /** La lista de un canal en vivo con el colchón puesto, o null si no se toca (no es una lista de trozos, terminó,
     *  o es tan corta que no se gana nada frente a lo de siempre: 3 trozos). */
    fun rewrite(text: String): String? {
        if (!text.startsWith("#EXTM3U") || !text.contains("#EXTINF") || text.contains("#EXT-X-ENDLIST")) return null
        val lines = text.lines()
        var total = 0.0
        var target = 0.0
        for (l in lines) {
            if (l.startsWith("#EXTINF:")) total += l.substring(8).substringBefore(',').trim().toDoubleOrNull() ?: 0.0
            else if (l.startsWith("#EXT-X-TARGETDURATION:")) target = l.substring(22).trim().toDoubleOrNull() ?: 0.0
        }
        if (target <= 0.0 || total <= 0.0) return null
        val hold = minOf(WANT_MS / 1000.0, total - 2 * target)
        lastListMs = (total * 1000).toLong(); lastTargetMs = (target * 1000).toLong()
        if (hold <= 3 * target) { lastHoldMs = 0; return null }
        lastHoldMs = (hold * 1000).toLong()
        val tag = "HOLD-BACK=" + secs(lastHoldMs)
        val hasControl = lines.any { it.startsWith("#EXT-X-SERVER-CONTROL") }
        val out = StringBuilder(text.length + 48)
        for ((i, l) in lines.withIndex()) {
            when {
                // Un comienzo fijado por el servidor le ganaría al colchón: se quita (solo en las listas de GTD)
                l.startsWith("#EXT-X-START") -> continue
                l.startsWith("#EXT-X-SERVER-CONTROL") -> {
                    val attrs = l.substringAfter(':', "").split(',').map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("HOLD-BACK=") }
                    out.append("#EXT-X-SERVER-CONTROL:").append((attrs + tag).joinToString(",")).append('\n')
                }
                else -> {
                    if (i == lines.lastIndex && l.isEmpty()) break
                    out.append(l).append('\n')
                    if (i == 0 && !hasControl) out.append("#EXT-X-SERVER-CONTROL:").append(tag).append('\n')
                }
            }
        }
        return out.toString()
    }

    private fun secs(ms: Long): String = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

    /** En el cliente de En vivo (`Net.liveClient`): reescribe las listas de trozos de GTD al llegar. */
    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val resp = chain.proceed(req)
        val url = resp.request().url()
        if (!applies(url.host()) || req.method() != "GET" || req.header("Range") != null || resp.code() != 200 ||
            !url.encodedPath().endsWith(".m3u8", true) || resp.header("Content-Encoding") != null) return@Interceptor resp
        val body = resp.body() ?: return@Interceptor resp
        if (body.contentLength() > MAX_BYTES) return@Interceptor resp
        val peek = try { resp.peekBody(MAX_BYTES + 1) } catch (_: Exception) { return@Interceptor resp }
        val bytes = peek.bytes()
        if (bytes.size > MAX_BYTES) return@Interceptor resp
        val out = runCatching { rewrite(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return@Interceptor resp
        body.close()
        val nb = out.toByteArray(Charsets.UTF_8)
        resp.newBuilder().body(ResponseBody.create(body.contentType(), nb))
            .header("Content-Length", nb.size.toString()).build()
    }
}
