package dev.tvchile.app.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.tvchile.app.R
import dev.tvchile.app.phone.dp

/** Las filas de tarjetas que se pueden reordenar (la de «Continuar viendo» en la TV y en el celular). */
interface Reorderable {
    /** El título que se está moviendo con las flechas (las demás tarjetas quedan tenues); null = fuera del modo */
    var moving: String?
    fun idAt(pos: Int): String?
    fun indexOfId(id: String): Int
    /** Cambia de lugar la tarjeta en la lista y en la pantalla (sin rearmar la fila) */
    fun moveItem(from: Int, to: Int)
}

/**
 * «Reordenar» de «Continuar viendo» (13-12, pedido del usuario: «Mover a la izquierda y derecha que sea reordenar, que
 * permita reordenar con las flechas del mando o desplazando con touch»). Se entra desde el panel (CwPanel): la tarjeta
 * queda marcada y las demás tenues; con el control, ← → la mueven de a un lugar (la fila se corre para que siga a la
 * vista) y OK o Atrás terminan; con el dedo, cualquier tarjeta de la fila se arrastra a otro lugar y «Listo» termina.
 * Abajo, un aviso dice cómo. Cada cambio se guarda al momento en el equipo (ContinueWatching.move): 0 peticiones.
 */
class CwReorder private constructor(
    private val a: ComponentActivity,
    private val list: RecyclerView,
    private val adapter: Reorderable,
    private val id: String,
    private val done: () -> Unit,
) {
    private val touch = list.isInTouchMode
    private val hint = LinearLayout(a)
    private var gone = false
    private val back = object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { finish() } }
    private val helper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder) = makeMovementFlags(ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0)
        override fun isLongPressDragEnabled() = false
        override fun isItemViewSwipeEnabled() = false
        override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val from = vh.bindingAdapterPosition; val to = target.bindingAdapterPosition
            if (from < 0 || to < 0) return false
            val moved = adapter.idAt(from) ?: return false
            adapter.moveItem(from, to)
            ContinueWatching.move(a, moved, to)
            return true
        }
        override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
            super.onSelectedChanged(vh, state)
            // La que se arrastra se agranda un poco, como levantada
            vh?.itemView?.animate()?.scaleX(1.06f)?.scaleY(1.06f)?.setDuration(120)?.start()
        }
        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            vh.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        }
    })
    // Con el dedo: tocar una tarjeta ya la toma para arrastrarla (no hace falta mantener)
    private val grab = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) rv.findChildViewUnder(e.x, e.y)?.let { helper.startDrag(rv.getChildViewHolder(it)) }
            return false
        }
    }

    private fun start() {
        adapter.moving = if (touch) DRAG else id // con el dedo todas se pueden arrastrar (ninguna tenue)
        dim()
        helper.attachToRecyclerView(list)
        list.addOnItemTouchListener(grab)
        a.onBackPressedDispatcher.addCallback(back)
        buildHint()
        if (!touch) focusMoving()
    }

    private fun dim() {
        for (i in 0 until list.childCount) {
            val c = list.getChildAt(i); val p = list.getChildAdapterPosition(c)
            c.alpha = if (gone || touch || adapter.idAt(p) == id) 1f else DIM
        }
    }

    private fun focusMoving() {
        val p = adapter.indexOfId(id).takeIf { it >= 0 } ?: return
        (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(p, 0)
        list.post { list.layoutManager?.findViewByPosition(p)?.requestFocus(); dim() }
    }

    private fun buildHint() {
        val tv = a is TvActivity
        hint.orientation = LinearLayout.HORIZONTAL; hint.gravity = Gravity.CENTER_VERTICAL
        hint.background = GradientDrawable().apply { setColor(0xF2101215.toInt()); cornerRadius = a.dp(32).toFloat(); setStroke(a.dp(1), 0x33FFFFFF) }
        hint.setPadding(a.dp(22), a.dp(10), a.dp(if (touch) 10 else 26), a.dp(10))
        hint.isClickable = true
        hint.addView(ImageView(a).apply { setImageResource(R.drawable.ic_reorder) }, LinearLayout.LayoutParams(a.dp(28), a.dp(28)))
        hint.addView(TextView(a).apply {
            text = if (touch) "Arrastra la tarjeta a su nuevo lugar" else "Usa ← → para moverlo  ·  OK para terminar"
            textSize = if (tv) 18f else 16f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(14) })
        if (touch) hint.addView(TextView(a).apply {
            text = "Listo"; textSize = 16f; setTextColor(Color.BLACK); setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = a.dp(22).toFloat() }
            setPadding(a.dp(22), 0, a.dp(22), 0); setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(-2, a.dp(44)).apply { marginStart = a.dp(16) })
        val content = a.findViewById<ViewGroup>(android.R.id.content)
        content.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = a.dp(if (tv) 36 else 90) })
        hint.translationY = a.dp(40).toFloat(); hint.alpha = 0f
        hint.animate().translationY(0f).alpha(1f).setDuration(200).start()
    }

    private fun step(d: Int) {
        val i = adapter.indexOfId(id); if (i < 0) return finish()
        val j = i + d
        if (j !in 0 until (list.adapter?.itemCount ?: 0)) return
        adapter.moveItem(i, j)
        ContinueWatching.move(a, id, j)
        focusMoving()
    }

    fun key(e: KeyEvent): Boolean {
        if (gone) return false
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || e.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) return false
        val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE || ok) {
            if (e.action == KeyEvent.ACTION_UP && (!ok || okDown)) finish()
            if (ok && e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) okDown = true
            return true
        }
        if (e.action != KeyEvent.ACTION_DOWN) return true
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> step(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> step(1)
        }
        return true
    }
    // OK termina al soltarlo, solo si se apretó dentro del modo (el OK del panel que lo abrió no cuenta)
    private var okDown = false

    fun finish() {
        if (gone) return
        gone = true
        if (current?.get() === this) current = null
        back.remove()
        helper.attachToRecyclerView(null)
        list.removeOnItemTouchListener(grab)
        adapter.moving = null
        dim()
        hint.animate().translationY(a.dp(40).toFloat()).alpha(0f).setDuration(160).withEndAction { (hint.parent as? ViewGroup)?.removeView(hint) }.start()
        done()
    }

    companion object {
        const val DIM = 0.38f
        const val DRAG = "*"
        /** Opacidad de una tarjeta según el modo (la usan los adaptadores al armarla) */
        fun alphaFor(moving: String?, id: String) = if (moving == null || moving == DRAG || moving == id) 1f else DIM
        private var current: java.lang.ref.WeakReference<CwReorder>? = null
        val isActive get() = current?.get()?.gone == false

        fun start(a: ComponentActivity, list: RecyclerView, id: String, done: () -> Unit) {
            val ad = list.adapter as? Reorderable ?: return
            if (ad.indexOfId(id) < 0) return
            current?.get()?.finish()
            current = java.lang.ref.WeakReference(CwReorder(a, list, ad, id, done).also { it.start() })
        }

        /** Para el dispatchKeyEvent de la pantalla: true = la tecla era del modo «Reordenar». */
        fun key(a: Activity, e: KeyEvent): Boolean { val r = current?.get() ?: return false; if (r.a !== a) return false; return r.key(e) }
    }
}
