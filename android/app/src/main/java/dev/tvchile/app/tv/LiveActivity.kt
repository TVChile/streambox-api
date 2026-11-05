package dev.tvchile.app.tv

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp
import kotlinx.coroutines.launch

// "En vivo" (EPG) en la TV, diseño elegido por el usuario (05-11): imagen del canal a la izquierda + "ESTÁS VIENDO",
// nombre y descripción; categorías en píldoras; filas de tarjetas negras AHORA / A CONTINUACIÓN. Al elegir un canal se reproduce su m3u8 directo (PlayLauncher.playLive).
class LiveActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(tvScaledContext(newBase)) }

    private lateinit var list: RecyclerView
    private lateinit var loading: ProgressBar
    private lateinit var heroArt: ImageView
    private lateinit var heroLogo: ImageView
    private lateinit var heroIni: TextView
    private lateinit var heroName: TextView
    private lateinit var heroDesc: TextView
    private var all: List<Api.Channel> = emptyList()
    private var filter = "Todos"
    // El canal elegido: siempre queda marcado (borde blanco fino), aunque el foco esté en las categorías o en el menú
    private var selected = 0

    // Atrás vuelve a Inicio sin animación (igual que el menú)
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_live)
        heroArt = findViewById(R.id.heroArt); heroLogo = findViewById(R.id.heroLogo); heroIni = findViewById(R.id.heroIni)
        heroName = findViewById(R.id.heroName); heroDesc = findViewById(R.id.heroDesc)
        list = findViewById(R.id.list); loading = findViewById(R.id.loading)
        list.layoutManager = CenterLayoutManager(this)
        TvSidebar.attach(this, TvSidebar.Section.LIVE)
        // Al volver a la lista desde las categorías o el menú, el foco cae en el canal elegido (no en otro cualquiera)
        list.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new == null || !isInside(new, list) || (old != null && isInside(old, list))) return@addOnGlobalFocusChangeListener
            val target = list.findViewHolderForAdapterPosition(selected)?.itemView
            if (target != null && target !== new) target.post { target.requestFocus() }
        }
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            Api.ensureConfig(this@LiveActivity)
            all = try { Api.live() } catch (e: Exception) { emptyList() }
            loading.visibility = View.GONE
            if (all.isEmpty()) {
                findViewById<TextView>(R.id.empty).apply { text = "Todavía no hay canales. Agrégalos en la web, en /tv."; visibility = View.VISIBLE }
                return@launch
            }
            buildChips(); show()
        }
    }

    private fun buildChips() {
        val box = findViewById<LinearLayout>(R.id.chips); box.removeAllViews()
        val cats = listOf("Todos") + all.map { it.category }.distinct()
        for (c in cats) {
            val chip = TextView(this).apply {
                text = c; textSize = 17f; gravity = Gravity.CENTER
                setPadding(dp(20), dp(6), dp(20), dp(6))
                isClickable = true; isFocusable = true
                setOnClickListener { filter = c; buildChips(); show() }
            }
            styleChip(chip, c == filter)
            chip.setOnFocusChangeListener { _, has -> styleChip(chip, c == filter, has) }
            box.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
    }

    // Píldoras: la elegida en blanco, las demás gris muy oscuro; la enfocada lleva borde azul (se ve de lejos)
    private fun styleChip(chip: TextView, on: Boolean, focused: Boolean = false) {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat(); setColor(if (on) 0xFFFFFFFF.toInt() else 0xFF1A1A1A.toInt())
            if (focused) setStroke(dp(3), 0xFF4FA8F7.toInt())
        }
        chip.background = bg; chip.setTextColor(if (on) 0xFF000000.toInt() else 0xFFEDEDED.toInt())
    }

    // Último canal que se abrió: se recuerda en el equipo (sin API) para que al volver o al entrar quede marcado
    private val prefs by lazy { getSharedPreferences("live", MODE_PRIVATE) }

    private fun show() {
        val shown = all.filter { filter == "Todos" || it.category == filter }
        val last = prefs.getInt("lastId", -1)
        selected = shown.indexOfFirst { it.id == last }.coerceAtLeast(0)
        list.adapter = LiveAdapter(shown, onFocus = { ch, idx -> paintHero(ch, idx) }, onClick = { ch ->
            prefs.edit().putInt("lastId", ch.id).apply()
            PlayLauncher.playLive(this, ch)
        })
        if (shown.isNotEmpty()) { paintHero(shown[selected], selected); focusSelected(0) }
    }

    // Deja el canal elegido al centro de la lista (en los extremos queda arriba o abajo: la lista no deja huecos) y lo
    // enfoca. Si la lista todavía no lo dibujó, reintenta en el siguiente cuadro (unas pocas veces).
    private fun focusSelected(tries: Int) {
        list.post {
            if (tries == 0) {
                val h = list.height - list.paddingTop - list.paddingBottom
                (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(selected, ((h - dp(90)) / 2).coerceAtLeast(0))
            }
            val v = list.findViewHolderForAdapterPosition(selected)?.itemView
            if (v != null) v.requestFocus()
            else if (tries < 10) focusSelected(tries + 1)
        }
    }

    // Al volver del reproductor, el canal que se abrió queda enfocado y al centro
    override fun onResume() {
        super.onResume()
        if (list.adapter != null) focusSelected(0)
    }

    private fun isInside(v: View, parent: View): Boolean {
        var p: Any? = v
        while (p is View) { if (p === parent) return true; p = p.parent }
        return false
    }

    // Bloques de 1 hora por defecto (sin EPG real todavía): "Ahora" = la hora en curso, "A continuación" = la que viene
    private val nowHour by lazy { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    private val nowMin by lazy { java.util.Calendar.getInstance().get(java.util.Calendar.MINUTE) }
    private fun hhmm(h: Int) = String.format("%02d:00", (h % 24 + 24) % 24)
    private val slotNow get() = "${hhmm(nowHour)} – ${hhmm(nowHour + 1)}"
    private val slotNext get() = "${hhmm(nowHour + 1)} – ${hhmm(nowHour + 2)}"

    private fun paintHero(ch: Api.Channel, idx: Int) {
        heroArt.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(colorFor(ch), 0xFF0B0D10.toInt()))
        if (ch.logo != null) { heroLogo.visibility = View.VISIBLE; heroIni.visibility = View.GONE; Glide.with(this).load(ch.logo).into(heroLogo) }
        else { heroLogo.visibility = View.GONE; heroIni.visibility = View.VISIBLE; heroIni.text = initials(ch.name) }
        heroName.text = ch.name
        heroDesc.text = "Canal en directo · ${ch.category} · $slotNow"
    }

    // ---------- Lista (dos tarjetas: AHORA / A CONTINUACIÓN, bloques de 1 hora) ----------
    inner class LiveAdapter(private val chans: List<Api.Channel>, private val onFocus: (Api.Channel, Int) -> Unit, private val onClick: (Api.Channel) -> Unit) : RecyclerView.Adapter<LiveAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val chanCell: View = v.findViewById(R.id.chanCell)
            val nowCell: View = v.findViewById(R.id.nowCell); val nextCell: View = v.findViewById(R.id.nextCell)
            val prog: TextView = v.findViewById(R.id.prog)
            val num: TextView = v.findViewById(R.id.num); val logo: ImageView = v.findViewById(R.id.logo); val ini: TextView = v.findViewById(R.id.ini)
            val logoBox: View = v.findViewById(R.id.logoBox); val eq: View = v.findViewById(R.id.eq)
            val name: TextView = v.findViewById(R.id.name); val time: TextView = v.findViewById(R.id.time)
            val track: View = v.findViewById(R.id.track); val bar: View = v.findViewById(R.id.bar)
            val nameNext: TextView = v.findViewById(R.id.nameNext); val timeNext: TextView = v.findViewById(R.id.timeNext)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_row2, parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = chans[position]
            holder.num.text = (position + 1).toString()
            holder.name.text = ch.name; holder.prog.text = "En directo"; holder.time.text = slotNow // sin guía todavía
            holder.nameNext.text = "Programación"; holder.timeNext.text = slotNext // sin guía todavía: no repetir el nombre
            // Barrita de avance de la hora en curso
            holder.track.post { holder.bar.layoutParams = holder.bar.layoutParams.apply { width = (holder.track.width * (nowMin / 60f)).toInt() } }
            if (ch.logo != null) {
                holder.ini.text = ""; holder.logoBox.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                Glide.with(holder.itemView).load(ch.logo).centerCrop().into(holder.logo)
            } else {
                holder.logo.setImageDrawable(null); holder.ini.text = initials(ch.name)
                holder.logoBox.backgroundTintList = android.content.res.ColorStateList.valueOf(colorFor(ch))
            }
            paint(holder, position == selected)
            holder.itemView.setOnFocusChangeListener { _, has ->
                val pos = holder.bindingAdapterPosition
                if (has && pos != RecyclerView.NO_POSITION && pos != selected) {
                    val old = selected; selected = pos
                    (list.findViewHolderForAdapterPosition(old) as? VH)?.let { paint(it, false) }
                }
                paint(holder, holder.bindingAdapterPosition == selected)
                if (has) onFocus(ch, position)
            }
            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION && pos != selected) {
                    val old = selected; selected = pos
                    (list.findViewHolderForAdapterPosition(old) as? VH)?.let { paint(it, false) }
                    paint(holder, true); onFocus(ch, pos)
                }
                onClick(ch)
            }
        }
        // Tres tarjetas negras: CANAL | AHORA | A CONTINUACIÓN (el canal no se mezcla con la programación). El canal elegido (tenga o no el foco: en el celular en modo TV no hay foco) marca TODA la fila:
        // las tres tarjetas se aclaran (#262626) y solo el programa actual (AHORA) lleva borde blanco, más el número en
        // blanco y las barritas de "sonando" (pedido del usuario, 05-11).
        private fun paint(holder: VH, on: Boolean) {
            val r = dp(14).toFloat() // bloques bien redondeados (pedido del usuario)
            val bg = if (on) 0xFF262626.toInt() else 0xFF141414.toInt()
            // Bloque del canal: esquinas rectas a la izquierda (junto al número) y redondeadas a la derecha (pedido del usuario)
            holder.chanCell.background = GradientDrawable().apply { cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f); setColor(bg) }
            // AHORA del canal elegido: más claro que el resto de la fila, borde blanco y texto en negrita (opción 2 elegida)
            holder.nowCell.background = GradientDrawable().apply { cornerRadius = r; setColor(if (on) 0xFF383838.toInt() else bg); if (on) setStroke(dp(3), 0xFFFFFFFF.toInt()) }
            holder.nextCell.background = GradientDrawable().apply { cornerRadius = r; setColor(bg) }
            holder.eq.visibility = if (on) View.VISIBLE else View.GONE
            // La línea de la barrita se aclara en la fila elegida para que se siga viendo sobre el fondo más claro
            holder.track.setBackgroundColor(if (on) 0xFF5A5A5A.toInt() else 0xFF3A3A3A.toInt())
            holder.num.setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFFB5B5B5.toInt())
            holder.prog.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            // La fila del canal elegido es más alta y con letra y logo más grandes (pedido del usuario)
            holder.itemView.layoutParams = holder.itemView.layoutParams.apply { height = dp(if (on) 90 else 70) }
            holder.name.textSize = if (on) 19f else 17f
            holder.prog.textSize = if (on) 20f else 18f
            holder.time.textSize = if (on) 17f else 16f
            holder.nextNameSize(on)
            holder.logoBox.layoutParams = holder.logoBox.layoutParams.apply { width = dp(if (on) 56 else 46); height = width }
        }
        private fun VH.nextNameSize(on: Boolean) { nameNext.textSize = if (on) 20f else 18f; timeNext.textSize = if (on) 17f else 16f }
        override fun getItemCount() = chans.size
    }

    private fun initials(name: String) = name.split(Regex("\\s+")).mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString("").uppercase()
    private fun colorFor(ch: Api.Channel): Int {
        val colors = intArrayOf(0xFF2563EB.toInt(), 0xFF16A34A.toInt(), 0xFFE11D48.toInt(), 0xFFDB2777.toInt(), 0xFFF97316.toInt(), 0xFF7C3AED.toInt(), 0xFF0EA5E9.toInt())
        return colors[(ch.id.coerceAtLeast(0)) % colors.size]
    }
}

// Lista que deja el canal enfocado siempre al centro; en los primeros y últimos canales no puede pasar del borde,
// así que ahí queda arriba o abajo (pedido del usuario).
class CenterLayoutManager(ctx: android.content.Context) : LinearLayoutManager(ctx) {
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        val parentCenter = (parent.paddingTop + parent.height - parent.paddingBottom) / 2
        val childCenter = getDecoratedTop(child) + getDecoratedMeasuredHeight(child) / 2
        val dy = childCenter - parentCenter
        if (dy == 0) return false
        if (immediate) parent.scrollBy(0, dy) else parent.smoothScrollBy(0, dy)
        return true
    }
}
