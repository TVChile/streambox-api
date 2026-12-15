package dev.tvchile.app.phone

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import dev.tvchile.app.MainActivity
import dev.tvchile.app.R

/**
 * Barra de abajo del celular (02-12, pedido del usuario: «Catálogo pasa a primera opción, se llamará Inicio y tendrá
 * icono de casita; en la búsqueda igual va a tener el navbottom»). Una sola para todas las pantallas que la llevan
 * (`res/layout/phone_nav.xml`): Inicio, Búsqueda, En vivo y Mi perfil, con la sección activa marcada.
 * 15-12 (pedido del usuario): «Configuración» pasó a ser «Mi perfil» (con la imagen del perfil, como Netflix) y los
 * ajustes quedaron dentro de Mi perfil (PhoneSettingsActivity). Solo en el celular: la TV sigue con Configuración.
 * Ir a Inicio vuelve a la pantalla de inicio que ya está abierta (no abre otra encima). 0 peticiones.
 */
object PhoneNav {
    enum class Tab { HOME, SEARCH, LIVE, SETTINGS }

    /** Arma la barra de [a]; [onSame] corre al tocar la sección en la que ya se está (p. ej. subir al principio). */
    fun attach(a: Activity, current: Tab, onSame: () -> Unit = {}) {
        val tabs = listOf(Tab.HOME to R.id.navHome, Tab.SEARCH to R.id.navSearch, Tab.LIVE to R.id.navLive, Tab.SETTINGS to R.id.navSettings)
        val icons = mapOf(R.id.navHome to R.id.navHomeIcon, R.id.navSearch to R.id.navSearchIcon, R.id.navLive to R.id.navLiveIcon, R.id.navSettings to R.id.navSettingsIcon)
        val texts = mapOf(R.id.navHome to R.id.navHomeText, R.id.navSearch to R.id.navSearchText, R.id.navLive to R.id.navLiveText, R.id.navSettings to R.id.navSettingsText)
        val on = ContextCompat.getColor(a, R.color.nv_accent2)
        val off = ContextCompat.getColor(a, R.color.nv_tertiary)
        hideWithKeyboard(a)
        // La imagen del perfil se repinta al volver a la pantalla (pudo cambiar de perfil en otra)
        (a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) { paintProfile(a, current == Tab.SETTINGS) }
        })
        for ((tab, id) in tabs) {
            val active = tab == current
            if (tab != Tab.SETTINGS) a.findViewById<ImageView>(icons.getValue(id))?.imageTintList = ColorStateList.valueOf(if (active) on else off)
            // 15-12 (pedido del usuario): la casa va rellena solo en la sección abierta; si no, de línea
            if (tab == Tab.HOME) a.findViewById<ImageView>(icons.getValue(id))?.setImageResource(if (active) R.drawable.ic_nav_home_on else R.drawable.ic_nav_home)
            a.findViewById<TextView>(texts.getValue(id))?.setTextColor(if (active) 0xFFFFFFFF.toInt() else off)
            a.findViewById<android.view.View>(id)?.setOnClickListener {
                if (active) { onSame(); return@setOnClickListener }
                when (tab) {
                    // El inicio ya está abierto debajo: se vuelve a él (sin dejar la búsqueda u otra pantalla abierta encima)
                    Tab.HOME -> a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    Tab.SEARCH -> go(a, PhoneSearchActivity::class.java, current)
                    Tab.LIVE -> go(a, PhoneLiveActivity::class.java, current)
                    Tab.SETTINGS -> go(a, PhoneSettingsActivity::class.java, current)
                }
                // Desde una sección que no es el inicio, al cambiar se cierra la actual: Atrás siempre vuelve al inicio
                if (current != Tab.HOME) a.finish()
                a.overridePendingTransition(0, 0)
            }
        }
    }

    /**
     * «Mi perfil»: la imagen del perfil activo (cuadrada redondeada desde el 15-12) (con un anillo blanco si es la sección abierta) o, sin
     * familia, una persona como los demás iconos (rellena solo si es la sección abierta).
     */
    fun paintProfile(a: Activity, active: Boolean) {
        val iv = a.findViewById<ImageView>(R.id.navSettingsIcon) ?: return
        val p = dev.tvchile.app.tv.Family.active(a)
        if (p == null) {
            iv.setImageResource(if (active) R.drawable.ic_nav_profile_on else R.drawable.ic_nav_profile); iv.background = null; iv.setPadding(0, 0, 0, 0)
            iv.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(a, if (active) R.color.nv_accent2 else R.color.nv_tertiary))
            return
        }
        iv.imageTintList = null
        val pad = a.dp(2)
        iv.setPadding(pad, pad, pad, pad)
        // 15-12 (celular como Netflix): cuadrada con las esquinas redondeadas, no círculo
        iv.background = if (active) android.graphics.drawable.GradientDrawable().apply {
            // 15-12 (el usuario: «el borde debería ser azul como los otros íconos activos»)
            cornerRadius = a.dp(6).toFloat(); setStroke(a.dp(2), ContextCompat.getColor(a, R.color.nv_accent2))
        } else null
        dev.tvchile.app.tv.TvSidebar.showProfile(a, iv, p, 26, square = true)
    }

    /** Esconde la barra mientras haga falta (p. ej. pantalla completa de En vivo), sin que el teclado la vuelva a mostrar. */
    fun hide(a: Activity, hidden: Boolean) {
        val nav = a.findViewById<android.view.View>(R.id.bottomNav) ?: return
        nav.setTag(R.id.bottomNav, hidden)
        nav.visibility = if (hidden) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun go(a: Activity, cls: Class<out Activity>, current: Tab) {
        a.startActivity(Intent(a, cls).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    // 02-12 (foto del usuario: «la barra de abajo no debe subir con el teclado»): con el teclado abierto la barra se
    // esconde (la pantalla se achica para el teclado y la barra quedaba encima de él); al cerrarlo vuelve
    private fun hideWithKeyboard(a: Activity) {
        val nav = a.findViewById<android.view.View>(R.id.bottomNav) ?: return
        val root = a.window.decorView
        val r = android.graphics.Rect()
        root.viewTreeObserver.addOnGlobalLayoutListener {
            root.getWindowVisibleDisplayFrame(r)
            val screen = root.rootView.height
            val keyboard = screen > 0 && screen - r.bottom > screen * 0.15f
            val want = if (keyboard || nav.getTag(R.id.bottomNav) == true) android.view.View.GONE else android.view.View.VISIBLE
            if (nav.visibility != want) nav.visibility = want
        }
    }
}
