package dev.tvchile.app.tv

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.FragmentActivity
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp
import kotlin.random.Random

// Trivia (08-12, pedido del usuario: «tiene que ser más como un juego, más interactivo; la sección de juegos sí con la
// interfaz de la app, pero el juego no»). Estilo de concurso de TV: escenario morado con focos, letra redonda (Baloo 2),
// 3 vidas, 3 rondas de 10 preguntas que suben de dificultad (fácil 30 s, media 25 s, difícil 20 s; valen 100/200/300),
// rachas que multiplican, comodines 50:50 y Saltar (uno de cada uno por ronda), +1 vida al pasar de ronda, confeti al
// acertar, temblor al fallar, estrellas al final, música y efectos propios (TriviaSound, se apagan en la portada). Se juega con el control: flechas, OK, teclas 1 a 4 y Atrás; también con el dedo.
// Las preguntas vienen de TriviaData (se editan en /trivia, sin APK nueva). 0 peticiones durante el juego.
//
// Todo se dibuja en un escenario fijo de 1200x675 dp que se escala para llenar la pantalla (en un celular en modo TV,
// con la pantalla más baja, se achica entero en vez de amontonarse).
class TriviaActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(tvScaledContext(newBase)) }
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    private enum class Screen { INTRO, QUIZ, END }
    private class RoundQ(val text: String, val answers: List<String>, val right: Int, val level: Int)

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var baloo: Typeface
    private lateinit var cats: List<TriviaData.Cat>

    // Estado del juego
    private var screen = Screen.INTRO
    private var focus = 0
    private var catIdx = 0
    private var rounds: List<List<RoundQ>> = emptyList() // una ronda por dificultad (fácil, media, difícil)
    private var roundNo = 0
    private var round: List<RoundQ> = emptyList()
    private var tLimit = 30
    private var totalOk = 0
    private var totalAsked = 0
    private var lastTick = -1
    private lateinit var sound: TriviaSound
    private var qi = 0
    private var picked = NONE
    private var score = 0
    private var shownScore = 0
    private var streak = 0
    private var bestStreak = 0
    private var lives = 3
    private val results = ArrayList<Int>() // OK, BAD, SKIP por pregunta de la ronda
    private var removed = HashSet<Int>()
    private var used50 = false
    private var usedSkip = false
    private var qStart = 0L
    private var frozenLeft = 0
    private var prevBest = -1

    // Vistas
    private lateinit var stage: FrameLayout
    private lateinit var intro: FrameLayout
    private lateinit var quiz: FrameLayout
    private lateinit var end: FrameLayout
    private lateinit var confetti: ConfettiView
    private val catTiles = ArrayList<Tile>()
    private var catCols = 1
    private val hearts = ArrayList<ImageView>()
    private lateinit var dots: LinearLayout
    private lateinit var streakPill: LinearLayout
    private lateinit var streakText: TextView
    private lateinit var scoreText: TextView
    private lateinit var ring: TimerRing
    private lateinit var catLabel: TextView
    private lateinit var questionText: TextView
    private lateinit var gainText: TextView
    private lateinit var grid: LinearLayout
    private val answerTiles = ArrayList<Tile>()
    private lateinit var lifeRow: LinearLayout
    private val lifeBtns = ArrayList<TextView>()
    private lateinit var feedRow: LinearLayout
    private lateinit var feedText: TextView
    private lateinit var nextBtn: TextView
    private lateinit var endTitle: TextView
    private val endStars = ArrayList<ImageView>()
    private lateinit var endScore: TextView
    private lateinit var endLine: TextView
    private lateinit var endRecord: TextView
    private val endBtns = ArrayList<TextView>()
    private var pulse: ValueAnimator? = null
    private lateinit var interlude: LinearLayout
    private lateinit var interTitle: TextView
    private lateinit var interSub: TextView
    private lateinit var interNote: TextView
    private var inInterlude = false
    private lateinit var soundBtn: TextView

    private val tick = object : Runnable {
        override fun run() {
            if (screen != Screen.QUIZ || picked != NONE) return
            val left = leftNow()
            ring.set(left, tLimit)
            if (left in 1..5 && left != lastTick) { lastTick = left; sound.play(TriviaSound.Fx.TICK, 0.8f) }
            if (left <= 0) answer(TIMEOUT) else ui.postDelayed(this, 200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TvSidebar.gamesOn(this)) { finish(); return } // Juegos solo con el modo prueba (08-12)
        TvSidebar.fullscreen(this)
        window.setBackgroundDrawable(null)
        baloo = ResourcesCompat.getFont(this, R.font.baloo2_extrabold) ?: Typeface.DEFAULT_BOLD
        sound = TriviaSound(this)
        cats = TriviaData.local(this).let { if (it.size >= 2) it + TriviaData.Cat(MIX, "Mezcla", "★", 0xFFF2C94C.toInt(), it.flatMap { c -> c.qs }) else it }
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0E0330.toInt()) }
        stage = FrameLayout(this).apply { background = StageBg(this@TriviaActivity); clipChildren = false }
        root.addView(stage, FrameLayout.LayoutParams(dp(W), dp(H), Gravity.CENTER))
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val s = minOf(v.width / dp(W).toFloat(), v.height / dp(H).toFloat()).coerceAtLeast(0.1f)
            if (stage.scaleX != s) { stage.scaleX = s; stage.scaleY = s }
        }
        intro = buildIntro(); quiz = buildQuiz(); end = buildEnd()
        for (l in listOf(intro, quiz, end)) stage.addView(l, FrameLayout.LayoutParams(-1, -1))
        interlude = buildInterlude()
        stage.addView(interlude, FrameLayout.LayoutParams(-1, -1))
        confetti = ConfettiView(this)
        stage.addView(confetti, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        show(Screen.INTRO)
    }

    override fun onPause() { super.onPause(); sound.pause(); ui.removeCallbacks(tick); if (screen == Screen.QUIZ && picked == NONE && !inInterlude) frozenLeft = leftNow() }
    override fun onResume() {
        super.onResume()
        sound.resume()
        // Al volver (Home y regreso) el reloj sigue desde donde quedó, no se pierde tiempo estando fuera
        if (screen == Screen.QUIZ && picked == NONE && !inInterlude && frozenLeft > 0) { qStart = SystemClock.elapsedRealtime() - (tLimit - frozenLeft) * 1000L; ui.post(tick) }
    }
    override fun onDestroy() { ui.removeCallbacksAndMessages(null); pulse?.cancel(); sound.release(); super.onDestroy() }

    // ---------------- Armado ----------------
    private fun text(t: String, size: Float, color: Int = WHITE): TextView = TextView(this).apply {
        text = t; typeface = baloo; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_DIP, size); includeFontPadding = false
    }

    private fun rounded(color: Int, r: Int, stroke: Int = 0, strokeColor: Int = WHITE) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat(); if (stroke > 0) setStroke(dp(stroke), strokeColor)
    }

    /** Una ficha de color con «canto» abajo (se ve en relieve) y anillo blanco cuando está elegida. */
    private inner class Tile(val view: FrameLayout, val ring: View, var color: Int, val radius: Int, val depth: Int) {
        fun paint(c: Int) {
            color = c
            val shade = Color.rgb((Color.red(c) * 0.62f).toInt(), (Color.green(c) * 0.62f).toInt(), (Color.blue(c) * 0.62f).toInt())
            view.background = LayerDrawable(arrayOf(rounded(shade, radius), rounded(c, radius))).apply {
                setLayerInset(0, 0, dp(depth), 0, 0); setLayerInset(1, 0, 0, 0, dp(depth))
            }
        }
        fun focused(on: Boolean, lift: Float) {
            ring.visibility = if (on) View.VISIBLE else View.INVISIBLE
            view.animate().scaleX(if (on) lift else 1f).scaleY(if (on) lift else 1f)
                .translationY(if (on) -dp(if (lift > 1f) 6 else 4).toFloat() else 0f).setDuration(140).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    /** [inside]: el anillo va por dentro de la ficha (las respuestas: nada sobresale del ancho de la pregunta). */
    private fun tile(color: Int, radius: Int, depth: Int = 7, inside: Boolean = false): Tile {
        val v = FrameLayout(this).apply { isClickable = true; clipChildren = false }
        val ring = View(this).apply { background = rounded(0, if (inside) radius else radius + 2, 5); visibility = View.INVISIBLE }
        val m = if (inside) 0 else -dp(5)
        v.addView(ring, FrameLayout.LayoutParams(-1, -1).apply { setMargins(m, m, m, if (inside) dp(depth) else dp(depth - 5)) })
        return Tile(v, ring, color, radius, depth).also { it.paint(color) }
    }

    private fun buildIntro(): FrameLayout {
        val f = FrameLayout(this).apply { clipChildren = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        // TRIVIA en relieve: tres capas de la misma palabra corridas hacia abajo
        val title = FrameLayout(this).apply { clipChildren = false }
        listOf(0xFF8E3B10.toInt() to 12, 0xFFE0811B.toInt() to 6, 0xFFFFD447.toInt() to 0).forEach { (c, off) ->
            title.addView(text("TRIVIA", 118f, c).apply { letterSpacing = 0.04f; translationY = dp(off).toFloat() })
        }
        ObjectAnimator.ofFloat(title, View.TRANSLATION_Y, 0f, -dp(10).toFloat()).apply {
            duration = 1200; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
        }
        col.addView(title, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(40) })
        col.addView(text("¿Cuánto sabes? Elige un tema", 30f), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(30) })
        // Temas: hasta 6 por fila
        val n = cats.size
        catCols = if (n <= 6) maxOf(1, n) else (n + 1) / 2
        val rows = (n + catCols - 1) / catCols
        val size = if (rows == 1) minOf(200, (1100 - (catCols - 1) * 22) / maxOf(1, catCols)) else minOf(170, (1100 - (catCols - 1) * 20) / catCols)
        val tall = if (rows == 1) 200 else 128
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        for (r in 0 until rows) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; clipChildren = false }
            for (c in 0 until catCols) {
                val i = r * catCols + c
                if (i >= n) break
                val cat = cats[i]
                val dark = isLight(cat.color)
                val t = tile(cat.color, 24, 8)
                val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                inner.addView(text(cat.icon.ifBlank { cat.name.take(1) }, if (rows == 1) 56f else 40f, if (dark) INK else WHITE), LinearLayout.LayoutParams(-2, -2))
                inner.addView(text(cat.name, if (rows == 1) 26f else 22f, if (dark) INK else WHITE).apply { gravity = Gravity.CENTER; maxLines = 2 },
                    LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
                inner.addView(text("", 17f, if (dark) INK else WHITE).apply { alpha = 0.9f; tag = "best" }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
                t.view.addView(inner, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(8) })
                t.view.setOnClickListener { focus = i; start(i) }
                catTiles.add(t)
                row.addView(t.view, LinearLayout.LayoutParams(dp(size), dp(tall)).apply { if (c > 0) leftMargin = dp(if (rows == 1) 22 else 20) })
            }
            grid.addView(row, LinearLayout.LayoutParams(-2, -2).apply { if (r > 0) topMargin = dp(18) })
        }
        col.addView(grid, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(if (rows == 1) 30 else 22) })
        col.addView(text("3 rondas que suben de dificultad  ·  3 vidas  ·  Comodines 50:50 y Saltar  ·  Rachas que suman más", 21f, 0xFFE7DCFF.toInt()),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(if (rows == 1) 34 else 22) })
        col.addView(text("Flechas para elegir · OK para jugar · Atrás para salir", 19f, 0xFFC9B8F5.toInt()),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
        if (n == 0) col.addView(text("No hay preguntas todavía. Conéctate a internet y vuelve a entrar.", 24f, 0xFFFF9B9B.toInt()),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(24) })
        f.addView(col, FrameLayout.LayoutParams(-1, -1))
        f.addView(text("‹ Salir", 22f, 0xFFFFD447.toInt()).apply { setPadding(dp(28), dp(22), dp(20), dp(12)); setOnClickListener { finish() } },
            FrameLayout.LayoutParams(-2, -2))
        soundBtn = text("", 20f).apply {
            gravity = Gravity.CENTER; setPadding(dp(22), dp(4), dp(22), 0)
            setOnClickListener { sound.toggle(); focus = cats.size; paintIntro() }
        }
        f.addView(soundBtn, FrameLayout.LayoutParams(-2, dp(46), Gravity.END or Gravity.TOP).apply { topMargin = dp(20); rightMargin = dp(28) })
        return f
    }

    /** Pantalla entre rondas: «RONDA 2 · Media», el tiempo por pregunta y la vida extra. OK (o 2,6 s) para seguir. */
    private fun buildInterlude(): LinearLayout {
        val l = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(0xF70E0330.toInt())
            visibility = View.GONE; isClickable = true; setOnClickListener { endInterlude() }
        }
        interTitle = text("", 110f, 0xFFFFD447.toInt()).apply { setShadowLayer(0.01f, 0f, dp(7).toFloat(), 0xFF8E3B10.toInt()) }
        l.addView(interTitle, LinearLayout.LayoutParams(-2, -2))
        interSub = text("", 40f); l.addView(interSub, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        interNote = text("", 26f, 0xFF5CFFA0.toInt()); l.addView(interNote, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })
        l.addView(text("OK para empezar", 22f, 0xFFC9B8F5.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(36) })
        return l
    }

    private fun buildQuiz(): FrameLayout {
        val f = FrameLayout(this).apply { clipChildren = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(40), dp(22), dp(40), 0); clipChildren = false; clipToPadding = false }
        // Barra de arriba: vidas, avance y puntos
        val hud = FrameLayout(this)
        val heartRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        repeat(3) {
            val h = ImageView(this).apply { setImageResource(R.drawable.ic_heart) }
            hearts.add(h); heartRow.addView(h, LinearLayout.LayoutParams(dp(42), dp(40)).apply { rightMargin = dp(8) })
        }
        hud.addView(heartRow, FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL))
        dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        hud.addView(dots, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val right = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        streakPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = rounded(0xFFFF7A1A.toInt(), 20)
            setPadding(dp(8), dp(4), dp(14), dp(2)); visibility = View.INVISIBLE
        }
        streakPill.addView(ImageView(this).apply { setImageResource(R.drawable.ic_flame) }, LinearLayout.LayoutParams(dp(22), dp(26)))
        streakText = text("x2", 24f); streakPill.addView(streakText, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(4) })
        right.addView(streakPill, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
        val scoreBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = rounded(0x59000000, 16, 2, 0x40FFFFFF); setPadding(dp(16), dp(6), dp(16), dp(4)); minimumWidth = dp(150)
        }
        // Las dos líneas centradas en la caja (antes «PUNTOS» y el número quedaban corridos entre sí)
        scoreBox.addView(text("PUNTOS", 13f, 0xFFC9B8F5.toInt()).apply { letterSpacing = 0.15f; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
        scoreText = text("0", 28f, 0xFFFFD447.toInt()).apply { gravity = Gravity.CENTER }
        scoreBox.addView(scoreText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        right.addView(scoreBox)
        hud.addView(right, FrameLayout.LayoutParams(-2, -1, Gravity.END or Gravity.CENTER_VERTICAL))
        col.addView(hud, LinearLayout.LayoutParams(-1, dp(64)))

        // Tarjeta de la pregunta con el reloj encima
        val cardBox = FrameLayout(this).apply { clipChildren = false; setPadding(0, dp(52), 0, 0); clipToPadding = false }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = LayerDrawable(arrayOf(rounded(0xFFC9B8F5.toInt(), 28), rounded(WHITE, 28))).apply {
                setLayerInset(0, 0, dp(12), 0, 0); setLayerInset(1, 0, 0, 0, dp(12))
            }
            setPadding(dp(50), dp(62), dp(50), dp(12 + 24))
        }
        catLabel = text("", 18f, 0xFF7B3FE4.toInt()).apply { letterSpacing = 0.1f }
        card.addView(catLabel, LinearLayout.LayoutParams(-2, -2))
        questionText = text("", 38f, INK).apply { gravity = Gravity.CENTER; maxLines = 2 }
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(questionText, 22, 38, 1, TypedValue.COMPLEX_UNIT_DIP)
        card.addView(questionText, LinearLayout.LayoutParams(-1, dp(100)).apply { topMargin = dp(8) })
        cardBox.addView(card, FrameLayout.LayoutParams(dp(1000), -2, Gravity.CENTER_HORIZONTAL))
        ring = TimerRing(this, baloo)
        // La caja tiene 52 dp arriba (para el reloj): el reloj sube esos 52 y queda mitad fuera, mitad dentro de la tarjeta
        cardBox.addView(ring, FrameLayout.LayoutParams(dp(104), dp(104), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = -dp(52) })
        gainText = text("", 46f, 0xFF1FB866.toInt()).apply { visibility = View.INVISIBLE }
        cardBox.addView(gainText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(26) })
        col.addView(cardBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // Las cuatro respuestas
        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        for (r in 0..1) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
            for (c in 0..1) {
                val i = r * 2 + c
                val t = tile(ANSWER_COLORS[i], 20, inside = true)
                val inner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), 0, dp(18), dp(7)) }
                val badge = text("${i + 1}", 30f).apply { gravity = Gravity.CENTER; background = rounded(0x38000000, 14); tag = "badge" }
                inner.addView(badge, LinearLayout.LayoutParams(dp(52), dp(52)))
                val label = text("", 30f).apply { maxLines = 2; tag = "label" }
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(label, 18, 30, 1, TypedValue.COMPLEX_UNIT_DIP)
                inner.addView(label, LinearLayout.LayoutParams(0, dp(70), 1f).apply { leftMargin = dp(16) })
                label.gravity = Gravity.CENTER_VERTICAL
                t.view.addView(inner, FrameLayout.LayoutParams(-1, -1))
                t.view.setOnClickListener { if (picked == NONE && i !in removed) answer(i) }
                answerTiles.add(t)
                row.addView(t.view, LinearLayout.LayoutParams(0, dp(84), 1f).apply { if (c == 1) leftMargin = dp(22) })
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (r == 1) topMargin = dp(18) })
        }
        col.addView(grid, LinearLayout.LayoutParams(dp(1000), -2).apply { topMargin = dp(24); gravity = Gravity.CENTER_HORIZONTAL })

        // Abajo: comodines (antes de responder) o el resultado y «Siguiente» (después)
        val bottom = FrameLayout(this)
        lifeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        listOf("50:50", "Saltar").forEachIndexed { j, l ->
            val b = text(l, 22f).apply { gravity = Gravity.CENTER; setPadding(dp(26), dp(4), dp(26), 0) }
            b.setOnClickListener { if (j == 0) fifty() else skip() }
            lifeBtns.add(b); lifeRow.addView(b, LinearLayout.LayoutParams(-2, dp(48)).apply { if (j == 1) leftMargin = dp(18) })
        }
        bottom.addView(lifeRow, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        feedRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.INVISIBLE }
        feedText = text("", 30f)
        feedRow.addView(feedText)
        nextBtn = text("Siguiente ›", 24f, INK).apply {
            gravity = Gravity.CENTER; setPadding(dp(30), dp(4), dp(30), 0)
            background = LayerDrawable(arrayOf(rounded(0xFFE0811B.toInt(), 26), rounded(0xFFFFD447.toInt(), 26))).apply {
                setLayerInset(0, 0, dp(5), 0, 0); setLayerInset(1, 0, 0, 0, dp(5))
            }
            setOnClickListener { next(false) }
        }
        feedRow.addView(nextBtn, LinearLayout.LayoutParams(-2, dp(56)).apply { leftMargin = dp(20) })
        bottom.addView(feedRow, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        col.addView(bottom, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(16) })
        f.addView(col, FrameLayout.LayoutParams(-1, -1))
        return f
    }

    private fun buildEnd(): FrameLayout {
        val f = FrameLayout(this).apply { clipChildren = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; clipChildren = false }
        endTitle = text("", 56f, 0xFFFFD447.toInt()).apply { setShadowLayer(0.01f, 0f, dp(5).toFloat(), 0xFF8E3B10.toInt()) }
        col.addView(endTitle, LinearLayout.LayoutParams(-2, -2))
        val stars = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        repeat(3) { i ->
            val s = ImageView(this).apply { setImageResource(R.drawable.ic_star) }
            endStars.add(s); stars.addView(s, LinearLayout.LayoutParams(dp(78), dp(78)).apply { if (i > 0) leftMargin = dp(14) })
        }
        col.addView(stars, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        col.addView(text("PUNTOS", 24f, 0xFFE7DCFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        endScore = text("0", 96f); col.addView(endScore, LinearLayout.LayoutParams(-2, -2))
        endLine = text("", 24f, 0xFFE7DCFF.toInt()); col.addView(endLine, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        endRecord = text("", 24f, 0xFF5CFFA0.toInt()); col.addView(endRecord, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; setPadding(dp(12), dp(4), dp(12), dp(4)); clipToPadding = false }
        listOf("Jugar otra vez", "Cambiar tema").forEachIndexed { i, l ->
            val b = text(l, 25f).apply { gravity = Gravity.CENTER; setPadding(dp(36), dp(4), dp(36), 0) }
            b.setOnClickListener { if (i == 0) start(catIdx) else toIntro() }
            endBtns.add(b); btns.addView(b, LinearLayout.LayoutParams(-2, dp(62)).apply { if (i > 0) leftMargin = dp(20) })
        }
        col.addView(btns, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(30) })
        f.addView(col, FrameLayout.LayoutParams(-1, -1))
        return f
    }

    // ---------------- Juego ----------------
    private fun show(s: Screen) {
        screen = s
        intro.visibility = if (s == Screen.INTRO) View.VISIBLE else View.GONE
        quiz.visibility = if (s == Screen.QUIZ) View.VISIBLE else View.GONE
        end.visibility = if (s == Screen.END) View.VISIBLE else View.GONE
        when (s) { Screen.INTRO -> paintIntro(); Screen.QUIZ -> paintQuiz(); Screen.END -> paintEnd() }
    }

    private fun toIntro() {
        ui.removeCallbacksAndMessages(null); pulse?.cancel(); inInterlude = false; interlude.visibility = View.GONE
        focus = catIdx; show(Screen.INTRO)
    }

    private fun paintIntro() {
        sound.music(true)
        catTiles.forEachIndexed { i, t ->
            val b = TriviaData.best(this, cats[i].id)
            (t.view.findViewWithTag<TextView>("best"))?.text = if (b < 0) "Nuevo" else "Récord ${fmt(b)}"
            t.focused(i == focus, 1.1f)
        }
        val f = focus == cats.size
        soundBtn.text = if (sound.on) "Sonido: Sí" else "Sonido: No"
        soundBtn.background = if (f) rounded(WHITE, 23, 4, 0xFFFFD447.toInt()) else rounded(0x24FFFFFF, 23, 2, 0x59FFFFFF)
        soundBtn.setTextColor(if (f) INK else WHITE)
    }

    private fun start(cat: Int) {
        if (cat !in cats.indices) return
        catIdx = cat
        // Una ronda por dificultad (10 preguntas cada una); si un tema no tiene de algún nivel, esa ronda no va
        rounds = (1..3).map { lv ->
            cats[cat].qs.filter { it.level == lv }.shuffled().take(ROUND).map { q ->
                val order = q.answers.indices.shuffled()
                RoundQ(q.text, order.map { q.answers[it] }, order.indexOf(0), lv)
            }
        }.filter { it.isNotEmpty() }
        if (rounds.isEmpty()) return
        sound.play(TriviaSound.Fx.OK); sound.music(true)
        roundNo = 0; score = 0; shownScore = 0; streak = 0; bestStreak = 0; lives = 3; totalOk = 0; totalAsked = 0
        hearts.forEach { it.setColorFilter(HEART); it.alpha = 1f; it.scaleX = 1f; it.scaleY = 1f }
        scoreText.text = "0"
        show(Screen.QUIZ)
        beginRound()
    }

    private fun beginRound() {
        round = rounds[roundNo]
        val lv = round.first().level
        tLimit = when (lv) { 1 -> 30; 2 -> 25; else -> 20 }
        qi = 0; results.clear(); used50 = false; usedSkip = false
        var bonus = false
        if (roundNo > 0 && lives < 3) { lives++; bonus = true; hearts[lives - 1].let { h ->
            h.setColorFilter(HEART); h.scaleX = 0.3f; h.scaleY = 0.3f
            h.animate().scaleX(1f).scaleY(1f).setStartDelay(700).setDuration(450).setInterpolator(OvershootInterpolator(3f)).start()
        } }
        dots.removeAllViews()
        repeat(round.size) { dots.addView(View(this), LinearLayout.LayoutParams(dp(16), dp(16)).apply { leftMargin = dp(5); rightMargin = dp(5) }) }
        // Pantalla de la ronda
        picked = NONE; removed = HashSet(); focus = 0; qStart = SystemClock.elapsedRealtime(); paintQuiz()
        questionText.alpha = 0f; answerTiles.forEach { it.view.alpha = 0f } // la pregunta no se lee antes de que corra el reloj
        interTitle.text = "RONDA ${roundNo + 1}"
        interSub.text = "${LEVEL_NAMES[lv - 1]}  ·  $tLimit segundos por pregunta"
        interNote.text = when {
            bonus -> "¡Ganaste una vida!  ·  Cada respuesta vale ${lv * 100}"
            roundNo > 0 -> "Comodines de vuelta  ·  Cada respuesta vale ${lv * 100}"
            else -> "Cada respuesta vale ${lv * 100} más el tiempo que sobre"
        }
        inInterlude = true
        interlude.visibility = View.VISIBLE; interlude.alpha = 0f
        interlude.animate().alpha(1f).setDuration(220).start()
        interTitle.scaleX = 0.3f; interTitle.scaleY = 0.3f
        interTitle.animate().scaleX(1f).scaleY(1f).setDuration(450).setInterpolator(OvershootInterpolator(2f)).start()
        sound.play(TriviaSound.Fx.ROUND)
        ui.postDelayed(interludeEnd, 2600)
    }

    private val interludeEnd = Runnable { endInterlude() }

    private fun endInterlude() {
        if (!inInterlude) return
        inInterlude = false
        ui.removeCallbacks(interludeEnd)
        interlude.animate().alpha(0f).setDuration(200).withEndAction { interlude.visibility = View.GONE }.start()
        beginQuestion()
    }

    private fun beginQuestion() {
        picked = NONE; removed = HashSet(); focus = 0; frozenLeft = 0; lastTick = -1
        qStart = SystemClock.elapsedRealtime()
        pulse?.cancel(); grid.translationX = 0f
        gainText.visibility = View.INVISIBLE
        paintQuiz()
        // La pregunta entra con un pequeño salto
        questionText.scaleX = 0.92f; questionText.scaleY = 0.92f; questionText.alpha = 0f
        questionText.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260).setInterpolator(OvershootInterpolator()).start()
        answerTiles.forEachIndexed { i, t ->
            t.view.alpha = 0f; t.view.translationY = dp(24).toFloat()
            t.view.animate().alpha(1f).translationY(0f).setStartDelay(80L + i * 60L).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
        }
        ui.removeCallbacks(tick); ui.post(tick)
    }

    private fun leftNow(): Int = maxOf(0, kotlin.math.ceil(tLimit - (SystemClock.elapsedRealtime() - qStart) / 1000.0).toInt())

    private fun paintQuiz() {
        if (round.isEmpty()) return
        val q = round[qi]
        val answered = picked != NONE
        catLabel.text = "${cats[catIdx].name.uppercase()} · RONDA ${roundNo + 1} · PREGUNTA ${qi + 1} DE ${round.size}"
        questionText.text = q.text
        ring.set(if (answered) frozenLeft else leftNow(), tLimit)
        for (i in 0 until dots.childCount) {
            val d = dots.getChildAt(i)
            val r = results.getOrNull(i)
            val c = when { r == OK -> 0xFF5CFFA0.toInt(); r == BAD -> 0xFFFF6B6B.toInt(); r == SKIP -> 0xFFC9B8F5.toInt(); i == qi -> WHITE; else -> 0x40FFFFFF }
            d.background = rounded(c, 8)
            val w = if (i == qi && r == null) dp(40) else dp(16)
            if (d.layoutParams.width != w) d.layoutParams = d.layoutParams.apply { width = w }
        }
        streakPill.visibility = if (streak >= 2) View.VISIBLE else View.INVISIBLE
        streakText.text = "x${minOf(3, streak)}"
        answerTiles.forEachIndexed { i, t ->
            val gone = i in removed
            val label = t.view.findViewWithTag<TextView>("label")
            val badge = t.view.findViewWithTag<TextView>("badge")
            label.text = if (gone) "" else q.answers[i]
            var color = ANSWER_COLORS[i]; var fg = if (i == 2) INK else WHITE; var a = if (gone) 0.12f else 1f; badge.text = "${i + 1}"
            if (answered) {
                when (i) {
                    q.right -> { color = 0xFF1FB866.toInt(); fg = WHITE; badge.text = "✓" }
                    picked -> { color = 0xFF6E2B2B.toInt(); fg = 0xFFFFD0D0.toInt(); badge.text = "✕" }
                    else -> a = 0.25f
                }
            }
            if (t.color != color) t.paint(color)
            label.setTextColor(fg); badge.setTextColor(WHITE)
            t.view.alpha = a
            t.focused(!answered && focus == i, 1f)
        }
        if (answered && picked == q.right) answerTiles[q.right].ring.visibility = View.VISIBLE // destella (answer)
        lifeRow.visibility = if (answered) View.INVISIBLE else View.VISIBLE
        feedRow.visibility = if (answered) View.VISIBLE else View.INVISIBLE
        lifeBtns.forEachIndexed { j, b ->
            val used = if (j == 0) used50 else usedSkip
            val f = !answered && focus == 4 + j
            b.background = if (f) rounded(WHITE, 24, 4, 0xFFFFD447.toInt()) else rounded(0x24FFFFFF, 24, 2, 0x59FFFFFF)
            b.setTextColor(if (f) INK else WHITE)
            b.alpha = if (used) 0.3f else 1f
        }
        nextBtn.text = when {
            lives <= 0 || (qi + 1 >= round.size && roundNo + 1 >= rounds.size) -> "Ver resultado ›"
            qi + 1 >= round.size -> "Ronda ${roundNo + 2} ›"
            else -> "Siguiente ›"
        }
    }

    private fun answer(i: Int) {
        if (picked != NONE || round.isEmpty()) return
        ui.removeCallbacks(tick)
        frozenLeft = leftNow()
        val q = round[qi]
        picked = i
        if (i == q.right) {
            streak++; bestStreak = maxOf(bestStreak, streak)
            val gain = (round[qi].level * 100 + frozenLeft * 5) * minOf(3, streak)
            score += gain; results.add(OK); totalOk++; totalAsked++
            sound.play(TriviaSound.Fx.RIGHT)
            feedText.text = if (streak >= 2) "¡Correcto! Racha x${minOf(3, streak)}" else "¡Correcto!"
            feedText.setTextColor(0xFF5CFFA0.toInt())
            gainText.text = "+${fmt(gain)}"; gainText.visibility = View.VISIBLE; gainText.alpha = 0f; gainText.translationY = 0f
            gainText.animate().alpha(1f).translationY(-dp(70).toFloat()).setDuration(1300).withEndAction { gainText.visibility = View.INVISIBLE }.start()
            countScore()
            confetti.burst()
            // La correcta destella (anillo blanco que se prende y apaga) hasta pasar a la siguiente; sin agrandarse
            val ringV = answerTiles[q.right].ring
            ringV.visibility = View.VISIBLE
            pulse = ValueAnimator.ofFloat(1f, 0.15f).apply {
                duration = 480; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
                addUpdateListener { ringV.alpha = it.animatedValue as Float }; start()
            }
        } else {
            streak = 0; lives--; results.add(BAD); totalAsked++
            sound.play(if (i == TIMEOUT) TriviaSound.Fx.TIMEOUT else TriviaSound.Fx.WRONG)
            feedText.text = if (i == TIMEOUT) "¡Se acabó el tiempo!" else "Era: ${q.answers[q.right]}"
            feedText.setTextColor(0xFFFF9B9B.toInt())
            ObjectAnimator.ofFloat(grid, View.TRANSLATION_X, 0f, -dp(14).toFloat(), dp(12).toFloat(), -dp(8).toFloat(), dp(5).toFloat(), 0f).setDuration(450).start()
            hearts.getOrNull(lives)?.let { h ->
                h.animate().scaleX(1.5f).scaleY(1.5f).setDuration(150).withEndAction {
                    h.setColorFilter(LOST); h.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
                }.start()
            }
        }
        paintQuiz()
    }

    private fun countScore() {
        val from = shownScore; val to = score; shownScore = score
        ValueAnimator.ofInt(from, to).apply { duration = 600; addUpdateListener { scoreText.text = fmt(it.animatedValue as Int) }; start() }
        scoreText.animate().scaleX(1.25f).scaleY(1.25f).setDuration(150).withEndAction { scoreText.animate().scaleX(1f).scaleY(1f).setDuration(200).start() }.start()
    }

    private fun fifty() {
        if (used50 || picked != NONE || round.isEmpty()) return
        val right = round[qi].right
        val wrong = (0..3).filter { it != right }.shuffled().take(2)
        used50 = true; removed = HashSet(wrong); sound.play(TriviaSound.Fx.LIFELINE)
        if (focus in removed || focus >= 4) focus = (0..3).first { it !in removed }
        wrong.forEach { w -> answerTiles[w].view.animate().alpha(0.12f).setDuration(250).start() }
        paintQuiz()
    }

    private fun skip() {
        if (usedSkip || picked != NONE) return
        usedSkip = true; ui.removeCallbacks(tick); sound.play(TriviaSound.Fx.LIFELINE)
        next(true)
    }

    private fun next(skipped: Boolean) {
        if (skipped) results.add(SKIP)
        pulse?.cancel()
        answerTiles.forEach { it.ring.alpha = 1f; it.ring.visibility = View.INVISIBLE }
        if (lives <= 0) { finishRound(); return }
        if (qi + 1 >= round.size) {
            if (roundNo + 1 >= rounds.size) { finishRound(); return }
            roundNo++; beginRound(); return
        }
        qi++
        beginQuestion()
    }

    private fun finishRound() {
        ui.removeCallbacks(tick)
        val id = cats[catIdx].id
        prevBest = TriviaData.best(this, id)
        if (score > prevBest) TriviaData.setBest(this, id, score)
        focus = 0
        show(Screen.END)
    }

    private fun paintEnd() {
        val n = rounds.sumOf { it.size }.coerceAtLeast(1)
        val ok = totalOk
        val ratio = ok.toFloat() / n
        val won = lives > 0
        val stars = when { ratio >= 0.9f -> 3; ratio >= 0.6f -> 2; ratio >= 0.3f -> 1; else -> 0 }
        endTitle.text = when { !won -> "¡Se acabaron las vidas!"; stars == 3 -> "¡Increíble!"; else -> "¡Completaste las ${rounds.size} rondas!" }
        sound.music(false)
        sound.play(if (won) TriviaSound.Fx.WIN else TriviaSound.Fx.LOSE)
        endScore.text = fmt(score)
        endLine.text = (if (won) "" else "Llegaste a la ronda ${roundNo + 1}  ·  ") + "$ok de $totalAsked correctas  ·  Mejor racha x${minOf(3, bestStreak)}"
        endRecord.text = when {
            prevBest < 0 -> "¡Primer récord en ${cats[catIdx].name}!"
            score > prevBest -> "¡Nuevo récord! Antes: ${fmt(prevBest)}"
            else -> "Récord: ${fmt(prevBest)}"
        }
        endStars.forEachIndexed { i, s ->
            s.setColorFilter(if (i < stars) 0xFFFFD447.toInt() else LOST)
            s.scaleX = 0f; s.scaleY = 0f
            s.animate().scaleX(1f).scaleY(1f).setStartDelay(200L + i * 250L).setDuration(450).setInterpolator(OvershootInterpolator(2.5f)).start()
        }
        endTitle.scaleX = 0.3f; endTitle.scaleY = 0.3f
        endTitle.animate().scaleX(1f).scaleY(1f).setDuration(450).setInterpolator(OvershootInterpolator()).start()
        if (stars >= 2) ui.postDelayed({ confetti.burst() }, 600)
        paintEndButtons()
    }

    private fun paintEndButtons() {
        endBtns.forEachIndexed { i, b ->
            val f = focus == i
            b.background = if (f) LayerDrawable(arrayOf(rounded(0xFFE0811B.toInt(), 31), rounded(0xFFFFD447.toInt(), 31))).apply {
                setLayerInset(0, 0, dp(6), 0, 0); setLayerInset(1, 0, 0, 0, dp(6))
            } else rounded(0x24FFFFFF, 31, 2, 0x59FFFFFF)
            b.setTextColor(if (f) INK else WHITE)
            b.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(120).start()
        }
    }

    // ---------------- Control remoto ----------------
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val k = e.keyCode
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e)
        if (e.action != KeyEvent.ACTION_DOWN) return k != KeyEvent.KEYCODE_HOME
        val ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A
        val back = k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE || k == KeyEvent.KEYCODE_BUTTON_B
        val num = when (k) { in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_4 -> k - KeyEvent.KEYCODE_1; in KeyEvent.KEYCODE_NUMPAD_1..KeyEvent.KEYCODE_NUMPAD_4 -> k - KeyEvent.KEYCODE_NUMPAD_1; else -> -1 }
        when (screen) {
            Screen.INTRO -> {
                if (back) { finish(); return true }
                val n = cats.size
                var f = focus
                if (f == n) { // botón de sonido (arriba a la derecha)
                    if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT) f = if (n > 0) minOf(catIdx, n - 1) else n
                    if (ok) { sound.toggle(); sound.play(TriviaSound.Fx.OK); paintIntro(); return true }
                } else {
                    if (n == 0) return true
                    when (k) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (f % catCols > 0) f--
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (f % catCols < catCols - 1 && f + 1 < n) f++
                        KeyEvent.KEYCODE_DPAD_UP -> f = if (f - catCols >= 0) f - catCols else n
                        KeyEvent.KEYCODE_DPAD_DOWN -> if (f + catCols < n) f += catCols
                    }
                    if (ok) { start(f); return true }
                }
                if (f != focus) { focus = f; sound.play(TriviaSound.Fx.MOVE, 0.6f); paintIntro() }
                return true
            }
            Screen.QUIZ -> {
                if (back) { toIntro(); return true }
                if (inInterlude) { if (ok) endInterlude(); return true }
                if (picked != NONE) { if (ok) { sound.play(TriviaSound.Fx.OK, 0.7f); next(false) }; return true }
                if (num >= 0) { if (num !in removed) answer(num); return true }
                var f = focus
                val free = { i: Int -> i !in removed }
                if (f < 4) {
                    when (k) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (f % 2 == 1 && free(f - 1)) f--
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (f % 2 == 0 && free(f + 1)) f++
                        KeyEvent.KEYCODE_DPAD_UP -> if (f > 1 && free(f - 2)) f -= 2
                        KeyEvent.KEYCODE_DPAD_DOWN -> f = if (f < 2 && free(f + 2)) f + 2 else 4
                    }
                } else {
                    when (k) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> f = 4
                        KeyEvent.KEYCODE_DPAD_RIGHT -> f = 5
                        KeyEvent.KEYCODE_DPAD_UP -> f = listOf(2, 3, 0, 1).first(free)
                    }
                }
                if (ok) { when { f < 4 -> answer(f); f == 4 -> fifty(); else -> skip() }; return true }
                if (f != focus) { focus = f; sound.play(TriviaSound.Fx.MOVE, 0.6f); paintQuiz() }
                return true
            }
            Screen.END -> {
                if (back) { toIntro(); return true }
                val was = focus
                when (k) { KeyEvent.KEYCODE_DPAD_LEFT -> focus = 0; KeyEvent.KEYCODE_DPAD_RIGHT -> focus = 1 }
                if (was != focus) sound.play(TriviaSound.Fx.MOVE, 0.6f)
                if (ok) { if (focus == 0) start(catIdx) else toIntro(); return true }
                paintEndButtons()
                return true
            }
        }
    }

    private fun fmt(n: Int): String { // 12.345 (con punto de miles, como en Chile)
        val s = n.toString(); val b = StringBuilder()
        s.forEachIndexed { i, ch -> if (i > 0 && (s.length - i) % 3 == 0) b.append('.'); b.append(ch) }
        return b.toString()
    }

    private fun isLight(c: Int) = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000 > 170

    companion object {
        const val W = 1200
        const val H = 675
        private const val ROUND = 10
        private val LEVEL_NAMES = arrayOf("Fácil", "Media", "Difícil")
        private const val MIX = -1
        private const val NONE = -1
        private const val TIMEOUT = -2
        private const val OK = 1
        private const val BAD = 2
        private const val SKIP = 3
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val INK = 0xFF1A0748.toInt()
        private const val HEART = 0xFFFF4D6D.toInt()
        private const val LOST = 0xFF4A2A85.toInt() // corazón perdido / estrella vacía
        private val ANSWER_COLORS = intArrayOf(0xFFFF5A5F.toInt(), 0xFF2D9CDB.toInt(), 0xFFF2C94C.toInt(), 0xFF27AE60.toInt())
    }
}

/** Fondo del escenario: degradado morado con dos focos y estrellas quietas (se dibuja una sola vez; nada se anima). */
private class StageBg(private val c: Context) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val stars = run {
        val r = Random(7)
        List(42) { floatArrayOf(r.nextFloat(), r.nextFloat(), 1f + r.nextInt(3), 0.25f + r.nextFloat() * 0.75f) }
    }
    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
        paint.shader = RadialGradient(w / 2, -h * 0.1f, w * 0.85f,
            intArrayOf(0xFF8A4DFF.toInt(), 0xFF3C1592.toInt(), 0xFF1A0748.toInt(), 0xFF0E0330.toInt()), floatArrayOf(0f, 0.38f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        // Focos: dos haces claros inclinados
        paint.shader = LinearGradient(0f, 0f, 0f, h, 0x22FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        for (side in listOf(-1f, 1f)) {
            canvas.save()
            canvas.rotate(-24f * side, if (side < 0) w * 0.08f else w * 0.92f, 0f)
            val x = if (side < 0) w * 0.08f else w * 0.92f
            canvas.drawRect(x - w * 0.15f, -h * 0.1f, x + w * 0.15f, h * 1.2f, paint)
            canvas.restore()
        }
        paint.shader = null
        val d = c.resources.displayMetrics.density
        for (s in stars) { star.alpha = (s[3] * 255).toInt(); canvas.drawCircle(s[0] * w, s[1] * h, s[2] * d / 2f, star) }
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/** Reloj redondo: anillo que se vacía y los segundos al medio (verde; naranja en los últimos 10). */
private class TimerRing(c: Context, private val face: Typeface) : View(c) {
    private var left = 30; private var total = 30
    private val d = c.resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A0748.toInt() }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 5 * d }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2EFFFFFF; style = Paint.Style.STROKE; strokeWidth = 8 * d }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8 * d; strokeCap = Paint.Cap.ROUND }
    private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textSize = 40 * d; textAlign = Paint.Align.CENTER }
    private val box = RectF()
    fun set(l: Int, t: Int) { if (l != left || t != total) { left = l; total = t; invalidate() } }
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val cx = w / 2; val cy = height / 2f; val r = w / 2
        canvas.drawCircle(cx, cy, r - 2.5f * d, bg)
        canvas.drawCircle(cx, cy, r - 2.5f * d, border)
        val rr = r - 12 * d
        canvas.drawCircle(cx, cy, rr, track)
        val color = if (left <= 10) 0xFFFF7A1A.toInt() else 0xFF5CFFA0.toInt()
        arc.color = color; num.color = color
        box.set(cx - rr, cy - rr, cx + rr, cy + rr)
        canvas.drawArc(box, -90f, 360f * left / total.coerceAtLeast(1), false, arc)
        canvas.drawText(left.toString(), cx, cy - (num.descent() + num.ascent()) / 2, num)
    }
}

/** Confeti al acertar: ~46 papelitos de colores que caen girando durante ~2 s y se apaga solo. */
private class ConfettiView(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val colors = intArrayOf(0xFFFFD447.toInt(), 0xFFFF5A5F.toInt(), 0xFF2D9CDB.toInt(), 0xFF27AE60.toInt(), Color.WHITE, 0xFFFF7A1A.toInt())
    private class P(val x: Float, val w: Float, val color: Int, val dur: Float, val delay: Float, val spin: Float, val drift: Float)
    private var parts: List<P> = emptyList()
    private var t = 0f
    private var anim: ValueAnimator? = null
    init { isClickable = false; isFocusable = false }
    fun burst() {
        val r = Random(System.nanoTime())
        parts = List(46) { P(0.08f + r.nextFloat() * 0.84f, (8 + r.nextInt(9)) * d, colors[it % colors.size], 1.2f + r.nextFloat() * 1.1f, r.nextFloat() * 0.3f, 180f + r.nextFloat() * 540f, (r.nextFloat() - 0.5f) * 80 * d) }
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 2.7f).apply {
            duration = 2700
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { parts = emptyList(); invalidate() }
            })
            start()
        }
    }
    override fun onDraw(canvas: Canvas) {
        if (parts.isEmpty()) return
        val top = 120 * d; val fall = 520 * d
        for (p in parts) {
            val k = ((t - p.delay) / p.dur)
            if (k < 0f || k > 1f) continue
            val e = k * k // cae acelerando
            paint.color = p.color; paint.alpha = ((1f - k) * 255).toInt()
            canvas.save()
            canvas.translate(p.x * width + p.drift * k, top - 20 * d + fall * e)
            canvas.rotate(p.spin * k)
            canvas.drawRoundRect(-p.w / 2, -8 * d, p.w / 2, 8 * d, 3 * d, 3 * d, paint)
            canvas.restore()
        }
    }
}
