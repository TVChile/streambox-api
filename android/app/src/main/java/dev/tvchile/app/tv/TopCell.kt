package dev.tvchile.app.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.res.ResourcesCompat
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp
import java.lang.ref.WeakReference

/**
 * Fila «Top 10» como Netflix (30-12, pedido del usuario: «haz lo más parecido a Netflix, no solo en diseño sino de
 * experiencia»), en la TV y el celular: el puesto en un número gigante de borde gris y, montada encima, la carátula.
 * Los puestos son de verdad (Top 10 oficial de Netflix en Chile, top10.js de la API; aquí es el lugar en la fila).
 *
 * Liviano: cada número se dibuja UNA vez en una imagen (se comparte entre celdas mientras alguna la use) y en cada cuadro
 * solo se pega; la letra trae solo los 10 dígitos (Inter negra, OFL, 2 KB). 0 peticiones.
 */
class RankView(ctx: Context) : View(ctx) {
    private var rank = 0
    private var tall = 0
    private var bmp: Bitmap? = null
    private val p = Paint(Paint.FILTER_BITMAP_FLAG)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun show(n: Int, h: Int) {
        if (n == rank && h == tall && bmp != null) return
        rank = n; tall = h; bmp = TopCell.number(context, n, h)
        invalidate()
    }

    override fun onDraw(c: Canvas) { bmp?.let { c.drawBitmap(it, 0f, (height - it.height).toFloat(), p) } }
}

object TopCell {
    /** Alto del número y cuánto queda tapado por la carátula (partes del alto de la carátula y del ancho del número). */
    private const val NUM_H = 0.74f
    private const val OVER = 0.17f
    private const val SQUEEZE = 0.86f // la letra, un poco más angosta (como los números de Netflix)
    private const val STROKE = 0xFF85858C.toInt()

    private val shared = HashMap<Long, WeakReference<Bitmap>>()

    /** Mete la carátula [box] en una celda con su número a la izquierda. */
    fun wrap(ctx: Context, box: View, w: Int, h: Int): FrameLayout {
        val cell = FrameLayout(ctx)
        cell.clipChildren = false; cell.clipToPadding = false
        cell.layoutParams = ViewGroup.MarginLayoutParams(w, h)
        cell.addView(RankView(ctx).apply { id = R.id.topRank }, FrameLayout.LayoutParams(1, h, Gravity.START or Gravity.BOTTOM))
        box.id = R.id.topPoster
        box.isFocusable = false; box.isClickable = false
        cell.addView(box, FrameLayout.LayoutParams(w, h, Gravity.END or Gravity.BOTTOM))
        cell.isFocusable = true; cell.isClickable = true
        if (android.os.Build.VERSION.SDK_INT >= 26) cell.defaultFocusHighlightEnabled = false
        return cell
    }

    fun bind(cell: View, rank: Int, w: Int, h: Int) {
        val v = cell.findViewById<RankView>(R.id.topRank) ?: return
        val nh = (h * NUM_H).toInt()
        v.show(rank, nh)
        val nw = number(cell.context, rank, nh).width
        v.layoutParams?.let { lp -> if (lp.width != nw) { lp.width = nw; v.layoutParams = lp } }
        val total = w + nw - (nw * OVER).toInt()
        cell.layoutParams?.let { lp -> if (lp.width != total) { lp.width = total; cell.layoutParams = lp } }
    }

    /** Ancho de la celda entera (número + carátula de [w]x[h]). */
    fun cellWidth(ctx: Context, rank: Int, w: Int, h: Int): Int { val nw = number(ctx, rank, (h * NUM_H).toInt()).width; return w + nw - (nw * OVER).toInt() }

    @Synchronized fun number(ctx: Context, n: Int, h: Int): Bitmap {
        val key = n.toLong() shl 32 or h.toLong()
        shared[key]?.get()?.let { return it }
        return draw(ctx, n, h).also { shared[key] = WeakReference(it) }
    }

    private fun draw(ctx: Context, n: Int, h: Int): Bitmap {
        val line = (h * 0.026f).coerceAtLeast(ctx.dp(2).toFloat())
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = runCatching { ResourcesCompat.getFont(ctx, R.font.top_numbers) }.getOrNull() ?: android.graphics.Typeface.DEFAULT_BOLD
            textSize = 1000f
        }
        // Todos los dígitos con la misma altura y la misma línea de abajo
        val ref = Path().also { text.getTextPath("0", 0, 1, 0f, 0f, it) }
        val rb = RectF().also { ref.computeBounds(it, true) }
        if (rb.height() <= 0f || h <= 0) return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) // sin letra no hay número (nunca se cierra la app por esto)
        val k = (h - line) / rb.height()
        val paths = ArrayList<Path>(); val b = RectF(); var x = line / 2
        for (ch in n.toString()) {
            val raw = Path(); text.getTextPath(ch.toString(), 0, 1, 0f, 0f, raw)
            val d = Path().apply { op(raw, raw, Path.Op.UNION) } // el 4 trae trazos encimados: solo el contorno de afuera
            d.computeBounds(b, true)
            // En «10» los dos dígitos van pegados, el 0 montado apenas sobre el 1
            if (paths.isNotEmpty()) x -= h * 0.075f
            d.transform(Matrix().apply { setTranslate(-b.left, -rb.top); postScale(k * SQUEEZE, k); postTranslate(x, line / 2) })
            paths += d; x += b.width() * k * SQUEEZE
        }
        val out = Bitmap.createBitmap((x + line / 2).toInt() + 1, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = STROKE; style = Paint.Style.STROKE; strokeWidth = line; strokeJoin = Paint.Join.ROUND }
        for (d in paths) { c.drawPath(d, fill); c.drawPath(d, edge) }
        return out
    }
}
