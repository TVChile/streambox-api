package dev.tvchile.app.tv

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

// Tope al final de una fila (1.9.224, pedido del usuario: «al ir más a la derecha del último capítulo no me frena,
// se va arriba a las temporadas, cuando nunca apreté arriba; lo mismo en el menú si voy más abajo del último»).
// Android, cuando no hay nada más en esa dirección, busca «lo más cercano» aunque esté en otra fila. Aquí, en TODAS las
// pantallas de la TV: derecha sobre la última tarjeta de una fila horizontal y abajo sobre el último ícono del menú
// lateral NO hacen nada (el foco se queda). Las filas que dan la vuelta (la guía de En vivo) no se tocan.
object FocusWall {
    const val TAG = "focusWall" // tag de un LinearLayout vertical cuyo último hijo es tope hacia abajo (menú lateral)

    // 1.9.225: ANTES se envolvía el «callback» de la ventana (1.9.224) y la app se cerraba al abrir en los equipos
    // reales (AppCompat no acepta otro envoltorio). Ahora cada pantalla de la TV lo llama desde su dispatchKeyEvent.
    fun blocks(a: Activity, e: KeyEvent): Boolean = runCatching { blocks(a.window, e) }.getOrDefault(false)

    private fun blocks(w: Window, e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val f = w.decorView.findFocus() ?: return false
        return when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> toSidebar(w, f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> lastInHorizontalRow(f)
            KeyEvent.KEYCODE_DPAD_DOWN -> lastInWall(f)
            else -> false
        }
    }

    private fun lastInHorizontalRow(f: View): Boolean {
        var child: View = f
        var p = f.parent
        while (p is ViewGroup) {
            if (p is RecyclerView) {
                val lm = p.layoutManager as? LinearLayoutManager ?: return false
                if (lm.orientation != RecyclerView.HORIZONTAL) { child = p; p = p.parent; continue }
                val pos = p.getChildAdapterPosition(child)
                val n = p.adapter?.itemCount ?: return false
                return pos != RecyclerView.NO_POSITION && pos == n - 1
            }
            child = p; p = p.parent
        }
        return false
    }

    // 1.9.276 (el usuario: «estoy en el primer título de una fila, voy a la izquierda para ir al menú y en lugar de ir al
    // menú pasa a la fila de abajo»): con la portada fuera (1.9.237) las filas ocupan toda la pantalla y pasan por detrás
    // del menú lateral; desde la primera tarjeta, Android elegía «lo más cercano a la izquierda», que podía ser una
    // tarjeta de otra fila escondida detrás del menú. Ahora, izquierda en la primera tarjeta de una fila horizontal que
    // empieza junto al menú (o detrás) va SIEMPRE al menú. Una fila con otra cosa a su izquierda (las categorías de la
    // Búsqueda, al lado del teclado) no se toca
    private fun toSidebar(w: Window, f: View): Boolean {
        val bar = findBar(w.decorView) ?: return false
        if (isInside(f, bar)) return false
        var child: View = f
        var p = f.parent
        while (p is ViewGroup) {
            if (p is RecyclerView) {
                val lm = p.layoutManager as? LinearLayoutManager
                if (lm == null || lm.orientation != RecyclerView.HORIZONTAL) { child = p; p = p.parent; continue }
                if (p.getChildAdapterPosition(child) != 0) return false
                val rowLeft = IntArray(2).also { p.getLocationOnScreen(it) }[0]
                val barRight = IntArray(2).also { bar.getLocationOnScreen(it) }[0] + bar.width
                if (rowLeft > barRight + (48 * p.resources.displayMetrics.density).toInt()) return false
                // A la sección activa del menú (como al entrar al menú de cualquier otra forma); si no hay, al primer ícono
                val target = (bar.getTag(dev.tvchile.app.R.id.sidebarActive) as? View)
                    ?: (0 until bar.childCount).map { bar.getChildAt(it) }.firstOrNull { it.isFocusable && it.visibility == View.VISIBLE } ?: return false
                target.requestFocus()
                return true
            }
            child = p; p = p.parent
        }
        return false
    }

    private fun findBar(v: View): LinearLayout? {
        if (v is LinearLayout && v.tag == TAG) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findBar(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun isInside(v: View, parent: View): Boolean {
        var p: Any? = v
        while (p is View) { if (p === parent) return true; p = p.parent }
        return false
    }

    private fun lastInWall(f: View): Boolean {
        var child: View = f
        var p = f.parent
        while (p is ViewGroup) {
            if (p is LinearLayout && p.tag == TAG) {
                val last = (p.childCount - 1 downTo 0).map { p.getChildAt(it) }.firstOrNull { it.isFocusable && it.visibility == View.VISIBLE }
                return last === child
            }
            child = p; p = p.parent
        }
        return false
    }
}
