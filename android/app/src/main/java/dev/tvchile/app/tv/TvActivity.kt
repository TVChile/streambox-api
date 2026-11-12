package dev.tvchile.app.tv

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import dev.tvchile.app.MainActivity
import dev.tvchile.app.R
import dev.tvchile.app.phone.Card
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch

// Catálogo de la TV (1.9.142, diseño tipo plataformas de pago, hecho a mano sin Leanback): arriba la portada del
// título enfocado (fondo grande que cambia con fundido, logo, datos y sinopsis); abajo las filas, con la fila y la tarjeta enfocadas siempre en el mismo lugar (la lista se desliza por debajo).
// Consumo (REGLA 1): igual o menos que antes. El inicio se muestra al instante desde el equipo y solo se vuelve a
// pedir si el guardado tiene más de 5 min; la ficha del título enfocado se pide cuando el foco se detiene 0,45 s
// (como antes) y queda en memoria 30 min (volver a un título o abrir su ficha ya no la pide de nuevo).
class TvActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private val adapter = TvRowsAdapter(
        onFocus = { c -> showHero(c) },
        onClick = { c -> openDetail(c.type, c.id) },
    )
    private lateinit var fade: Crossfade
    private lateinit var info: View
    private lateinit var logo: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var overview: TextView
    private lateinit var rows: RecyclerView
    private val ui = Handler(Looper.getMainLooper())
    private var focusedId = ""
    private var home: List<Api.Row> = emptyList()
    private var shownKey = ""     // lo que está dibujado (para no redibujar si nada cambió)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (dev.tvchile.app.Device.redirectIfNeeded(this)) return
        // Al abrir la app se entra siempre a En vivo (1.9.49, pedido del usuario); el catálogo se abre desde el menú
        if (!intent.getBooleanExtra(TvSidebar.EXTRA_CATALOG, false)) {
            startActivity(android.content.Intent(this, LiveActivity::class.java)); TvSidebar.noAnim(this); finish(); return
        }
        setContentView(R.layout.activity_tv)
        val backdrop = findViewById<ImageView>(R.id.tvBackdrop); val backdrop2 = findViewById<ImageView>(R.id.tvBackdrop2)
        val bdFade = findViewById<View>(R.id.tvBdFade)
        info = findViewById(R.id.tvInfo); logo = findViewById(R.id.tvLogo)
        title = findViewById(R.id.tvTitle); meta = findViewById(R.id.tvMeta); overview = findViewById(R.id.tvOverview)
        rows = findViewById(R.id.tvRows)
        // Fondo: desde arriba hasta un poco por debajo del comienzo de las filas (se funde con ellas), 16:9 y como
        // mínimo el 62 % del ancho. En una TV 16:9 (675 dp de alto) queda más grande que en un celular en modo TV (540).
        val dm = resources.displayMetrics
        val h = dm.heightPixels - dp(300 - 64)
        val w = (h * 16 / 9).coerceIn((dm.widthPixels * 0.62).toInt(), (dm.widthPixels * 0.78).toInt())
        for (v in listOf(backdrop, backdrop2, bdFade)) v.layoutParams = v.layoutParams.apply { width = w; height = h }
        fade = Crossfade(backdrop, backdrop2)
        // Con más alto (TV 16:9) cabe una línea más de sinopsis
        overview.maxLines = if (dm.heightPixels >= dp(620)) 3 else 2
        rows.layoutManager = AnchorLayoutManager(this, LinearLayoutManager.VERTICAL)
        rows.itemAnimator = null
        rows.adapter = adapter
        TvSidebar.attach(this, TvSidebar.Section.HOME) { rows.scrollToPosition(0); focusFirst() }
        // Atrás: si se bajó por las filas, primero vuelve arriba (a la primera fila); desde arriba, sale a En vivo
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val first = (rows.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                if (first > 0) { rows.scrollToPosition(0); focusFirst() } else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        showSkeleton()
        load()
    }

    // Con el control: si por algo no hay nada enfocado (p. ej. la fila se redibujó), la primera tecla devuelve el foco
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && ::rows.isInitialized && window.decorView.findFocus() == null &&
            event.keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_CENTER) { focusFirst(); return true }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() { super.onResume(); if (home.isNotEmpty()) render() }

    // ---------- Portada del título enfocado ----------
    private fun showHero(c: Card) {
        if (c.id.isEmpty() || c.id == focusedId) return
        focusedId = c.id
        ui.removeCallbacksAndMessages(TOKEN)
        val known = Api.detailsCached(c.type, c.id)
        if (known != null) { fill(c, known, true); return }
        // Al instante lo que ya se sabe (nombre, tipo y año); el logo, la nota y la sinopsis llegan con la ficha
        Glide.with(this).clear(logo); logo.visibility = View.GONE
        title.text = c.title; title.visibility = View.VISIBLE
        meta.text = CatalogUi.meta(c.type, c.year, null)
        overview.text = ""
        // El fondo se carga cuando el foco se detiene un momento (1.9.53, rendimiento): al recorrer rápido la fila no
        // se baja ni decodifica una imagen grande en cada paso
        ui.postAtTime({ if (focusedId == c.id) fade.show(CatalogUi.backdropOf(c.id)) }, TOKEN, SystemClock.uptimeMillis() + 180)
        // La ficha se pide con un respiro (no en cada movimiento)
        ui.postAtTime({
            lifecycleScope.launch {
                val d = runCatching { Api.details(c.type, c.id) }.getOrNull() ?: return@launch
                if (focusedId == c.id) fill(c, d)
            }
        }, TOKEN, SystemClock.uptimeMillis() + 450)
    }

    // known = la ficha ya estaba en memoria: el logo sale casi seguro al instante, así que no se muestra antes el nombre
    private fun fill(c: Card, d: Api.Details, known: Boolean = false) {
        meta.text = CatalogUi.meta(c.type, c.year, d)
        overview.text = d.overview ?: ""
        fade.show(d.backdrop ?: CatalogUi.backdropOf(c.id))
        title.text = d.title.ifEmpty { c.title }
        if (d.logo == null) { Glide.with(this).clear(logo); logo.visibility = View.GONE; title.visibility = View.VISIBLE; return }
        // El logo del título reemplaza al nombre escrito en cuanto está listo (si falla, queda el nombre)
        if (known) { title.visibility = View.GONE; logo.visibility = View.VISIBLE } else title.visibility = View.VISIBLE
        Glide.with(this).load(d.logo).listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                logo.post { if (focusedId == c.id) { logo.visibility = View.GONE; title.visibility = View.VISIBLE } }
                return false
            }
            override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                logo.post { if (focusedId == c.id) { logo.visibility = View.VISIBLE; title.visibility = View.GONE } }
                return false
            }
        }).into(logo)
    }

    private fun openDetail(type: String, id: String) =
        startActivity(Intent(this, DetailActivity::class.java).putExtra("type", type).putExtra("id", id))

    // Mientras llega el inicio por primera vez: filas de tarjetas vacías (después se muestra al instante el guardado)
    private fun showSkeleton() {
        val blank = List(9) { Card("", "", "", null, null, false) }
        adapter.submit(listOf(RowModel("", blank), RowModel("", blank)))
    }

    private fun load() {
        lifecycleScope.launch {
            Api.ensureConfig(this@TvActivity)
            // Al instante lo guardado en el equipo; lo nuevo lo reemplaza en silencio (solo si cambió)
            Api.homeCached(this@TvActivity)?.let { home = it; render() }
            if (!Api.homeFresh()) {
                val fresh = try { Api.home(20, this@TvActivity) } catch (e: Exception) { emptyList() }
                if (fresh.isNotEmpty() && fresh != home) { home = fresh; render() }
            }
            if (home.isEmpty()) {
                adapter.submit(emptyList())
                Toast.makeText(this@TvActivity, "No se pudo cargar el catálogo. Revisa tu internet.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun render() {
        val list = ArrayList<RowModel>()
        val cw = ContinueWatching.load(this).map { MainActivity.cwCard(it) }
        if (cw.isNotEmpty()) list.add(RowModel("Continuar viendo", cw))
        home.mapTo(list) { r -> RowModel(r.title, r.items.map { i -> Card(i.id, i.type, i.title, null, i.poster, false, year = i.year) }, type = r.type) }
        // Si no cambió nada (volver de una ficha sin reproducir), no se redibuja: el foco y las filas quedan donde estaban
        val key = cw.joinToString(",") { "${it.id}:${it.subtitle}:${it.progress}" } + "|" + System.identityHashCode(home)
        if (key == shownKey) return
        shownKey = key
        focusedId = ""
        adapter.submit(list)
        rows.scrollToPosition(0)
        list.firstOrNull()?.cards?.firstOrNull()?.let { showHero(it) }
        focusFirst()
    }

    private fun focusFirst() {
        rows.post {
            val first = rows.findViewHolderForAdapterPosition(0) as? TvRowsAdapter.VH ?: return@post
            first.list.post { first.list.getChildAt(0)?.requestFocus() }
        }
    }

    override fun onDestroy() { ui.removeCallbacksAndMessages(null); super.onDestroy() }

    private companion object { val TOKEN = Any() }
}
