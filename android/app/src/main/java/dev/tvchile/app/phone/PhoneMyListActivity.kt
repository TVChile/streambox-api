package dev.tvchile.app.phone

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.tv.MyList

// «Mi lista» entera (15-12, celular como Netflix: «Ver todo ›» de Mi perfil). Cuadrícula de carátulas como la búsqueda;
// tocar una abre su ficha. Lo guardado está en el equipo: 0 peticiones.
class PhoneMyListActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(dev.tvchile.app.TextSize.wrap(newBase)) }
    private lateinit var grid: RecyclerView
    private lateinit var empty: TextView
    private var gridWidth = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.nv_bg)) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(6)) }
        top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back); setBackgroundResource(R.drawable.btn_bg); setPadding(dp(10), dp(10), dp(10), dp(10))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; contentDescription = "Volver"; setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        top.addView(TextView(this).apply { text = "Mi lista"; setTextColor(0xFFFFFFFF.toInt()); textSize = 22f; setTypeface(typeface, android.graphics.Typeface.BOLD) },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        root.addView(top)
        empty = TextView(this).apply {
            text = "Todavía no agregas nada. En la ficha de una película o serie toca «+» para guardarla aquí."
            setTextColor(0xFFC2C6D0.toInt()); textSize = 16f; setPadding(dp(20), dp(24), dp(20), 0); visibility = View.GONE
        }
        root.addView(empty)
        val w = resources.displayMetrics.widthPixels
        val span = (w / dp(120)).coerceIn(3, 6)
        gridWidth = (w - dp(20)) / span - dp(8)
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@PhoneMyListActivity, span)
            clipToPadding = false; setPadding(dp(10), dp(10), dp(10), dp(10)); overScrollMode = View.OVER_SCROLL_NEVER
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) { out.bottom = dp(8) }
            })
        }
        root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    // Al volver de una ficha (pudo quitarlo de la lista) se vuelve a armar
    override fun onResume() {
        super.onResume()
        val cards = MyList.load(this).map { searchCard(it) }
        empty.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
        grid.adapter = CardsAdapter(cards, gridWidth, onLong = { c -> QuickSheet.open(this, c, changed = { onResume() }) }) { c ->
            startActivity(Intent(this, PhoneDetailActivity::class.java).putExtra("type", c.type).putExtra("id", c.id))
        }
    }
}
