package dev.tvchile.app.tv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

// Preguntas de la trivia (08-12, pedido del usuario: «que sea posible actualizar las preguntas sin hacer una nueva APK»).
// Se editan en la página /trivia y la API las entrega en GET /v1/trivia con huella. La app guarda la última versión en
// el equipo (filesDir/trivia.json) y trae una copia de respaldo en la APK (assets/trivia.json) para la primera vez sin
// internet. Al entrar a Juegos se pregunta a la API si cambió: casi siempre responde 304 sin cuerpo.
// Consumo: 1 petición chica por entrada a Juegos (como mucho 1 cada 10 min), 0 lecturas de D1 (memoria de la API).
object TriviaData {
    class Cat(val id: Int, val name: String, val icon: String, val color: Int, val qs: List<Q>)
    /** [answers]: la primera es la correcta (el juego las mezcla). [level]: 1 fácil, 2 media, 3 difícil. */
    class Q(val text: String, val answers: List<String>, val level: Int = 2)

    private const val FILE = "trivia.json"
    private const val CHECK_EVERY_MS = 10 * 60_000L
    @Volatile private var mem: List<Cat>? = null
    @Volatile private var checkedAt = 0L

    /** Lo que hay en el equipo (lo último bajado o la copia de la APK). Nunca espera a internet. */
    fun local(ctx: Context): List<Cat> {
        mem?.let { return it }
        val app = ctx.applicationContext
        val saved = runCatching { File(app.filesDir, FILE).readText() }.getOrNull()?.let { runCatching { parse(it) }.getOrNull() }
        val list = saved?.takeIf { it.isNotEmpty() }
            ?: runCatching { parse(app.assets.open(FILE).use { String(it.readBytes(), Charsets.UTF_8) }) }.getOrDefault(emptyList())
        mem = list
        return list
    }

    /** Pregunta a la API si hay preguntas nuevas. true si cambiaron. */
    suspend fun refresh(ctx: Context, force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        if (!force && System.currentTimeMillis() - checkedAt < CHECK_EVERY_MS) return@withContext false
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("trivia", Context.MODE_PRIVATE)
        try {
            Api.ensureConfig(app)
            val hasFile = File(app.filesDir, FILE).exists()
            val r = Api.apiGetCond(Api.apiUrl("/v1/trivia"), if (hasFile) prefs.getString("etag", null) else null)
            checkedAt = System.currentTimeMillis()
            if (r.code == 304) return@withContext false
            val list = parse(r.text) // si no se entiende, falla aquí y no se guarda
            if (list.isEmpty()) return@withContext false
            File(app.filesDir, FILE).writeText(r.text)
            prefs.edit().putString("etag", r.etag).apply()
            mem = list
            true
        } catch (e: Exception) {
            false // sin internet: queda lo guardado
        }
    }

    internal fun parse(text: String): List<Cat> {
        val cats = JSONObject(text).optJSONArray("cats") ?: return emptyList()
        return (0 until cats.length()).mapNotNull { i ->
            val c = cats.optJSONObject(i) ?: return@mapNotNull null
            val qa = c.optJSONArray("qs") ?: return@mapNotNull null
            val qs = (0 until qa.length()).mapNotNull { j ->
                val q = qa.optJSONArray(j) ?: return@mapNotNull null
                val a = q.optJSONArray(1) ?: return@mapNotNull null
                val answers = (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                if (answers.size != 4 || q.optString(0).isBlank()) null else Q(q.optString(0), answers, q.optInt(2, 2).coerceIn(1, 3))
            }
            if (qs.isEmpty()) null
            else Cat(c.optInt("id"), c.optString("name"), c.optString("icon"),
                runCatching { android.graphics.Color.parseColor(c.optString("color")) }.getOrDefault(0xFF2D9CDB.toInt()), qs)
        }
    }

    // Récord por tema, en el equipo
    fun best(ctx: Context, cat: Int): Int = ctx.getSharedPreferences("trivia", Context.MODE_PRIVATE).getInt("best_$cat", -1)
    fun setBest(ctx: Context, cat: Int, score: Int) = ctx.getSharedPreferences("trivia", Context.MODE_PRIVATE).edit().putInt("best_$cat", score).apply()
}
