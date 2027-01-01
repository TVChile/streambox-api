package dev.tvchile.app.tv

import android.app.Activity
import android.graphics.Rect
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

// Tope en el borde en las 4 direcciones (1.9.224 y 04-12, pedido del usuario: «si voy a la izquierda, a la derecha,
// arriba o abajo y llegué hasta el tope, hasta ahí nomás; que no salte a otra fila o columna»). Android, cuando no hay
// nada en esa dirección, igual busca «lo más cercano» aunque esté en otra fila o columna (en la guía, derecha sin nada
// a la derecha saltaba arriba). Aquí, en TODAS las pantallas de la TV, un movimiento se bloquea si el destino que
// elegiría Android NO está de verdad en esa dirección (es un salto a otra fila/columna). Reglas:
//  - Solo se bloquea cuando hay un destino PERO está mal ubicado; si no hay destino, no se bloquea (así la pantalla hace
//    lo suyo: la vuelta de la guía, cambiar de nivel en la ficha…; Android por su cuenta tampoco mueve el foco).
//  - Izquierda tiene además el salto DESEADO al menú lateral desde la primera tarjeta de una fila (toSidebar).
//  - Arriba/abajo no se tocan dentro de una lista marcada con vuelta propia (la guía, R.id.focusWrap): ella los maneja.
object FocusWall {
    const val TAG = "focusWall" // tag de un LinearLayout vertical cuyo último hijo es tope hacia abajo (menú lateral)

    // 1.9.225: ANTES se envolvía el «callback» de la ventana (1.9.224) y la app se cerraba al abrir en los equipos
    // reales (AppCompat no acepta otro envoltorio). Ahora cada pantalla de la TV lo llama desde su dispatchKeyEvent.
    fun blocks(a: Activity, e: KeyEvent): Boolean { dev.tvchile.app.FrameWatch.key(); return runCatching { blocks(a.window, e) }.getOrDefault(false) }

    /** Una flecha que la pantalla maneja sola (arriba/abajo del Catálogo): lo que [blocks] hace de paso. */
    fun passed(a: Activity) { dev.tvchile.app.FrameWatch.key(); findBar(a.window.decorView)?.let { TvSidebar.keyOutside(it) } }

    private fun blocks(w: Window, e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val root = w.decorView as? ViewGroup ?: return false
        val f = root.findFocus() ?: return false
        findBar(root)?.let { TvSidebar.keyOutside(it) } // 16-12: la imagen de atrás del menú se suelta si ya se salió de él
        // 13-12: en el banner del Catálogo la izquierda la decide el banner (desliza; dos toques o mantenida, al menú)
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && f.id == dev.tvchile.app.R.id.tvBanner) return false
        // 01-01-2027 (el usuario: «al mantener la flecha izquierda para volver enfoca todo el tiempo la navbar»): con la fila corriendo,
        // la tarjeta anterior todavía no estaba armada y lo más cercano a la izquierda era el menú. Dentro de una fila la izquierda va
        // SIEMPRE a la tarjeta anterior (si falta, se arma) y con la tecla mantenida nunca se entra al menú: hay que soltar y apretar
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (stepBack(f)) return true
            if (e.repeatCount > 0) { val bar = findBar(root); if (bar != null && !isInside(f, bar) && (atRowStart(f) || leadsTo(root, f, bar))) return true }
        }
        // Izquierda: primero el salto deseado al menú lateral (desde la primera tarjeta de una fila junto al menú)
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && toSidebar(w, f)) return true
        // 04-12 (el usuario: «al abrir la navbar desde En vivo queda enfocado Configuración»): entrar al menú con la
        // izquierda, desde donde sea, lleva SIEMPRE a la sección en la que se está (antes Android elegía el ícono más
        // cercano: desde la guía, Configuración). Se hace antes de mover el foco: sin salto visible
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && intoSidebar(root, w, f)) return true
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> return false
        }
        // Arriba/abajo en una lista con vuelta propia (la guía): la maneja la pantalla, no se bloquea
        if ((dir == View.FOCUS_UP || dir == View.FOCUS_DOWN) && insideWrapList(f)) return false
        // 04-12 (el usuario: «en Catálogo, izquierda abre el menú y derecha lo cierra pero baja una fila»): derecha desde
        // el menú vuelve a lo que estaba enfocado antes de entrar (Android elegía lo más cercano al ícono: otra fila)
        if (dir == View.FOCUS_RIGHT && outOfSidebar(w, f)) return true
        // Reglas precisas de las dos filas conocidas (más seguras que la geometría: Android a veces encuentra «lo más
        // cercano» en otra fila que sí queda a la derecha/abajo): última tarjeta de una fila horizontal (derecha) y
        // último ícono del menú lateral (abajo). Además, la geometría general para todo lo demás (p. ej. la guía)
        if (dir == View.FOCUS_RIGHT && lastInHorizontalRow(f)) return true
        if (dir == View.FOCUS_DOWN && lastInWall(f)) return true
        return wrongWay(root, f, dir, strictRow = dir == View.FOCUS_RIGHT && insideList(f))
    }

    private fun rowOf(f: View): Pair<RecyclerView, Int>? {
        var child: View = f; var p = f.parent
        while (p is ViewGroup) {
            if (p is RecyclerView && (p.layoutManager as? LinearLayoutManager)?.orientation == RecyclerView.HORIZONTAL) return p to p.getChildAdapterPosition(child)
            child = p; p = p.parent
        }
        return null
    }
    private fun atRowStart(f: View) = rowOf(f)?.second == 0
    private fun leadsTo(root: ViewGroup, f: View, bar: View) = FocusFinder.getInstance().findNextFocus(root, f, View.FOCUS_LEFT)?.let { isInside(it, bar) } == true

    /** Izquierda en una fila cuya tarjeta anterior no está armada: se corre hasta ella y toma el foco. */
    private fun stepBack(f: View): Boolean {
        val (rv, pos) = rowOf(f) ?: return false
        if (pos <= 0) return false
        val lm = rv.layoutManager as LinearLayoutManager
        if (lm.findViewByPosition(pos - 1) != null) return false // está: lo hace la pantalla como siempre
        val d = (lm as? AnchorLayoutManager)?.offsetOf(pos - 1) ?: -f.width
        rv.scrollBy(-1, 0) // con eso se arma la de al lado; al tomar el foco la fila se desliza sola
        if (lm.findViewByPosition(pos - 1) == null) { rv.stopScroll(); rv.scrollBy(d, 0) }
        lm.findViewByPosition(pos - 1)?.requestFocus()
        return true
    }

    private fun outOfSidebar(w: Window, f: View): Boolean {
        val bar = findBar(w.decorView) ?: return false
        if (!isInside(f, bar)) return false
        val t = TvSidebar.returnTarget(bar) ?: return false
        return t.requestFocus()
    }

    private fun intoSidebar(root: ViewGroup, w: Window, f: View): Boolean {
        val bar = findBar(w.decorView) ?: return false
        if (bar.visibility != View.VISIBLE || isInside(f, bar)) return false
        val next = FocusFinder.getInstance().findNextFocus(root, f, View.FOCUS_LEFT) ?: return false
        if (!isInside(next, bar)) return false
        val target = (bar.getTag(dev.tvchile.app.R.id.sidebarActive) as? View)?.takeIf { it.visibility == View.VISIBLE } ?: return false
        if (target === next) return false // Android ya iba a la sección activa: que lo haga él
        target.requestFocus()
        return true
    }

    // ¿El foco está dentro de una lista (la guía, una grilla de resultados, una fila de tarjetas)?
    private fun insideList(f: View): Boolean {
        var p = f.parent
        while (p is View) { if (p is RecyclerView) return true; p = p.parent }
        return false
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

    // El destino que elegiría Android (FocusFinder) existe pero NO está de verdad en la dirección pedida: es un salto a
    // otra fila/columna → se bloquea. Se compara por el centro de cada vista en la pantalla. Si no hay destino, o el
    // destino es la misma vista, no se bloquea (Android tampoco movería el foco por su cuenta)
    // [strictRow] (04-12, el usuario: «en la guía y en la búsqueda, a la derecha no hay tope: se va arriba a las píldoras
    // de grupos / géneros»): dentro de una lista, a la derecha solo se pasa a algo que esté en la MISMA altura (que se
    // cruce de arriba a abajo con lo enfocado). Las píldoras quedan arriba-derecha: su centro está más a la derecha que
    // el de la fila y la regla del centro no las frenaba
    private fun wrongWay(root: ViewGroup, f: View, dir: Int, strictRow: Boolean = false): Boolean {
        val next = FocusFinder.getInstance().findNextFocus(root, f, dir) ?: return false
        if (next === f) return false
        // 09-12 (el usuario: «Dexter tiene 8 temporadas pero en la TV solo se puede llegar hasta la 7»): con la parte VISIBLE
        // de cada vista, una que está fuera de la pantalla (la «Temporada 8», escondida a la derecha de la barra que se
        // desliza) daba un rectángulo vacío en 0,0 y la derecha se bloqueaba. Se usa dónde está de verdad (con lo deslizado)
        val fr = place(root, f)
        val cr = place(root, next)
        if (strictRow && (cr.top >= fr.bottom || cr.bottom <= fr.top)) return true
        return when (dir) {
            View.FOCUS_RIGHT -> cr.centerX() <= fr.centerX()
            View.FOCUS_LEFT -> cr.centerX() >= fr.centerX()
            View.FOCUS_DOWN -> cr.centerY() <= fr.centerY()
            View.FOCUS_UP -> cr.centerY() >= fr.centerY()
            else -> false
        }
    }

    private fun place(root: ViewGroup, v: View): Rect {
        val r = Rect(0, 0, v.width, v.height)
        return runCatching { root.offsetDescendantRectToMyCoords(v, r); r }.getOrElse { Rect().also { v.getGlobalVisibleRect(it) } }
    }

    // ¿El foco está dentro de una lista marcada con vuelta propia (la guía de En vivo, R.id.focusWrap)?
    private fun insideWrapList(f: View): Boolean {
        var p: Any? = f
        while (p is View) { if (p.getTag(dev.tvchile.app.R.id.focusWrap) != null) return true; p = p.parent }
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

    // 16-12 (el usuario: «optimiza al máximo la navbar»): el menú queda guardado en la ventana (TvSidebar.attach); antes se
    // buscaba en cada flecha recorriendo TODA la pantalla (el menú es lo último: pasaba por cada tarjeta, canal y logo).
    // Una pantalla sin menú (la ficha) lo anota la 1.ª vez y no vuelve a buscar
    private val NO_BAR = Any()
    private fun findBar(v: View): LinearLayout? {
        when (val t = v.getTag(dev.tvchile.app.R.id.sidebarBar)) {
            is LinearLayout -> if (t.isAttachedToWindow) return t
            NO_BAR -> return null
        }
        return search(v).also { if (it == null && v.isAttachedToWindow) v.setTag(dev.tvchile.app.R.id.sidebarBar, NO_BAR) }
    }
    private fun search(v: View): LinearLayout? {
        if (v is LinearLayout && v.tag == TAG) return v
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) search(v.getChildAt(i))?.let { return it } // el menú va al final
        return null
    }

    private fun isInside(v: View, parent: View): Boolean {
        var p: Any? = v
        while (p is View) { if (p === parent) return true; p = p.parent }
        return false
    }

    /** Lleva el foco a la sección activa del menú lateral (12-12: el banner del Catálogo ocupa todo el ancho y Android no
     *  ve el menú «a su izquierda»: izquierda en el primer destacado va aquí). */
    fun focusSidebar(w: Window): Boolean {
        val bar = findBar(w.decorView) ?: return false
        val target = (bar.getTag(dev.tvchile.app.R.id.sidebarActive) as? View)?.takeIf { it.visibility == View.VISIBLE }
            ?: (0 until bar.childCount).map { bar.getChildAt(it) }.firstOrNull { it.isFocusable && it.visibility == View.VISIBLE } ?: return false
        return target.requestFocus()
    }
}
