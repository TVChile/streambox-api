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

// "En vivo" (EPG) en la TV: hero con la imagen del canal + "ESTÁS VIENDO" + nombre, chips de categoría y la lista
// de canales ("AHORA"). Al elegir un canal se reproduce su m3u8 directo (PlayLauncher.playLive).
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
    // El canal elegido: siempre queda marcado (naranja), aunque el foco esté en las categorías o en el menú
    private var selected = 0

    // Atrás vuelve a Inicio sin animación (igual que el menú)
    override fun finish() { super.finish(); TvSidebar.noAnim(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_live)
        heroArt = findViewById(R.id.heroArt); heroLogo = findViewById(R.id.heroLogo); heroIni = findViewById(R.id.heroIni)
        heroName = findViewById(R.id.heroName); heroDesc = findViewById(R.id.heroDesc)
        list = findViewById(R.id.list); loading = findViewById(R.id.loading)
        list.layoutManager = LinearLayoutManager(this)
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
                text = c; textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(24), dp(11), dp(24), dp(11))
                isClickable = true; isFocusable = true
                setOnClickListener { filter = c; buildChips(); show() }
            }
            styleChip(chip, c == filter)
            chip.setOnFocusChangeListener { _, has -> styleChip(chip, c == filter, has) }
            box.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
        }
    }

    // Categoría enfocada: borde azul grueso (se ve de lejos)
    private fun styleChip(chip: TextView, on: Boolean, focused: Boolean = false) {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat(); setColor(if (on) 0xFFFFFFFF.toInt() else 0xFF15181D.toInt())
            if (focused) setStroke(dp(4), 0xFF4FA8F7.toInt())
        }
        chip.background = bg; chip.setTextColor(if (on) 0xFF000000.toInt() else 0xFFC7CBD3.toInt())
    }

    private fun show() {
        val shown = all.filter { filter == "Todos" || it.category == filter }
        selected = 0
        list.adapter = LiveAdapter(shown, onFocus = { ch, idx -> paintHero(ch, idx) }, onClick = { ch -> PlayLauncher.playLive(this, ch) })
        if (shown.isNotEmpty()) { paintHero(shown[0], 0); focusSelected(0) }
    }

    // Enfoca el canal elegido; si la lista todavía no lo dibujó, reintenta en el siguiente cuadro (unas pocas veces)
    private fun focusSelected(tries: Int) {
        list.post {
            val v = list.findViewHolderForAdapterPosition(selected)?.itemView
            if (v != null) v.requestFocus()
            else if (tries < 10) { list.scrollToPosition(selected); focusSelected(tries + 1) }
        }
    }

    // Al volver del reproductor, el foco vuelve al canal que se estaba viendo
    override fun onResume() {
        super.onResume()
        if (list.adapter != null && currentFocus?.let { isInside(it, list) } != true) focusSelected(0)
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
        heroDesc.text = "${ch.category} · $slotNow"
    }

    // ---------- Lista (dos columnas: Ahora / A continuación, bloques de 1 hora) ----------
    inner class LiveAdapter(private val chans: List<Api.Channel>, private val onFocus: (Api.Channel, Int) -> Unit, private val onClick: (Api.Channel) -> Unit) : RecyclerView.Adapter<LiveAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val chanCell: View = v.findViewById(R.id.chanCell)
            val nowCell: View = v.findViewById(R.id.nowCell); val nextCell: View = v.findViewById(R.id.nextCell)
            val num: TextView = v.findViewById(R.id.num); val logo: ImageView = v.findViewById(R.id.logo); val ini: TextView = v.findViewById(R.id.ini)
            val name: TextView = v.findViewById(R.id.name); val time: TextView = v.findViewById(R.id.time); val bar: View = v.findViewById(R.id.bar)
            val nameNext: TextView = v.findViewById(R.id.nameNext); val timeNext: TextView = v.findViewById(R.id.timeNext)
            val logoBox: View = logo.parent as View
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_row2, parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = chans[position]
            holder.num.text = (position + 1).toString()
            holder.name.text = ch.name; holder.time.text = slotNow
            holder.nameNext.text = ch.name; holder.timeNext.text = slotNext
            // Avance de la hora en curso: relleno más claro a la izquierda de "Ahora" (como en las guías de TV)
            holder.nowCell.post {
                holder.bar.layoutParams = holder.bar.layoutParams.apply { width = (holder.nowCell.width * (nowMin / 60f)).toInt() }
            }
            holder.logoBox.backgroundTintList = android.content.res.ColorStateList.valueOf(colorFor(ch))
            if (ch.logo != null) { holder.ini.text = ""; Glide.with(holder.itemView).load(ch.logo).centerCrop().into(holder.logo) }
            else { holder.logo.setImageDrawable(null); holder.ini.text = initials(ch.name) }
            paint(holder, holder.itemView.hasFocus() || holder.itemView.isFocused, position == selected)
            holder.itemView.setOnFocusChangeListener { _, has ->
                val pos = holder.bindingAdapterPosition
                if (has && pos != RecyclerView.NO_POSITION && pos != selected) {
                    val old = selected; selected = pos
                    (list.findViewHolderForAdapterPosition(old) as? VH)?.let { paint(it, false, false) }
                }
                paint(holder, has, holder.bindingAdapterPosition == selected)
                if (has) onFocus(ch, position)
            }
            holder.itemView.setOnClickListener { onClick(ch) }
        }
        // Estilo guía de TV (pedido del usuario): celdas gris oscuro; la fila ENFOCADA se aclara (canal en gris medio,
        // "Ahora" casi blanco con letra negra y el avance de la hora en blanco). Si el foco está en las categorías o el
        // menú, el canal elegido queda marcado en un gris algo más claro, sin colores que "salgan de la nada".
        private fun paint(holder: VH, focused: Boolean, selected: Boolean) {
            val r = dp(6).toFloat()
            fun box(c: Int) = GradientDrawable().apply { cornerRadius = r; setColor(c) }
            fun fill(c: Int) = GradientDrawable().apply { cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r); setColor(c) }
            when {
                focused -> {
                    holder.chanCell.background = box(0xFF9A9DA4.toInt()); holder.num.setTextColor(0xFF000000.toInt())
                    holder.nowCell.background = box(0xFFD4D5D8.toInt()); holder.bar.background = fill(0xFFFFFFFF.toInt())
                    holder.name.setTextColor(0xFF000000.toInt()); holder.time.setTextColor(0xFF2A2C31.toInt())
                    holder.nextCell.background = box(0xFF33363C.toInt())
                }
                selected -> {
                    holder.chanCell.background = box(0xFF45484F.toInt()); holder.num.setTextColor(0xFFFFFFFF.toInt())
                    holder.nowCell.background = box(0xFF3A3D44.toInt()); holder.bar.background = fill(0xFF4A4E56.toInt())
                    holder.name.setTextColor(0xFFFFFFFF.toInt()); holder.time.setTextColor(0xFFD0D3DA.toInt())
                    holder.nextCell.background = box(0xFF2A2C31.toInt())
                }
                else -> {
                    holder.chanCell.background = box(0xFF2A2C31.toInt()); holder.num.setTextColor(0xFFC8CCD6.toInt())
                    holder.nowCell.background = box(0xFF24262B.toInt()); holder.bar.background = fill(0xFF2E3036.toInt())
                    holder.name.setTextColor(0xFFFFFFFF.toInt()); holder.time.setTextColor(0xFFC2C6D0.toInt())
                    holder.nextCell.background = box(0xFF24262B.toInt())
                }
            }
        }
        override fun getItemCount() = chans.size
    }

    private fun initials(name: String) = name.split(Regex("\\s+")).mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString("").uppercase()
    private fun colorFor(ch: Api.Channel): Int {
        val colors = intArrayOf(0xFF2563EB.toInt(), 0xFF16A34A.toInt(), 0xFFE11D48.toInt(), 0xFFDB2777.toInt(), 0xFFF97316.toInt(), 0xFF7C3AED.toInt(), 0xFF0EA5E9.toInt())
        return colors[(ch.id.coerceAtLeast(0)) % colors.size]
    }
}
