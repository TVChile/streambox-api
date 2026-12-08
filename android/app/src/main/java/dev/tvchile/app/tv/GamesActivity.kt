package dev.tvchile.app.tv

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch

// Sección «Juegos» de la TV (08-12, pedido del usuario). Con el diseño de la app (fondo negro, menú lateral, foco
// blanco); el juego que se abre desde aquí tiene su propio estilo (TriviaActivity). Por ahora: Trivia y, de muestra,
// «Juegos retro · Próximamente». Al entrar se pregunta de fondo si hay preguntas nuevas (TriviaData.refresh).
class GamesActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(tvScaledContext(newBase)) }
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    private lateinit var triviaCard: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TvSidebar.gamesOn(this)) { finish(); return } // Juegos solo con el modo prueba (08-12)
        window.setBackgroundDrawable(null)
        setContentView(buildLayout())
        TvSidebar.attach(this, TvSidebar.Section.GAMES) { triviaCard.requestFocus() }
        triviaCard.requestFocus()
        lifecycleScope.launch { TriviaData.refresh(this@GamesActivity) }
    }

    private fun buildLayout(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(72 + 48), dp(40), dp(48), dp(24)) }
        col.addView(TextView(this).apply { text = "Juegos"; setTextColor(WHITE); textSize = 30f; setTypeface(typeface, Typeface.BOLD) })
        col.addView(TextView(this).apply { text = "Para jugar con el control de la TV."; setTextColor(SECONDARY); textSize = 18f },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6); bottomMargin = dp(30) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        triviaCard = triviaCard()
        row.addView(triviaCard, LinearLayout.LayoutParams(dp(420), dp(236)))
        row.addView(soonCard(), LinearLayout.LayoutParams(dp(420), dp(236)).apply { leftMargin = dp(26) })
        col.addView(row)
        col.addView(TextView(this).apply { text = "Presiona OK sobre «Trivia» para jugar."; setTextColor(TERTIARY); textSize = 17f },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(34) })
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        root.clipChildren = false; col.clipChildren = false; col.clipToPadding = false
        return root
    }

    private fun triviaCard(): View {
        val baloo = ResourcesCompat.getFont(this, R.font.baloo2_extrabold)
        val face = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(0xFF7B3FE4.toInt(), 0xFF2A0E61.toInt(), 0xFF120530.toInt())
            gradientRadius = dp(420).toFloat(); setGradientCenter(0.3f, 0.2f); cornerRadius = dp(16).toFloat()
        }
        val card = FrameLayout(this).apply {
            background = face; isFocusable = true; isClickable = true; clipToOutline = true
            if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
            contentDescription = "Trivia"
        }
        // Los cuatro colores del juego, como fichas
        val chips = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (pair in listOf(intArrayOf(0xFFFF5A5F.toInt(), 0xFF2D9CDB.toInt()), intArrayOf(0xFFF2C94C.toInt(), 0xFF27AE60.toInt()))) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, c -> r.addView(View(this).apply { background = rounded(c, 9) }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { if (i == 1) leftMargin = dp(8) }) }
            chips.addView(r, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(8) })
        }
        card.addView(chips, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply { topMargin = dp(22); rightMargin = dp(24) })
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), 0, dp(22), dp(20)) }
        text.addView(TextView(this).apply {
            this.text = "TRIVIA"; typeface = baloo; setTextColor(WHITE); textSize = 54f; includeFontPadding = false
            setShadowLayer(0.01f, 0f, dp(4).toFloat(), 0xFF3B1690.toInt())
        })
        text.addView(TextView(this).apply { this.text = "Preguntas y respuestas · 1 jugador"; setTextColor(0xFFE7DCFF.toInt()); textSize = 18f })
        card.addView(text, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        val ring = View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setStroke(dp(4), WHITE) }; visibility = View.INVISIBLE }
        card.addView(ring, FrameLayout.LayoutParams(-1, -1))
        card.setOnFocusChangeListener { v, has ->
            ring.visibility = if (has) View.VISIBLE else View.INVISIBLE
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(150).start()
        }
        card.setOnClickListener {
            startActivity(Intent(this, TriviaActivity::class.java))
            TvSidebar.noAnim(this)
        }
        return card
    }

    private fun soonCard(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; background = rounded(0xFF15181C.toInt(), 16)
        setPadding(dp(22), 0, dp(22), dp(22))
        addView(TextView(context).apply { text = "Juegos retro"; setTextColor(0xFFC8C8CC.toInt()); textSize = 26f; setTypeface(typeface, Typeface.BOLD) })
        addView(TextView(context).apply { text = "Próximamente"; setTextColor(TERTIARY); textSize = 18f })
    }

    private fun rounded(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (FocusWall.blocks(this, event)) return true
        if (event.keyCode == KeyEvent.KEYCODE_GUIDE) { if (event.action == KeyEvent.ACTION_UP) TvSidebar.openLiveGuide(this); return true }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val SECONDARY = 0xFFC8C8CC.toInt()
        private const val TERTIARY = 0xFFA8A8AE.toInt()
    }
}
