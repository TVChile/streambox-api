package dev.tvchile.app.tv

import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch

// Ficha de la TV, estilo Nuvio: fondo grande, logo/título a la izquierda, botones redondeados (con foco), temporadas
// en chips y lista de episodios.
class DetailActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private lateinit var detail: Api.Details

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_detail)
        TvSidebar.attach(this, TvSidebar.Section.NONE)
        val type = intent.getStringExtra("type") ?: "movie"
        val id = intent.getStringExtra("id") ?: return finish()
        lifecycleScope.launch {
            Api.ensureConfig(this@DetailActivity)
            try { detail = Api.details(type, id); bind() }
            catch (e: Exception) { Toast.makeText(this@DetailActivity, "No se pudo abrir: ${e.message}", Toast.LENGTH_LONG).show(); finish() }
        }
    }

    override fun onResume() { super.onResume(); if (::detail.isInitialized) buildButtons() }

    private fun bind() {
        findViewById<TextView>(R.id.title).text = detail.title
        (detail.backdrop ?: detail.poster)?.let { Glide.with(this).load(it).centerCrop().into(findViewById<ImageView>(R.id.backdrop)) }
        detail.logo?.let { Glide.with(this).load(it).into(findViewById<ImageView>(R.id.logo)); findViewById<View>(R.id.logo).visibility = View.VISIBLE }
        val meta = SpannableStringBuilder()
        detail.rating?.let { val s = "★ ${"%.1f".format(it)}"; val a = meta.length; meta.append(s); meta.setSpan(ForegroundColorSpan(0xFFFFD700.toInt()), a, meta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        for (m in listOfNotNull(detail.year?.toString(), detail.runtime?.let { "$it min" }, detail.genres.take(3).joinToString(", ").ifEmpty { null })) { if (meta.isNotEmpty()) meta.append("   ·   "); meta.append(m) }
        findViewById<TextView>(R.id.meta).text = meta
        findViewById<TextView>(R.id.overview).text = detail.overview ?: ""
        val side = findViewById<TextView>(R.id.side)
        if (detail.cast.isNotEmpty()) side.text = "Reparto: ${detail.cast.take(8).joinToString(", ")}" else side.visibility = View.GONE
        buildButtons(); buildSeasons()
    }

    private fun buildButtons() {
        val box = findViewById<LinearLayout>(R.id.actions); box.removeAllViews()
        val cw = ContinueWatching.load(this).firstOrNull { it.optString("id") == detail.id }
        val pos = cw?.optDouble("pos", 0.0) ?: 0.0
        if (detail.type == "series") {
            if (cw != null) pill("▶ Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}", true) { PlayLauncher.playEpisode(this, detail, cw.optInt("season"), cw.optInt("episode"), pos) }
            detail.seasons.firstOrNull()?.episodes?.firstOrNull()?.let { f -> pill(if (cw != null) "Desde el principio" else "▶ Reproducir", cw == null) { PlayLauncher.playEpisode(this, detail, f.season, f.episode) } }
        } else {
            if (cw != null) pill("▶ Continuar", true) { PlayLauncher.playMovie(this, detail, pos) }
            pill(if (cw != null) "Desde el inicio" else "▶ Reproducir", cw == null) { PlayLauncher.playMovie(this, detail) }
        }
        detail.trailer?.let { url -> pill("Tráiler", false) { runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.onFailure {} } }
        box.getChildAt(0)?.requestFocus()
    }

    private fun focusScale(v: View) = v.setOnFocusChangeListener { _, h ->
        v.animate().scaleX(if (h) 1.06f else 1f).scaleY(if (h) 1.06f else 1f).setDuration(110).start()
        v.elevation = if (h) dp(6).toFloat() else 0f
    }

    private fun pill(text: String, primary: Boolean, onClick: () -> Unit) {
        val tv = TextView(this).apply {
            this.text = text; textSize = 17f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            setPadding(dp(24), dp(11), dp(24), dp(11)); background = getDrawable(R.drawable.nv_btn_ghost)
            setTextColor(0xFFFFFFFF.toInt()); isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
        }
        // Solo el botón enfocado va en blanco (así de lejos se sabe siempre cuál está elegido)
        tv.setOnFocusChangeListener { _, h ->
            tv.background = getDrawable(if (h) R.drawable.nv_btn_primary else R.drawable.nv_btn_ghost)
            tv.setTextColor(if (h) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            tv.animate().scaleX(if (h) 1.06f else 1f).scaleY(if (h) 1.06f else 1f).setDuration(110).start()
        }
        findViewById<LinearLayout>(R.id.actions).addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
    }

    private fun buildSeasons() {
        val bar = findViewById<LinearLayout>(R.id.seasonBar); val list = findViewById<LinearLayout>(R.id.episodes)
        bar.removeAllViews(); list.removeAllViews()
        if (detail.type != "series" || detail.seasons.isEmpty()) return
        val chips = ArrayList<TextView>()
        detail.seasons.forEachIndexed { i, s ->
            val chip = TextView(this).apply {
                text = "T${s.number}"; textSize = 16f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(18), dp(8), dp(18), dp(8)); background = getDrawable(R.drawable.nv_chip)
                isSelected = i == 0; setTextColor(if (i == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()); isClickable = true; isFocusable = true
                setOnClickListener { chips.forEach { it.isSelected = false; it.setTextColor(0xFFFFFFFF.toInt()) }; isSelected = true; setTextColor(0xFF000000.toInt()); showEpisodes(s) }
            }
            focusScale(chip); chips.add(chip)
            bar.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        showEpisodes(detail.seasons.first())
    }

    private fun showEpisodes(s: Api.Season) {
        val list = findViewById<LinearLayout>(R.id.episodes); list.removeAllViews()
        for (e in s.episodes) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_episode_row, list, false)
            row.findViewById<TextView>(R.id.num).text = e.episode.toString()
            row.findViewById<TextView>(R.id.epTitle).text = e.title
            val ov = row.findViewById<TextView>(R.id.epOverview)
            if (e.overview.isNullOrEmpty()) ov.visibility = View.GONE else ov.text = e.overview
            e.thumbnail?.let { Glide.with(this).load(it).centerCrop().into(row.findViewById<ImageView>(R.id.thumb)) }
            row.setOnFocusChangeListener { _, h -> row.background = if (h) getDrawable(R.drawable.nv_focus_ring)?.mutate()?.also { (it as? android.graphics.drawable.GradientDrawable)?.setColor(0xFF24384C.toInt()) } else null }
            row.setOnClickListener { PlayLauncher.playEpisode(this, detail, e.season, e.episode) }
            list.addView(row)
        }
    }
}
