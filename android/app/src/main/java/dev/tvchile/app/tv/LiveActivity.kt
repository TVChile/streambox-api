package dev.tvchile.app.tv

import android.content.Intent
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_live)
        heroArt = findViewById(R.id.heroArt); heroLogo = findViewById(R.id.heroLogo); heroIni = findViewById(R.id.heroIni)
        heroName = findViewById(R.id.heroName); heroDesc = findViewById(R.id.heroDesc)
        list = findViewById(R.id.list); loading = findViewById(R.id.loading)
        list.layoutManager = LinearLayoutManager(this)
        findViewById<View>(R.id.navHome).setOnClickListener { finish() }
        findViewById<View>(R.id.navSearch).setOnClickListener { startActivity(Intent(this, SearchActivity::class.java)) }
        findViewById<View>(R.id.navSettings).setOnClickListener { dev.tvchile.app.Device.showPicker(this) }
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
                text = c; textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(dp(24), dp(11), dp(24), dp(11))
                isClickable = true; isFocusable = true
                setOnClickListener { filter = c; buildChips(); show() }
            }
            styleChip(chip, c == filter)
            box.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
        }
    }

    private fun styleChip(chip: TextView, on: Boolean) {
        val bg = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(if (on) 0xFFFFFFFF.toInt() else 0xFF15181D.toInt()) }
        chip.background = bg; chip.setTextColor(if (on) 0xFF000000.toInt() else 0xFFC7CBD3.toInt())
    }

    private fun show() {
        val shown = all.filter { filter == "Todos" || it.category == filter }
        list.adapter = LiveAdapter(shown, onFocus = { ch, idx -> paintHero(ch, idx) }, onClick = { ch -> PlayLauncher.playLive(this, ch) })
        if (shown.isNotEmpty()) paintHero(shown[0], 0)
        list.post { list.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
    }

    private fun paintHero(ch: Api.Channel, idx: Int) {
        heroArt.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(colorFor(ch), 0xFF0B0D10.toInt()))
        if (ch.logo != null) { heroLogo.visibility = View.VISIBLE; heroIni.visibility = View.GONE; Glide.with(this).load(ch.logo).into(heroLogo) }
        else { heroLogo.visibility = View.GONE; heroIni.visibility = View.VISIBLE; heroIni.text = initials(ch.name) }
        heroName.text = ch.name
        heroDesc.text = "${ch.category} · señal en directo las 24 horas."
    }

    // ---------- Lista ----------
    inner class LiveAdapter(private val chans: List<Api.Channel>, private val onFocus: (Api.Channel, Int) -> Unit, private val onClick: (Api.Channel) -> Unit) : RecyclerView.Adapter<LiveAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val num: TextView = v.findViewById(R.id.num); val logo: ImageView = v.findViewById(R.id.logo); val ini: TextView = v.findViewById(R.id.ini)
            val name: TextView = v.findViewById(R.id.name); val status: TextView = v.findViewById(R.id.status); val eq: View = v.findViewById(R.id.eq)
            val logoBox: View = logo.parent as View
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_row, parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = chans[position]
            holder.num.text = (position + 1).toString()
            holder.name.text = ch.name
            holder.status.text = "● En directo"
            holder.logoBox.backgroundTintList = android.content.res.ColorStateList.valueOf(colorFor(ch))
            if (ch.logo != null) { holder.ini.text = ""; Glide.with(holder.itemView).load(ch.logo).centerCrop().into(holder.logo) }
            else { holder.logo.setImageDrawable(null); holder.ini.text = initials(ch.name) }
            holder.itemView.setOnFocusChangeListener { v, has ->
                v.setBackgroundResource(if (has) R.drawable.nv_row_orange else R.drawable.nv_card)
                holder.num.setTextColor(if (has) 0xFFFFFFFF.toInt() else 0xFF9AA1B2.toInt())
                holder.status.setTextColor(if (has) 0xFFFFFFFF.toInt() else 0xFF8E94A4.toInt())
                if (has) onFocus(ch, position)
            }
            holder.itemView.setOnClickListener { onClick(ch) }
        }
        override fun getItemCount() = chans.size
    }

    private fun initials(name: String) = name.split(Regex("\\s+")).mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString("").uppercase()
    private fun colorFor(ch: Api.Channel): Int {
        val colors = intArrayOf(0xFF2563EB.toInt(), 0xFF16A34A.toInt(), 0xFFE11D48.toInt(), 0xFFDB2777.toInt(), 0xFFF97316.toInt(), 0xFF7C3AED.toInt(), 0xFF0EA5E9.toInt())
        return colors[(ch.id.coerceAtLeast(0)) % colors.size]
    }
}
