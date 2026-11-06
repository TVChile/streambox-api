package dev.tvchile.app.tv

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.RowModel
import kotlinx.coroutines.launch
import org.json.JSONObject

// Inicio de la TV, idéntico a Nuvio (hecho a mano, sin Leanback): menú lateral de iconos que se abre, fondo del
// título enfocado arriba a la derecha, info a la izquierda y filas ancladas abajo. Foco azul.
class TvActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private val adapter = TvRowsAdapter(
        onFocus = { c -> showHero(c) },
        onClick = { c -> openDetail(c.type, c.id) },
    )
    private lateinit var backdrop: ImageView
    private lateinit var bdFade: View
    private lateinit var info: View
    private lateinit var logo: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var overview: TextView
    private lateinit var rows: RecyclerView
    private val ui = Handler(Looper.getMainLooper())
    private var focusedId = ""
    private var homeRows: List<RowModel> = emptyList()
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (dev.tvchile.app.Device.redirectIfNeeded(this)) return
        // Al abrir la app se entra siempre a En vivo (1.9.49, pedido del usuario); el catálogo se abre desde el menú
        if (!intent.getBooleanExtra(TvSidebar.EXTRA_CATALOG, false)) {
            startActivity(android.content.Intent(this, LiveActivity::class.java)); TvSidebar.noAnim(this); finish(); return
        }
        setContentView(R.layout.activity_tv)
        backdrop = findViewById(R.id.tvBackdrop); bdFade = findViewById(R.id.tvBdFade)
        info = findViewById(R.id.tvInfo); logo = findViewById(R.id.tvLogo)
        title = findViewById(R.id.tvTitle); meta = findViewById(R.id.tvMeta); overview = findViewById(R.id.tvOverview)
        rows = findViewById(R.id.tvRows)
        // Fondo = 72 % del ancho (como Nuvio)
        val w = resources.displayMetrics.widthPixels
        for (v in listOf(backdrop, bdFade)) v.layoutParams = v.layoutParams.apply { width = (w * 0.72).toInt() }
        rows.layoutManager = LinearLayoutManager(this)
        rows.adapter = adapter
        TvSidebar.attach(this, TvSidebar.Section.HOME) { rows.smoothScrollToPosition(0); focusFirst() }
        load()
    }

    override fun onResume() { super.onResume(); if (loaded) render() }

    // ---------- Fondo del título enfocado ----------
    private fun showHero(c: Card) {
        focusedId = c.id
        title.text = c.title
        meta.text = ""; overview.text = ""; logo.visibility = View.GONE
        val tt = if (Regex("^tt\\d+$").matches(c.id)) c.id else null
        // El fondo se carga cuando el foco se detiene un momento (1.9.53, rendimiento): al recorrer rápido la fila no se
        // baja ni decodifica una imagen grande en cada paso
        ui.removeCallbacksAndMessages("bd")
        ui.postAtTime({
            if (focusedId != c.id) return@postAtTime
            if (tt != null) Glide.with(this).load("https://images.metahub.space/background/medium/$tt/img").centerCrop().into(backdrop)
            else backdrop.setImageDrawable(null)
        }, "bd", android.os.SystemClock.uptimeMillis() + 180)
        // La sinopsis/logo se piden con un respiro (no en cada movimiento)
        ui.removeCallbacksAndMessages("hero")
        ui.postAtTime({
            lifecycleScope.launch {
                val d = runCatching { Api.details(c.type, c.id) }.getOrNull() ?: return@launch
                if (focusedId != c.id) return@launch
                overview.text = d.overview ?: ""
                meta.text = listOfNotNull(d.year?.toString(), d.rating?.let { "★ ${"%.1f".format(it)}" }, d.genres.take(2).joinToString(", ").ifEmpty { null }).joinToString("  ·  ")
                d.logo?.let { Glide.with(this@TvActivity).load(it).into(logo); logo.visibility = View.VISIBLE }
            }
        }, "hero", android.os.SystemClock.uptimeMillis() + 450)
    }

    private fun openDetail(type: String, id: String) =
        startActivity(Intent(this, DetailActivity::class.java).putExtra("type", type).putExtra("id", id))

    private fun load() {
        lifecycleScope.launch {
            Api.ensureConfig(this@TvActivity)
            homeRows = try { Api.home(20).map { r -> RowModel(r.title, r.items.map { i -> Card(i.id, i.type, i.title, null, i.poster, false) }) } }
            catch (e: Exception) { emptyList() }
            loaded = true
            render()
            homeRows.firstOrNull { it.cards.isNotEmpty() }?.cards?.firstOrNull()?.let { showHero(it) }
            ui.postDelayed({ focusFirst() }, 300)
            if (homeRows.isEmpty()) Toast.makeText(this@TvActivity, "No se pudo cargar el inicio. Revisa tu internet.", Toast.LENGTH_LONG).show()
        }
    }

    private fun render() {
        val list = ArrayList<RowModel>()
        val cw = ContinueWatching.load(this).map { cwCard(it) }
        if (cw.isNotEmpty()) list.add(RowModel("Continuar viendo", cw))
        list.addAll(homeRows)
        adapter.submit(list)
    }

    private fun focusFirst() {
        rows.post {
            val firstRow = rows.getChildAt(0)?.findViewById<RecyclerView>(R.id.rowList)
            firstRow?.post { firstRow.getChildAt(0)?.requestFocus() }
        }
    }

    private fun cwCard(o: JSONObject): Card {
        val type = o.optString("type")
        val badge = if (type == "series") "T${o.optInt("season")}:E${o.optInt("episode")}" else "Seguir"
        val img = o.optString("backdrop").ifEmpty { o.optString("poster") }.ifEmpty { null }
        val pos = o.optDouble("pos", 0.0); val dur = o.optDouble("dur", 0.0)
        return Card(o.optString("id"), type, o.optString("title"), badge, img, true, if (dur > 0) (pos / dur).toFloat() else 0f)
    }
}
