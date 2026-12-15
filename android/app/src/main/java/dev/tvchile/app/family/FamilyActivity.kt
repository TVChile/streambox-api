package dev.tvchile.app.family

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import dev.tvchile.app.NvDialog
import dev.tvchile.app.tv.Api
import dev.tvchile.app.tv.Family
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Familias y perfiles (14-12, pedido del usuario; diseño de la demo aprobada, como Netflix). Una sola pantalla con varias
 * vistas, para la TV (FamilyTvActivity: medidas de TV, control remoto) y el celular (táctil):
 *  - «¿Quién está viendo?» (y «Administrar perfiles»), el PIN (con números en pantalla que se pueden esconder en la TV),
 *    crear o editar un perfil con su imagen (las sube el administrador en /familias);
 *  - sin familia: crear una, unirse (este equipo muestra QR + código y alguien de la familia lo aprueba) o escribir un
 *    código de invitación del administrador;
 *  - en familia: aprobar otro equipo (escanear su QR o escribir su código), recibir una visita (TV), terminar visitas y
 *    salir de la familia.
 * Pide a la API solo lo que el usuario toca (Family.call); mientras muestra un QR espera la aprobación (pairWait, ~20 s
 * por pedido) y nada más.
 */
open class FamilyActivity : FragmentActivity() {
    open val tv = false

    private lateinit var root: FrameLayout
    private val back = ArrayList<() -> Unit>() // pantallas anteriores (Atrás vuelve)
    private var current: (() -> Unit)? = null
    private var keyHandler: ((Int) -> Boolean)? = null // números del control en el PIN y los códigos
    private var waitJob: Job? = null
    private var gate = false // PIN pedido al abrir la app: Atrás sale de la app

    // ---------- Medidas ----------
    // TV: la demo es de 1280x720; la pantalla de TV mide 1200 dp de ancho (TvScale): ~0,94
    private fun d(v: Int) = ((if (tv) v * 0.94f else v.toFloat()) * resources.displayMetrics.density).toInt()
    private fun sp(tvPx: Float, phone: Float) = if (tv) tvPx * 0.94f else phone

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        if (tv) dev.tvchile.app.tv.TvSidebar.fullscreen(this)
        gate = intent.getBooleanExtra(EXTRA_GATE, false)
        val qr = intent.dataString ?: intent.getStringExtra(EXTRA_QR)
        when {
            qr != null && Regex("#i=").containsMatchIn(qr) -> joinWith(qr)
            qr != null -> approveWith(qr)
            else -> when (intent.getStringExtra(EXTRA_MODE)) {
                MODE_PIN -> Family.active(this)?.let { showPin(it) } ?: showWho(false)
                MODE_FAMILY -> showHub()
                MODE_JOIN -> showJoin()
                MODE_MANAGE -> showWho(true)
                else -> if (Family.inFamily(this)) showWho(false) else showHub()
            }
        }
    }

    override fun onDestroy() { if (gate) gateOpen = false; super.onDestroy() }

    // ---------- Navegación ----------
    private fun go(screen: () -> Unit) { current?.let { back += it }; screen() }
    private fun set(screen: () -> Unit, content: View, keys: ((Int) -> Boolean)? = null) {
        waitJob?.cancel(); waitJob = null; keyHandler = keys
        current = screen
        root.removeAllViews()
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        noHighlight(content)
        content.post { firstFocus(content)?.requestFocus() }
    }

    // Sin el rectángulo gris de foco de Android (el foco lo marcan el anillo blanco y el fondo blanco)
    private fun noHighlight(v: View) {
        if (android.os.Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
        if (v is ViewGroup) for (i in 0 until v.childCount) noHighlight(v.getChildAt(i))
    }

    private fun firstFocus(v: View): View? {
        if (v.isFocusable && v.visibility == View.VISIBLE && v.tag == FOCUS) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstFocus(v.getChildAt(i))?.let { return it }
        return null
    }

    @Deprecated("Atrás")
    override fun onBackPressed() {
        if (back.isNotEmpty()) { back.removeAt(back.size - 1)(); return }
        if (gate) { finishAffinity(); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) {
            val k = e.keyCode
            val digit = when (k) { in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> k - KeyEvent.KEYCODE_0; in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> k - KeyEvent.KEYCODE_NUMPAD_0; else -> -1 }
            if (digit >= 0 && keyHandler?.invoke(digit) == true) return true
            if (k == KeyEvent.KEYCODE_DEL && keyHandler?.invoke(-1) == true) return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun done() {
        if (gate) gateOpen = false
        finish()
    }

    // ---------- Piezas ----------
    private fun text(s: CharSequence, size: Float, color: Int = WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun shape(fill: Int, radius: Int, stroke: Int = 0, strokeW: Int = 2) = GradientDrawable().apply {
        setColor(fill); cornerRadius = d(radius).toFloat(); if (stroke != 0) setStroke(d(strokeW), stroke)
    }

    private fun column(gravity: Int = Gravity.CENTER) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; this.gravity = gravity }

    /** Botón como en la demo: blanco (principal) o con borde (los demás). En la TV, el enfocado se pone blanco. */
    private fun button(label: String, primary: Boolean = false, upper: Boolean = tv, onTap: () -> Unit): TextView = TextView(this).apply {
        text = if (upper) label.uppercase() else label
        textSize = sp(20f, 16f); gravity = Gravity.CENTER
        letterSpacing = if (upper) 0.1f else 0f
        setPadding(d(34), d(14), d(34), d(14))
        isFocusable = true; isClickable = true; tag = if (primary) FOCUS else null
        fun paint(f: Boolean) {
            val white = primary || (tv && f)
            val r = if (tv && upper) 0 else 14
            background = if (white) shape(if (tv && !f && primary) 0xFFE6E6EA.toInt() else WHITE, r) else shape(0, r, if (tv) SECONDARY else 0xFF3A3F47.toInt(), 1)
            setTextColor(if (white) Color.BLACK else SECONDARY)
            setTypeface(null, if (white) Typeface.BOLD else Typeface.NORMAL)
        }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setOnClickListener { onTap() }
    }

    /** Fila de opción (como Configuración): nombre, explicación y valor; la enfocada en blanco en la TV. */
    private fun row(label: String, help: String? = null, value: String = "›", danger: Boolean = false, onTap: () -> Unit): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(d(22), d(14), d(22), d(14)); isFocusable = true; isClickable = true
            minimumHeight = d(if (tv) 62 else 60)
        }
        val texts = column(Gravity.START)
        val l = text(label, sp(20f, 17f), if (danger) 0xFFFF8A80.toInt() else WHITE)
        texts.addView(l)
        val h = help?.let { text(it, sp(16f, 14f), SECONDARY).apply { setPadding(0, d(3), 0, 0) } }
        h?.let { texts.addView(it) }
        r.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val v = text(value, sp(20f, 17f), SECONDARY)
        r.addView(v, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = d(14) })
        fun paint(f: Boolean) {
            r.background = shape(if (f && tv) WHITE else CARD, 14)
            l.setTextColor(if (f && tv) Color.BLACK else if (danger) 0xFFFF8A80.toInt() else WHITE)
            h?.setTextColor(if (f && tv) 0xFF333333.toInt() else SECONDARY)
            v.setTextColor(if (f && tv) Color.BLACK else SECONDARY)
        }
        paint(false)
        r.setOnFocusChangeListener { _, f -> paint(f) }
        r.setOnClickListener { onTap() }
        if (!tv) r.foreground = getDrawable(dev.tvchile.app.R.drawable.nv_press)
        return r
    }

    private fun page(title: String?, vararg children: View, width: Int = if (tv) 760 else -1): View {
        val col = column(Gravity.CENTER_HORIZONTAL).apply { setPadding(d(if (tv) 48 else 20), d(if (tv) 44 else 56), d(if (tv) 48 else 20), d(32)) }
        if (title != null) col.addView(text(title, sp(40f, 24f), bold = true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = d(28) })
        for (c in children) col.addView(c, LinearLayout.LayoutParams(if (width < 0) -1 else d(width), -2).apply { bottomMargin = d(12) })
        return ScrollView(this).apply { isFillViewport = true; addView(col, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.CENTER }) }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // Llama a la API y muestra el error en palabras simples
    // 14-12 (el usuario: tocar «Guardar» varias veces creó varios perfiles iguales): mientras una acción va a la API, los
    // toques repetidos no hacen nada (guardar, crear familia, aprobar, unirse…)
    private var busy = false
    private fun run(block: suspend () -> Unit): Job {
        if (busy) return Job().apply { complete() }
        busy = true
        return lifecycleScope.launch {
            try { block() } catch (e: Family.FamError) { toast(e.message ?: "No se pudo") } catch (e: Exception) { toast("No se pudo. Revisa tu internet.") }
            finally { busy = false }
        }
    }

    // ---------- Imagen del perfil ----------
    private val PALETTE = intArrayOf(0xFF1E88E5.toInt(), 0xFF2E7D5B.toInt(), 0xFF8E3B8F.toInt(), 0xFFC25A1C.toInt(), 0xFFC2185B.toInt(), 0xFF00897B.toInt(), 0xFF5E35B1.toInt(), 0xFF6D4C41.toInt())

    /** Cuadrado redondeado con la imagen elegida o, sin imagen, la inicial sobre un color. */
    private fun avatar(name: String, avatar: Int?, size: Int): FrameLayout {
        val f = FrameLayout(this)
        // Color por el lugar del perfil en la familia (así dos perfiles nunca salen del mismo color)
        val at = Family.profiles(this).indexOfFirst { it.name == name }
        val bg = PALETTE[(if (at >= 0) at else (name.hashCode() and 0x7fffffff)) % PALETTE.size]
        f.background = shape(bg, 6)
        f.clipToOutline = true
        @Suppress("DEPRECATION") val sd = resources.displayMetrics.scaledDensity
        f.addView(text(name.take(1).uppercase(), size * 0.42f / sd, bold = true).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        val url = Family.avatarUrl(this, avatar)
        if (url != null) {
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            f.addView(iv, FrameLayout.LayoutParams(-1, -1))
            Glide.with(this).load(url).into(iv)
        }
        f.layoutParams = LinearLayout.LayoutParams(size, size)
        return f
    }

    // ---------- ¿Quién está viendo? ----------
    private fun showWho(manage: Boolean) {
        val screen = { showWho(manage) }
        val ps = Family.profiles(this)
        val own = ps.count { !it.guest }
        val col = column()
        col.setPadding(d(24), d(if (tv) 40 else 48), d(24), d(32))
        if (!tv) {
            // Celular: arriba el título y «Editar» / «Listo»
            // 15-12 (el usuario con foto: «se ve mal»): el título se corría y chocaba con «Editar» con letra grande. Ahora el
            // título va centrado entre dos márgenes iguales (se achica solo si no cabe) y «Editar» queda en su esquina.
            val top = FrameLayout(this)
            val side = d(84)
            top.addView(text(if (manage) "Administrar perfiles" else "¿Quién está viendo?", 20f, bold = true).apply {
                gravity = Gravity.CENTER; maxLines = 1
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 13, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, FrameLayout.LayoutParams(-1, d(44), Gravity.CENTER).apply { leftMargin = side; rightMargin = side })
            top.addView(text(if (manage) "Listo" else "Editar", 16f, bold = true).apply {
                gravity = Gravity.CENTER; maxLines = 1
                setPadding(d(8), d(10), d(4), d(10)); isClickable = true
                setOnClickListener { if (manage) showWho(false) else go { showWho(true) } }
            }, FrameLayout.LayoutParams(side, -2, Gravity.END or Gravity.CENTER_VERTICAL))
            col.addView(top, LinearLayout.LayoutParams(-1, -2))
        } else {
            col.addView(text(if (manage) "Administrar perfiles" else "¿Quién está viendo?", 47f, bold = false).apply { gravity = Gravity.CENTER })
        }
        // Celular: 2 columnas de imágenes grandes, como Netflix (antes 3 de 96 dp: con letra grande los nombres chocaban)
        val size = if (tv) d(150) else minOf(d(140), (resources.displayMetrics.widthPixels * 0.34f).toInt())
        val tiles = ArrayList<View>()
        for (p in ps) tiles += profileTile(p, size, manage) {
            if (manage) { if (!p.guest) go { showEdit(p) } }
            else if (p.pin) go { showPin(p) } // como Netflix: con PIN se pide siempre al elegirlo
            else { Family.select(this, p.id); done() }
        }
        if (own in 1 until 5 && Family.inFamily(this)) tiles += addTile(size) { go { showEdit(null) } }
        if (tv) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP; clipChildren = false }
            tiles.forEachIndexed { i, t -> line.addView(t, LinearLayout.LayoutParams(size, -2).apply { if (i > 0) leftMargin = d(22) }) }
            col.clipChildren = false
            col.addView(line, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(56) })
            col.addView(button(if (manage) "Listo" else "Administrar perfiles") { if (manage) showWho(false) else go { showWho(true) } }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(60) })
        } else {
            // Celular: 2 columnas, al medio de la pantalla
            val grid = column(Gravity.CENTER_HORIZONTAL)
            var line: LinearLayout? = null
            tiles.forEachIndexed { i, t ->
                if (i % 2 == 0) { line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }; grid.addView(line, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = d(26) }) }
                line!!.addView(t, LinearLayout.LayoutParams(size, -2).apply { if (i % 2 == 1) leftMargin = d(28) })
            }
            line?.let { l -> if (l.childCount < 2) l.addView(View(this), LinearLayout.LayoutParams(size, 1).apply { leftMargin = d(28) }) }
            col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
            col.addView(grid, LinearLayout.LayoutParams(-1, -2))
            col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1.3f))
        }
        if (Family.profiles(this).isEmpty()) col.addView(text("Este equipo no está en una familia.", sp(20f, 16f), SECONDARY), LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(40) })
        if (!tv) col.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL // celular: el título arriba y los perfiles al medio
        set(screen, ScrollView(this).apply { isFillViewport = true; addView(col, FrameLayout.LayoutParams(-1, if (tv) -2 else -1, Gravity.CENTER)) })
    }

    private fun profileTile(p: Family.Profile, size: Int, manage: Boolean, onTap: () -> Unit): LinearLayout {
        val t = column(Gravity.CENTER_HORIZONTAL).apply { isFocusable = true; isClickable = true; clipChildren = false }
        val av = avatar(p.name, p.avatar, size)
        val box = FrameLayout(this).apply { clipChildren = false }
        box.addView(av, FrameLayout.LayoutParams(size, size))
        val ring = View(this).apply { background = shape(0, 6, WHITE, 4); visibility = View.INVISIBLE }
        box.addView(ring, FrameLayout.LayoutParams(size, size))
        if (manage && !p.guest) {
            // Lápiz sobre la imagen (como Netflix)
            box.addView(View(this).apply { background = shape(0xCC000000.toInt(), 6) }, FrameLayout.LayoutParams(size, size))
            box.addView(ImageView(this).apply { setImageResource(dev.tvchile.app.R.drawable.ic_edit_pencil) }, FrameLayout.LayoutParams(size / 3, size / 3, Gravity.CENTER))
        }
        ring.bringToFront() // el anillo de foco encima de la sombra del lápiz
        t.addView(box, LinearLayout.LayoutParams(size, size))
        val nameRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val name = text(p.name, sp(22f, 15f), if (tv) TERTIARY else 0xFFE6E6EA.toInt()).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        nameRow.addView(name)
        if (p.pin) nameRow.addView(ImageView(this).apply { setImageResource(dev.tvchile.app.R.drawable.ic_lock); setColorFilter(TERTIARY) },
            LinearLayout.LayoutParams(d(if (tv) 20 else 15), d(if (tv) 20 else 15)).apply { leftMargin = d(6) })
        t.addView(nameRow, LinearLayout.LayoutParams(if (tv) -2 else size, -2).apply { topMargin = d(if (tv) 14 else 10) })
        if (p.guest) t.addView(text("Visita", sp(15f, 13f), TERTIARY), LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(2) })
        t.setOnFocusChangeListener { _, f ->
            ring.visibility = if (f) View.VISIBLE else View.INVISIBLE
            box.animate().scaleX(if (f) 1.08f else 1f).scaleY(if (f) 1.08f else 1f).setDuration(120).start()
            name.setTextColor(if (f) WHITE else TERTIARY); name.setTypeface(null, if (f) Typeface.BOLD else Typeface.NORMAL)
        }
        t.setOnClickListener { onTap() }
        if (p.id == Family.activeId(this)) t.tag = FOCUS
        return t
    }

    private fun addTile(size: Int, onTap: () -> Unit): LinearLayout {
        val t = column(Gravity.CENTER_HORIZONTAL).apply { isFocusable = true; isClickable = true }
        val box = FrameLayout(this)
        val circle = FrameLayout(this).apply { background = shape(0xFF22262C.toInt(), 999) }
        circle.addView(text("+", size * 0.28f / resources.displayMetrics.density, SECONDARY).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        box.addView(circle, FrameLayout.LayoutParams((size * 0.62f).toInt(), (size * 0.62f).toInt(), Gravity.CENTER))
        t.addView(box, LinearLayout.LayoutParams(size, size))
        val name = text("Agregar perfil", sp(22f, 15f), TERTIARY).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER }
        t.addView(name, LinearLayout.LayoutParams(if (tv) -2 else size, -2).apply { topMargin = d(if (tv) 14 else 10) })
        t.setOnFocusChangeListener { _, f -> circle.background = shape(if (f) WHITE else 0xFF22262C.toInt(), 999); name.setTextColor(if (f) WHITE else TERTIARY) }
        t.setOnClickListener { onTap() }
        return t
    }

    // ---------- PIN ----------
    /** Pide el PIN de [p]. Por defecto entra al perfil; con [verify] solo devuelve el PIN escrito (para editarlo). */
    private fun showPin(p: Family.Profile, verify: ((String) -> Unit)? = null) {
        val screen = { showPin(p, verify) }
        val col = column()
        col.setPadding(d(24), d(if (tv) 30 else 60), d(24), d(24))
        col.addView(avatar(p.name, p.avatar, d(84)))
        col.addView(text("El bloqueo de perfil está activado.", sp(20f, 15f), TERTIARY).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(26) })
        col.addView(text(if (verify != null) "Escribe el PIN actual de ${p.name}." else "Escribe tu PIN para entrar a tu perfil.", sp(38f, 20f), bold = !tv).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(14) })
        val entry = StringBuilder()
        val err = text("", sp(18f, 14f), 0xFFFF8A80.toInt()).apply { gravity = Gravity.CENTER }
        val boxes = digitBoxes(4, if (tv) 84 else 56)
        col.addView(boxes.first, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(36) })
        col.addView(err, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(12) })
        fun submit() {
            val pin = entry.toString()
            if (verify != null) { current = null; back.removeLastOrNull()?.invoke(); verify(pin); return }
            run {
                val o = Family.call(this, "pin", JSONObject().put("profile", p.id).put("pin", pin))
                Family.select(this, p.id, o.optString("ticket"))
                Family.markUnlocked(p.id)
                done()
            }.invokeOnCompletion {
                // Si no entró (PIN incorrecto), se borra para volver a escribir
                if (!isFinishing) { entry.clear(); boxes.second(entry) }
            }
        }
        val input: (Int) -> Boolean = { dgt ->
            if (dgt < 0) { if (entry.isNotEmpty()) entry.deleteCharAt(entry.length - 1) } else if (entry.length < 4) entry.append(dgt)
            err.text = ""
            boxes.second(entry)
            if (entry.length == 4) submit()
            true
        }
        val pad = keypad(input)
        col.addView(pad, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(if (tv) 44 else 30) })
        val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        if (tv) {
            pad.visibility = if (Family.keypad(this)) View.VISIBLE else View.GONE
            links.addView(link(if (Family.keypad(this)) "Ocultar números" else "Números en pantalla", primary = true) {
                Family.setKeypad(this, !Family.keypad(this)); screen()
            })
        }
        links.addView(link("¿Olvidaste tu PIN?") {
            NvDialog.build(this, "¿Olvidaste tu PIN?").message("Pídele al administrador de la app que le quite el PIN a «${p.name}» desde su panel.").button("Entendido").show()
        })
        if (verify == null) links.addView(link("Cambiar de perfil") { go { showWho(false) } })
        col.addView(links, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(if (tv) 40 else 28) })
        set(screen, ScrollView(this).apply { isFillViewport = true; addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }, input)
    }

    private fun link(label: String, primary: Boolean = false, onTap: () -> Unit) = TextView(this).apply {
        text = label; textSize = sp(20f, 15f); setTextColor(SECONDARY)
        setPadding(d(18), d(10), d(18), d(10)); isFocusable = true; isClickable = true
        if (primary) tag = FOCUS
        setOnFocusChangeListener { _, f -> background = if (f) shape(WHITE, 10) else null; setTextColor(if (f) Color.BLACK else SECONDARY) }
        setOnClickListener { onTap() }
    }

    /** Casillas para N números; la segunda función repinta con lo escrito. */
    private fun digitBoxes(n: Int, sizeDp: Int, secret: Boolean = true): Pair<LinearLayout, (CharSequence) -> Unit> {
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val cells = (0 until n).map { i ->
            text("", sizeDp * 0.5f * (if (tv) 0.94f else 1f), WHITE).apply { gravity = Gravity.CENTER }.also {
                line.addView(it, LinearLayout.LayoutParams(d(sizeDp), d(sizeDp)).apply { if (i > 0) leftMargin = d(if (n > 4) 10 else 18); if (n == 6 && i == 3) leftMargin = d(26) })
            }
        }
        val paint: (CharSequence) -> Unit = { s ->
            cells.forEachIndexed { i, c ->
                c.text = if (i < s.length) (if (secret) "●" else s[i].toString()) else ""
                val cur = i == s.length
                c.background = shape(if (tv) 0 else 0xFF15181C.toInt(), if (tv) 0 else 10, if (cur) WHITE else TERTIARY, if (cur) 3 else 2)
            }
        }
        paint("")
        return line to paint
    }

    /** Números en pantalla: 1–9, 0 y borrar (en la TV en una fila, como la demo; en el celular en 3 columnas). */
    private fun keypad(input: (Int) -> Boolean): LinearLayout {
        val keys = (1..9).toList() + listOf(0, -1)
        fun key(v: Int) = TextView(this).apply {
            text = if (v < 0) "⌫" else v.toString(); textSize = sp(28f, 26f); gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD); isFocusable = true; isClickable = true
            if (v == 1) tag = FOCUS
            fun paint(f: Boolean) { background = shape(if (f) WHITE else 0xFF22262C.toInt(), if (tv) 8 else 999); setTextColor(if (f) Color.BLACK else WHITE) }
            paint(false)
            setOnFocusChangeListener { _, f -> if (tv) paint(f) }
            setOnClickListener { input(v) }
            contentDescription = if (v < 0) "Borrar" else v.toString()
        }
        val out = column()
        if (tv) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            keys.forEachIndexed { i, v -> line.addView(key(v), LinearLayout.LayoutParams(d(64), d(64)).apply { if (i > 0) leftMargin = d(10) }) }
            out.addView(line)
        } else {
            val grid = listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(-2, 0, -1))
            for (r in grid) {
                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                r.forEachIndexed { i, v ->
                    val lp = LinearLayout.LayoutParams(d(72), d(72)).apply { if (i > 0) leftMargin = d(22) }
                    line.addView(if (v == -2) View(this) else key(v), lp)
                }
                out.addView(line, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = d(14) })
            }
        }
        return out
    }

    // ---------- Crear o editar un perfil ----------
    private fun showEdit(p: Family.Profile?, draft: Draft? = null) {
        val st = draft ?: Draft(p?.name ?: "", p?.avatar, p?.pin == true, null, null)
        val screen = { showEdit(p, st) }
        val col = column()
        col.setPadding(d(24), d(if (tv) 36 else 56), d(24), d(24))
        col.addView(text(if (p == null) "Nuevo perfil" else "Editar perfil", sp(44f, 22f), bold = !tv).apply { gravity = Gravity.CENTER })
        val body = LinearLayout(this).apply { orientation = if (tv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; gravity = if (tv) Gravity.TOP else Gravity.CENTER_HORIZONTAL }
        val av = avatar(st.name.ifEmpty { "?" }, st.avatar, d(if (tv) 200 else 120)).apply { isFocusable = true; isClickable = true }
        val avBox = FrameLayout(this)
        avBox.addView(av, FrameLayout.LayoutParams(d(if (tv) 200 else 120), d(if (tv) 200 else 120)))
        avBox.addView(ImageView(this).apply { setImageResource(dev.tvchile.app.R.drawable.ic_edit_pencil); setPadding(d(10), d(10), d(10), d(10)); background = shape(Color.BLACK, 999, WHITE, 2) },
            FrameLayout.LayoutParams(d(44), d(44), Gravity.START or Gravity.BOTTOM).apply { leftMargin = d(10); bottomMargin = d(10) })
        av.setOnFocusChangeListener { _, f -> av.foreground = if (f) shape(0, 6, WHITE, 4) else null }
        av.setOnClickListener { go { showAvatars(p, st) } }
        body.addView(avBox, LinearLayout.LayoutParams(-2, -2).apply { if (tv) rightMargin = d(48) else bottomMargin = d(24) })
        val form = column(Gravity.START)
        form.addView(text("Nombre", sp(18f, 14f), SECONDARY), LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = d(8) })
        val house = p?.house == true
        val name = EditText(this).apply {
            setText(if (house) "Casa" else st.name); isEnabled = !house
            textSize = sp(24f, 18f); setTextColor(WHITE); setHintTextColor(TERTIARY); hint = "Nombre"
            setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(20)); imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(d(18), 0, d(18), 0); background = shape(0xFF22262C.toInt(), if (tv) 0 else 10, if (tv) TERTIARY else 0, 2)
            setOnFocusChangeListener { _, f -> background = shape(0xFF22262C.toInt(), if (tv) 0 else 10, if (f) WHITE else if (tv) TERTIARY else 0, 3) }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { st.name = s?.toString() ?: "" }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        if (p == null) name.tag = FOCUS
        form.addView(name, LinearLayout.LayoutParams(-1, d(60)).apply { bottomMargin = d(16) })
        if (!house) {
            form.addView(row("Bloquear con PIN", if (st.pin) "Se pide al entrar a este perfil." else "Cualquiera de la familia puede entrar.", if (st.pin) "Sí ›" else "No ›") {
                if (st.pin) { st.pin = false; st.newPin = ""; screen() }
                else go { showNewPin(p, st) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(12) })
            if (st.pin && p?.pin == true) form.addView(row("Cambiar el PIN", null) { go { showNewPin(p, st) } }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(12) })
        }
        form.addView(row("Cambiar imagen", null) { go { showAvatars(p, st) } }, LinearLayout.LayoutParams(-1, -2))
        body.addView(form, LinearLayout.LayoutParams(if (tv) d(520) else -1, -2))
        // 15-12 (el usuario con foto): en el celular el formulario medía lo que la imagen (120 dp) y «Bloquear con PIN» salía
        // partido en sílabas: ahora ocupa todo el ancho
        col.addView(body, LinearLayout.LayoutParams(if (tv) -2 else -1, -2).apply { topMargin = d(if (tv) 36 else 28) })
        val btns = LinearLayout(this).apply { orientation = if (tv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val save = button("Guardar", primary = true) { saveProfile(p, st) }
        if (p != null) save.tag = null
        fun add(v: View) = btns.addView(v, LinearLayout.LayoutParams(if (tv) -2 else -1, -2).apply { if (tv) rightMargin = d(18) else bottomMargin = d(10) })
        add(save)
        add(button("Cancelar") { onBackPressedCompat() })
        if (p != null && !house) add(button("Borrar perfil") {
            NvDialog.build(this, "¿Borrar «${p.name}»?").message("Se borra su Continuar viendo, Mi lista y sus recomendaciones. No se puede deshacer.")
                .button("Cancelar").button("Borrar") { withPin(p, st) { cur -> run { Family.call(this, "profileDelete", JSONObject().put("id", p.id).put("cur", cur)); back.clear(); showWho(false) } } }.show()
        })
        col.addView(btns, LinearLayout.LayoutParams(if (tv) -2 else -1, -2).apply { topMargin = d(36) })
        set(screen, ScrollView(this).apply { isFillViewport = true; addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) })
    }

    private fun onBackPressedCompat() { @Suppress("DEPRECATION") onBackPressed() }

    private class Draft(var name: String, var avatar: Int?, var pin: Boolean, var newPin: String?, var cur: String?)

    // Un perfil con PIN se edita sabiendo su PIN actual (lo pide la API): se pide una vez
    private fun withPin(p: Family.Profile, st: Draft, then: (String?) -> Unit) {
        if (!p.pin || st.cur != null) { then(st.cur); return }
        go { showPin(p) { pin -> st.cur = pin; then(pin) } }
    }

    private fun saveProfile(p: Family.Profile?, st: Draft) {
        val name = st.name.trim()
        if (name.isEmpty() && p?.house != true) { toast("Escribe un nombre"); return }
        withPin(p ?: Family.Profile("", "", null, false, false, "", ""), st) { cur ->
            run {
                val body = JSONObject().put("name", name.ifEmpty { "Casa" }).put("avatar", st.avatar ?: JSONObject.NULL)
                if (p != null) body.put("id", p.id)
                if (cur != null) body.put("cur", cur)
                if (st.newPin != null) body.put("pin", st.newPin)
                try { Family.call(this, "profileSave", body) } catch (e: Family.FamError) { if (e.code == 403) st.cur = null; throw e }
                back.clear(); showWho(p != null)
            }
        }
    }

    // PIN nuevo: se escribe dos veces
    private fun showNewPin(p: Family.Profile?, st: Draft, first: String? = null) {
        val screen = { showNewPin(p, st, first) }
        val col = column()
        col.setPadding(d(24), d(if (tv) 60 else 80), d(24), d(24))
        col.addView(text(if (first == null) "Elige un PIN de 4 números" else "Escríbelo otra vez", sp(38f, 22f), bold = !tv).apply { gravity = Gravity.CENTER })
        col.addView(text("Se pedirá al entrar a este perfil.", sp(20f, 15f), TERTIARY), LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(14) })
        val entry = StringBuilder()
        val boxes = digitBoxes(4, if (tv) 84 else 56)
        col.addView(boxes.first, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(36) })
        val input: (Int) -> Boolean = { dgt ->
            if (dgt < 0) { if (entry.isNotEmpty()) entry.deleteCharAt(entry.length - 1) } else if (entry.length < 4) entry.append(dgt)
            boxes.second(entry)
            if (entry.length == 4) {
                val pin = entry.toString()
                when {
                    first == null -> { current = null; showNewPin(p, st, pin) }
                    first == pin -> {
                        // Para cambiar el PIN de uno que ya tiene, primero el actual
                        val apply = { st.pin = true; st.newPin = pin; back.removeLastOrNull(); showEdit(p, st) }
                        if (p?.pin == true && st.cur == null) withPin(p, st) { apply() } else apply()
                    }
                    else -> { toast("Los PIN no coinciden. Prueba otra vez."); current = null; showNewPin(p, st, null) }
                }
            }
            true
        }
        val pad = keypad(input)
        col.addView(pad, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(40) })
        if (tv) {
            pad.visibility = if (Family.keypad(this)) View.VISIBLE else View.GONE
            col.addView(link(if (Family.keypad(this)) "Ocultar números" else "Números en pantalla", primary = true) { Family.setKeypad(this, !Family.keypad(this)); screen() },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(36) })
        }
        set(screen, ScrollView(this).apply { isFillViewport = true; addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }, input)
    }

    // Imágenes para elegir (las sube el administrador, por grupos)
    private fun showAvatars(p: Family.Profile?, st: Draft) {
        val screen = { showAvatars(p, st) }
        val col = column(Gravity.START)
        col.setPadding(d(if (tv) 72 else 20), d(if (tv) 40 else 56), d(if (tv) 72 else 20), d(32))
        col.addView(text("Elige una imagen", sp(40f, 22f), bold = !tv))
        val loading = text("Cargando…", sp(20f, 15f), SECONDARY)
        col.addView(loading, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(24) })
        set(screen, ScrollView(this).apply { addView(col) })
        run {
            Api.ensureConfig(this)
            val o = JSONObject(Api.apiText(this, "/v1/fam/avatars"))
            col.removeView(loading)
            val size = d(if (tv) 120 else 84)
            val perLine = if (tv) 7 else 3
            fun group(name: String, items: List<Pair<Int?, String?>>) {
                col.addView(text(name, sp(22f, 16f), bold = true), LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(28); bottomMargin = d(12) })
                var line: LinearLayout? = null
                items.forEachIndexed { i, (id, _) ->
                    if (i % perLine == 0) { line = LinearLayout(this@FamilyActivity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }; col.addView(line, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = d(16) }) }
                    val a = avatar(st.name.ifEmpty { "?" }, id, size).apply { isFocusable = true; isClickable = true }
                    if (id == st.avatar) a.tag = FOCUS
                    a.setOnFocusChangeListener { v, f -> v.foreground = if (f) shape(0, 6, WHITE, 4) else null; v.animate().scaleX(if (f) 1.08f else 1f).scaleY(if (f) 1.08f else 1f).setDuration(120).start() }
                    a.setOnClickListener { st.avatar = id; back.removeLastOrNull(); showEdit(p, st) }
                    line!!.addView(a, LinearLayout.LayoutParams(size, size).apply { if (i % perLine > 0) leftMargin = d(16) })
                }
            }
            group("Sin imagen", listOf(null to null))
            val gs = o.optJSONArray("groups")
            for (i in 0 until (gs?.length() ?: 0)) {
                val g = gs!!.getJSONObject(i); val it = g.optJSONArray("items") ?: continue
                group(g.optString("name").ifEmpty { "Imágenes" }, (0 until it.length()).map { j -> it.getJSONObject(j).optInt("id") to null })
            }
            if ((gs?.length() ?: 0) == 0) col.addView(text("Todavía no hay imágenes. El administrador puede subirlas en su panel.", sp(18f, 14f), TERTIARY), LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(20) })
            noHighlight(col); root.post { firstFocus(col)?.requestFocus() }
        }
    }

    // ---------- Familia ----------
    private fun showHub() {
        val screen = { showHub() }
        val views = ArrayList<View>()
        val fam = Family.familyName(this)
        if (fam == null) {
            views += card("Este equipo no está en una familia",
                "La app funciona igual. Con una familia, tu «Continuar viendo», «Mi lista» y tus recomendaciones te siguen en la TV y en el celular.")
            views += button("Crear una familia", primary = true, upper = false) { go { showCreate() } }
            views += row("Unirme a una familia", "Este equipo muestra un código y alguien de tu familia lo aprueba.") { go { showJoin() } }
            views += row("Tengo un código de invitación", "El que te dio el administrador (6 números o la imagen del QR).") { go { showCode(CODE_INVITE) } }
        } else {
            views += card(fam, "Perfil: ${Family.active(this)?.name ?: "—"}. Cada perfil tiene su «Continuar viendo», su «Mi lista» y sus recomendaciones.")
            views += row("Cambiar de perfil") { go { showWho(false) } }
            views += row("Administrar perfiles", "Crear, cambiar el nombre, la imagen o el PIN.") { go { showWho(true) } }
            if (!tv) views += row("Escanear el QR de un equipo", "Para sumar un equipo a tu familia o ver con tu familia en otra TV.") { scan() }
            views += row("Escribir el código de un equipo", "Los 6 números que muestra el otro equipo.") { go { showCode(CODE_APPROVE) } }
            if (!tv) views += row("Usar una imagen de QR", "Una foto o captura del código.") { pickImage.launch("image/*") }
            if (tv) views += row("Recibir una visita", "Otra familia ve con sus perfiles en esta TV por unas horas.") { go { showVisitQr() } }
            val snap = Family.snapshot(this)
            val guests = snap?.optJSONArray("guests")
            for (i in 0 until (guests?.length() ?: 0)) {
                val g = guests!!.getJSONObject(i); val f = g.optJSONObject("family") ?: continue
                views += row("Terminar la visita de ${f.optString("name")}", "Hasta las ${hour(g.optLong("until"))}.", "Terminar") {
                    run { Family.call(this, "visitEnd", JSONObject().put("family", f.optString("id"))); screen() }
                }
            }
            val away = snap?.optJSONArray("visiting")
            for (i in 0 until (away?.length() ?: 0)) {
                val v = away!!.getJSONObject(i); val dv = v.optJSONObject("device") ?: continue
                views += row("De visita en ${dv.optString("name").ifEmpty { "otra TV" }}", "Hasta las ${hour(v.optLong("until"))}.", "Terminar") {
                    run { Family.call(this, "visitEnd", JSONObject().put("device", dv.optString("id"))); screen() }
                }
            }
            views += row("Salir de la familia", "Este equipo vuelve a funcionar sin perfiles.", "", danger = true) {
                NvDialog.build(this, "¿Salir de «$fam»?").message("Este equipo deja de ver los perfiles de la familia. Para volver, alguien de la familia lo tiene que aprobar otra vez.")
                    .button("Cancelar").button("Salir") { run { Family.leave(this); screen() } }.show()
            }
        }
        if (fam != null) views.getOrNull(1)?.tag = FOCUS
        set(screen, page(if (tv) "Familia" else "Familia y perfiles", *views.toTypedArray()))
    }

    private fun hour(ms: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale("es", "CL")).format(java.util.Date(ms))

    private fun card(title: String, body: String) = column(Gravity.START).apply {
        background = shape(CARD, 16); setPadding(d(24), d(20), d(24), d(20))
        addView(text(title, sp(22f, 18f), bold = true))
        addView(text(body, sp(18f, 15f), SECONDARY).apply { setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(8) })
    }

    private fun showCreate() {
        val screen = { showCreate() }
        val field = EditText(this).apply {
            hint = "Por ejemplo: Familia Soto"; textSize = sp(24f, 18f); setTextColor(WHITE); setHintTextColor(TERTIARY)
            setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(40)); setPadding(d(18), 0, d(18), 0)
            background = shape(0xFF22262C.toInt(), 10, WHITE, 2); tag = FOCUS; imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val go = button("Crear", primary = true) {
            val n = field.text.toString().trim()
            if (n.isEmpty()) { toast("Escribe un nombre para la familia"); return@button }
            run {
                Family.call(this, "create", JSONObject().put("name", n))
                Family.profiles(this).firstOrNull { it.house }?.let { Family.select(this, it.id) }
                back.clear(); showWho(false)
            }
        }.apply { tag = null }
        field.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { go.performClick(); true } else false }
        set(screen, page("Crear una familia",
            text("Ponle un nombre. Este equipo queda como el primero de la familia, con el perfil «Casa».", sp(20f, 15f), SECONDARY).apply { gravity = Gravity.CENTER },
            FrameLayout(this).apply { addView(field, FrameLayout.LayoutParams(-1, d(60))) }, go))
    }

    // Este equipo muestra QR + código y espera que alguien de la familia lo apruebe
    private fun showJoin() = showQr(visit = false)
    private fun showVisitQr() = showQr(visit = true)

    @SuppressLint("SetTextI18n")
    private fun showQr(visit: Boolean, tries: Int = 0) {
        val screen = { showQr(visit, tries) }
        val box = LinearLayout(this).apply { orientation = if (tv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        box.setPadding(d(if (tv) 90 else 20), d(if (tv) 40 else 56), d(if (tv) 90 else 20), d(24))
        val qrBox = column().apply { background = shape(WHITE, 20); setPadding(d(20), d(20), d(20), d(20)) }
        val qrImg = ImageView(this)
        val qrSize = d(if (tv) 320 else 240)
        qrBox.addView(qrImg, LinearLayout.LayoutParams(qrSize, qrSize))
        val codeText = text("··· ···", sp(34f, 28f), Color.BLACK, bold = true).apply { letterSpacing = 0.12f; gravity = Gravity.CENTER }
        qrBox.addView(codeText, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(8) })
        box.addView(qrBox, LinearLayout.LayoutParams(-2, -2).apply { if (tv) rightMargin = d(64) else bottomMargin = d(24) })
        val info = column(Gravity.START)
        info.addView(text(if (visit) "Recibir una visita" else "Unirme a una familia", sp(40f, 22f), bold = true))
        val steps = if (visit) "1. Tu visita abre la app en su celular (de su familia).\n2. Toca Configuración › Familia › Escanear el QR de un equipo.\n3. Apunta a este código, o escribe los 6 números, y elige cuánto tiempo."
            else "1. Abre la app en un celular que ya esté en tu familia.\n2. Toca Configuración › Familia › Escanear el QR de un equipo.\n3. Apunta a este código (o escribe los 6 números) y toca Aprobar."
        info.addView(text(steps, sp(22f, 16f), 0xFFE6E6EA.toInt()).apply { setLineSpacing(0f, 1.35f) }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(20) })
        val status = text("Esperando la aprobación…", sp(18f, 14f), TERTIARY)
        info.addView(status, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(18) })
        if (!visit) {
            info.addView(View(this).apply { setBackgroundColor(0xFF262626.toInt()) }, LinearLayout.LayoutParams(-1, d(1)).apply { topMargin = d(22); bottomMargin = d(18) })
            info.addView(text("¿Te mandaron un código de invitación?", sp(20f, 15f), SECONDARY))
            info.addView(button("Escribir el código de 6 números", primary = true, upper = false) { go { showCode(CODE_INVITE) } }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(14) })
        } else {
            info.addView(button("Listo", primary = true) { onBackPressedCompat() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(22) })
        }
        box.addView(info, LinearLayout.LayoutParams(if (tv) 0 else -1, -2, if (tv) 1f else 0f))
        set(screen, ScrollView(this).apply { isFillViewport = true; addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) })
        waitJob = lifecycleScope.launch {
            try {
                val o = Family.call(this@FamilyActivity, "pairStart", JSONObject().apply { if (visit) put("kind", "visit") })
                val code = o.optString("code"); val nonce = o.optString("nonce")
                codeText.text = "${code.take(3)} ${code.drop(3)}"
                qrImg.setImageBitmap(qrBitmap(o.optString("qr"), qrSize))
                while (true) {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val w = Family.call(this@FamilyActivity, "pairWait", JSONObject().put("nonce", nonce))
                    // La API espera ~20 s por pedido; si respondió antes, se espera aquí (nunca pedidos seguidos: REGLA 1)
                    if (w.optString("state") == "waiting") delay((5_000 - (android.os.SystemClock.elapsedRealtime() - t0)).coerceAtLeast(0))
                    when (w.optString("state")) {
                        "done" -> {
                            if (visit) toast("Listo: la visita ya puede elegir su perfil")
                            else Family.profiles(this@FamilyActivity).firstOrNull { it.house && !it.guest }?.let { Family.select(this@FamilyActivity, it.id) }
                            back.clear(); showWho(false); return@launch
                        }
                        "expired" -> { if (tries < 3) { current = null; showQr(visit, tries + 1) } else status.text = "El código venció. Vuelve a entrar para generar otro."; return@launch }
                    }
                }
            } catch (e: Family.FamError) { status.text = e.message } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                status.text = "Sin conexión. Reintentando…"; delay(5_000); if (current === screen) { current = null; showQr(visit, tries) }
            }
        }
    }

    // Escribir 6 números: código de invitación (este equipo entra) o el de otro equipo (lo apruebo)
    private fun showCode(purpose: Int) {
        val screen = { showCode(purpose) }
        val col = column()
        col.setPadding(d(24), d(if (tv) 50 else 70), d(24), d(24))
        col.addView(text(if (purpose == CODE_INVITE) "Código de invitación" else "Código del otro equipo", sp(40f, 22f), bold = !tv).apply { gravity = Gravity.CENTER })
        col.addView(text(if (purpose == CODE_INVITE) "Escribe los 6 números que te dio el administrador." else "Escribe los 6 números que aparecen en la pantalla del otro equipo.",
            sp(20f, 15f), TERTIARY).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(14) })
        val entry = StringBuilder()
        val boxes = digitBoxes(6, if (tv) 70 else 46, secret = false)
        col.addView(boxes.first, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(36) })
        val input: (Int) -> Boolean = { dgt ->
            if (dgt < 0) { if (entry.isNotEmpty()) entry.deleteCharAt(entry.length - 1) } else if (entry.length < 6) entry.append(dgt)
            boxes.second(entry)
            if (entry.length == 6) {
                val code = entry.toString()
                entry.clear()
                if (purpose == CODE_INVITE) joinWith(code) else approveWith(code)
                boxes.second(entry)
            }
            true
        }
        val pad = keypad(input)
        col.addView(pad, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(40) })
        if (tv) {
            pad.visibility = if (Family.keypad(this)) View.VISIBLE else View.GONE
            col.addView(link(if (Family.keypad(this)) "Ocultar números" else "Números en pantalla", primary = true) { Family.setKeypad(this, !Family.keypad(this)); screen() },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(36) })
        }
        set(screen, ScrollView(this).apply { isFillViewport = true; addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }, input)
    }

    private fun joinWith(codeOrQr: String) = run {
        val body = JSONObject().put(if (codeOrQr.length == 6 && codeOrQr.all { it.isDigit() }) "code" else "qr", codeOrQr)
        Family.call(this, "join", body)
        Family.profiles(this).firstOrNull { it.house && !it.guest }?.let { Family.select(this, it.id) }
        toast("Listo: este equipo ya está en «${Family.familyName(this) ?: "tu familia"}»")
        back.clear(); showWho(false)
    }

    // Aprobar otro equipo (entra a mi familia) o una visita de mi familia en esa TV
    private fun approveWith(codeOrQr: String) {
        if (!Family.inFamily(this)) {
            if (current == null) showHub()
            NvDialog.build(this, "Este equipo no está en una familia").message("Para aprobar otro equipo, primero crea una familia o únete a una.").button("Entendido").show()
            return
        }
        val key = if (codeOrQr.length == 6 && codeOrQr.all { it.isDigit() }) "code" else "qr"
        run {
            val peek = Family.call(this, "peek", JSONObject().put(key, codeOrQr))
            val dev = peek.optJSONObject("device")
            val devName = listOfNotNull(dev?.optString("name")?.ifEmpty { null }, dev?.optString("city")?.ifEmpty { null }).joinToString(" · ").ifEmpty { "el equipo" }
            val fam = Family.familyName(this) ?: "tu familia"
            if (current == null) showHub()
            if (peek.optString("kind") == "visit") {
                val opts = listOf("4 horas", "1 día", "3 días"); val hrs = listOf(4, 24, 72)
                NvDialog.build(this, "¿Ver con tu familia en $devName?").message("Los perfiles de «$fam» aparecen en esa TV (de «${peek.optString("family")}») por el tiempo que elijas.")
                    .options(opts, 1) { i -> doApprove(key, codeOrQr, hrs[i], "Listo: tu familia ya está de visita en $devName") }.button("Cancelar").show()
            } else {
                NvDialog.build(this, "¿Agregar $devName a «$fam»?").message("Ese equipo verá los perfiles de tu familia.")
                    .button("Cancelar").button("Aprobar") { doApprove(key, codeOrQr, null, "Listo: $devName ya está en tu familia") }.show()
            }
        }
    }

    private fun doApprove(key: String, v: String, hours: Int?, ok: String) = run {
        Family.call(this, "approve", JSONObject().put(key, v).apply { if (hours != null) put("hours", hours) })
        toast(ok)
        if (current == null || back.isEmpty()) { back.clear(); showHub() }
    }

    // ---------- QR ----------
    private fun qrBitmap(content: String, size: Int): Bitmap {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(content, com.google.zxing.BarcodeFormat.QR_CODE, size, size, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
    }

    // Celular: escanear con la cámara (lector de los servicios de Google: la app no pide permiso de cámara)
    private fun scan() {
        runCatching {
            val opts = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, opts).startScan()
                .addOnSuccessListener { b -> b.rawValue?.let { handleScanned(it) } }
                .addOnFailureListener { toast("No se pudo abrir la cámara. Prueba con «Escribir el código» o «Usar una imagen de QR».") }
        }.onFailure { toast("Este equipo no puede escanear. Prueba con «Escribir el código».") }
    }

    private val pickImage = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val text = runCatching { decodeQr(uri) }.getOrNull()
        if (text == null) toast("No se encontró un código QR en esa imagen.") else handleScanned(text)
    }

    private fun decodeQr(uri: Uri): String? {
        val bmp = contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }) } ?: return null
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val src = com.google.zxing.RGBLuminanceSource(bmp.width, bmp.height, px)
        return runCatching { com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(src)), mapOf(com.google.zxing.DecodeHintType.TRY_HARDER to true)).text }.getOrNull()
    }

    private fun handleScanned(s: String) {
        when {
            Regex("#i=").containsMatchIn(s) -> if (Family.inFamily(this)) toast("Ese es un código de invitación: sirve para un equipo que todavía no está en una familia.") else joinWith(s)
            Regex("#[pv]=").containsMatchIn(s) || Regex("^[A-Za-z0-9_-]{20}$").matches(s) -> approveWith(s)
            else -> toast("Ese QR no es de la app.")
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_QR = "qr"
        const val EXTRA_GATE = "gate"
        const val MODE_WHO = "who"
        const val MODE_PIN = "pin"
        const val MODE_FAMILY = "family"
        const val MODE_JOIN = "join"
        const val MODE_MANAGE = "manage"
        private const val CODE_INVITE = 1
        private const val CODE_APPROVE = 2
        private const val FOCUS = "focus"
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val SECONDARY = 0xFFC2C6D0.toInt()
        private const val TERTIARY = 0xFFA8A8AE.toInt()
        private const val CARD = 0xFF15181C.toInt()

        @Volatile var gateOpen = false

        /** Abre la pantalla de familias (la de TV o la del celular, según la pantalla desde la que se abre). */
        fun open(from: android.app.Activity, mode: String, gate: Boolean = false) {
            val tvUi = from.javaClass.name.contains(".tv.")
            from.startActivity(Intent(from, if (tvUi) FamilyTvActivity::class.java else FamilyActivity::class.java).putExtra(EXTRA_MODE, mode).putExtra(EXTRA_GATE, gate))
        }

        /** Al volver a cualquier pantalla de la app: si el perfil activo tiene PIN y no se escribió desde que se abrió la app, se pide. */
        fun gateIfNeeded(a: android.app.Activity) {
            if (gateOpen || a is FamilyActivity || a is dev.tvchile.app.PlayerActivity || !Family.needsPin(a)) return
            if (!a.javaClass.name.startsWith("dev.tvchile.app.")) return
            gateOpen = true
            open(a, MODE_PIN, gate = true)
        }
    }
}

/** La misma pantalla con las medidas de la TV (control remoto). */
class FamilyTvActivity : FamilyActivity() {
    override val tv = true
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(dev.tvchile.app.tv.tvScaledContext(newBase)) }
}
