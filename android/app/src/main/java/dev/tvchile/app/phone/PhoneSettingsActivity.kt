package dev.tvchile.app.phone

import dev.tvchile.app.NvDialog
import dev.tvchile.app.PlayerOptions
import dev.tvchile.app.TextSize
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import dev.tvchile.app.BuildConfig
import dev.tvchile.app.Device
import dev.tvchile.app.R
import dev.tvchile.app.Updater

// Configuración del celular como pantalla propia (1.9.185, pedido del usuario 17-11: «en celular la configuración igual
// la tienes que mejorar»; antes era un cuadro de diálogo con una lista). Diseño del celular: volver + título arriba,
// secciones con tarjetas redondeadas y filas grandes para el dedo (nombre, explicación corta y el valor a la derecha).
// Las opciones con varios valores se eligen en una lista; las acciones se hacen al tocar. Modo prueba: tocar 7 veces
// «Versión instalada» (igual que en la TV). 0 peticiones (salvo «Buscar actualizaciones», 1 a Pages).
class PhoneSettingsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) } // 1.9.231: tamaño de letra
    private class Row(val icon: Int, val label: String, val value: () -> String, val onTap: () -> Unit)

    private val player get() = getSharedPreferences("player", MODE_PRIVATE)
    private lateinit var list: LinearLayout
    private var taps = 0
    private var lastTap = 0L

    private lateinit var scroll: ScrollView

    // 15-12 (pedido del usuario: «en celular Configuración pasa a ser Mi perfil y dentro de Mi perfil están los ajustes»):
    // es una sección de la barra de abajo (sin botón de volver); arriba el perfil (imagen grande, nombre y «Cambiar de
    // perfil»), después la familia y al final los ajustes de siempre. La TV sigue con Configuración.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.nv_bg)) }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(20)) }
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layoutInflater.inflate(R.layout.phone_nav, root, false))
        setContentView(root)
        PhoneNav.attach(this, PhoneNav.Tab.SETTINGS) { scroll.smoothScrollTo(0, 0) }
        render()
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) render() }

    // 15-12 (celular como Netflix, maqueta «Mi perfil» elegida por el usuario): una sola lista de filas con un círculo
    // oscuro con ícono, el nombre y el valor debajo (las mismas opciones de antes; solo cambia cómo se ven)
    private fun rows(): List<Row> {
        val F = dev.tvchile.app.family.FamilyActivity
        val fam = dev.tvchile.app.tv.Family.familyName(this)
        val pip = PlayerOptions.pipSupported(this)
        return listOf(
            Row(R.drawable.ic_prof_people, if (fam == null) "Familia" else "Familia y perfiles",
                { if (fam == null) "Crear o unirse a una familia" else "Administrar perfiles, visitas" }) { F.open(this, F.MODE_FAMILY) },
            Row(R.drawable.ic_prof_device, "Dispositivo", { if (Device.mode(this) == "tv") "TV" else "Celular o tablet" }) { Device.showPicker(this) },
            // 1.9.231 (pedido del usuario: la usa gente mayor)
            Row(R.drawable.ic_prof_text, "Tamaño de letra", { TextSize.NAMES[TextSize.get(this)] }) {
                choose("Tamaño de letra", TextSize.NAMES, TextSize.get(this)) { i ->
                    if (i != TextSize.get(this)) { TextSize.set(this, i); window.decorView.post { recreate() } }
                }
            },
            // 06-12: la imagen ya no se cambia en el reproductor sino aquí; y la ventanita (PiP) con Home
            Row(R.drawable.ic_prof_player, "Imagen y reproductor", {
                PlayerOptions.FITS[PlayerOptions.fit(this)] + if (!pip) "" else if (PlayerOptions.pip(this)) " · Imagen sobre otras apps" else " · Cerrar al salir"
            }) {
                val mix = player.getBoolean("mixLatino", true) // 29-12: video de otra copia con mejor imagen + el audio latino
                val opts = listOfNotNull("Imagen: ${PlayerOptions.FITS[PlayerOptions.fit(this)]}", "Mejor imagen con audio latino: ${if (mix) "Sí" else "No"}",
                    if (pip) "Al salir con Home: ${if (PlayerOptions.pip(this)) "seguir en una ventana" else "cerrar el video"}" else null)
                NvDialog.build(this, "Imagen y reproductor").options(opts, -1) { which ->
                    if (which == 0) choose("Imagen de películas y series", PlayerOptions.FITS, PlayerOptions.fit(this)) { i -> PlayerOptions.setFit(this, i) }
                    else if (which == 1) choose("Mejor imagen con audio latino (películas, solo con wifi)", listOf("No", "Sí"), if (mix) 1 else 0) { i -> player.edit().putBoolean("mixLatino", i == 1).apply() }
                    else choose("Al salir con Home", listOf("Cerrar el video", "Seguir viendo en una ventana"), if (PlayerOptions.pip(this)) 1 else 0) { i ->
                        PlayerOptions.setPip(this, i == 1)
                    }
                }.button("Cerrar").show()
            },
            Row(R.drawable.ic_prof_update, "Buscar actualizaciones", { "Versión " + BuildConfig.VERSION_NAME }) { Updater.checkNow(this) },
        )
    }

    private fun testRows(): List<Row> {
        fun flag(label: String, key: String) = Row(R.drawable.ic_prof_test, label, { if (player.getBoolean(key, false)) "Sí" else "No" }) {
            choose(label, listOf("No", "Sí"), if (player.getBoolean(key, false)) 1 else 0) { i -> player.edit().putBoolean(key, i == 1).apply() }
        }
        return listOf(
            flag("Probar VidRift primero", "vrFirst"),
            flag("Mostrar «Descargar»", "showDownload"),
            flag("Elegir fuente en el reproductor", "pickSource"),
            flag("HTTP/3 para la API", "h3Api"),
            flag("Mostrar fuentes y servidores", "showSources"),
        )
    }

    /** Arriba de Mi perfil (maqueta): la imagen del perfil cuadrada redondeada, el nombre con la flecha hacia abajo y «Familia · Cambiar de
     *  perfil». Tocar cualquiera abre «¿Quién está viendo?». Sin familia, un botón para crear o unirse a una. */
    private fun header(): View {
        val F = dev.tvchile.app.family.FamilyActivity
        val p = dev.tvchile.app.tv.Family.active(this)
        val fam = dev.tvchile.app.tv.Family.familyName(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(24), 0, dp(4)) }
        val iv = android.widget.ImageView(this)
        if (p != null) dev.tvchile.app.tv.TvSidebar.showProfile(this, iv, p, 76, square = true)
        else {
            iv.setImageResource(R.drawable.ic_nav_profile_on); iv.setColorFilter(SECONDARY)
            iv.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0xFF22262C.toInt()) }
            iv.setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        col.addView(iv, LinearLayout.LayoutParams(dp(76), dp(76)))
        col.addView(TextView(this).apply {
            text = if (p != null) p.name else "Mi perfil"; chevronDown(p != null)
            setTextColor(WHITE); textSize = 24f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
        if (p != null) {
            col.addView(TextView(this).apply {
                text = "Cambiar de perfil" // 15-12 (pedido del usuario): sin el nombre de la familia
                setTextColor(SECONDARY); textSize = 15f; gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
            col.isClickable = true; col.foreground = getDrawable(R.drawable.nv_press)
            col.setOnClickListener { F.open(this, F.MODE_WHO) }
        } else col.addView(TextView(this).apply {
            text = "Crear o unirse a una familia"
            setTextColor(WHITE); textSize = 16f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            setPadding(dp(22), dp(11), dp(22), dp(11))
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xFF22262C.toInt()) }
            foreground = getDrawable(R.drawable.nv_press)
            isClickable = true
            setOnClickListener { F.open(this@PhoneSettingsActivity, F.MODE_FAMILY) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        return col
    }

    /** «Mi lista» con «Ver todo ›» y sus carátulas en una fila (como el inicio). Sin nada en la lista, no se muestra. */
    private fun myList(): View? {
        val items = dev.tvchile.app.tv.MyList.load(this)
        if (items.isEmpty()) return null
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(8), 0) }
        head.addView(TextView(this).apply { text = "Mi lista"; setTextColor(WHITE); textSize = 20f; setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(this).apply {
            text = "Ver todo ›"; setTextColor(SECONDARY); textSize = 15f; setPadding(dp(8), dp(8), dp(8), dp(8))
            isClickable = true; foreground = getDrawable(R.drawable.nv_press)
            setOnClickListener { startActivity(android.content.Intent(this@PhoneSettingsActivity, PhoneMyListActivity::class.java)) }
        })
        box.addView(head)
        val rv = androidx.recyclerview.widget.RecyclerView(this).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@PhoneSettingsActivity, androidx.recyclerview.widget.RecyclerView.HORIZONTAL, false)
            clipToPadding = false; setPadding(dp(16), dp(8), dp(8), 0); overScrollMode = View.OVER_SCROLL_NEVER
            addItemDecoration(object : androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
                override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: androidx.recyclerview.widget.RecyclerView, state: androidx.recyclerview.widget.RecyclerView.State) { out.right = dp(8) }
            })
            adapter = CardsAdapter(items.map { searchCard(it) }) { c -> openDetail(c) }
        }
        box.addView(rv, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    private fun openDetail(c: Card) =
        startActivity(android.content.Intent(this, PhoneDetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id))

    private fun testMode() = player.getBoolean("testMode", false)

    // Modo prueba escondido: 7 toques seguidos sobre «Versión instalada» lo activan o apagan (como en la TV)
    private fun versionTapped() {
        val now = SystemClock.elapsedRealtime()
        taps = if (now - lastTap < 1500) taps + 1 else 1
        lastTap = now
        if (taps < 7) return
        taps = 0
        val on = !testMode()
        player.edit().putBoolean("testMode", on).apply()
        Toast.makeText(this, if (on) "Modo prueba activado" else "Modo prueba desactivado", Toast.LENGTH_LONG).show()
        render()
    }

    private fun choose(title: String, options: List<String>, current: Int, pick: (Int) -> Unit) {
        NvDialog.build(this, title).options(options, current) { which -> pick(which); render() }.button("Cerrar").show()
    }

    private fun render() {
        list.removeAllViews()
        list.addView(header())
        myList()?.let { list.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) }) }
        val rowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
        rows().forEach { rowsBox.addView(rowView(it)) }
        if (testMode()) {
            rowsBox.addView(TextView(this).apply { text = "Modo prueba"; setTextColor(WHITE); textSize = 20f; setTypeface(typeface, Typeface.BOLD) },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18); bottomMargin = dp(4); leftMargin = dp(8) })
            testRows().forEach { rowsBox.addView(rowView(it)) }
        }
        list.addView(rowsBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        // Modo prueba escondido: 7 toques seguidos sobre la versión (como «Versión instalada» en la TV)
        list.addView(TextView(this).apply {
            text = "Versión " + BuildConfig.VERSION_NAME + if (testMode()) " · modo prueba" else ""
            setTextColor(TERTIARY); textSize = 13f; gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { versionTapped() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    // Fila como Netflix: círculo oscuro con el ícono, el nombre y el valor debajo, y «›»
    private fun rowView(r: Row): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(10), dp(8), dp(10)); minimumHeight = dp(70)
        isClickable = true; isFocusable = true
        // 02-12: antes list_selector_background (en los Samsung, un bloque naranjo opaco que tapaba la fila al tocarla)
        foreground = getDrawable(R.drawable.nv_press)
        setOnClickListener { r.onTap() }
        addView(android.widget.ImageView(context).apply {
            setImageResource(r.icon); setPadding(dp(13), dp(13), dp(13), dp(13))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CIRCLE) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply { text = r.label; setTextColor(WHITE); textSize = 17f; setTypeface(typeface, Typeface.BOLD); maxLines = 2 })
        r.value().takeIf { it.isNotEmpty() }?.let { v ->
            texts.addView(TextView(context).apply { text = v; setTextColor(TERTIARY); textSize = 14f; setPadding(0, dp(2), 0, 0); maxLines = 2 })
        }
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16) })
        addView(TextView(context).apply { text = "›"; setTextColor(TERTIARY); textSize = 26f }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
    }

    companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val SECONDARY = 0xFFC2C6D0.toInt()
        private const val TERTIARY = 0xFFA8A8AE.toInt()
                private const val CIRCLE = 0xFF1F1F23.toInt()
    }
}
