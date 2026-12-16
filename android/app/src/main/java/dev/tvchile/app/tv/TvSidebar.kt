package dev.tvchile.app.tv

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

import android.app.Activity
import android.content.Context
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
    enum class Section { HOME, SEARCH, LIVE, GAMES, SETTINGS, NONE }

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
    private val widthMemo = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private const val ACTIVE = 0xFF3AA9F2.toInt() // celeste de la referencia del usuario (04-12; antes el azul #1E88E5)
    private const val IDLE = 0xFFE0E3E8.toInt()

    /**
     * Pone el menú en la pantalla. [onHome]: qué hacer al tocar la sección en la que ya se está (Catálogo: volver arriba).
     * [sub] = una pantalla que está DENTRO de una sección (la ficha): marca esa sección en el menú, igual que su
     * pantalla principal (1.9.143, pedido del usuario: dentro de una ficha el menú no decía en qué sección estaba).
     */
    /** 08-12 (pedido del usuario): la sección Juegos solo aparece con Modo prueba → «Mostrar «Juegos»» (apagado de fábrica). */
    fun gamesOn(c: Context): Boolean {
        val p = c.getSharedPreferences("player", Context.MODE_PRIVATE)
        return p.getBoolean("testMode", false) && p.getBoolean("showGames", false)
    }

    fun attach(a: Activity, section: Section, sub: Boolean = false, onHome: (() -> Unit)? = null): LinearLayout {
        if (section != Section.NONE && !sub) noAnimSelf(a)
        fullscreen(a)
        val root = a.findViewById<FrameLayout>(android.R.id.content)
        val bar = SideBar(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            // 04-12 (rediseño, pedido del usuario con imagen): fondo que se desvanece de negro (izquierda) a transparente
            // (derecha), así el contenido se ve por detrás; sin panel sólido. Negro sólido y degradado solo en el último
            // tramo (FADE dp; cerrado, el último 25 %), medido en dp: así la píldora nunca cae en la parte transparente.
            // El fondo se dibuja según el ancho que SE VE (SideBg), así al abrir y cerrar no hay que rearmar la pantalla
            background = SideBg(this, a.dp(FADE).toFloat())
            clipChildren = false // los márgenes de la píldora los pone cada fila
            layoutParams = FrameLayout.LayoutParams(a.dp(COLLAPSED), ViewGroup.LayoutParams.MATCH_PARENT)
            tag = FocusWall.TAG // abajo en el último ícono: el foco se queda (no salta a otra parte)
        }
        data class Item(val icon: Int, val label: String, val sec: Section, val profile: Family.Profile? = null, val action: () -> Unit)
        // 14-12 (pedido del usuario con foto): con una familia, el perfil va ARRIBA en el menú: su imagen en un círculo y,
        // al abrirse el menú, su nombre; OK abre «¿Quién está viendo?»
        val me = if (Family.inFamily(a)) Family.active(a) else null
        val items = listOfNotNull(
            me?.let { p -> Item(0, "Mi perfil", Section.NONE, p) { dev.tvchile.app.family.FamilyActivity.open(a, dev.tvchile.app.family.FamilyActivity.MODE_WHO) } },
            // 1.9.49 (pedido del usuario, con imagen de referencia): Búsqueda, En vivo, Catálogo (películas y series) y
            // Configuración, con sus iconos; al entrar se abre el Catálogo (13-12) o En vivo si así se eligió en Configuración
            Item(R.drawable.ic_tv_search, "Búsqueda", Section.SEARCH) { if (section == Section.SEARCH) onHome?.invoke() else goSection(a, Intent(a, SearchActivity::class.java), bar.hasFocus()) },
            // 02-12 (el usuario: «en En vivo con el menú abierto, OK en "En vivo" no cierra el menú»): OK en la sección en
            // la que ya se está cierra el menú y devuelve el foco a la pantalla (onHome); antes no hacía nada
            Item(R.drawable.ic_tv_live, "En vivo", Section.LIVE) { if (section == Section.LIVE) onHome?.invoke() else goLive(a, menu = bar.hasFocus(), viaMenu = true) },
            Item(R.drawable.ic_tv_catalog, "Catálogo", Section.HOME) { if (section == Section.HOME) onHome?.invoke() else goSection(a, catalogIntent(a), bar.hasFocus()) },
            // 08-12 (pedido del usuario): sección Juegos (la trivia, con preguntas que se editan en /trivia)
            Item(R.drawable.ic_tv_games, "Juegos", Section.GAMES) { if (section == Section.GAMES) onHome?.invoke() else goSection(a, Intent(a, GamesActivity::class.java), bar.hasFocus()) },
            // 1.9.182 (pedido del usuario): Configuración es una sección propia (antes, un cuadro de diálogo)
            Item(R.drawable.ic_tv_settings, "Configuración", Section.SETTINGS) { if (section == Section.SETTINGS) onHome?.invoke() else goSection(a, Intent(a, SettingsActivity::class.java), bar.hasFocus()) },
        ).filter { it.sec != Section.GAMES || gamesOn(a) } // 08-12 (pedido del usuario): Juegos solo con el modo prueba
        // Ancho abierto según el nombre más largo, con la misma letra que los nombres (respeta «Tamaño de letra»)
        // 16-12: medido UNA vez por tamaño de letra y pantalla (antes en cada pantalla que se abría: en la TV box de Entel
        // esa medición salió en el reporte de trabas, 0,8 s al abrir En vivo)
        val mKey = items.joinToString("|") { it.label } + "@" + a.resources.displayMetrics.density + "x" + a.resources.configuration.fontScale
        val longest = widthMemo[mKey] ?: run {
            val measure = TextView(a).apply { textSize = 20f; setTypeface(typeface, Typeface.BOLD) }.paint
            items.maxOf { measure.measureText(it.label) }.toInt().also { widthMemo[mKey] = it }
        }
        val pillEnd = a.dp(CONTENT_START) + longest + a.dp(PILL_AIR)
        val openW = pillEnd + a.dp(BLACK_PAST) + a.dp(FADE)
        expandedW[bar] = openW
        var activeRow: View? = null
        for (item in items) {
            val active = item.sec == section && section != Section.NONE
            val ic = ImageView(a).apply {
                if (item.profile != null) showProfile(a, this, item.profile) else { setImageResource(item.icon); setColorFilter(if (active) ACTIVE else IDLE) }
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
                background = pill; visibility = View.INVISIBLE; alpha = 0f; pivotX = 0f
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
            // Enfocado: píldora blanca ancha uniforme con ícono y nombre en negro. Sin foco: ícono y nombre en celeste si
            // es la sección activa, blanco si no. 04-12 (el usuario: «no quiero que la píldora del foco tenga animación»):
            // aparece y se va de una, sin fundido ni crecimiento
            val paint = { has: Boolean ->
                pillBg.animate().cancel(); pillBg.alpha = 1f; pillBg.scaleX = 1f
                // 16-12 (el usuario: «al navegar por la navbar se pega»): la píldora se muestra/oculta con INVISIBLE (antes
                // GONE): pasar de GONE a visible obligaba a medir y ubicar la pantalla entera en cada flecha; así solo se
                // redibuja esa fila (se ve igual: tiene tamaño fijo)
                if (has) {
                    if (item.profile == null) ic.setColorFilter(0xFF000000.toInt()); lbl.setTextColor(0xFF000000.toInt())
                    pillBg.visibility = View.VISIBLE
                } else {
                    if (item.profile == null) ic.setColorFilter(if (active) ACTIVE else IDLE); lbl.setTextColor(if (active) ACTIVE else 0xFFDADDE2.toInt())
                    pillBg.visibility = View.INVISIBLE
                }
            }
            paintOf[row] = paint
            row.setOnFocusChangeListener { _, has -> paint(has) }
            row.setOnClickListener { item.action() }
            row.tag = lbl
            if (active) activeRow = row
            if (item.profile != null) {
                // 14-12 (el usuario: «que quede como las demás secciones, no tan arriba»): primero del grupo centrado,
                // con el mismo espacio que las secciones
                bar.addView(row)
                // Otro perfil (elegido aquí o en otro lado): se cambia la imagen y el nombre sin rearmar el menú
                val upd: () -> Unit = { Family.active(a)?.let { p -> showProfile(a, ic, p) } }
                row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) { Family.listen(upd) }
                    override fun onViewDetachedFromWindow(v: View) { Family.unlisten(upd) }
                })
            } else bar.addView(row)
        }
        // 21-11 (el usuario: «en el menú no puedo llegar a la búsqueda desde el catálogo si bajo»): con la portada
        // fuera, las filas ocupan toda la pantalla y pasan por detrás del menú; arriba desde «Catálogo» Android elegía
        // una tarjeta escondida detrás (más cerca que «En vivo») y el foco se escapaba. Dentro del menú, arriba y abajo
        // van SIEMPRE al ícono vecino (en el primero y el último, el foco se queda)
        val rowsInBar = (0 until bar.childCount).map { bar.getChildAt(it) }.filter { it.isFocusable } // sin los espacios
        rowsInBar.forEach { it.id = View.generateViewId() }
        rowsInBar.forEachIndexed { i, r ->
            r.nextFocusUpId = rowsInBar[maxOf(0, i - 1)].id
            r.nextFocusDownId = rowsInBar[minOf(rowsInBar.size - 1, i + 1)].id
            r.nextFocusLeftId = r.id
        }
        bar.setTag(R.id.sidebarActive, activeRow) // izquierda desde la primera tarjeta va directo aquí (FocusWall, 1.9.276)
        root.addView(bar)
        // 16-12 (el usuario: «optimiza al máximo la navbar»): FocusWall buscaba el menú en cada flecha recorriendo TODA la
        // pantalla (el menú es lo último: antes pasaba por cada tarjeta o canal). Queda guardado en la ventana
        a.window.decorView.setTag(R.id.sidebarBar, bar)
        // Se abre al entrar al menú y se cierra al salir. 04-12 (pedido del usuario: «el foco como que viene de otro lado
        // y ahí se enfoca la sección activa, se ve feo»): ya NO se re-enfoca la sección activa al entrar (eso hacía el
        // salto feo); el foco entra directo donde toca (FocusWall.toSidebar lleva a la activa al entrar con la izquierda)
        root.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            val inNew = new != null && isInside(new, bar)
            val inOld = old != null && isInside(old, bar)
            if (inNew && !inOld) {
                // 04-12 (el usuario: «en Catálogo, izquierda abre el menú y derecha lo cierra pero baja una fila»): se
                // recuerda dónde estaba el foco antes de entrar al menú; derecha vuelve justo ahí (FocusWall.outOfSidebar)
                if (old != null) returnTo[bar] = java.lang.ref.WeakReference(old)
                expand(a, bar, true)
            } else if (!inNew && inOld) expand(a, bar, false)
        }
        arriveFromMenu(a, bar, a.intent)
        return bar
    }

    // La imagen del perfil en un círculo (la que eligió en «Administrar perfiles»); sin imagen, su inicial sobre su color
    private val PROFILE_COLORS = intArrayOf(0xFF1E88E5.toInt(), 0xFF2E7D5B.toInt(), 0xFF8E3B8F.toInt(), 0xFFC25A1C.toInt(), 0xFFC2185B.toInt(), 0xFF00897B.toInt(), 0xFF5E35B1.toInt(), 0xFF6D4C41.toInt())
    // 15-12: también la usa la barra de abajo del celular («Mi perfil») y su pantalla, con otro tamaño
    // 15-12 (celular como Netflix): `square` = cuadrado con las esquinas redondeadas (como Netflix) en vez de círculo
    fun showProfile(a: Activity, iv: ImageView, p: Family.Profile, sizeDp: Int = ICON, square: Boolean = false) {
        iv.clearColorFilter()
        val size = a.dp(sizeDp)
        val at = Family.profiles(a).indexOfFirst { it.id == p.id }
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = PROFILE_COLORS[(if (at >= 0) at else 0) % PROFILE_COLORS.size] }
        val r = size * 0.16f
        if (square) cv.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), r, r, paint) else cv.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = 0xFFFFFFFF.toInt(); paint.textSize = size * 0.48f; paint.typeface = Typeface.DEFAULT_BOLD; paint.textAlign = android.graphics.Paint.Align.CENTER
        cv.drawText(p.name.take(1).uppercase(), size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
        val initial = android.graphics.drawable.BitmapDrawable(a.resources, bmp)
        val url = Family.avatarUrl(a, p.avatar)
        if (url == null || a.isDestroyed) {
            if (!a.isDestroyed) { com.bumptech.glide.Glide.with(a).clear(iv); iv.setImageDrawable(initial) }
            // 14-12 (el usuario con fotos: en el Catálogo salía la inicial y en Configuración la imagen): el menú se arma
            // antes de tener la dirección de la API (se lee al abrir); apenas llega, se pone la imagen
            if (p.avatar != null && Api.base().isEmpty() && !a.isDestroyed && a is androidx.lifecycle.LifecycleOwner)
                a.lifecycleScope.launch {
                    Api.ensureConfig(a)
                    if (!a.isDestroyed && Api.base().isNotEmpty() && Family.active(a)?.id == p.id) showProfile(a, iv, p, sizeDp, square)
                }
            return
        }
        val req = com.bumptech.glide.Glide.with(a).load(url)
        (if (square) req.transform(com.bumptech.glide.load.resource.bitmap.CenterCrop(), com.bumptech.glide.load.resource.bitmap.RoundedCorners(r.toInt().coerceAtLeast(1)))
         else req.circleCrop()).placeholder(initial).error(initial).into(iv)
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
    // 10-12 (fuga de memoria, FugasTest): la animación va guardada en el propio menú (etiqueta), no en un mapa global: en
    // un WeakHashMap su escucha (que usa el menú) mantenía viva la clave y con ella toda la pantalla
    private val widthAnim = object {
        fun remove(b: View): android.animation.ValueAnimator? = (b.getTag(R.id.sidebarAnim) as? android.animation.ValueAnimator)?.also { b.setTag(R.id.sidebarAnim, null) }
        operator fun set(b: View, va: android.animation.ValueAnimator) = b.setTag(R.id.sidebarAnim, va)
    }
    // 04-12 (el usuario: «hay muchos glitches, sobre todo al entrar a En vivo, y la navbar se pega»): antes se animaba el
    // ANCHO del menú, y cada cuadro obligaba a rearmar la pantalla de atrás (en la guía de En vivo, pesada). Ahora el
    // menú toma el ancho abierto UNA vez y se anima solo lo que se ve (recorte + fondo, `SideBar.visW`): cada cuadro
    // redibuja solo el menú. Al terminar de cerrarse vuelve a su ancho chico (una sola vez)
    private fun expand(a: Activity, bar: LinearLayout, open: Boolean) {
        val sb = bar as? SideBar ?: return
        val openW = expandedW[bar] ?: a.dp(300)
        val small = a.dp(COLLAPSED)
        val to = if (open) openW else small
        val from = if (sb.visW >= 0) sb.visW else sb.width.takeIf { it > 0 } ?: if (open) small else openW
        if (open) for (i in 0 until bar.childCount) (bar.getChildAt(i).tag as? TextView)?.visibility = View.VISIBLE
        widthAnim.remove(bar)?.cancel()
        if (bar.layoutParams.width != openW) bar.layoutParams = bar.layoutParams.apply { width = openW }
        sb.visW = from
        backLayer(bar, true) // lo de atrás como UNA imagen mientras el menú se mueve o está abierto (ver backLayer)
        dev.tvchile.app.FrameWatch.menu(true)
        android.animation.ValueAnimator.ofInt(from, to).apply {
            // Cierre suave (340 ms, frena al final; antes 190 ms acelerando se sentía un golpe)
            // 16-12 (el usuario: «al abrir y cerrar la navbar se pega»): en un equipo que dibuja lento (FrameWatch.slowUi:
            // cuadros medidos de más de 25 ms) la misma curva pero más corta: con cuadros lentos una animación larga se ve
            // a saltos; corta, se siente inmediata
            val slow = slowUi(a)
            duration = if (open) (if (slow) 160L else 240L) else (if (slow) 200L else 340L)
            interpolator = if (open) android.view.animation.DecelerateInterpolator(1.5f) else SMOOTH
            addUpdateListener { va -> sb.visW = va.animatedValue as Int }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                var cut = false
                override fun onAnimationCancel(an: android.animation.Animator) { cut = true }
                override fun onAnimationEnd(an: android.animation.Animator) {
                    if (cut) return
                    widthAnim.remove(bar)
                    if (!open) { bar.layoutParams = bar.layoutParams.apply { width = small }; backLayer(bar, false); dev.tvchile.app.FrameWatch.menu(false) }
                    sb.visW = -1
                }
            })
            widthAnim[bar] = this; start()
        }
        for (i in 0 until bar.childCount) (bar.getChildAt(i).tag as? TextView)?.let { lbl ->
            lbl.animate().cancel()
            val slow = slowUi(a)
            if (open) { lbl.translationX = a.dp(-12).toFloat(); lbl.animate().alpha(1f).translationX(0f).setStartDelay(if (slow) 0 else 50).setDuration(if (slow) 160 else 240).setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).start() }
            else lbl.animate().alpha(0f).translationX(a.dp(-10).toFloat()).setStartDelay(0).setDuration(if (slow) 110 else 160).setInterpolator(SMOOTH)
                .withEndAction { lbl.visibility = View.GONE }.start()
        }
    }

    /** La vista de la pantalla que queda DETRÁS del menú. Sin decirlo, el contenido de la pantalla; En vivo pone la guía
     *  (el video va en su propia capa del equipo y no puede ir dentro de una imagen). */
    fun setBackView(bar: View, v: View) = bar.setTag(R.id.sidebarBack, v)
    private fun backOf(bar: View): View? = (bar.getTag(R.id.sidebarBack) as? View)
        ?: (bar.parent as? ViewGroup)?.getChildAt(0)?.takeIf { it !== bar }

    // 16-12 (el usuario: «optimiza al máximo la navbar, al ampliarse y cerrar anda lento a veces, igual al navegar por
    // ella»). Los reportes de fluidez de la TV box de Entel: cada cuadro de la guía o del Catálogo le cuesta 40–50 ms, casi
    // todo en DIBUJAR la pantalla entera (la tarjeta gráfica redibuja todo en cada cuadro aunque solo se mueva el menú).
    // Mientras el menú se abre, está abierto o se cierra, lo de atrás (que no cambia) se guarda como UNA imagen en la tarjeta
    // gráfica: por cuadro se pega esa imagen y se dibuja el menú, en vez de rearmar decenas de tarjetas, textos y logos. Si
    // algo de atrás cambia (las barritas de sonido, una carátula que llega), solo se rehace esa parte. Se suelta al terminar
    // de cerrarse (o con la primera tecla fuera del menú). Pesa lo que una pantalla (≈8 MB en Full HD, solo ese rato); en una
    // TV que dibuja la interfaz en 4K no se hace (≈33 MB)
    internal fun backLayer(bar: View, on: Boolean) {
        val v = backOf(bar) ?: return
        if (on) {
            if (v.getTag(R.id.sidebarLayer) != null) return
            if (!v.isAttachedToWindow || !v.isShown || v.width <= 0 || v.height <= 0) return
            if (v.width.toLong() * v.height > 2_300_000L) return
            v.setTag(R.id.sidebarLayer, v.layerType)
            if (v.layerType != View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        } else {
            val prev = v.getTag(R.id.sidebarLayer) as? Int ?: return
            v.setTag(R.id.sidebarLayer, null)
            if (prev != View.LAYER_TYPE_HARDWARE) v.setLayerType(prev, null)
        }
    }

    /** Una tecla con el foco FUERA del menú mientras se termina de cerrar: lo de atrás va a moverse (la guía, una fila),
     *  así que la imagen guardada ya no ayuda y se suelta al tiro (FocusWall, en cada tecla). */
    fun keyOutside(bar: View) { if (!bar.hasFocus()) backLayer(bar, false) }

    private val SMOOTH = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f) // curva «rápido al salir, suave al llegar»
    @Volatile private var slowMemo: Boolean? = null
    private fun slowUi(a: Activity): Boolean = slowMemo ?: dev.tvchile.app.FrameWatch.slowUi(a).also { slowMemo = it }
    // 10-12 (el usuario: «testing a full… dispositivos con poca memoria»; la TV box SDMC llegaba al 93 % de memoria y
    // se cerraba): esto era un WeakHashMap<View, (Boolean) -> Unit> y cada función guardaba su propia fila (la clave):
    // la entrada nunca se borraba y TODA pantalla con menú lateral (Catálogo, Búsqueda, En vivo, Configuración, Juegos)
    // quedaba viva para siempre con sus vistas e imágenes, una por cada vez que se abría. Ahora va en la fila misma.
    @Suppress("UNCHECKED_CAST")
    private val paintOf = object {
        operator fun get(v: View): ((Boolean) -> Unit)? = v.getTag(R.id.sidebarPaint) as? (Boolean) -> Unit
        operator fun set(v: View, f: (Boolean) -> Unit) = v.setTag(R.id.sidebarPaint, f)
    }
    private val returnTo = java.util.WeakHashMap<View, java.lang.ref.WeakReference<View>>()

    /** Dónde estaba el foco antes de entrar al menú (si sigue en pantalla), para volver ahí con la derecha. */
    fun returnTarget(bar: View): View? = returnTo[bar]?.get()?.takeIf {
        it.isAttachedToWindow && it.isShown && it.isFocusable && !isInside(it, bar)
    }

    /** Marca para la pantalla que se abre desde el menú: llega con el menú abierto y lo cierra con la animación. */
    const val EXTRA_MENU = "fromMenu"

    /** 04-12 (el usuario: «la animación de cerrar la navbar al acceder a una sección se hace muy rápido y poco
     *  premium»): antes la pantalla nueva aparecía con el menú ya cerrado (un corte seco). Ahora llega con el menú
     *  abierto, la sección elegida con su píldora, y un instante después se cierra suave. Solo al llegar desde el menú
     *  (no con Atrás ni al abrir la app). */
    fun arriveFromMenu(a: Activity, bar: View, intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_MENU, false) != true) return
        intent.removeExtra(EXTRA_MENU) // una sola vez (al rearmar la pantalla no se repite)
        val b = bar as? SideBar ?: return
        val openW = expandedW[b] ?: return
        widthAnim.remove(b)?.cancel()
        b.layoutParams = b.layoutParams.apply { width = openW }
        b.visW = -1
        val activeRow = b.getTag(R.id.sidebarActive) as? View
        for (i in 0 until b.childCount) {
            val row = b.getChildAt(i)
            (row.tag as? TextView)?.let { it.animate().cancel(); it.visibility = View.VISIBLE; it.alpha = 1f; it.translationX = 0f }
            if (row === activeRow) paintOf[row]?.invoke(true)
        }
        // 04-12 (el usuario: «glitches al entrar a En vivo»): el cierre parte recién cuando la pantalla nueva ya se dibujó
        // y el hilo de la pantalla quedó libre (si no, competía con el arranque del canal y se veía a saltos); máx. 0,8 s
        var done = false
        val close = Runnable {
            if (done) return@Runnable
            done = true
            val f = a.window.decorView.findFocus()
            if (f != null && isInside(f, b)) return@Runnable // el foco entró al menú: se queda abierto
            activeRow?.let { if (!it.hasFocus()) paintOf[it]?.invoke(false) }
            expand(a, b, false)
        }
        b.postDelayed(close, 800)
        b.post { android.os.Looper.myQueue().addIdleHandler { b.postDelayed(close, 120); false } }
    }

    /** Cierra el menú al instante, sin animación (ancho, nombres y píldoras). Para cuando el foco sale del menú con la
     *  pantalla ya tapada por otra: al volver se ve cerrado de una (04-12, el usuario: «vuelvo del Catálogo a la guía y
     *  se ve como se cierra la navbar y ahí muestra la guía»). */
    fun collapseNow(a: Activity, bar: View) {
        val b = bar as? LinearLayout ?: return
        widthAnim.remove(b)?.cancel()
        backLayer(b, false); dev.tvchile.app.FrameWatch.menu(false)
        (b as? SideBar)?.visW = -1
        b.layoutParams = b.layoutParams.apply { width = a.dp(COLLAPSED) }
        for (i in 0 until b.childCount) {
            val row = b.getChildAt(i) as? ViewGroup ?: continue
            (row.tag as? TextView)?.let { it.animate().cancel(); it.alpha = 0f; it.visibility = View.GONE }
            row.getChildAt(0)?.let { if (it.background != null && it !is ViewGroup) { it.animate().cancel(); it.alpha = 0f; it.visibility = View.INVISIBLE } }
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

    /** El catálogo (películas y series) es TvActivity con esta marca; sin ella, TvActivity abre la sección de inicio. */
    const val EXTRA_CATALOG = "catalog"
    fun catalogIntent(a: Activity): Intent = Intent(a, TvActivity::class.java).putExtra(EXTRA_CATALOG, true)

    /** Al abrir la app y base (13-12). 1.9.434 (el usuario: «la app en TV es muy invasiva: siempre abre los canales y al
     *  volver atrás siempre vuelve a los canales»): la base dejó de ser siempre En vivo. 1.9.436 (el usuario: «por defecto
     *  debe ser donde se dejó, no Catálogo o En vivo»): Configuración → Dispositivo → «Al abrir la app»: «Donde lo dejé»
     *  (de fábrica: abre en la última sección principal que se vio, Catálogo o En vivo), «Catálogo» o «En vivo».
     *  La BASE es la sección principal en la que se está (Catálogo o En vivo): Búsqueda, Juegos y Configuración quedan
     *  encima de ella y Atrás vuelve a ella; desde la base, Atrás pide confirmar para salir. Con «Donde lo dejé», pasar
     *  de Catálogo a En vivo (o al revés) por el menú cambia la base; con «Catálogo» o «En vivo» la base es fija. */
    const val START_LAST = "last"; const val START_CATALOG = "catalog"; const val START_LIVE = "live"
    private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)
    fun startAt(c: Context): String = prefs(c).getString("startAt", null)
        ?: if (prefs(c).getBoolean("liveHome", false)) START_LIVE else START_LAST // la 1.9.434 guardaba solo Sí/No
    fun setStartAt(c: Context, v: String) { prefs(c).edit().putString("startAt", v).remove("liveHome").apply() }
    /** La última sección principal que se vio (la anotan TvActivity y LiveActivity al mostrarse). */
    fun noteSection(c: Context, live: Boolean) {
        val p = prefs(c); val v = if (live) START_LIVE else START_CATALOG
        if (p.getString("lastSection", null) != v) p.edit().putString("lastSection", v).apply()
    }
    /** ¿La app abre en En vivo? Según lo elegido en Configuración. */
    fun opensLive(c: Context): Boolean = when (startAt(c)) {
        START_LIVE -> true
        START_CATALOG -> false
        else -> prefs(c).getString("lastSection", null) == START_LIVE
    }
    // La base de esta apertura (null: aún no se decidió, p. ej. Android rearmó la app: se calcula como al abrir)
    @Volatile private var liveBase: Boolean? = null
    fun setLiveBase(on: Boolean) { liveBase = on }
    /** ¿La base es En vivo? */
    fun liveHome(c: Context): Boolean = liveBase ?: opensLive(c).also { liveBase = it }
    private fun swapsBase(c: Context) = startAt(c) == START_LAST
    // Cambiar de base (solo con «Donde lo dejé»): la sección nueva queda sola (se cierra todo lo de antes)
    private fun asNewBase(i: Intent) = i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    // La base (En vivo o Catálogo): se vuelve a ella cerrando lo que haya encima
    private fun liveIntent(a: Activity) = Intent(a, LiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    private fun catalogBase(a: Activity) = catalogIntent(a).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Se llegó a En vivo eligiéndolo en el menú (con o sin animación de cierre): si Android rearmó En vivo, abre con la guía. */
    const val EXTRA_VIA_MENU = "viaMenu"

    private fun goLive(a: Activity, menu: Boolean = false, viaMenu: Boolean = menu) {
        val live = liveIntent(a).also { if (menu) it.putExtra(EXTRA_MENU, true); if (viaMenu) it.putExtra(EXTRA_VIA_MENU, true) }
        when {
            liveHome(a) -> { a.startActivity(live); if (a !is LiveActivity) a.finish() }
            // «Donde lo dejé»: En vivo pasa a ser la base (Atrás desde En vivo pide confirmar para salir)
            swapsBase(a) -> { liveBase = true; a.startActivity(asNewBase(live)); a.finish() }
            // Base Catálogo (13-12): En vivo queda encima del Catálogo (Atrás vuelve al Catálogo)
            a is TvActivity -> a.startActivity(live)
            else -> { a.startActivities(arrayOf(catalogBase(a), live)); a.finish() }
        }
        noAnim(a)
    }

    // Las secciones quedan siempre justo encima de la base (En vivo o Catálogo, `liveHome`): Atrás vuelve a la base, sin apilar pantallas
    // 05-12 (el usuario: «la navbar se cierra siempre al cambiar de sección aunque no esté abierta»): la pantalla nueva
    // llega con el menú abierto y lo cierra SOLO si el menú estaba abierto al elegir (con el control: el foco estaba en
    // él). Tocando un ícono con el dedo el menú está cerrado: la pantalla nueva sale con el menú cerrado, sin animación
    private fun goSection(a: Activity, target: Intent, menu: Boolean) {
        if (menu) target.putExtra(EXTRA_MENU, true)
        val toCatalog = target.component?.className == TvActivity::class.java.name
        // «Donde lo dejé»: ir al Catálogo desde la base En vivo hace del Catálogo la base
        if (toCatalog && liveHome(a) && swapsBase(a)) {
            liveBase = false
            a.startActivity(asNewBase(target)); a.finish(); noAnim(a)
            return
        }
        if (liveHome(a)) {
            if (a is LiveActivity) { a.startActivity(target); noAnim(a); return }
            a.startActivities(arrayOf(liveIntent(a), target))
            a.finish()
            noAnim(a)
            return
        }
        // Base Catálogo (13-12): las demás secciones quedan justo encima del Catálogo; ir al Catálogo cierra lo de encima
        if (toCatalog) {
            a.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            if (a !is TvActivity) a.finish()
        } else if (a is TvActivity) a.startActivity(target)
        else { a.startActivities(arrayOf(catalogBase(a), target)); a.finish() }
        noAnim(a)
    }
}

/** El menú lateral: [visW] es el ancho que se ve mientras se abre o se cierra (-1 = todo). Se recorta y el fondo se dibuja
 *  hasta ahí, sin cambiar su tamaño (así la pantalla de atrás no se rearma en cada cuadro). */
internal class SideBar(c: android.content.Context) : LinearLayout(c) {
    private val clip = android.graphics.Rect()
    var visW = -1
        set(v) {
            if (field == v) return
            field = v
            clipBounds = if (v < 0) null else clip.apply { set(0, 0, v, maxOf(1, height)) }
            invalidate()
        }
    fun shownW(): Int = if (visW < 0) width else minOf(visW, width)
    // 16-12: si el menú (o la pantalla entera) deja de verse con la imagen de atrás guardada, se suelta (no queda ocupando
    // memoria de la tarjeta gráfica con la pantalla tapada)
    override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != android.view.View.VISIBLE) { TvSidebar.backLayer(this, false); dev.tvchile.app.FrameWatch.menu(false) }
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != android.view.View.VISIBLE) { TvSidebar.backLayer(this, false); dev.tvchile.app.FrameWatch.menu(false) }
    }
    // Mientras se cierra, un toque fuera de lo que se ve pasa a la pantalla de atrás
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean =
        if (visW >= 0 && e.x > visW) false else super.dispatchTouchEvent(e)
}

/** Fondo del menú: negro sólido y, en el último tramo de lo que se ve, degradado a transparente (FADE; cerrado, el 25 %). */
internal class SideBg(private val bar: SideBar, private val fadeMax: Float) : android.graphics.drawable.Drawable() {
    private val black = android.graphics.Paint().apply { color = 0xFF000000.toInt() }
    private val shader = android.graphics.LinearGradient(0f, 0f, 1f, 0f, 0xFF000000.toInt(), 0x00000000, android.graphics.Shader.TileMode.CLAMP)
    private val fadePaint = android.graphics.Paint().apply { this.shader = this@SideBg.shader }
    override fun draw(canvas: android.graphics.Canvas) {
        val w = bar.shownW().toFloat()
        if (w <= 0f) return
        val h = bounds.height().toFloat()
        val fade = minOf(fadeMax, w * 0.25f)
        canvas.drawRect(0f, 0f, w - fade, h, black)
        // 16-12: el degradado (de 0 a 1 de ancho) se estira y corre con el lienzo, no cambiando la matriz del degradado:
        // eso lo rearmaba en cada cuadro de la animación de abrir y cerrar (mismo dibujo)
        val save = canvas.save()
        canvas.translate(w - fade, 0f); canvas.scale(fade, 1f)
        canvas.drawRect(0f, 0f, 1f, h, fadePaint)
        canvas.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
