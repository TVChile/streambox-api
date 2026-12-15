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
    private class Row(val label: String, val help: String, val value: () -> String, val onTap: () -> Unit)
    private class Section(val title: String, val rows: List<Row>)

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
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(28)) }
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layoutInflater.inflate(R.layout.phone_nav, root, false))
        setContentView(root)
        PhoneNav.attach(this, PhoneNav.Tab.SETTINGS) { scroll.smoothScrollTo(0, 0) }
        render()
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) render() }

    private fun sections(): List<Section> = listOfNotNull(
        // 14-12 (pedido del usuario): familias y perfiles como Netflix (FamilyActivity)
        Section("Familia y perfiles", famRows()),
        Section("Dispositivo", listOf(
            Row("¿En qué dispositivo estás?", "La app cambia a la pantalla de TV o de celular.",
                { if (Device.mode(this) == "tv") "TV" else "Celular o tablet" }) { Device.showPicker(this) },
            // 1.9.231 (pedido del usuario: la usa gente mayor)
            Row("Tamaño de letra", "Agranda las letras de toda la app.", { TextSize.NAMES[TextSize.get(this)] }) {
                choose("Tamaño de letra", TextSize.NAMES, TextSize.get(this)) { i ->
                    if (i != TextSize.get(this)) { TextSize.set(this, i); window.decorView.post { recreate() } }
                }
            },
        )),
        // 06-12 (pedido del usuario): la imagen ya no se cambia en el reproductor sino aquí; y la ventanita (PiP) con Home
        Section("Reproductor", listOfNotNull(
            Row("Imagen de películas y series", "Completa: todo el cuadro. Estirada: llena la pantalla. Recortada: llena cortando los bordes.",
                { PlayerOptions.FITS[PlayerOptions.fit(this)] }) {
                choose("Imagen de películas y series", PlayerOptions.FITS, PlayerOptions.fit(this)) { i -> PlayerOptions.setFit(this, i) }
            },
            if (!PlayerOptions.pipSupported(this)) null else
            Row("Al salir con Home", "Seguir viendo la película o serie en una ventanita encima de las otras apps.",
                { if (PlayerOptions.pip(this)) "Ventana" else "Cerrar" }) {
                choose("Al salir con Home", listOf("Cerrar el video", "Seguir viendo en una ventana"), if (PlayerOptions.pip(this)) 1 else 0) { i ->
                    PlayerOptions.setPip(this, i == 1)
                }
            },
        )),
        Section("Actualizaciones", listOf(
            Row("Versión instalada", "La versión de la app en este equipo.",
                { BuildConfig.VERSION_NAME + if (testMode()) " · modo prueba" else "" }) { versionTapped() },
            Row("Buscar actualizaciones", "Revisa si hay una versión nueva y te ofrece instalarla.", { "Buscar" }) { Updater.checkNow(this) },
        )),
        if (!testMode()) null else Section("Modo prueba", listOf(
            Row("Probar VidRift primero", "Las películas y series se piden primero a VidRift (audio latino + inglés).",
                { if (player.getBoolean("vrFirst", false)) "Sí" else "No" }) {
                choose("Probar VidRift primero", listOf("No", "Sí"), if (player.getBoolean("vrFirst", false)) 1 else 0) { i ->
                    player.edit().putBoolean("vrFirst", i == 1).apply()
                }
            },
            Row("Mostrar «Descargar»", "Muestra el botón «Descargar» en el reproductor de películas y series.",
                { if (player.getBoolean("showDownload", false)) "Sí" else "No" }) {
                choose("Mostrar «Descargar»", listOf("No", "Sí"), if (player.getBoolean("showDownload", false)) 1 else 0) { i ->
                    player.edit().putBoolean("showDownload", i == 1).apply()
                }
            },
            Row("Elegir fuente en el reproductor", "Botón «Fuente» en el reproductor: cambia entre las fuentes del título (Mi fuente, Nuve+…).",
                { if (player.getBoolean("pickSource", false)) "Sí" else "No" }) {
                choose("Elegir fuente en el reproductor", listOf("No", "Sí"), if (player.getBoolean("pickSource", false)) 1 else 0) { i ->
                    player.edit().putBoolean("pickSource", i == 1).apply()
                }
            },
            Row("HTTP/3 para la API", "Conecta con la API por HTTP/3 (motor de Chrome): más rápido con Starlink o datos móviles.",
                { if (player.getBoolean("h3Api", false)) "Sí" else "No" }) {
                choose("HTTP/3 para la API", listOf("No", "Sí"), if (player.getBoolean("h3Api", false)) 1 else 0) { i ->
                    player.edit().putBoolean("h3Api", i == 1).apply()
                }
            },
            Row("Mostrar fuentes y servidores", "Muestra de qué fuente sale el video y los avisos de «probando otro servidor».",
                { if (player.getBoolean("showSources", false)) "Sí" else "No" }) {
                choose("Mostrar fuentes y servidores", listOf("No", "Sí"), if (player.getBoolean("showSources", false)) 1 else 0) { i ->
                    player.edit().putBoolean("showSources", i == 1).apply()
                }
            },
        )),
    )

    private fun famRows(): List<Row> {
        val F = dev.tvchile.app.family.FamilyActivity
        val fam = dev.tvchile.app.tv.Family.familyName(this)
        return if (fam == null) listOf(
            Row("Familia", "Tu «Continuar viendo», «Mi lista» y tus recomendaciones te siguen en la TV y en el celular.", { "Sin familia" }) { F.open(this, F.MODE_FAMILY) },
        ) else listOf(
            Row("Administrar perfiles", "Cambia el nombre, la imagen o el PIN de los perfiles.", { "" }) { F.open(this, F.MODE_MANAGE) },
            Row("Familia", "Escanear otro equipo, visitas o salir.", { fam }) { F.open(this, F.MODE_FAMILY) },
        )
    }

    /** Arriba de Mi perfil: la imagen del perfil grande, su nombre y «Cambiar de perfil» (sin familia: unirse a una). */
    private fun header(): View {
        val F = dev.tvchile.app.family.FamilyActivity
        val p = dev.tvchile.app.tv.Family.active(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(28), 0, dp(6)) }
        val iv = android.widget.ImageView(this)
        if (p != null) dev.tvchile.app.tv.TvSidebar.showProfile(this, iv, p, 92)
        else {
            iv.setImageResource(R.drawable.ic_nav_profile); iv.setColorFilter(SECONDARY)
            iv.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF22262C.toInt()) }
            iv.setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        col.addView(iv, LinearLayout.LayoutParams(dp(92), dp(92)))
        col.addView(TextView(this).apply {
            text = p?.name ?: "Mi perfil"; setTextColor(WHITE); textSize = 24f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        dev.tvchile.app.tv.Family.familyName(this)?.let { fam ->
            col.addView(TextView(this).apply { text = fam; setTextColor(TERTIARY); textSize = 15f; gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
        }
        col.addView(TextView(this).apply {
            text = if (p != null) "Cambiar de perfil" else "Crear o unirse a una familia"
            setTextColor(WHITE); textSize = 16f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            setPadding(dp(22), dp(11), dp(22), dp(11))
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xFF22262C.toInt()) }
            foreground = getDrawable(R.drawable.nv_press)
            isClickable = true
            setOnClickListener { F.open(this@PhoneSettingsActivity, if (p != null) F.MODE_WHO else F.MODE_FAMILY) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        return col
    }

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
        sections().forEachIndexed { n, sec ->
            // Después de la familia, el título «Ajustes» (lo que antes era Configuración)
            if (n == 1) list.addView(TextView(this).apply { text = "Ajustes"; setTextColor(WHITE); textSize = 22f; setTypeface(typeface, Typeface.BOLD) },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(30); leftMargin = dp(4) })
            list.addView(TextView(this).apply {
                text = sec.title.uppercase(); setTextColor(TERTIARY); textSize = 14f; setTypeface(typeface, Typeface.BOLD); letterSpacing = 0.06f
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18); bottomMargin = dp(8); leftMargin = dp(6) })
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(CARD) }
                clipToOutline = true
            }
            sec.rows.forEachIndexed { i, r ->
                if (i > 0) card.addView(View(this).apply { setBackgroundColor(0xFF262A31.toInt()) }, LinearLayout.LayoutParams(-1, dp(1)).apply { leftMargin = dp(16) })
                card.addView(rowView(r))
            }
            list.addView(card, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun rowView(r: Row): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(14), dp(14), dp(14)); minimumHeight = dp(64)
        isClickable = true; isFocusable = true
        // 02-12: antes list_selector_background (en los Samsung, un bloque naranjo opaco que tapaba la fila al tocarla)
        foreground = getDrawable(R.drawable.nv_press)
        setOnClickListener { r.onTap() }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply { text = r.label; setTextColor(WHITE); textSize = 17f })
        texts.addView(TextView(context).apply { text = r.help; setTextColor(SECONDARY); textSize = 14f; setPadding(0, dp(3), 0, 0) })
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (r.value().isNotEmpty()) addView(TextView(context).apply { text = r.value(); setTextColor(ACCENT); textSize = 15f; setTypeface(typeface, Typeface.BOLD); maxLines = 2; gravity = Gravity.END },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
        addView(TextView(context).apply { text = "›"; setTextColor(TERTIARY); textSize = 24f }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
    }

    companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val SECONDARY = 0xFFC2C6D0.toInt()
        private const val TERTIARY = 0xFFA8A8AE.toInt()
        private const val ACCENT = 0xFF64B5F6.toInt()
        private const val CARD = 0xFF15181C.toInt()
    }
}
