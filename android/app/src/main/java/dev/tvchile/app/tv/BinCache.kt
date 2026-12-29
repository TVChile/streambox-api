package dev.tvchile.app.tv

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

// Inicio y fichas guardados en el equipo en formato binario ya armado (22-11, optimización extrema), como la guía
// (Epg.writeBin, 1.9.177: 2–3 veces más rápido que leer el JSON). Antes, cada apertura leía el inicio como texto JSON
// entero (~30 KB) y lo convertía objeto por objeto; cada ficha abierta, lo mismo (10–40 KB). Ahora se lee de corrido,
// sin armar objetos JSON intermedios (menos basura para el recolector en una TV lenta). Cada archivo guarda también la
// huella (ETag) que dio la API: al renovar, la API responde «no cambió» (304) y no se lee ni se repinta nada.
// Si un archivo está dañado o es de otro formato, se lee como «no hay» (y se vuelve a pedir).
internal object BinCache {
    private const val HOME_MAGIC = 0x484F4D31 // "HOM1"
    private const val DET_MAGIC = 0x46494332 // "FIC2" (1.9.293: con la nota de cada capítulo; las «FIC1» se vuelven a pedir)
    private const val LIVE_MAGIC = 0x4C495633 // "LIV3" (27-12: + el fondo de la carga; 07-12: + el logo blanco en SVG; la «LIV1» se vuelve a pedir una vez)
    private const val ITEMS_MAGIC = 0x49544D31 // "ITM1"

    private fun DataOutputStream.s(v: String?) {
        if (v == null) { writeInt(-1); return }
        val b = v.toByteArray(Charsets.UTF_8); writeInt(b.size); write(b)
    }
    private fun DataInputStream.s(): String? {
        val n = readInt()
        if (n < 0) return null
        if (n > 4_000_000) throw java.io.IOException("dañado")
        val b = ByteArray(n); readFully(b); return String(b, Charsets.UTF_8)
    }
    private fun DataOutputStream.list(v: List<String>) { writeInt(v.size); v.forEach { s(it) } }
    private fun DataInputStream.list(): List<String> { val n = readInt(); if (n !in 0..100_000) throw java.io.IOException("dañado"); return List(n) { s() ?: "" } }
    private fun DataOutputStream.item(i: Api.Item) { s(i.id); s(i.type); s(i.title); writeInt(i.year ?: 0); s(i.poster); writeBoolean(i.posterEdited) }
    private fun DataInputStream.item() = Api.Item(s() ?: "", s() ?: "movie", s() ?: "", readInt().takeIf { it > 0 }, s(), readBoolean())
    private fun DataOutputStream.items(v: List<Api.Item>) { writeInt(v.size); v.forEach { item(it) } }
    private fun DataInputStream.items(): List<Api.Item> { val n = readInt(); if (n !in 0..100_000) throw java.io.IOException("dañado"); return List(n) { item() } }

    private inline fun write(f: File, body: DataOutputStream.() -> Unit) {
        val tmp = File(f.path + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 32 * 1024)).use { it.body() }
        if (!tmp.renameTo(f)) tmp.delete()
    }
    private inline fun <T> read(f: File, body: DataInputStream.() -> T): T? {
        if (!f.exists()) return null
        return runCatching { DataInputStream(BufferedInputStream(FileInputStream(f), 32 * 1024)).use { it.body() } }.getOrNull()
    }

    /** Filas del inicio tal como llegan (sin ordenar por tema) + su huella. */
    fun writeHome(f: File, rows: List<Api.Row>, etag: String?) = write(f) {
        writeInt(HOME_MAGIC); s(etag); writeInt(rows.size)
        for (r in rows) { s(r.title); s(r.type); s(r.id); items(r.items) }
    }
    fun readHome(f: File): Pair<String?, List<Api.Row>>? = read(f) {
        if (readInt() != HOME_MAGIC) return@read null
        val etag = s()
        val n = readInt()
        if (n !in 0..10_000) return@read null
        etag to List(n) { val t = s() ?: ""; val ty = s() ?: ""; val id = s() ?: ""; Api.Row(t, items(), ty, id) }
    }

    fun writeDetails(f: File, d: Api.Details, etag: String?) = write(f) {
        writeInt(DET_MAGIC); s(etag)
        s(d.id); s(d.type); s(d.title); writeInt(d.year ?: 0); s(d.poster); s(d.backdrop); s(d.logo); s(d.overview)
        list(d.genres); writeDouble(d.rating ?: 0.0); writeInt(d.runtime ?: 0); list(d.cast); s(d.trailer)
        writeInt(d.seasons.size)
        for (se in d.seasons) {
            writeInt(se.number); writeInt(se.episodes.size)
            for (e in se.episodes) { writeInt(e.season); writeInt(e.episode); s(e.title); s(e.overview); s(e.thumbnail); writeDouble(e.rating ?: 0.0) }
        }
        list(d.directors); s(d.age); list(d.studio); list(d.countries); s(d.language); s(d.originalTitle); s(d.released)
        list(d.creators); s(d.status); writeInt(d.episodeCount ?: 0); list(d.backdrops); s(d.backPick)
        writeBoolean(d.edited); writeBoolean(d.logoDark); items(d.related); writeBoolean(d.hasRelated)
        s(d.keyArt) // 15-12: al final (las guardadas antes no lo traen y se leen igual)
        d.soon.let { writeBoolean(it != null); if (it != null) { s(it.title); s(it.day); s(it.line); writeLong(it.at) } } // 29-12: igual, al final
    }
    fun readDetails(f: File): Pair<String?, Api.Details>? = read(f) {
        if (readInt() != DET_MAGIC) return@read null
        val etag = s()
        val id = s() ?: ""; val type = s() ?: "movie"; val title = s() ?: ""; val year = readInt().takeIf { it > 0 }
        val poster = s(); val backdrop = s(); val logo = s(); val overview = s()
        val genres = list(); val rating = readDouble().takeIf { it > 0 }; val runtime = readInt().takeIf { it > 0 }
        val cast = list(); val trailer = s()
        val ns = readInt()
        if (ns !in 0..10_000) return@read null
        val seasons = List(ns) {
            val number = readInt(); val ne = readInt()
            if (ne !in 0..100_000) throw java.io.IOException("dañado")
            Api.Season(number, List(ne) { Api.Episode(readInt(), readInt(), s() ?: "", s(), s(), readDouble().takeIf { it > 0 }) })
        }
        val directors = list(); val age = s(); val studio = list(); val countries = list(); val language = s()
        val originalTitle = s(); val released = s(); val creators = list(); val status = s()
        val episodeCount = readInt().takeIf { it > 0 }; val backdrops = list(); val backPick = s()
        val edited = readBoolean(); val logoDark = readBoolean(); val related = items(); val hasRelated = readBoolean()
        val keyArt = if (available() > 0) s() else null
        val soon = if (available() > 0 && readBoolean()) Api.Soon(s() ?: "", s() ?: "", s() ?: "", readLong()) else null
        etag to Api.Details(id, type, title, year, poster, backdrop, logo, overview, genres, rating, runtime, cast, trailer, seasons,
            directors, age, studio, countries, language, originalTitle, released, creators, status, episodeCount, backdrops,
            backPick, edited, logoDark, related, hasRelated, keyArt = keyArt, soon = soon)
    }

    // ---------- Lista de canales (1.9.277): se leía como JSON (~46 KB) en cada apertura de En vivo ----------
    // El DRM, las cabeceras y los respaldos (pocos canales los tienen) van como texto y se arman solo si están
    fun writeLive(f: File, list: List<Api.Channel>, etag: String?) = write(f) {
        writeInt(LIVE_MAGIC); s(etag); writeInt(list.size)
        for (c in list) {
            writeInt(c.id); s(c.name); s(c.category); s(c.url); s(c.logo); s(c.image); s(c.description); s(c.resolved); writeLong(c.resolvedAt)
            s(c.drm?.toString()); s(c.tvgId); writeBoolean(c.logoFlat); s(c.whiteLogo); writeInt(c.whiteLogoScale); s(c.headers?.toString())
            writeInt(c.volume); s(c.backups?.toString()); s(c.whiteLogoSvg); s(c.loadBg)
        }
    }
    fun readLive(f: File): Pair<String?, List<Api.Channel>>? = read(f) {
        if (readInt() != LIVE_MAGIC) return@read null
        val etag = s()
        val n = readInt()
        if (n !in 0..100_000) return@read null
        etag to List(n) {
            Api.Channel(readInt(), s() ?: "", s() ?: "General", s() ?: "", s(), s(), s(), s(), readLong(), s()?.let { org.json.JSONObject(it) },
                s(), readBoolean(), s(), readInt(), s()?.let { org.json.JSONObject(it) }, readInt(), s()?.let { org.json.JSONArray(it) }, s(), s())
        }
    }

    // ---------- Lista de títulos con un número (novedades del día, lo ya buscado): 1.9.277 ----------
    fun writeItems(f: File, stamp: Long, items: List<Api.Item>) = write(f) { writeInt(ITEMS_MAGIC); writeLong(stamp); items(items) }
    fun readItems(f: File): Pair<Long, List<Api.Item>>? = read(f) {
        if (readInt() != ITEMS_MAGIC) return@read null
        readLong() to items()
    }
}
