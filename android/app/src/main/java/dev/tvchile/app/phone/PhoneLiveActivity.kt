package dev.tvchile.app.phone

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.PlayLauncher
import kotlinx.coroutines.launch

// "En vivo" en el celular (estilo de referencia): hero del canal destacado, chips de categoría y la lista de
// canales ("AHORA"). Tocar un canal lo reproduce (m3u8 directo).
class PhoneLiveActivity : ComponentActivity() {
    private var all: List<Api.Channel> = emptyList()
    private var filter = "Todos"

    private val nowHour by lazy { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    private fun hhmm(h: Int) = String.format("%02d:00", (h % 24 + 24) % 24)
    private val slotNow get() = "${hhmm(nowHour)} – ${hhmm(nowHour + 1)}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_phone_live)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        lifecycleScope.launch {
            Api.ensureConfig(this@PhoneLiveActivity)
            all = try { Api.live() } catch (e: Exception) { emptyList() }
            if (all.isEmpty()) {
                findViewById<TextView>(R.id.empty).apply { text = "Todavía no hay canales. Agrégalos en la web, en /tv."; visibility = View.VISIBLE }
                return@launch
            }
            buildChips(); show(); all.firstOrNull()?.let { paintHero(it) }
        }
    }

    private fun buildChips() {
        val box = findViewById<LinearLayout>(R.id.chips); box.removeAllViews()
        val cats = listOf("Todos") + all.map { it.category }.distinct()
        for (c in cats) {
            val chip = TextView(this).apply {
                text = c; textSize = 14f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(18), dp(9), dp(18), dp(9)); isClickable = true
                val on = c == filter
                background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(if (on) 0xFFFFFFFF.toInt() else 0xFF15181D.toInt()) }
                setTextColor(if (on) 0xFF000000.toInt() else 0xFFC7CBD3.toInt())
                setOnClickListener { filter = c; buildChips(); show() }
            }
            box.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        }
    }

    private fun show() {
        val box = findViewById<LinearLayout>(R.id.channels); box.removeAllViews()
        val shown = all.filter { filter == "Todos" || it.category == filter }
        shown.forEachIndexed { i, ch ->
            val row = LayoutInflater.from(this).inflate(R.layout.item_live_row, box, false)
            row.findViewById<TextView>(R.id.num).text = (i + 1).toString()
            row.findViewById<TextView>(R.id.name).text = ch.name
            row.findViewById<TextView>(R.id.status).text = slotNow
            (row.findViewById<ImageView>(R.id.logo).parent as View).backgroundTintList = ColorStateList.valueOf(colorFor(ch))
            if (ch.logo != null) Glide.with(this).load(ch.logo).centerCrop().into(row.findViewById<ImageView>(R.id.logo))
            else row.findViewById<TextView>(R.id.ini).text = initials(ch.name)
            row.setOnClickListener { PlayLauncher.playLive(this, ch) }
            box.addView(row)
        }
    }

    private fun paintHero(ch: Api.Channel) {
        findViewById<ImageView>(R.id.heroArt).background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(colorFor(ch), 0xFF0B0D10.toInt()))
        val logo = findViewById<ImageView>(R.id.heroLogo); val ini = findViewById<TextView>(R.id.heroIni)
        if (ch.logo != null) { logo.visibility = View.VISIBLE; ini.visibility = View.GONE; Glide.with(this).load(ch.logo).into(logo) }
        else { logo.visibility = View.GONE; ini.visibility = View.VISIBLE; ini.text = initials(ch.name) }
        findViewById<TextView>(R.id.heroName).text = ch.name
        findViewById<TextView>(R.id.heroDesc).text = "${ch.category} · señal en directo las 24 horas."
    }

    private fun initials(name: String) = name.split(Regex("\\s+")).mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString("").uppercase()
    private fun colorFor(ch: Api.Channel): Int {
        val colors = intArrayOf(0xFF2563EB.toInt(), 0xFF16A34A.toInt(), 0xFFE11D48.toInt(), 0xFFDB2777.toInt(), 0xFFF97316.toInt(), 0xFF7C3AED.toInt(), 0xFF0EA5E9.toInt())
        return colors[(ch.id.coerceAtLeast(0)) % colors.size]
    }
}
