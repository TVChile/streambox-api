package dev.tvchile.lgprueba

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * El paquete de la LG (.ipk) abierto en la carpeta de la app: app/ (la página: index.html, js, css…) y service/
 * (service.js). La primera vez sale del que viene dentro de la APK; después se baja el más nuevo publicado
 * (tvchile.pages.dev/lg/tvchile.ipk, el mismo archivo que se instala en las LG) y se abre en una carpeta nueva.
 * Cuál se usa queda en files/lg/actual.txt (lo lee también el proceso de Node).
 */
object Pkg {
    const val WEB = "https://tvchile.pages.dev/lg/"

    private fun root(ctx: Context) = File(ctx.filesDir, "lg").apply { mkdirs() }

    fun currentDir(ctx: Context): File? {
        val name = runCatching { File(root(ctx), "actual.txt").readText().trim() }.getOrNull() ?: return null
        return File(root(ctx), name).takeIf { File(it, "app/index.html").exists() }
    }

    fun version(dir: File?): String? = dir?.let { runCatching { JSONObject(File(it, "app/appinfo.json").readText()).optString("version") }.getOrNull() }

    /** Que haya un paquete abierto (la primera vez, el de la APK). */
    fun ensure(ctx: Context): File {
        currentDir(ctx)?.let { dir ->
            // Si la APK trae una versión más nueva que la abierta (APK nueva instalada), se usa esa
            val inApk = ctx.assets.open("tvchile.ipk").use { it.readBytes() }
            val v = runCatching { readVersion(inApk) }.getOrNull()
            if (v == null || !newer(v, version(dir) ?: "0")) return dir
            return install(ctx, inApk)
        }
        return install(ctx, ctx.assets.open("tvchile.ipk").use { it.readBytes() })
    }

    /** ¿Hay una versión publicada más nueva? La baja, la comprueba y la deja lista (devuelve su versión). */
    fun update(ctx: Context): String? {
        val info = JSONObject(get(WEB + "version.json?t=" + System.currentTimeMillis()).toString(Charsets.UTF_8))
        val v = info.optString("version")
        if (v.isEmpty() || !newer(v, version(currentDir(ctx)) ?: "0")) return null
        val bytes = get(WEB + "tvchile.ipk?v=" + v)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (bytes.size.toLong() != info.optLong("size") || !sha.equals(info.optString("sha256"), true)) error("la versión $v no calza (se está publicando)")
        install(ctx, bytes)
        return v
    }

    private fun get(u: String): ByteArray {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 30000
        c.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    private fun install(ctx: Context, ipk: ByteArray): File {
        val name = "v" + System.currentTimeMillis()
        val dir = File(root(ctx), name)
        unpack(ipk) { path, data ->
            val f = File(dir, path)
            if (!f.canonicalPath.startsWith(dir.canonicalPath)) return@unpack
            f.parentFile?.mkdirs(); f.writeBytes(data)
        }
        if (!File(dir, "app/index.html").exists()) { dir.deleteRecursively(); error("paquete sin la app") }
        File(root(ctx), "actual.txt").writeText(name)
        // Se borran los paquetes viejos (el que se usaba hasta ahora se deja: la pantalla puede tenerlo abierto)
        root(ctx).listFiles()?.filter { it.isDirectory && it.name != name }?.sortedBy { it.name }?.dropLast(1)?.forEach { it.deleteRecursively() }
        return dir
    }

    private fun readVersion(ipk: ByteArray): String? {
        var v: String? = null
        unpack(ipk) { path, data -> if (path == "app/appinfo.json") v = JSONObject(String(data)).optString("version") }
        return v
    }

    /** .ipk = archivo «ar» con data.tar.gz; de ahí se sacan la app y el servicio. */
    private fun unpack(ipk: ByteArray, out: (String, ByteArray) -> Unit) {
        require(String(ipk, 0, 8, Charsets.US_ASCII) == "!<arch>\n") { "no es una .ipk" }
        var p = 8
        while (p + 60 <= ipk.size) {
            val name = String(ipk, p, 16, Charsets.US_ASCII).trim().trimEnd('/')
            val size = String(ipk, p + 48, 10, Charsets.US_ASCII).trim().toInt()
            val start = p + 60
            if (name == "data.tar.gz") { untar(GZIPInputStream(ByteArrayInputStream(ipk, start, size)), out); return }
            p = start + size + (size and 1)
        }
        error("la .ipk no trae data.tar.gz")
    }

    private fun untar(inp: InputStream, out: (String, ByteArray) -> Unit) {
        val h = ByteArray(512)
        var longName: String? = null
        fun readFully(b: ByteArray, n: Int = b.size): Boolean {
            var o = 0
            while (o < n) { val r = inp.read(b, o, n - o); if (r < 0) return false; o += r }
            return true
        }
        fun str(o: Int, n: Int): String { var e = o; while (e < o + n && h[e] != 0.toByte()) e++; return String(h, o, e - o, Charsets.UTF_8) }
        while (readFully(h)) {
            if (h.all { it == 0.toByte() }) break
            val size = str(124, 12).trim().ifEmpty { "0" }.toLong(8).toInt()
            val type = h[156].toInt().toChar()
            var name = str(0, 100)
            if (str(257, 5) == "ustar") { val pre = str(345, 155); if (pre.isNotEmpty()) name = "$pre/$name" }
            val data = ByteArray(size)
            if (!readFully(data)) break
            val pad = (512 - size % 512) % 512
            if (pad > 0) readFully(ByteArray(pad))
            if (type == 'L') { longName = String(data, Charsets.UTF_8).trimEnd('\u0000'); continue }
            if (longName != null) { name = longName!!; longName = null }
            if (type != '0' && type != '\u0000') continue
            val path = name.removePrefix("./")
            val app = Regex("^usr/palm/applications/[^/]+/(.+)$").find(path)
            val svc = Regex("^usr/palm/services/[^/]+/(.+)$").find(path)
            when {
                app != null -> out("app/" + app.groupValues[1], data)
                svc != null -> out("service/" + svc.groupValues[1], data)
            }
        }
    }

    fun newer(a: String, b: String): Boolean {
        val x = a.split('.'); val y = b.split('.')
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i)?.toIntOrNull() ?: 0) - (y.getOrNull(i)?.toIntOrNull() ?: 0)
            if (d != 0) return d > 0
        }
        return false
    }
}
