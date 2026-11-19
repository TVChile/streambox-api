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

    fun install(a: Activity) {
        val w = a.window
        val orig = w.callback ?: return
        if (orig is Wrapped) return
        w.callback = java.lang.reflect.Proxy.newProxyInstance(Window.Callback::class.java.classLoader,
            arrayOf(Window.Callback::class.java, Wrapped::class.java)) { _, m, args ->
            if (m.name == "dispatchKeyEvent" && args?.size == 1 && blocks(w, args[0] as KeyEvent)) true
            else if (args == null) m.invoke(orig) else m.invoke(orig, *args)
        } as Window.Callback
    }

    private interface Wrapped

    private fun blocks(w: Window, e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val f = w.decorView.findFocus() ?: return false
        return when (e.keyCode) {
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
