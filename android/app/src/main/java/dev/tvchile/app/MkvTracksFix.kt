package dev.tvchile.app

/**
 * MKV con la lista de pistas al FINAL del archivo (02-12, «Mi pobre angelito» de Telegram: hecho con HandBrake 1.1.1).
 *
 * El lector de MKV del reproductor (Media3) necesita el elemento `Tracks` (qué pistas hay: video, audio…) ANTES del
 * primer `Cluster` (el video). Si el archivo lo trae al final, el reproductor lee y lee sin prepararse nunca: no sabe
 * qué hay adentro (en el reporte del equipo leyó 1 GB sin una sola pista).
 *
 * Arreglo sin tocar el archivo ni bajar nada extra: al leerlo, en el comienzo se «ve» la lista de pistas puesta en el
 * lugar de relleno que ya trae el archivo antes del primer Cluster (elementos `Void` y `Tags`, que el reproductor no
 * usa), y la del final se «ve» como relleno (así no aparece dos veces). Ninguna posición se corre: el índice (`Cues`) y
 * los Cluster siguen donde estaban. Si no cabe, no se toca nada.
 */
object MkvTracksFix {
    /** Bytes a mostrar en lugar de los del archivo desde [at]. */
    class Patch(val at: Long, val bytes: ByteArray)

    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_SEEKHEAD = 0x114D9B74L
    private const val ID_SEEK = 0x4DBBL
    private const val ID_SEEK_ID = 0x53ABL
    private const val ID_SEEK_POS = 0x53ACL
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_CLUSTER = 0x1F43B675L
    private const val ID_VOID = 0xECL
    private const val ID_TAGS = 0x1254C367L
    private const val MAX_TRACKS = 1 shl 20 // una lista de pistas nunca pesa tanto: si dice más, no es lo que creemos

    private class Vint(val value: Long, val len: Int)

    // Número de largo variable de EBML (id con su marca; tamaño sin ella)
    private fun vint(b: ByteArray, p: Int, keepMarker: Boolean): Vint? {
        if (p >= b.size) return null
        val first = b[p].toInt() and 0xFF
        if (first == 0) return null
        var len = 1; var mask = 0x80
        while (first and mask == 0) { mask = mask shr 1; len++ }
        if (p + len > b.size) return null
        var v = (if (keepMarker) first else first and (mask - 1)).toLong()
        for (i in 1 until len) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
        return Vint(v, len)
    }

    private class El(val id: Long, val start: Long, val dataStart: Long, val end: Long)

    /** Lo que hay que mostrar distinto, o null si el archivo no lo necesita (o no se puede arreglar).
     *  [head] = el comienzo del archivo (64 KB alcanzan); [readAt] lee bytes del archivo en una posición. */
    fun plan(head: ByteArray, size: Long, readAt: (Long, Int) -> ByteArray?): List<Patch>? {
        val ebmlId = vint(head, 0, true) ?: return null
        if (ebmlId.value != ID_EBML) return null
        val ebmlSize = vint(head, ebmlId.len, false) ?: return null
        var p = ebmlId.len + ebmlSize.len + ebmlSize.value.toInt()
        val segId = vint(head, p, true) ?: return null
        if (segId.value != ID_SEGMENT) return null
        val segSize = vint(head, p + segId.len, false) ?: return null
        val segStart = (p + segId.len + segSize.len).toLong()
        p = segStart.toInt()
        // Elementos de arriba hasta el primer Cluster
        val els = ArrayList<El>()
        var clusterAt = -1L
        var tracksRel = -1L
        while (p < head.size) {
            val id = vint(head, p, true) ?: return null
            val sz = vint(head, p + id.len, false) ?: return null
            val data = p + id.len + sz.len
            if (id.value == ID_CLUSTER) { clusterAt = p.toLong(); break }
            if (id.value == ID_TRACKS) return null // ya está al comienzo: nada que hacer
            val end = data.toLong() + sz.value
            if (end > head.size) return null
            if (id.value == ID_SEEKHEAD) seekEntries(head, data, end.toInt())[ID_TRACKS]?.let { tracksRel = it }
            els.add(El(id.value, p.toLong(), data.toLong(), end))
            p = end.toInt()
        }
        if (clusterAt < 0 || tracksRel < 0) return null
        val tracksAt = segStart + tracksRel
        if (tracksAt <= clusterAt || tracksAt >= size) return null
        // La lista de pistas del final: su encabezado y después entera
        val th = readAt(tracksAt, minOf(12L, size - tracksAt).toInt()) ?: return null
        val tid = vint(th, 0, true) ?: return null
        if (tid.value != ID_TRACKS) return null
        val tsz = vint(th, tid.len, false) ?: return null
        val total = tid.len + tsz.len + tsz.value
        if (total > MAX_TRACKS || tracksAt + total > size) return null
        val tracks = readAt(tracksAt, total.toInt()) ?: return null
        if (tracks.size.toLong() != total) return null
        // Un tramo seguido de relleno (Void/Tags) antes del primer Cluster donde quepa
        for (i in els.indices) {
            if (els[i].id != ID_VOID && els[i].id != ID_TAGS) continue
            var j = i
            var room = els[i].end - els[i].start
            while (room < total || room - total == 1L) {
                j++
                if (j >= els.size || (els[j].id != ID_VOID && els[j].id != ID_TAGS) || els[j].start != els[j - 1].end) break
                room += els[j].end - els[j].start
            }
            if (room < total || room - total == 1L) continue
            val region = ByteArray(room.toInt())
            System.arraycopy(tracks, 0, region, 0, tracks.size)
            fillVoid(region, tracks.size, (room - total).toInt())
            val tail = ByteArray(total.toInt())
            fillVoid(tail, 0, total.toInt())
            return listOf(Patch(els[i].start, region), Patch(tracksAt, tail))
        }
        return null
    }

    /** Desde dónde está al final lo que el reproductor va a pedir antes de partir (el índice y la lista de pistas,
     *  según el SeekHead), si está después del video. Para bajarlo de una vez (02-12: eran 3 viajes a Telegram, ~7 s). */
    fun tailStart(head: ByteArray): Long? {
        val ebmlId = vint(head, 0, true) ?: return null
        if (ebmlId.value != ID_EBML) return null
        val ebmlSize = vint(head, ebmlId.len, false) ?: return null
        var p = ebmlId.len + ebmlSize.len + ebmlSize.value.toInt()
        val segId = vint(head, p, true) ?: return null
        if (segId.value != ID_SEGMENT) return null
        val segSize = vint(head, p + segId.len, false) ?: return null
        val segStart = (p + segId.len + segSize.len).toLong()
        p = segStart.toInt()
        var entries: Map<Long, Long> = emptyMap()
        var clusterAt = -1L
        while (p < head.size) {
            val id = vint(head, p, true) ?: return null
            val sz = vint(head, p + id.len, false) ?: return null
            val data = p + id.len + sz.len
            if (id.value == ID_CLUSTER) { clusterAt = p.toLong(); break }
            val end = data.toLong() + sz.value
            if (end > head.size) return null
            if (id.value == ID_SEEKHEAD) entries = seekEntries(head, data, end.toInt())
            p = end.toInt()
        }
        if (clusterAt < 0) return null
        return entries.values.map { segStart + it }.filter { it > clusterAt }.minOrNull()
    }

    /** 23-12 («Los padrinos mágicos» de Mi fuente: el archivo subido a Telegram quedó CORTADO, 569 de 683 MB): el SeekHead
     *  apunta a elementos (el índice `Cues`) más allá del final del archivo y el reproductor iba a buscarlos ahí y fallaba
     *  antes de mostrar nada. Esas entradas se «ven» como relleno (`Void` del mismo largo): el reproductor no las busca y
     *  se ve lo que sí está (sin índice: no se puede adelantar lejos). Null si nada apunta fuera del archivo. */
    fun beyondEnd(head: ByteArray, size: Long): List<Patch>? {
        val ebmlId = vint(head, 0, true) ?: return null
        if (ebmlId.value != ID_EBML) return null
        val ebmlSize = vint(head, ebmlId.len, false) ?: return null
        var p = ebmlId.len + ebmlSize.len + ebmlSize.value.toInt()
        val segId = vint(head, p, true) ?: return null
        if (segId.value != ID_SEGMENT) return null
        val segSize = vint(head, p + segId.len, false) ?: return null
        val segStart = (p + segId.len + segSize.len).toLong()
        p = segStart.toInt()
        val out = ArrayList<Patch>()
        while (p < head.size) {
            val id = vint(head, p, true) ?: break
            val sz = vint(head, p + id.len, false) ?: break
            val data = p + id.len + sz.len
            if (id.value == ID_CLUSTER) break
            val end = data.toLong() + sz.value
            if (end > head.size) break
            if (id.value == ID_SEEKHEAD) {
                var q = data
                while (q < end) {
                    val cid = vint(head, q, true) ?: break
                    val csz = vint(head, q + cid.len, false) ?: break
                    val cd = q + cid.len + csz.len
                    val ce = cd + csz.value.toInt()
                    if (ce > end) break
                    if (cid.value == ID_SEEK) {
                        var r = cd; var spos = -1L
                        while (r < ce) {
                            val a = vint(head, r, true) ?: break
                            val z = vint(head, r + a.len, false) ?: break
                            val d = r + a.len + z.len
                            if (a.value == ID_SEEK_POS) { var v = 0L; for (k in 0 until z.value.toInt()) v = (v shl 8) or (head[d + k].toLong() and 0xFF); spos = v }
                            r = d + z.value.toInt()
                        }
                        val len = ce - q
                        if (spos >= 0 && segStart + spos >= size && len >= 2) {
                            val v = ByteArray(len); fillVoid(v, 0, len); out.add(Patch(q.toLong(), v))
                        }
                    }
                    q = ce
                }
            }
            p = end.toInt()
        }
        return out.takeIf { it.isNotEmpty() }
    }

    // Lo que dice el SeekHead: id del elemento → posición (relativa al Segment)
    private fun seekEntries(b: ByteArray, from: Int, to: Int): Map<Long, Long> {
        var p = from
        val found = HashMap<Long, Long>()
        while (p < to) {
            val id = vint(b, p, true) ?: return found
            val sz = vint(b, p + id.len, false) ?: return found
            val data = p + id.len + sz.len
            val end = data + sz.value.toInt()
            if (id.value == ID_SEEK) {
                var q = data; var sid = -1L; var spos = -1L
                while (q < end) {
                    val cid = vint(b, q, true) ?: break
                    val csz = vint(b, q + cid.len, false) ?: break
                    val cd = q + cid.len + csz.len
                    if (cid.value == ID_SEEK_ID) sid = vint(b, cd, true)?.value ?: -1
                    if (cid.value == ID_SEEK_POS) { var v = 0L; for (k in 0 until csz.value.toInt()) v = (v shl 8) or (b[cd + k].toLong() and 0xFF); spos = v }
                    q = cd + csz.value.toInt()
                }
                if (sid >= 0 && spos >= 0) found[sid] = spos
            }
            p = end
        }
        return found
    }

    // Un elemento Void que ocupa exactamente [len] bytes (len 0 = nada; nunca 1)
    private fun fillVoid(b: ByteArray, at: Int, len: Int) {
        if (len <= 0) return
        b[at] = ID_VOID.toByte()
        if (len - 2 <= 126) {
            b[at + 1] = (0x80 or (len - 2)).toByte()
        } else {
            // tamaño en 8 bytes: 0x01 + 7 bytes
            val v = (len - 9).toLong()
            b[at + 1] = 0x01
            for (k in 0 until 7) b[at + 2 + k] = (v shr (8 * (6 - k))).toByte()
        }
        for (k in at + (if (len - 2 <= 126) 2 else 9) until at + len) b[k] = 0
    }

    /** Pone los parches sobre lo leído: [buf] desde [off] trae [n] bytes que empiezan en [pos] del archivo. */
    fun apply(patches: List<Patch>, pos: Long, buf: ByteArray, off: Int, n: Int) {
        for (pt in patches) {
            val s = maxOf(pos, pt.at)
            val e = minOf(pos + n, pt.at + pt.bytes.size)
            if (s < e) System.arraycopy(pt.bytes, (s - pt.at).toInt(), buf, off + (s - pos).toInt(), (e - s).toInt())
        }
    }
}
