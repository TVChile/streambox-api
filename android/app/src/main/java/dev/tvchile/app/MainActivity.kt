package dev.tvchile.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.Hero
import dev.tvchile.app.phone.HomeAdapter
import dev.tvchile.app.phone.PhoneDetailActivity
import dev.tvchile.app.phone.PhoneSearchActivity
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.ContinueWatching
import kotlinx.coroutines.launch
import org.json.JSONObject

// Inicio del celular con el diseño de Nuvio: portada arriba, "Continuar viendo" y filas de pósters, barra inferior.
class MainActivity : ComponentActivity() {
    private val adapter = HomeAdapter(
        onCard = { type, id -> openDetail(type, id) },
        onHero = { h -> openDetail(h.type, h.id) },
    )
    private lateinit var loading: ProgressBar
    private lateinit var empty: TextView
    private var hero: Hero? = null
    private var homeRows: List<RowModel> = emptyList()
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Device.redirectIfNeeded(this)) return
        setContentView(R.layout.activity_main)
        loading = findViewById(R.id.loading)
        empty = findViewById(R.id.empty)
        findViewById<RecyclerView>(R.id.rows).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }
        findViewById<View>(R.id.navHome).setOnClickListener { findViewById<RecyclerView>(R.id.rows).smoothScrollToPosition(0) }
        findViewById<View>(R.id.navSearch).setOnClickListener { startActivity(Intent(this, PhoneSearchActivity::class.java)) }
        findViewById<View>(R.id.navLive).setOnClickListener { startActivity(Intent(this, dev.tvchile.app.phone.PhoneLiveActivity::class.java)) }
        findViewById<View>(R.id.navSettings).setOnClickListener { Device.showSettings(this) }
        NetMirror.init(this)
        NetMirror.warmUp()
        load()
    }

    override fun onResume() {
        super.onResume()
        if (loaded) render()
    }

    private fun openDetail(type: String, id: String) {
        startActivity(Intent(this, PhoneDetailActivity::class.java).putExtra("type", type).putExtra("id", id))
    }

    private fun load() {
        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            Api.ensureConfig(this@MainActivity)
            homeRows = try {
                Api.home(20).map { r -> RowModel(r.title, r.items.map { i -> Card(i.id, i.type, i.title, null, i.poster, false) }) }
            } catch (e: Exception) { emptyList() }
            // Portada: el primer título de la primera fila (su backdrop y sinopsis)
            val first = homeRows.firstOrNull { it.cards.isNotEmpty() }?.cards?.firstOrNull()
            if (first != null) {
                hero = try {
                    val d = Api.details(first.type, first.id)
                    Hero(d.id, d.type, d.title, d.overview, d.backdrop ?: d.poster)
                } catch (e: Exception) { Hero(first.id, first.type, first.title, null, first.image) }
            }
            loaded = true
            loading.visibility = View.GONE
            render()
            empty.visibility = if (homeRows.isEmpty()) View.VISIBLE else View.GONE
            if (homeRows.isEmpty()) empty.text = "No se pudo cargar. Revisa tu internet y vuelve a entrar."
        }
    }

    private fun render() {
        val list = ArrayList<RowModel>()
        hero?.let { list.add(RowModel("", emptyList(), it)) }
        val cw = ContinueWatching.load(this).map { cwCard(it) }
        if (cw.isNotEmpty()) list.add(RowModel("Continuar viendo", cw))
        list.addAll(homeRows)
        adapter.submit(list)
    }

    private fun cwCard(o: JSONObject): Card {
        val type = o.optString("type")
        val badge = if (type == "series") "T${o.optInt("season")}:E${o.optInt("episode")}" else "Seguir"
        val img = o.optString("backdrop").ifEmpty { o.optString("poster") }.ifEmpty { null }
        val pos = o.optDouble("pos", 0.0); val dur = o.optDouble("dur", 0.0)
        val prog = if (dur > 0) (pos / dur).toFloat() else 0f
        return Card(o.optString("id"), type, o.optString("title"), badge, img, true, prog)
    }
}
