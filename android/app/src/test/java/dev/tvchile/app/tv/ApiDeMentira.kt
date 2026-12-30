package dev.tvchile.app.tv

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket

// API local de mentira para las pruebas y las capturas del Catálogo: responde /v1/home, las fichas y /v1/search con
// datos de ejemplo guardados en src/test/resources/capturas (no gasta la API real). sinRed = true: además cambia las
// direcciones de las imágenes y los ids para que la app no intente bajar nada de internet (las pruebas no salen a la red).
// real = true (30-12): un inicio y unas fichas de verdad de la API publicada (30-12-2026), para las capturas del Catálogo.
class ApiDeMentira(private val sinRed: Boolean, private val real: Boolean = false) {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    /** Cuántas veces se pidió cada dirección (para comprobar que no se pide de más) y cuánto tarda en responder */
    val pedidos = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    @Volatile var demoraMs = 0L
    /** 27-12: cuántas páginas de «30 filas más» tiene (/v1/home/more); 0 = no las tiene (404) */
    @Volatile var paginas = 0
    /** 12-12: fichas que la API todavía está traduciendo (salen con «pend» y la sinopsis en inglés) */
    @Volatile var pendientes: Set<String> = emptySet()

    private fun res(name: String): String? = javaClass.getResourceAsStream("/capturas/$name")?.bufferedReader()?.use { it.readText() }
    private fun out(s: String) = if (sinRed) s.replace("https://", "http://127.0.0.1:9/").replace("http://image.", "http://127.0.0.1:9/image.").replace("\"tt", "\"pp") else s

    fun start() {
        val home = res(if (real) "home-real.json" else "home.json")!!
        val fichas = if (real) JSONObject(res("fichas-real.json")!!).let { o -> o.keys().asSequence().associate { it.substringAfter(':') to o.getJSONObject(it).toString() } } else emptyMap()
        val items = HashMap<String, JSONObject>()
        val rows = JSONObject(home).getJSONArray("rows")
        for (i in 0 until rows.length()) { val a = rows.getJSONObject(i).getJSONArray("items"); for (j in 0 until a.length()) a.getJSONObject(j).let { items[it.getString("id")] = it } }
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        sock.use { k ->
                            val line = k.getInputStream().bufferedReader().readLine() ?: return@use
                            val path = line.split(" ").getOrElse(1) { "/" }.substringBefore('?')
                            pedidos.getOrPut(path) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                            if (demoraMs > 0) Thread.sleep(demoraMs)
                            val query = line.split(" ").getOrElse(1) { "/" }.substringAfter('?', "")
                            fun ficha(id: String): String? = fichas[id] ?: res("$id.json") ?: items[id]?.let {
                                JSONObject(it.toString()).put("backdrop", CatalogUi.backdropOf(id))
                                    .put("overview", "Una historia que atrapa desde el primer minuto: secretos, decisiones difíciles y un final que nadie espera.")
                                    .put("genres", JSONArray(listOf("Drama", "Suspenso"))).put("rating", 7.6).put("runtime", "118 min").toString()
                            }
                            val body = when {
                                path == "/v1/details" -> {
                                    val ids = java.net.URLDecoder.decode(query.split('&').firstOrNull { it.startsWith("ids=") }?.substringAfter("ids=") ?: "", "UTF-8")
                                    val out = JSONObject()
                                    for (k in ids.split(',').filter { it.isNotBlank() }) {
                                        val id = k.substringAfter(':').replace(Regex("^pp"), "tt")
                                        ficha(id)?.let { f -> out.put(k, JSONObject(f).apply { if (!has("related")) put("related", JSONArray()) }) }
                                    }
                                    JSONObject().put("items", out).toString()
                                }
                                path == "/v1/home" -> home
                                path == "/v1/home/more" -> if (paginas == 0) null else {
                                    val n = query.split('&').first { it.startsWith("page=") }.substringAfter('=').toInt()
                                    val src = rows.getJSONObject(rows.length() - 1).getJSONArray("items")
                                    JSONObject().put("page", n).put("more", n < paginas).put("rows", JSONArray((1..30).map { i -> JSONObject().put("id", "mas~$n-$i").put("type", "movie").put("title", "Más $n-$i").put("items", src) })).toString()
                                }
                                // 14-12 (familias): el QR y el código de «Unirme a una familia» (capturas)
                                path == "/v1/fam" -> """{"code":"482913","nonce":"AbCdEfGhIjKlMnOpQrSt","qr":"https://tvchile.pages.dev/f/#p=AbCdEfGhIjKlMnOpQrSt","state":"waiting"}"""
                                path == "/v1/fam/avatars" -> """{"groups":[]}"""
                                path == "/v1/live" -> res("live.json") // canales de ejemplo para la guía de En vivo
                                path == "/v1/search" -> JSONObject().put("results", JSONArray(items.values.filter { it.optString("title").contains("the", true) }.take(21))).toString()
                                else -> {
                                    val id = path.substringAfterLast('/').replace(Regex("^pp"), "tt")
                                    // Fichas: las de ejemplo; para el resto, una armada con lo que trae el inicio
                                    fichas[id] ?: res("$id.json") ?: items[id]?.let {
                                        JSONObject(it.toString()).put("backdrop", CatalogUi.backdropOf(id))
                                            .put("overview", "Una historia que atrapa desde el primer minuto: secretos, decisiones difíciles y un final que nadie espera.")
                                            .put("genres", JSONArray(listOf("Drama", "Suspenso"))).put("rating", 7.6).put("runtime", "118 min").toString()
                                    }
                                }
                            }
                            val id0 = path.substringAfterLast('/').replace(Regex("^pp"), "tt")
                            val body2 = if (body != null && id0 in pendientes) JSONObject(body).put("pend", true).put("overview", "A story that grips you from the first minute.").toString() else body
                            val bytes = out(body2 ?: "{}").toByteArray()
                            k.getOutputStream().apply {
                                write("HTTP/1.1 ${if (body2 == null) 404 else 200} OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                write(bytes); flush()
                            }
                        }
                    }
                }.start()
            }
        }.start()
        // La app apunta a esta API, y se olvida de lo que tuviera en memoria de otra prueba
        // 1.9.246: tampoco las fichas guardadas en el equipo de otra prueba
        runCatching { java.io.File(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "fichas").deleteRecursively() }
        for ((name, v) in listOf("base" to "http://127.0.0.1:${server.localPort}", "key" to "prueba", "homeMem" to null, "homeAt" to 0L, "homeEtag" to null)) {
            Api::class.java.getDeclaredField(name).apply { isAccessible = true }.set(Api, v)
        }
        (Api::class.java.getDeclaredField("detailsMem").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
        (Api::class.java.getDeclaredField("detailsEtag").apply { isAccessible = true }.get(Api) as MutableMap<*, *>).clear()
    }

    fun stop() { server.close() }
}
