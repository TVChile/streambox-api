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
import dev.tvchile.app.phone.PhoneDetailActivity
import dev.tvchile.app.phone.PhoneSearchActivity
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.phone.RowsAdapter
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.ContinueWatching
import kotlinx.coroutines.launch
import org.json.JSONObject

// Inicio del celular: interfaz NATIVA (RecyclerView, nada de WebView). Mismas listas que la web (/v1/home) y
// "Continuar viendo" del equipo. Reusa el reproductor nativo y la app de TV comparten Api/PlayLauncher.
class MainActivity : ComponentActivity() {
    private val adapter = RowsAdapter { card -> openDetail(card.type, card.id) }
    private lateinit var loading: ProgressBar
    private lateinit var empty: TextView
    private var homeRows: List<RowModel> = emptyList()
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        loading = findViewById(R.id.loading)
        empty = findViewById(R.id.empty)
        findViewById<RecyclerView>(R.id.rows).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
            setHasFixedSize(true)
        }
        findViewById<View>(R.id.searchBtn).setOnClickListener {
            startActivity(Intent(this, PhoneSearchActivity::class.java))
        }
        // NetMirror: prepara su URL en segundo plano (así el play no espera), igual que antes
        NetMirror.init(this)
        NetMirror.warmUp()
        load()
    }

    override fun onResume() {
        super.onResume()
        if (loaded) render() // al volver del reproductor, refresca "Continuar viendo"
    }

    private fun openDetail(type: String, id: String) {
        startActivity(Intent(this, PhoneDetailActivity::class.java).putExtra("type", type).putExtra("id", id))
    }

    private fun load() {
        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            Api.ensureConfig(this@MainActivity)
            homeRows = try { Api.home(20).map { RowModel(it.title, it.items.map { i -> Card(i.id, i.type, i.title, i.year?.toString(), i.poster, false) }) } }
            catch (e: Exception) { emptyList() }
            loaded = true
            loading.visibility = View.GONE
            render()
            if (homeRows.isEmpty()) {
                empty.text = "No se pudo cargar. Revisa tu internet y vuelve a entrar."
                empty.visibility = View.VISIBLE
            } else empty.visibility = View.GONE
        }
    }

    private fun render() {
        val cw = ContinueWatching.load(this).map { cwCard(it) }
        val rows = if (cw.isNotEmpty()) listOf(RowModel("Continuar viendo", cw)) + homeRows else homeRows
        adapter.submit(rows)
    }

    private fun cwCard(o: JSONObject): Card {
        val type = o.optString("type")
        val sub = if (type == "series") "T${o.optInt("season")}:E${o.optInt("episode")}" else "Continuar"
        val img = o.optString("backdrop").ifEmpty { o.optString("poster") }.ifEmpty { null }
        return Card(o.optString("id"), type, o.optString("title"), sub, img, true)
    }
}
