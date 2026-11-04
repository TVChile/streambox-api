package dev.tvchile.app.phone

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.ContinueWatching
import dev.tvchile.app.tv.PlayLauncher
import kotlinx.coroutines.launch

// Ficha táctil: imagen, datos, botones (Reproducir / Continuar / Tráiler) y, en series, los episodios por temporada.
class PhoneDetailActivity : ComponentActivity() {
    private lateinit var detail: Api.Details

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_phone_detail)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        val type = intent.getStringExtra("type") ?: "movie"
        val id = intent.getStringExtra("id") ?: return finish()
        lifecycleScope.launch {
            Api.ensureConfig(this@PhoneDetailActivity)
            try {
                detail = Api.details(type, id)
                bind()
            } catch (e: Exception) {
                Toast.makeText(this@PhoneDetailActivity, "No se pudo abrir la ficha: ${e.message}", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::detail.isInitialized) buildButtons() // refresca "Continuar" al volver del reproductor
    }

    private fun bind() {
        findViewById<TextView>(R.id.title).text = detail.title
        findViewById<TextView>(R.id.meta).text = listOfNotNull(
            detail.year?.toString(),
            detail.rating?.let { "★ ${"%.1f".format(it)}" },
            detail.runtime?.let { "$it min" },
            detail.genres.take(3).joinToString(", ").ifEmpty { null },
        ).joinToString("  ·  ")
        findViewById<TextView>(R.id.overview).text = detail.overview ?: ""
        (detail.backdrop ?: detail.poster)?.let { Glide.with(this).load(it).centerCrop().into(findViewById<ImageView>(R.id.backdrop)) }
        buildButtons()
        buildSeasons()
    }

    private fun buildButtons() {
        val box = findViewById<LinearLayout>(R.id.buttons)
        box.removeAllViews()
        val cw = ContinueWatching.load(this).firstOrNull { it.optString("id") == detail.id }
        val pos = cw?.optDouble("pos", 0.0) ?: 0.0
        if (detail.type == "series") {
            if (cw != null) pill("▶ Continuar T${cw.optInt("season")}:E${cw.optInt("episode")}", true) {
                PlayLauncher.playEpisode(this, detail, cw.optInt("season"), cw.optInt("episode"), pos)
            }
            detail.seasons.firstOrNull()?.episodes?.firstOrNull()?.let { first ->
                pill(if (cw != null) "Desde el principio" else "▶ Reproducir", cw == null) {
                    PlayLauncher.playEpisode(this, detail, first.season, first.episode)
                }
            }
        } else {
            if (cw != null) pill("▶ Continuar", true) { PlayLauncher.playMovie(this, detail, pos) }
            pill(if (cw != null) "Desde el inicio" else "▶ Reproducir", cw == null) { PlayLauncher.playMovie(this, detail) }
        }
        detail.trailer?.let { url ->
            pill("Tráiler", false) {
                runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                    .onFailure { Toast.makeText(this, "No hay app para abrir el tráiler.", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun pill(text: String, primary: Boolean, onClick: () -> Unit) {
        val box = findViewById<LinearLayout>(R.id.buttons)
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = getDrawable(if (primary) R.drawable.next_bg else R.drawable.pill_bg)
            if (primary) setTextColor(0xFF000000.toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        box.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
    }

    private fun buildSeasons() {
        val box = findViewById<LinearLayout>(R.id.seasons)
        box.removeAllViews()
        if (detail.type != "series") return
        for (s in detail.seasons) {
            box.addView(TextView(this).apply {
                text = "Temporada ${s.number}"
                setTextColor(0xFFF2F2F5.toInt())
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(16), dp(16), dp(16), dp(8))
            })
            val rv = RecyclerView(this).apply {
                layoutManager = LinearLayoutManager(this@PhoneDetailActivity, LinearLayoutManager.HORIZONTAL, false)
                setPadding(dp(12), 0, dp(12), 0)
                clipToPadding = false
                adapter = EpisodesAdapter(s.episodes) { e -> PlayLauncher.playEpisode(this@PhoneDetailActivity, detail, e.season, e.episode) }
            }
            box.addView(rv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }
}
