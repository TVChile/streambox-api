package dev.tvchile.app.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp

// Menú lateral de la TV, el MISMO en todas las pantallas (Búsqueda, En vivo, Catálogo y la ficha): columna de iconos de
// 72 dp que se abre con los nombres al enfocarla y se cierra al salir de ella. Se pone encima del contenido de la
// pantalla (el contenido deja libres los 72 dp de la izquierda). No pide nada a la API.
object TvSidebar {
    enum class Section { HOME, SEARCH, LIVE, SETTINGS, NONE }

    // 04-12 (pedido del usuario): el botón GUÍA del control en otra sección abre la guía de En vivo. Se enciende esta
    // bandera y se va a En vivo; LiveActivity.onResume la lee y abre la guía
    @Volatile var openGuide = false

    /** Abre En vivo con la guía (botón GUÍA del control desde Catálogo, Búsqueda o Configuración). */
    fun openLiveGuide(a: Activity) { if (a is LiveActivity) return; openGuide = true; goLive(a) }

    private const val COLLAPSED = 72
    // 04-12 (rediseño): navbar abierta (pedido del usuario; 460→400: «un poco menor»; 400→~300: «está muy ancha»).
    // El ancho NO es fijo: sale del nombre más largo («Configuración») al tamaño de letra elegido. La píldora del foco
    // termina PILL_AIR después de ese nombre; el negro sólido sigue BLACK_PAST más allá de la píldora y recién ahí
    // empieza el degradado a transparente (FADE). Así la píldora queda siempre DENTRO del negro (el usuario: «la píldora
    // se ve fuera de la navbar, en la parte degradado-transparente»)
    // Íconos 36 dp (04-12, el usuario: «un poco más grandes, abierta y cerrada»; antes 34, se probó 38 y pidió 36). El margen baja de 26 a 25
    // para que el centro del ícono quede donde estaba (el menú cerrado sigue de 72 dp)
    private const val ICON = 36
    private const val ICON_PAD = 25
    private const val CONTENT_START = ICON_PAD + ICON + 16 // margen + ícono + espacio hasta el nombre
    private const val PILL_START = 14
    private const val PILL_AIR = 24
    private const val BLACK_PAST = 14
    private const val FADE = 60
    private val expandedW = java.util.WeakHashMap<LinearLayout, Int>()
    private const val ACTIVE = 0xFF3AA9F2.toInt() // celeste de la referencia del usuario (04-12; antes el azul #1E88E5)
    private const val IDLE = 0xFFE0E3E8.toInt()

    /**
     * Pone el menú en la pantalla. [onHome]: qué hacer al tocar la sección en la que ya se está (Catálogo: volver arriba).
     * [sub] = una pantalla que está DENTRO de una sección (la ficha): marca esa sección en el menú, igual que su
     * pantalla principal (1.9.143, pedido del usuario: dentro de una ficha el menú no decía en qué sección estaba).
     */
    fun attach(a: Activity, section: Section, sub: Boolean = false, onHome: (() -> Unit)? = null): LinearLayout {
        if (section != Section.NONE && !sub) noAnimSelf(a)
        fullscreen(a)
        val root = a.findViewById<FrameLayout>(android.R.id.content)
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            // 04-12 (rediseño, pedido del usuario con imagen): fondo que se desvanece de negro (izquierda) a transparente
            // (derecha), así el contenido se ve por detrás; sin panel sólido. El tramo negro cubre los nombres
            // Negro puro hasta el 75 % del ancho (cubre los nombres) y recién ahí se desvanece (04-12, pedido del usuario:
            // «más negro detrás de los nombres»)
            // Negro sólido y degradado solo en el último tramo (FADE dp; cerrado, el último 25 %), medido en dp y no en
            // proporción del ancho: así la píldora nunca cae en la parte transparente
            background = android.graphics.drawable.ShapeDrawable(android.graphics.drawable.shapes.RectShape()).apply {
                shaderFactory = object : android.graphics.drawable.ShapeDrawable.ShaderFactory() {
                    override fun resize(width: Int, height: Int): android.graphics.Shader {
                        val w = width.coerceAtLeast(1)
                        val fade = minOf(a.dp(FADE), (w * 0.25f).toInt())
                        return android.graphics.LinearGradient(0f, 0f, w.toFloat(), 0f,
                            intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000), floatArrayOf(0f, (w - fade).toFloat() / w, 1f),
                            android.graphics.Shader.TileMode.CLAMP)
                    }
                }
            }
            clipChildren = false // los márgenes de la píldora los pone cada fila
            layoutParams = FrameLayout.LayoutParams(a.dp(COLLAPSED), ViewGroup.LayoutParams.MATCH_PARENT)
            tag = FocusWall.TAG // abajo en el último ícono: el foco se queda (no salta a otra parte)
        }
        data class Item(val icon: Int, val label: String, val sec: Section, val action: () -> Unit)
        val items = listOf(
            // 1.9.49 (pedido del usuario, con imagen de referencia): Búsqueda, En vivo, Catálogo (películas y series) y
            // Configuración, con sus iconos; En vivo es la sección que se abre siempre al entrar
            Item(R.drawable.ic_tv_search, "Búsqueda", Section.SEARCH) { if (section == Section.SEARCH) onHome?.invoke() else goSection(a, Intent(a, SearchActivity::class.java)) },
            // 02-12 (el usuario: «en En vivo con el menú abierto, OK en "En vivo" no cierra el menú»): OK en la sección en
            // la que ya se está cierra el menú y devuelve el foco a la pantalla (onHome); antes no hacía nada
            Item(R.drawable.ic_tv_live, "En vivo", Section.LIVE) { if (section == Section.LIVE) onHome?.invoke() else goLive(a) },
            Item(R.drawable.ic_tv_catalog, "Catálogo", Section.HOME) { if (section == Section.HOME) onHome?.invoke() else goSection(a, catalogIntent(a)) },
            // 1.9.182 (pedido del usuario): Configuración es una sección propia (antes, un cuadro de diálogo)
            Item(R.drawable.ic_tv_settings, "Configuración", Section.SETTINGS) { if (section == Section.SETTINGS) onHome?.invoke() else goSection(a, Intent(a, SettingsActivity::class.java)) },
        )
        // Ancho abierto según el nombre más largo, con la misma letra que los nombres (respeta «Tamaño de letra»)
        val measure = TextView(a).apply { textSize = 20f; setTypeface(typeface, Typeface.BOLD) }.paint
        val longest = items.maxOf { measure.measureText(it.label) }.toInt()
        val pillEnd = a.dp(CONTENT_START) + longest + a.dp(PILL_AIR)
        val openW = pillEnd + a.dp(BLACK_PAST) + a.dp(FADE)
        expandedW[bar] = openW
        var activeRow: View? = null
        for (item in items) {
            val active = item.sec == section && section != Section.NONE
            val ic = ImageView(a).apply {
                setImageResource(item.icon); setColorFilter(if (active) ACTIVE else IDLE)
                layoutParams = LinearLayout.LayoutParams(a.dp(ICON), a.dp(ICON)) // más grandes (1.9.50 y 04-12, pedidos del usuario)
            }
            val lbl = TextView(a).apply {
                text = item.label; setTextColor(if (active) ACTIVE else 0xFFDADDE2.toInt()); textSize = 20f // activa en celeste; letra un poco más grande (04-12, pedido del usuario)
                setTypeface(typeface, Typeface.BOLD); visibility = View.GONE; alpha = 0f; setPadding(a.dp(16), 0, 0, 0)
            }
            // 04-12 (pedido del usuario): la píldora del foco es ANCHA y UNIFORME (el mismo ancho para todas las secciones,
            // no abraza el texto: con textos de distinto largo se veía dispar), con margen a izquierda y derecha para no
            // salirse de la navbar. Va en una vista propia (`pillBg`) detrás del ícono y el nombre; crece desde la izquierda
            // y aparece con fundido al enfocar (premium). El ícono y el nombre quedan fijos, alineados a la izquierda
            val content = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(a.dp(ICON_PAD), 0, 0, 0); addView(ic); addView(lbl)
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.START or Gravity.CENTER_VERTICAL)
            }
            val pill = a.getDrawable(R.drawable.nv_btn_primary)!!.mutate()
            val pillBg = View(a).apply {
                background = pill; visibility = View.GONE; alpha = 0f; pivotX = 0f
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = a.dp(PILL_START); marginEnd = openW - pillEnd; topMargin = a.dp(5); bottomMargin = a.dp(5) // misma anchura para todas; margen izq/der
                }
            }
            val row = FrameLayout(a).apply {
                isFocusable = true; clipChildren = false; contentDescription = item.label
                // Sin el resaltado gris automático de Android (se veía una franja gris detrás de la píldora)
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                addView(pillBg); addView(content)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, a.dp(58)).apply { bottomMargin = a.dp(16) }
            }
            row.setOnFocusChangeListener { _, has ->
                // Enfocado: píldora blanca ancha uniforme con ícono y nombre en negro; crece desde la izquierda y aparece
                // con fundido (premium). Sin foco: ícono y nombre en celeste si es la sección activa, blanco si no
                pillBg.animate().cancel()
                if (has) {
                    ic.setColorFilter(0xFF000000.toInt()); lbl.setTextColor(0xFF000000.toInt())
                    pillBg.visibility = View.VISIBLE; pillBg.alpha = 0f; pillBg.scaleX = 0.84f
                    pillBg.animate().alpha(1f).scaleX(1f).setDuration(210)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.1f)).start()
                } else {
                    ic.setColorFilter(if (active) ACTIVE else IDLE); lbl.setTextColor(if (active) ACTIVE else 0xFFDADDE2.toInt())
                    pillBg.animate().alpha(0f).scaleX(0.9f).setDuration(120).withEndAction { pillBg.visibility = View.GONE }.start()
                }
            }
            row.setOnClickListener { item.action() }
            row.tag = lbl
            if (active) activeRow = row
            bar.addView(row)
        }
        // 21-11 (el usuario: «en el menú no puedo llegar a la búsqueda desde el catálogo si bajo»): con la portada
        // fuera, las filas ocupan toda la pantalla y pasan por detrás del menú; arriba desde «Catálogo» Android elegía
        // una tarjeta escondida detrás (más cerca que «En vivo») y el foco se escapaba. Dentro del menú, arriba y abajo
        // van SIEMPRE al ícono vecino (en el primero y el último, el foco se queda)
        val rowsInBar = (0 until bar.childCount).map { bar.getChildAt(it) }
        rowsInBar.forEach { it.id = View.generateViewId() }
        rowsInBar.forEachIndexed { i, r ->
            r.nextFocusUpId = rowsInBar[maxOf(0, i - 1)].id
            r.nextFocusDownId = rowsInBar[minOf(rowsInBar.size - 1, i + 1)].id
            r.nextFocusLeftId = r.id
        }
        bar.setTag(R.id.sidebarActive, activeRow) // izquierda desde la primera tarjeta va directo aquí (FocusWall, 1.9.276)
        root.addView(bar)
        // Se abre al entrar al menú y se cierra al salir. 04-12 (pedido del usuario: «el foco como que viene de otro lado
        // y ahí se enfoca la sección activa, se ve feo»): ya NO se re-enfoca la sección activa al entrar (eso hacía el
        // salto feo); el foco entra directo donde toca (FocusWall.toSidebar lleva a la activa al entrar con la izquierda)
        root.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            val inNew = new != null && isInside(new, bar)
            val inOld = old != null && isInside(old, bar)
            if (inNew && !inOld) expand(a, bar, true)
            else if (!inNew && inOld) expand(a, bar, false)
        }
        return bar
    }

    // 1.9.273 (optimización extrema): un bloque de varias capas de pantalla completa (fondo + degradados) que la tarjeta
    // gráfica compone UNA vez en una imagen y después solo pega en cada cuadro (1 pasada en vez de 3 o 4 mientras se
    // navega: lo más caro en una TV lenta). Se rehace solo cuando cambia algo adentro. Solo hasta Full HD (en una TV que
    // dibuja la interfaz en 4K la imagen ocuparía ~33 MB): ahí sigue como antes
    fun composeLayer(v: android.view.View) {
        val dm = v.resources.displayMetrics
        if (dm.widthPixels.toLong() * dm.heightPixels <= 2_300_000L) v.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
    }

    // La interfaz de TV siempre a pantalla completa (pedido del usuario, 1.9.44): sin barra de estado ni de navegación,
    // también en un celular en modo TV (deslizando desde el borde aparecen un momento y se vuelven a esconder)
    fun fullscreen(a: Activity) {
        if (android.os.Build.VERSION.SDK_INT >= 28) a.window.attributes = a.window.attributes.apply {
            layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(a.window, false)
        androidx.core.view.WindowInsetsControllerCompat(a.window, a.window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun isInside(v: View, parent: View): Boolean {
        var p: Any? = v
        while (p is View) { if (p === parent) return true; p = p.parent }
        return false
    }

    // 04-12 (pedido del usuario: «las animaciones de abrir, cerrar y moverse deben ser premium»): la navbar se abre y se
    // cierra animando su ancho con una curva suave, y los nombres aparecen con un fundido deslizando desde la izquierda
    private val widthAnim = java.util.WeakHashMap<LinearLayout, android.animation.ValueAnimator>()
    private fun expand(a: Activity, bar: LinearLayout, open: Boolean) {
        val openW = expandedW[bar] ?: a.dp(300)
        val to = if (open) openW else a.dp(COLLAPSED)
        val from = bar.width.takeIf { it > 0 } ?: if (open) a.dp(COLLAPSED) else openW
        if (open) for (i in 0 until bar.childCount) (bar.getChildAt(i).tag as? TextView)?.visibility = View.VISIBLE
        widthAnim.remove(bar)?.cancel()
        android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = if (open) 240L else 190L
            interpolator = if (open) android.view.animation.DecelerateInterpolator(1.5f) else android.view.animation.AccelerateInterpolator(1.2f)
            addUpdateListener { va -> bar.layoutParams = bar.layoutParams.apply { width = va.animatedValue as Int } }
            widthAnim[bar] = this; start()
        }
        for (i in 0 until bar.childCount) (bar.getChildAt(i).tag as? TextView)?.let { lbl ->
            lbl.animate().cancel()
            if (open) { lbl.translationX = a.dp(-12).toFloat(); lbl.animate().alpha(1f).translationX(0f).setStartDelay(50).setDuration(240).start() }
            else lbl.animate().alpha(0f).translationX(a.dp(-8).toFloat()).setDuration(120).withEndAction { lbl.visibility = View.GONE }.start()
        }
    }

    /** Cierra el menú al instante, sin animación (ancho, nombres y píldoras). Para cuando el foco sale del menú con la
     *  pantalla ya tapada por otra: al volver se ve cerrado de una (04-12, el usuario: «vuelvo del Catálogo a la guía y
     *  se ve como se cierra la navbar y ahí muestra la guía»). */
    fun collapseNow(a: Activity, bar: View) {
        val b = bar as? LinearLayout ?: return
        widthAnim.remove(b)?.cancel()
        b.layoutParams = b.layoutParams.apply { width = a.dp(COLLAPSED) }
        for (i in 0 until b.childCount) {
            val row = b.getChildAt(i) as? ViewGroup ?: continue
            (row.tag as? TextView)?.let { it.animate().cancel(); it.alpha = 0f; it.visibility = View.GONE }
            row.getChildAt(0)?.let { if (it.background != null && it !is ViewGroup) { it.animate().cancel(); it.alpha = 0f; it.visibility = View.GONE } }
        }
    }

    // Sin animación al cambiar de sección (pedido del usuario): la pantalla nueva aparece al instante, como en Nuvio.
    // Android 14+: se fija una vez para la pantalla (al abrir y al cerrar con Atrás).
    private fun noAnimSelf(a: Activity) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
    }

    /** Android viejo: quita la animación del cambio que se acaba de pedir (llamar justo después de abrir o cerrar). */
    @Suppress("DEPRECATION")
    fun noAnim(a: Activity) { a.overridePendingTransition(0, 0) }

    /** De qué sección viene una ficha ("search" o "home"): la ficha marca esa sección en el menú. */
    const val EXTRA_FROM = "from"
    fun sectionOf(from: String?) = if (from == "search") Section.SEARCH else Section.HOME

    /** Desde una ficha, volver a la pantalla principal de su sección (la que ya está abierta debajo, sin recargarla). */
    fun backToSection(a: Activity, section: Section) {
        val target = if (section == Section.SEARCH) Intent(a, SearchActivity::class.java) else catalogIntent(a)
        a.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        a.finish(); noAnim(a)
    }

    /** El catálogo (películas y series) es TvActivity con esta marca; sin ella, TvActivity abre En vivo (1.9.49). */
    const val EXTRA_CATALOG = "catalog"
    fun catalogIntent(a: Activity): Intent = Intent(a, TvActivity::class.java).putExtra(EXTRA_CATALOG, true)

    // En vivo siempre es la base (1.9.49): se vuelve a ella cerrando lo que haya encima
    private fun liveIntent(a: Activity) = Intent(a, LiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun goLive(a: Activity) {
        a.startActivity(liveIntent(a))
        if (a !is LiveActivity) a.finish()
        noAnim(a)
    }

    // Búsqueda y Catálogo quedan siempre justo encima de En vivo (Atrás vuelve a En vivo, sin apilar pantallas)
    private fun goSection(a: Activity, target: Intent) {
        if (a is LiveActivity) { a.startActivity(target); noAnim(a); return }
        a.startActivities(arrayOf(liveIntent(a), target))
        a.finish()
        noAnim(a)
    }
}
