package dev.tvchile.subir

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/**
 * Subir a Telegram: 1) elegir el video del teléfono, 2) el canal, 3) la película o el capítulo. «Subir» lo deja en la
 * lista y lo sube UploadService en segundo plano (partido solo si pasa de 2 GB); al terminar queda en Mi fuente.
 */
class MainActivity : Activity() {
    private val main = MainScope()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var tgState: TextView
    private lateinit var fileBtn: Button
    private lateinit var fileInfo: TextView
    private lateinit var chanBtn: Button
    private lateinit var query: EditText
    private lateinit var results: LinearLayout
    private lateinit var picked: TextView
    private lateinit var epRow: LinearLayout
    private lateinit var season: EditText
    private lateinit var episode: EditText
    private lateinit var queue: LinearLayout

    private lateinit var linkBox: EditText
    private lateinit var batteryCard: LinearLayout
    private var uri: Uri? = null
    private var link: String? = null // enlace directo o torrent (en vez de un archivo del teléfono)
    private var fileName = ""
    private var fileSize = 0L
    private var channels: List<Tg.Channel> = emptyList()
    private var channel: Tg.Channel? = null
    private var title: Cfg.Title? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(30)) }
        col.addView(text("Subir a Telegram", 26f, WHITE, bold = true))
        tgState = text("Conectando con Telegram…", 15f, GRAY).also { col.addView(it, lp(top = 4)) }
        // Ahorro de batería: si la app está «optimizada», algunos celulares la cierran con la pantalla apagada
        batteryCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(0xFF2A2210.toInt()); setPadding(dp(14), dp(12), dp(14), dp(12)) }
        batteryCard.addView(text("Para que siga subiendo con la pantalla apagada, deja la app fuera del ahorro de batería.", 15f, 0xFFFFD54F.toInt()))
        batteryCard.addView(button("Permitir") { askBattery() }, lp(top = 8))
        col.addView(batteryCard, lp(top = 12))

        col.addView(section("1 · Video"))
        fileBtn = button("Elegir video") { pickFile() }.also { col.addView(it, lp(top = 6)) }
        col.addView(text("o pega un enlace: torrent (magnet o .torrent) o directo a un video (.mp4, .mkv, .avi…)", 14f, GRAY), lp(top = 10))
        linkBox = EditText(this).apply {
            hint = "magnet:?xt=… o https://sitio.com/video.mkv"; setTextColor(WHITE); setHintTextColor(GRAY); textSize = 15f; isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ -> useLink(); true }
            background = round(CARD); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val lRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        lRow.addView(linkBox, LinearLayout.LayoutParams(0, -2, 1f))
        lRow.addView(button("Usar") { useLink() }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        col.addView(lRow, lp(top = 6))
        fileInfo = text("", 15f, GRAY).also { col.addView(it, lp(top = 6)) }

        col.addView(section("2 · Canal"))
        chanBtn = button("Elegir canal") { pickChannel() }.also { col.addView(it, lp(top = 6)) }

        col.addView(section("3 · Película o capítulo"))
        query = EditText(this).apply {
            hint = "Nombre o id de IMDb (tt…)"; setTextColor(WHITE); setHintTextColor(GRAY); textSize = 17f; isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ -> search(); true }
            background = round(CARD); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val qRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        qRow.addView(query, LinearLayout.LayoutParams(0, -2, 1f))
        qRow.addView(button("Buscar") { search() }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        col.addView(qRow, lp(top = 6))
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { col.addView(it, lp(top = 6)) }
        picked = text("", 16f, ACCENT, bold = true).also { col.addView(it, lp(top = 6)) }
        epRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        season = number("Temporada"); episode = number("Capítulo")
        epRow.addView(season, LinearLayout.LayoutParams(0, -2, 1f))
        epRow.addView(episode, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        col.addView(epRow, lp(top = 6))

        col.addView(button("Subir", primary = true) { enqueue() }, lp(top = 18))
        col.addView(text("Se sigue subiendo aunque salgas de la app. Si pesa más de 2 GB, se parte sola en varias partes.", 14f, GRAY), lp(top = 8))

        col.addView(section("Subidas"))
        queue = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { col.addView(it, lp(top = 6)) }

        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF000000.toInt()); addView(col) })
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        connect()
        // Si quedó algo a medias (Android cerró la app), se sigue solo
        if (Jobs.all(this).any { it.state == "wait" || it.state == "run" } && UploadService.runningId == null) UploadService.start(this)
    }

    override fun onResume() { super.onResume(); batteryCard.visibility = if (batteryFree()) View.GONE else View.VISIBLE; tick() }

    private fun batteryFree(): Boolean = Build.VERSION.SDK_INT < 23 ||
        (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)

    // Una pantalla de Android: «¿Permitir que la app siga en segundo plano?» (la app no está en Google Play: se puede)
    private fun askBattery() {
        if (batteryFree()) return
        runCatching {
            @Suppress("BatteryLife")
            startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure { runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
    }
    override fun onPause() { super.onPause(); ui.removeCallbacksAndMessages(null) }
    override fun onDestroy() { super.onDestroy(); main.cancel() }

    private fun tick() { renderQueue(); ui.postDelayed({ tick() }, 1000) }

    private fun connect(): Unit { main.launch {
        tgState.text = "Conectando con Telegram…"
        try {
            channels = withContext(Dispatchers.IO) { Cfg.ensure(this@MainActivity); Tg.channels(this@MainActivity) }
            tgState.text = "Conectado a Telegram"
            val last = getSharedPreferences("ui", MODE_PRIVATE).getLong("channel", 0)
            channels.firstOrNull { it.chatId == last }?.let { setChannel(it) } ?: channels.singleOrNull()?.let { setChannel(it) }
            if (channels.isEmpty()) tgState.text = "Conectado, pero la cuenta no tiene canales donde pueda publicar. Crea uno en Telegram."
        } catch (e: Exception) {
            tgState.text = "No se pudo conectar con Telegram: ${e.message}. Toca para reintentar."
            tgState.setOnClickListener { tgState.setOnClickListener(null); connect() }
        }
    } }

    private fun setChannel(c: Tg.Channel) {
        channel = c; chanBtn.text = c.title
        getSharedPreferences("ui", MODE_PRIVATE).edit().putLong("channel", c.chatId).apply()
    }

    private fun pickChannel() {
        if (channels.isEmpty()) { Toast.makeText(this, "Aún no hay canales (conectando…)", Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(this).setTitle("Canal").setItems(channels.map { it.title }.toTypedArray()) { _, i -> setChannel(channels[i]) }.show()
    }

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "application/x-matroska", "application/octet-stream")), 7)
    }

    @Deprecated("Activity clásica")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val u = data?.data ?: return
        if (requestCode != 7 || resultCode != RESULT_OK) return
        // Permiso que dura (para seguir aunque Android cierre la app a mitad)
        runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { fileName = c.getString(0) ?: "video"; fileSize = c.getLong(1) }
        }
        if (fileSize <= 0) { Toast.makeText(this, "No se pudo saber cuánto pesa el video", Toast.LENGTH_LONG).show(); return }
        uri = u; link = null; linkBox.setText("")
        val parts = ((fileSize + UploadJob.PART - 1) / UploadJob.PART).toInt()
        fileBtn.text = fileName
        fileInfo.text = gb(fileSize) + if (parts > 1) " · se subirá en $parts partes" else ""
        // Adivinar el título, la temporada y el capítulo por el nombre del archivo
        guess(fileName)
        search()
    }

    private fun useLink() {
        val l = linkBox.text.toString().trim()
        val ok = l.startsWith("magnet:", true) || Regex("(?i)^https?://\\S+$").matches(l)
        if (!ok) return toast("Pega un enlace magnet:, de un .torrent o directo a un video (https://…)")
        link = l; uri = null
        fileName = Fetch.guessName(l); fileSize = 0
        fileBtn.text = "Elegir video"
        fileInfo.text = (if (Fetch.isTorrent(l)) "Torrent" else "Enlace directo") + ": se baja en el teléfono y después se sube (si pasa de 2 GB, en partes)"
        guess(fileName)
        search()
    }

    private fun guess(name: String) {
        var n = name.substringBeforeLast('.').replace(Regex("[._]+"), " ")
        Regex("(?i)\\bS(\\d{1,2})\\s?E(\\d{1,3})\\b|\\b(\\d{1,2})x(\\d{1,3})\\b").find(n)?.let { m ->
            season.setText(m.groupValues[1].ifEmpty { m.groupValues[3] }.trimStart('0').ifEmpty { "0" })
            episode.setText(m.groupValues[2].ifEmpty { m.groupValues[4] }.trimStart('0'))
            n = n.substring(0, m.range.first)
        }
        Regex("\\b(19|20)\\d{2}\\b").find(n)?.let { n = n.substring(0, it.range.first) }
        n = n.replace(Regex("(?i)\\b(1080p|720p|2160p|4k|web.?dl|bluray|latino|dual|x26[45]|hevc)\\b.*"), "").replace(Regex("[\\[(].*"), "").trim()
        query.setText(n)
    }

    private fun search() {
        val q = query.text.toString().trim()
        if (q.length < 2) return
        results.removeAllViews()
        results.addView(ProgressBar(this))
        main.launch {
            val list = runCatching { withContext(Dispatchers.IO) { Cfg.ensure(this@MainActivity); Cfg.search(q) } }.getOrElse {
                results.removeAllViews(); results.addView(text("No se pudo buscar: ${it.message}", 15f, GRAY)); return@launch
            }
            results.removeAllViews()
            if (list.isEmpty()) results.addView(text(if (Regex("(?i)tt\\d{5,}").containsMatchIn(q)) "No se encontró ese id de IMDb." else "Sin resultados. Prueba con otro nombre.", 15f, GRAY))
            for (t in list.take(8)) {
                val row = text("${t.title}${t.year?.let { " ($it)" } ?: ""} · ${if (t.type == "series") "Serie" else "Película"}", 16f, WHITE)
                row.setPadding(dp(14), dp(12), dp(14), dp(12)); row.background = round(CARD)
                row.setOnClickListener { choose(t) }
                results.addView(row, lp(top = 4))
            }
        }
    }

    private fun choose(t: Cfg.Title) {
        title = t
        results.removeAllViews()
        picked.text = "✓ ${t.title}${t.year?.let { " ($it)" } ?: ""} · ${if (t.type == "series") "Serie" else "Película"}"
        epRow.visibility = if (t.type == "series") View.VISIBLE else View.GONE
    }

    private fun enqueue() {
        val u = uri
        val l = link
        if (u == null && l == null) return toast("Elige el video o pega un enlace")
        val ch = channel ?: return toast("Elige el canal")
        val t = title ?: return toast("Elige la película o el capítulo")
        val tj = JSONObject().put("type", t.type).put("id", t.id).put("title", t.title)
        t.year?.let { tj.put("year", it) }; t.poster?.let { tj.put("poster", it) }
        var label = t.title
        if (t.type == "series") {
            val s = season.text.toString().toIntOrNull(); val e = episode.text.toString().toIntOrNull()
            if (s == null || e == null || e < 1) return toast("Escribe la temporada y el capítulo")
            tj.put("season", s).put("episode", e)
            label += " · T$s:E$e"
        }
        val job = UploadJob(JSONObject().put("id", UUID.randomUUID().toString()).put("uri", u?.toString() ?: "").put("name", fileName)
            .put("size", fileSize).put("src", if (l == null) "file" else if (Fetch.isTorrent(l)) "torrent" else "url").put("link", l ?: "").put("chat", ch.chatId).put("channel", ch.supergroupId).put("label", label).put("title", tj).put("state", "wait"))
        Jobs.update(this, job)
        UploadService.start(this)
        toast("Agregado: $label")
        // La primera vez, pide quedar fuera del ahorro de batería (una sola pregunta)
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        if (!batteryFree() && !ui.getBoolean("askedBattery", false)) { ui.edit().putBoolean("askedBattery", true).apply(); askBattery() }
        uri = null; link = null; linkBox.setText(""); title = null; fileBtn.text = "Elegir video"; fileInfo.text = ""; picked.text = ""; epRow.visibility = View.GONE
        season.setText(""); episode.setText("")
        renderQueue()
    }

    private fun renderQueue() {
        queue.removeAllViews()
        val list = Jobs.all(this)
        if (list.isEmpty()) { queue.addView(text("Nada por ahora.", 15f, GRAY)); return }
        for (j in list.asReversed()) {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(CARD); setPadding(dp(14), dp(12), dp(14), dp(12)) }
            box.addView(text(j.label, 16f, WHITE, bold = true))
            box.addView(text(j.name + " · " + (if (j.size > 0) gb(j.size) else if (j.src == "torrent") "torrent" else "enlace") + if (j.parts > 1) " · ${j.msgs.size}/${j.parts} partes" else "", 13f, GRAY))
            val running = j.id == UploadService.runningId
            val (msg, color) = when (j.state) {
                "done" -> "Listo: ya está en Mi fuente" to 0xFF66BB6A.toInt()
                "error" -> "Error: ${j.error}" to 0xFFEF5350.toInt()
                else -> (if (running) UploadService.status + (if (UploadService.pct >= 0) " ${UploadService.pct}%" else "") else "En espera") to ACCENT
            }
            box.addView(text(msg, 15f, color), lp(top = 4))
            if (running && UploadService.pct >= 0) box.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = UploadService.pct }, lp(top = 4))
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (j.state == "error") actions.addView(button("Seguir") { j.state = "wait"; j.error = ""; Jobs.update(this, j); UploadService.start(this) })
            if (!running) actions.addView(button(if (j.state == "done") "Quitar de la lista" else "Cancelar") { Jobs.remove(this, j.id); renderQueue() },
                LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            if (actions.childCount > 0) box.addView(actions, lp(top = 8))
            queue.addView(box, lp(top = 6))
        }
    }

    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }
    private fun gb(b: Long) = if (b >= 1e9) String.format(java.util.Locale.US, "%.2f GB", b / 1e9) else "${b / 1_000_000} MB"
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun round(color: Int) = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(color) }
    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun section(s: String) = text(s.uppercase(), 14f, GRAY, bold = true).apply { letterSpacing = 0.06f; setPadding(0, dp(22), 0, 0) }
    private fun number(h: String) = EditText(this).apply {
        hint = h; setTextColor(WHITE); setHintTextColor(GRAY); textSize = 17f; inputType = InputType.TYPE_CLASS_NUMBER
        background = round(CARD); setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    private fun button(s: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 16f
        setTextColor(if (primary) 0xFF000000.toInt() else WHITE)
        background = round(if (primary) WHITE else 0xFF22262C.toInt())
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { onClick() }
    }

    companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val GRAY = 0xFFC2C6D0.toInt()
        private const val ACCENT = 0xFF64B5F6.toInt()
        private const val CARD = 0xFF15181C.toInt()
    }
}
