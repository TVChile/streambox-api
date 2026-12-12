package dev.tvchile.app

import android.content.Context

// Memoria de fuentes en el equipo (1.9.172, pedido del usuario 16-11: «que reproduzca de forma instantánea»).
// - Qué fuente funcionó en cada título (película o serie): la próxima vez la API la pone primera (prefer=).
// - Qué fuente NO tiene un título o episodio (NetMirror, GnulaHD o VidRift dijeron «no lo tengo» o «sin latino»):
//   durante 7 días no se le vuelve a preguntar (disabled=).
// Todo queda en el equipo (SharedPreferences «srcmem»): 0 peticiones, y menos pedidos a las fuentes que antes.
object SourceMemory {
    private const val OK_MS = 30L * 24 * 3600_000 // lo que funcionó se recuerda 30 días
    // lo que no lo tiene, 2 días (1.9.204; antes 7: «El deshielo» llegó a GnulaHD y se seguía saltando)
    private const val NO_MS = 2L * 24 * 3600_000
    private const val GNULA_FIXED_AT = 1_794_980_676_999L // 18-11: arreglo de las tarjetas de GnulaHD (1.9.205)
    private const val MAX_KEYS = 400
    // Solo estas se saltan por «no lo tiene»: las demás o ya las revisa la API o son de respaldo
    val SKIPPABLE = setOf("netmirror", "gnula", "vidrift", "cinecalidad")

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("srcmem", Context.MODE_PRIVATE)

    private fun fresh(v: String?, maxAge: Long, now: Long): String? {
        val i = v?.lastIndexOf('|') ?: return null
        if (i <= 0) return null
        val at = v.substring(i + 1).toLongOrNull() ?: return null
        return if (now - at in 0..maxAge) v.substring(0, i) else null
    }

    // La fuente que funcionó en este título (película o serie), si es reciente. La elegida a mano manda (pinned)
    fun preferred(ctx: Context, show: String, now: Long = System.currentTimeMillis()): String? =
        pinned(ctx, show, now) ?: fresh(prefs(ctx).getString("ok:$show", null), OK_MS, now)

    // 02-12 (el usuario: «cambié de fuente en una película y siguió recordando la anterior»): la fuente elegida A MANO en
    // el reproductor (botón «Fuente», modo prueba) queda fijada 30 días para el título: va primera también delante de
    // NetMirror (la API recibe pin=1). Se suelta si esa fuente dice que no lo tiene
    fun pinned(ctx: Context, show: String, now: Long = System.currentTimeMillis()): String? =
        fresh(prefs(ctx).getString("pin:$show", null), OK_MS, now)

    fun pin(ctx: Context, show: String, sourceId: String?, now: Long = System.currentTimeMillis()) {
        if (sourceId.isNullOrEmpty()) return
        val p = prefs(ctx)
        prune(p, now)
        p.edit().putString("pin:$show", "$sourceId|$now").putString("ok:$show", "$sourceId|$now").apply()
    }

    // Las fuentes que hace poco dijeron que no tienen este título/episodio
    fun skipped(ctx: Context, item: String, now: Long = System.currentTimeMillis()): List<String> {
        val p = prefs(ctx)
        return SKIPPABLE.filter { src ->
            val v = p.getString("no:$item|$src", null)
            // 1.9.205: los «GnulaHD no lo tiene» anotados antes del arreglo de sus tarjetas (18-11) eran falsos: no cuentan
            fresh(v, NO_MS, now) != null && !(src == "gnula" && (v?.substringAfter('|')?.toLongOrNull() ?: 0L) < GNULA_FIXED_AT)
        }
    }

    fun notHave(ctx: Context, item: String, sourceId: String?, now: Long = System.currentTimeMillis()) {
        if (sourceId == null || sourceId !in SKIPPABLE) return
        val p = prefs(ctx)
        prune(p, now)
        val e = p.edit().putString("no:$item|$sourceId", "1|$now")
        // La fijada a mano dijo que no lo tiene: se suelta (vuelve el orden de siempre)
        val show = item.substringBefore(':', item).let { if (it.startsWith("/")) it else item }
        if (fresh(p.getString("pin:$show", null), OK_MS, now) == sourceId) e.remove("pin:$show")
        e.apply()
    }

    // Empezó a verse: se recuerda la fuente para el título y se olvida un «no lo tiene» viejo de esa misma fuente
    fun worked(ctx: Context, show: String, item: String, sourceId: String?, now: Long = System.currentTimeMillis()) {
        if (sourceId.isNullOrEmpty()) return
        val p = prefs(ctx)
        if (fresh(p.getString("ok:$show", null), OK_MS, now) == sourceId && !p.contains("no:$item|$sourceId")) return // nada cambió: no se escribe
        prune(p, now)
        p.edit().putString("ok:$show", "$sourceId|$now").remove("no:$item|$sourceId").apply()
    }

    // 12-12: el título cambió en la API (/v1/edits): se olvida qué fuente funcionó, la fijada a mano y los «no lo tiene»
    // de sus capítulos (podían ser de otro capítulo: la serie se renumeró). paths: "/series/tt…" y "/movies/tt…"
    fun forgetTitles(ctx: Context, paths: List<String>) {
        val p = prefs(ctx)
        val gone = p.all.keys.filter { k ->
            paths.any { k == "ok:$it" || k == "pin:$it" || k.startsWith("no:$it|") || k.startsWith("no:$it:") }
        }
        if (gone.isNotEmpty()) p.edit().apply { gone.forEach { remove(it) } }.apply()
    }

    // Que no crezca sin fin: pasado el tope se borran los vencidos y, si aún sobra, los más viejos
    private fun prune(p: android.content.SharedPreferences, now: Long) {
        val all = p.all
        if (all.size < MAX_KEYS) return
        val ed = p.edit()
        val dated = all.mapNotNull { (k, v) ->
            val at = (v as? String)?.substringAfterLast('|')?.toLongOrNull() ?: return@mapNotNull k to 0L
            k to at
        }.sortedBy { it.second }
        var left = all.size
        for ((k, at) in dated) {
            val max = if (k.startsWith("ok:") || k.startsWith("pin:")) OK_MS else NO_MS
            if (now - at > max || left > MAX_KEYS * 3 / 4) { ed.remove(k); left-- }
        }
        ed.apply()
    }
}
