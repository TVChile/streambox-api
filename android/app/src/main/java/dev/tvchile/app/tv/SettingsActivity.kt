package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import dev.tvchile.app.BuildConfig
import dev.tvchile.app.Device
import dev.tvchile.app.Updater
import dev.tvchile.app.phone.dp

// Configuración de la TV como SECCIÓN propia (1.9.182, pedido del usuario 17-11 con una imagen de referencia: «quiero
// que Configuración sea una sección»; antes era un cuadro de diálogo encima de la pantalla). A la izquierda las
// categorías y a la derecha sus opciones: las que tienen varios valores se cambian con ← → (o OK) y muestran
// «‹ valor ›»; las que hacen algo dicen «… ›». Abajo, una línea que explica la opción enfocada. Atrás desde una opción
// vuelve a las categorías y desde las categorías, a En vivo. Letra grande y foco blanco (la usa gente mayor). El
// celular sigue con su cuadro de Configuración. Sin indicaciones de teclas abajo (el usuario las quitó). 0 peticiones (salvo «Buscar actualizaciones», 1 a Pages).
class SettingsActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(tvScaledContext(newBase)) }
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    // Una opción: con valores (‹ › los recorren) o una acción (OK)
    private class Option(
        val label: String,
        val help: String,
        val values: (() -> List<String>)? = null,
        val current: (() -> Int)? = null,
        val choose: ((Int) -> Unit)? = null,
        val value: (() -> String)? = null,
        val action: (() -> Unit)? = null,
    )
    private class Category(val name: String, val options: List<Option>)

    private lateinit var cats: List<Category>
    private lateinit var catList: LinearLayout
    private lateinit var optList: LinearLayout
    private lateinit var helpText: TextView
    private var catIndex = 0

    private val player get() = getSharedPreferences("player", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cats = buildCategories()
        setContentView(buildLayout())
        TvSidebar.attach(this, TvSidebar.Section.SETTINGS) { catList.getChildAt(catIndex)?.requestFocus() }
        // 1.9.231: al rearmarse (cambió el tamaño de letra) vuelve a la misma opción
        val cat = savedInstanceState?.getInt("cat", -1) ?: -1
        val opt = savedInstanceState?.getInt("opt", -1) ?: -1
        if (cat in cats.indices) {
            showCategory(cat, force = true)
            (optList.getChildAt(opt) ?: catList.getChildAt(cat)).requestFocus()
        } else {
            showCategory(0)
            catList.getChildAt(0).requestFocus()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("cat", catIndex)
        val f = window.decorView.findFocus()
        outState.putInt("opt", (0 until optList.childCount).firstOrNull { optList.getChildAt(it) === f || (f != null && isAncestor(optList.getChildAt(it), f)) } ?: -1)
    }

    private fun isAncestor(p: View, v: View): Boolean {
        var x: android.view.ViewParent? = v.parent
        while (x != null) { if (x === p) return true; x = x.parent }
        return false
    }

    override fun onResume() {
        super.onResume()
        // Vuelve de elegir el dispositivo o de una actualización: los valores se repintan
        if (::optList.isInitialized) refreshValues()
        // 14-12: la familia cambió (se creó, se unió, se salió): las opciones de «Familia y perfiles» son otras
        if (::catList.isInitialized && famShown.isNotEmpty() && famShown != famKey()) {
            val focusOpt = optList.hasFocus()
            cats = buildCategories(); showCategory(catIndex, force = true)
            if (focusOpt) optList.getChildAt(0)?.requestFocus()
        }
        famShown = famKey()
    }

    // Modo prueba (escondido, elegido por el usuario 17-11): OK 7 veces seguidas sobre «Versión instalada» lo activa o
    // lo apaga (como las opciones de desarrollador de Android). Muestra la categoría «Fuentes». Se guarda en el equipo.
    private fun testMode() = player.getBoolean("testMode", false)
    private var taps = 0
    private var lastTap = 0L
    private fun versionTapped() {
        val now = android.os.SystemClock.elapsedRealtime()
        taps = if (now - lastTap < 1500) taps + 1 else 1
        lastTap = now
        if (taps < 7) return
        taps = 0
        val on = !testMode()
        player.edit().putBoolean("testMode", on).apply()
        Toast.makeText(this, if (on) "Modo prueba activado" else "Modo prueba desactivado", Toast.LENGTH_LONG).show()
        rebuild()
    }

    // Vuelve a armar las categorías (aparece o se va «Fuentes») y deja el foco en «Versión instalada»
    private fun rebuild() {
        cats = buildCategories()
        catList.removeAllViews()
        cats.forEachIndexed { i, c -> catList.addView(categoryView(i, c)) }
        val up = cats.indexOfFirst { it.name == "Actualizaciones" }
        // Primero el foco a la categoría (si el foco queda en una opción que se borra, Android lo pasa a la primera
        // categoría y el panel saltaba a «Dispositivo»)
        catList.getChildAt(up).requestFocus()
        showCategory(up, force = true)
        optList.getChildAt(0)?.requestFocus()
    }

    private fun buildCategories(): List<Category> = listOf(
        Category("Dispositivo", listOf(
            // 13-12 (el usuario: «la app en TV es muy invasiva» y «por defecto debe ser donde se dejó»): de fábrica abre
            // donde se dejó (Catálogo o En vivo); también se puede fijar el Catálogo o En vivo
            Option("Al abrir la app",
                "Donde lo dejé: abre en la última sección que viste (Catálogo o En vivo). Catálogo o En vivo: abre siempre ahí y Atrás desde las demás secciones vuelve ahí. Se aplica al volver a abrir la app.",
                values = { listOf("Donde lo dejé", "Catálogo", "En vivo") },
                current = { when (TvSidebar.startAt(this)) { TvSidebar.START_CATALOG -> 1; TvSidebar.START_LIVE -> 2; else -> 0 } },
                choose = { i -> TvSidebar.setStartAt(this, when (i) { 1 -> TvSidebar.START_CATALOG; 2 -> TvSidebar.START_LIVE; else -> TvSidebar.START_LAST }) }),
            Option("¿En qué dispositivo estás?", "Elige TV o celular: la app cambia a la pantalla que corresponde.",
                value = { if (Device.mode(this) == "phone") "Celular o tablet ›" else "TV ›" },
                action = { Device.showPicker(this) }),
            // 1.9.231 (pedido del usuario: la usa gente mayor)
            Option("Tamaño de letra", "Agranda las letras de toda la app. Se ve al instante.",
                values = { dev.tvchile.app.TextSize.NAMES }, current = { dev.tvchile.app.TextSize.get(this) },
                choose = { i -> if (i != dev.tvchile.app.TextSize.get(this)) { dev.tvchile.app.TextSize.set(this, i); window.decorView.post { recreate() } } }),
        )),
        // 14-12 (pedido del usuario): familias y perfiles como Netflix (FamilyActivity)
        Category("Familia y perfiles", famOptions()),
        Category("Imagen y reproductor", listOf(
            Option("Modo liviano para TV lenta",
                "Automático: se enciende solo si esta TV no da abasto. Siempre: canales en vivo hasta 720p. Se aplica al volver a abrir En vivo.",
                values = { listOf(if (LiveLight.isOn(this) && LiveLight.mode(this) == "auto") "Automático (encendido)" else if (LiveLight.mode(this) == "auto") "Automático (apagado)" else "Automático", "Siempre", "Nunca") },
                current = { listOf("auto", "on", "off").indexOf(LiveLight.mode(this)).coerceAtLeast(0) },
                choose = { i ->
                    LiveLight.setMode(this, listOf("auto", "on", "off")[i])
                    if (i == 0) player.edit().remove("lightAuto").apply() // «Automático» de nuevo vuelve a medir desde cero
                }),
            Option("Modo túnel",
                "El video va directo al chip de la TV: usa mucho menos procesador. Si un canal queda en negro con él, la app lo abre sin túnel sola. Se aplica al volver a abrir la app.",
                values = { listOf("Apagado", "Encendido (recomendado)") },
                current = { if (Tunnel.isOn(this)) 1 else 0 },
                choose = { i -> Tunnel.set(this, i == 1) }),
            // 30-12 (el usuario: el Catálogo «sigue lento» en la TV box): en TV lentas el Catálogo se mueve al instante
            Option("Movimiento del Catálogo",
                "Automático: en una TV que dibuja lento, el Catálogo y la ficha se mueven al instante (un paso por tecla, sin deslizar); en las demás, suave. Se aplica al volver a abrir el Catálogo.",
                values = { listOf(if (CatalogMotion.mode(this) == CatalogMotion.AUTO) (if (CatalogMotion.instant(this)) "Automático (al instante)" else "Automático (suave)") else "Automático", "Suave", "Al instante") },
                current = { listOf(CatalogMotion.AUTO, CatalogMotion.SMOOTH, CatalogMotion.INSTANT).indexOf(CatalogMotion.mode(this)).coerceAtLeast(0) },
                choose = { i -> CatalogMotion.set(this, listOf(CatalogMotion.AUTO, CatalogMotion.SMOOTH, CatalogMotion.INSTANT)[i]) }),
            // 08-12 (pedido del usuario): de fábrica apagado
            Option("Canal detrás de la guía",
                "Con la guía abierta, el canal que suena se asoma borroso arriba a la derecha. Apagado, la guía va sobre fondo negro (y la TV trabaja menos).",
                values = { listOf("No", "Sí") }, current = { if (player.getBoolean("guideChannel", false)) 1 else 0 },
                choose = { i -> player.edit().putBoolean("guideChannel", i == 1).apply() }),
            Option("Precarga del zapping",
                "Reserva: un 2.º reproductor deja listo el canal siguiente. Liviana: sin 2.º reproductor, solo la conexión y las listas al día (mucha menos memoria). Viene en Liviana.",
                values = { listOf("Reserva", "Liviana (recomendada)") }, current = { if (LivePreheat.on(this)) 1 else 0 },
                choose = { i -> LivePreheat.set(this, i == 1) }),
        )),
        // 06-12 (pedido del usuario): opciones del reproductor de películas y series
        Category("Películas y series", listOf(
            // 06-12 (pedido del usuario): la imagen ya no se cambia en el reproductor sino aquí
            Option("Imagen",
                "Completa: se ve todo el cuadro (con franjas negras si la pantalla tiene otra forma). Estirada: llena la pantalla sin recortar. Recortada: llena la pantalla cortando los bordes.",
                values = { dev.tvchile.app.PlayerOptions.FITS }, current = { dev.tvchile.app.PlayerOptions.fit(this) },
                choose = { i -> dev.tvchile.app.PlayerOptions.setFit(this, i) }),
        ) + (if (!dev.tvchile.app.PlayerOptions.pipSupported(this)) emptyList() else listOf(
            Option("Al salir con Home",
                "Seguir viendo en una ventana: al apretar Home la película o serie sigue en una ventanita encima de lo demás.",
                values = { listOf("Cerrar el video", "Seguir viendo en una ventana") },
                current = { if (dev.tvchile.app.PlayerOptions.pip(this)) 1 else 0 },
                choose = { i -> dev.tvchile.app.PlayerOptions.setPip(this, i == 1) }),
        ))),
        // Reloj de En vivo a gusto (1.9.183, pedido del usuario)
        Category("Reloj", listOf(
            Option("Mostrar el reloj", "La hora arriba a la derecha en En vivo.",
                values = { listOf("Sí", "No") }, current = { if (LiveClock.on(this)) 0 else 1 },
                choose = { i -> LiveClock.setOn(this, i == 0) }),
            Option("Estilo", "Cómo se ve la hora en En vivo. «Limpio» va sin caja, con la letra de la guía.",
                values = { LiveClock.STYLES }, current = { LiveClock.styleOf(this) },
                choose = { i -> LiveClock.setStyle(this, i) }),
            Option("Tamaño", "Qué tan grande se ve la hora.",
                values = { LiveClock.SIZES.map { it.first } }, current = { LiveClock.size(this) },
                choose = { i -> LiveClock.setSize(this, i) }),
            Option("Transparencia", "Más transparente, la hora tapa menos la imagen del canal.",
                values = { LiveClock.OPACITY.map { it.first } }, current = { LiveClock.opacity(this) },
                choose = { i -> LiveClock.setOpacity(this, i) }),
            Option("Sombra", "Solo para el estilo «Clásico»: más sombra hace que la hora se lea mejor sobre imágenes claras. «Con fondo» le pone un recuadro oscuro detrás.",
                values = { LiveClock.SHADOWS }, current = { LiveClock.shadow(this) },
                choose = { i -> LiveClock.setShadow(this, i) }),
        )),
    ) + (if (!testMode()) emptyList() else listOf(
        // Solo en modo prueba (pedido del usuario 17-11: «no incluyas las fuentes, a menos que se active modo prueba»)
        Category("Modo prueba", listOf(
            Option("Probar VidRift primero",
                "Solo en este equipo: las películas y series se piden primero a VidRift (audio latino + inglés).",
                values = { listOf("No", "Sí") },
                current = { if (player.getBoolean("vrFirst", false)) 1 else 0 },
                choose = { i -> player.edit().putBoolean("vrFirst", i == 1).apply() }),
            Option("Mostrar fuentes y servidores",
                "Al reproducir películas y series, muestra de qué fuente sale el video y los avisos de «probando otro servidor». Apagado, la pantalla de carga queda limpia.",
                values = { listOf("No", "Sí") },
                current = { if (player.getBoolean("showSources", false)) 1 else 0 },
                choose = { i -> player.edit().putBoolean("showSources", i == 1).apply() }),
            Option("Mostrar «Descargar»",
                "Muestra el botón «Descargar» en el reproductor de películas y series (guardar en el equipo o subir a tu fuente).",
                values = { listOf("No", "Sí") },
                current = { if (player.getBoolean("showDownload", false)) 1 else 0 },
                choose = { i -> player.edit().putBoolean("showDownload", i == 1).apply() }),
            // 08-12 (pedido del usuario): la sección Juegos solo se ve con esto encendido
            Option("Mostrar «Juegos»",
                "Muestra la sección Juegos (la trivia) en el menú lateral.",
                values = { listOf("No", "Sí") }, current = { if (player.getBoolean("showGames", false)) 1 else 0 },
                choose = { i -> player.edit().putBoolean("showGames", i == 1).apply() }),
            // 1.9.233 (pedido del usuario: «cambiar de Mi fuente a Nuve+ y viceversa» dentro del reproductor)
            Option("Elegir fuente en el reproductor",
                "Muestra el botón «Fuente» en el reproductor de películas y series: lista las fuentes que tiene ese título (Mi fuente, Nuve+…) y cambia a la elegida en el mismo minuto.",
                values = { listOf("No", "Sí") }, current = { if (player.getBoolean("pickSource", false)) 1 else 0 },
                choose = { i -> player.edit().putBoolean("pickSource", i == 1).apply() }),
            // 22-11 (optimización extrema): para comparar con los reportes de tiempos antes de dejarlo de fábrica
            Option("HTTP/3 para la API",
                "Conecta con la API por HTTP/3 (el motor de Chrome): abrir y retomar la conexión es más rápido con Starlink o datos móviles. En prueba: si falla, sigue como siempre.",
                values = { listOf("No", "Sí") }, current = { if (player.getBoolean("h3Api", false)) 1 else 0 },
                choose = { i -> player.edit().putBoolean("h3Api", i == 1).apply() }),
            Option("Monitor de recursos",
                "Un recuadro en En vivo con la memoria, el procesador, los hilos, las imágenes botadas y cuánto tardó en partir cada canal.",
                values = { listOf("No", "Sí") }, current = { if (LiveMonitor.on(this)) 1 else 0 },
                choose = { i -> LiveMonitor.set(this, i == 1) }),
        )),
    )) + listOf(
        Category("Actualizaciones", listOf(
            Option("Versión instalada", "La versión de la app que tienes en esta TV.",
                value = { BuildConfig.VERSION_NAME + if (testMode()) "  ·  modo prueba" else "" },
                action = { versionTapped() }),
            Option("Buscar actualizaciones", "Revisa si hay una versión nueva; si la hay, la baja y te ofrece instalarla.",
                value = { "Buscar ahora ›" }, action = { Updater.checkNow(this) }),
        )),
    )

    
    private fun famOptions(): List<Option> {
        val open = { m: String -> dev.tvchile.app.family.FamilyActivity.open(this, m) }
        val fam = Family.familyName(this)
        return if (fam == null) listOf(
            Option("Familia", "Con una familia, «Continuar viendo», «Mi lista» y las recomendaciones de cada persona la siguen en la TV y en el celular.",
                value = { "Sin familia ›" }, action = { open(dev.tvchile.app.family.FamilyActivity.MODE_FAMILY) }),
            Option("Unirme a una familia", "Esta TV muestra un código y alguien de tu familia lo aprueba desde su celular.",
                value = { "›" }, action = { open(dev.tvchile.app.family.FamilyActivity.MODE_JOIN) }),
        ) else listOf(
            Option("Perfil", "Quién está viendo en esta TV. Cada perfil tiene su «Continuar viendo», su «Mi lista» y sus recomendaciones.",
                value = { (Family.active(this)?.name ?: "Elegir") + " ›" }, action = { open(dev.tvchile.app.family.FamilyActivity.MODE_WHO) }),
            Option("Administrar perfiles", "Crear perfiles, cambiar el nombre, la imagen o el PIN.",
                value = { "›" }, action = { open(dev.tvchile.app.family.FamilyActivity.MODE_MANAGE) }),
            Option("Familia", "Aprobar otro equipo, recibir una visita o salir de la familia.",
                value = { "$fam ›" }, action = { open(dev.tvchile.app.family.FamilyActivity.MODE_FAMILY) }),
        )
    }
    private fun famKey() = "${Family.familyName(this)}|${Family.activeId(this)}"
    private var famShown = ""

    // ---------- Pantalla ----------
    private fun buildLayout(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(getColor(dev.tvchile.app.R.color.nv_bg)) // negro, como las demás secciones (pedido del usuario)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(72 + 48), dp(40), dp(48), dp(24))
        }
        col.addView(TextView(this).apply {
            text = "Configuración"; setTextColor(WHITE); textSize = 30f; setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(26) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        catList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cats.forEachIndexed { i, c -> catList.addView(categoryView(i, c)) }
        body.addView(catList, LinearLayout.LayoutParams(dp(290), -2))
        optList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(optList, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(28) })
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        helpText = TextView(this).apply { setTextColor(SECONDARY); textSize = 18f; setLineSpacing(0f, 1.15f) }
        col.addView(helpText, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(290 + 28) })
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    private fun pill(color: Int, stroke: Int = 0) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat(); setColor(color)
        if (stroke != 0) setStroke(dp(2), stroke)
    }

    private fun categoryView(i: Int, c: Category): TextView = TextView(this).apply {
        text = c.name; textSize = 19f; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), 0, dp(16), 0); isFocusable = true; isClickable = true
        layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(10) }
        setOnFocusChangeListener { _, has -> if (has) showCategory(i); paintCategories() }
        // Con el dedo (celular en modo TV, 1.9.186): tocar la categoría muestra sus opciones (sin foco no cambiaba nada);
        // con el control, OK entra a las opciones como siempre
        setOnClickListener { if (hasFocus()) focusFirstOption() else { showCategory(i); paintCategories() } }
        setOnKeyListener { _, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { focusFirstOption(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> i == cats.size - 1 // no se sale por abajo
                KeyEvent.KEYCODE_DPAD_UP -> i == 0
                else -> false
            }
        }
    }

    private fun paintCategories() {
        for (i in 0 until catList.childCount) {
            val v = catList.getChildAt(i) as TextView
            when {
                v.hasFocus() -> { v.background = pill(WHITE); v.setTextColor(BLACK); v.setTypeface(null, Typeface.BOLD) }
                i == catIndex -> { v.background = pill(0xFF2A3445.toInt()); v.setTextColor(WHITE); v.setTypeface(null, Typeface.BOLD) }
                else -> { v.background = pill(0xFF1A202B.toInt()); v.setTextColor(0xFFDADDE2.toInt()); v.setTypeface(null, Typeface.NORMAL) }
            }
        }
    }

    private fun showCategory(i: Int, force: Boolean = false) {
        if (!force && i == catIndex && optList.childCount > 0) return
        catIndex = i
        optList.removeAllViews()
        cats[i].options.forEachIndexed { j, o -> optList.addView(optionView(j, o)) }
        helpText.text = ""
        paintCategories()
    }

    private fun focusFirstOption() { optList.getChildAt(0)?.requestFocus() }

    private fun valueText(o: Option): String {
        val vs = o.values?.invoke()
        if (vs != null) return "‹  ${vs[o.current!!.invoke().coerceIn(0, vs.size - 1)]}  ›"
        return o.value?.invoke().orEmpty()
    }

    private fun optionView(j: Int, o: Option): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), 0, dp(22), 0); isFocusable = true; isClickable = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(10) }
        }
        val label = TextView(this).apply { text = o.label; textSize = 19f; maxLines = 1 }
        val value = TextView(this).apply { text = valueText(o); textSize = 19f; gravity = Gravity.END; maxLines = 1 }
        row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(value, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(16) })
        row.tag = o
        fun paint(has: Boolean) {
            row.background = if (has) pill(WHITE) else pill(0xFF1A202B.toInt())
            label.setTextColor(if (has) BLACK else 0xFFDADDE2.toInt())
            value.setTextColor(if (has) BLACK else WHITE)
            label.setTypeface(null, if (has) Typeface.BOLD else Typeface.NORMAL)
            value.setTypeface(null, if (has) Typeface.BOLD else Typeface.NORMAL)
        }
        paint(false)
        row.setOnFocusChangeListener { _, has -> paint(has); if (has) helpText.text = o.help }
        fun step(d: Int): Boolean {
            val vs = o.values?.invoke() ?: return false
            val n = (o.current!!.invoke() + d + vs.size) % vs.size
            o.choose!!.invoke(n)
            value.text = valueText(o)
            return true
        }
        // Con el dedo (1.9.186): tocar la mitad izquierda del valor («‹») va al valor anterior y el resto al siguiente;
        // la explicación de abajo sale al tocar (sin foco no salía)
        var touchX = -1f
        row.setOnTouchListener { _, ev -> if (ev.action == android.view.MotionEvent.ACTION_DOWN) touchX = ev.x; false }
        row.setOnClickListener {
            helpText.text = o.help
            if (o.action != null) o.action.invoke()
            else step(if (touchX >= 0 && touchX < value.left + value.width / 2f) -1 else 1)
            touchX = -1f
        }
        row.setOnKeyListener { _, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { step(1); true } // nunca se va a otro lado por la derecha
                KeyEvent.KEYCODE_DPAD_LEFT -> if (o.values != null) step(-1) else { catList.getChildAt(catIndex).requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> j == cats[catIndex].options.size - 1
                KeyEvent.KEYCODE_DPAD_UP -> j == 0
                KeyEvent.KEYCODE_BACK -> { catList.getChildAt(catIndex).requestFocus(); true }
                else -> false
            }
        }
        return row
    }

    private fun refreshValues() {
        for (k in 0 until optList.childCount) {
            val row = optList.getChildAt(k) as? ViewGroup ?: continue
            val o = row.tag as? Option ?: continue
            (row.getChildAt(1) as? TextView)?.text = valueText(o)
        }
    }

    companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val BLACK = 0xFF000000.toInt()
        private const val SECONDARY = 0xFFC8C8CC.toInt()
        private const val TERTIARY = 0xFFA8A8AE.toInt()
    }

    // Tope al final de las filas y del menú (1.9.225); el botón GUÍA abre la guía de En vivo (04-12, pedido del usuario)
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (FocusWall.blocks(this, event)) return true
        if (event.keyCode == android.view.KeyEvent.KEYCODE_GUIDE) { if (event.action == android.view.KeyEvent.ACTION_UP) TvSidebar.openLiveGuide(this); return true }
        return super.dispatchKeyEvent(event)
    }

}
