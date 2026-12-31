package dev.tvchile.app.phone

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.tvchile.app.R

/**
 * Elegir temporada en el celular como Netflix (15-12, el usuario con foto del cuadro de opciones: «es incómodo cambiar
 * de temporada así, además eso no parece Netflix»): la pantalla entera se oscurece, las temporadas van centradas una
 * debajo de otra como texto (la elegida en blanco, más grande y en negrita; las demás en gris) y abajo al centro una
 * X blanca redonda para cerrar. Tocar una temporada la elige y cierra; tocar fuera, la X o Atrás cierran sin cambiar.
 */
object SeasonPicker {
    fun show(a: Activity, names: List<String>, selected: Int, onPick: (Int) -> Unit) {
        if (a.isFinishing || a.isDestroyed || names.isEmpty()) return
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val dlg = Dialog(a, android.R.style.Theme_Black_NoTitleBar)
        // 15-12 (el usuario con foto de Futurama, 14 temporadas: «esto tiene errores, que se vea bien con varias»):
        // fondo casi negro, la lista en una zona que termina ANTES de la X (nunca pasa por debajo), se desliza entera
        // (antes, con muchas, la «Temporada 1» quedaba cortada arriba y no se podía llegar a ella) y se apaga arriba y abajo
        val root = FrameLayout(a).apply { setBackgroundColor(0xF5000000.toInt()); setOnClickListener { dlg.dismiss() } }
        val list = LinearLayout(a).apply {
            // Pocas temporadas: al medio de la zona; muchas: se deslizan desde la primera
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(0, dp(40), 0, dp(40))
        }
        var chosen: View? = null
        names.forEachIndexed { i, n ->
            val sel = i == selected
            val t = TextView(a).apply {
                text = n; gravity = Gravity.CENTER; maxLines = 1
                setTextColor(if (sel) Color.WHITE else 0xFFA8A8AE.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (sel) 22f else 19f)
                typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(dp(24), dp(14), dp(24), dp(14))
                isClickable = true; isFocusable = true
                setOnClickListener { dlg.dismiss(); if (i != selected) onPick(i) }
            }
            list.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (sel) chosen = t
        }
        val scroll = ScrollView(a).apply {
            isVerticalScrollBarEnabled = false; isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER
            // Las temporadas se apagan al llegar a los bordes de la zona (arriba y justo antes de la X)
            isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(56))
            // Sin gravedad en el hijo: con gravedad al centro, una lista más alta que la zona quedaba corrida hacia arriba
            addView(list, FrameLayout.LayoutParams(-1, -2))
        }
        // Tocar fuera de una temporada (el espacio vacío) también cierra
        list.setOnClickListener { dlg.dismiss() }
        // La zona de la lista: desde arriba (dejando la hora) hasta 16 dp sobre la X
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(32); bottomMargin = dp(40 + 56 + 16) })
        val close = ImageView(a).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Color.BLACK)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            setPadding(dp(14), dp(14), dp(14), dp(14)); contentDescription = "Cerrar"
            isClickable = true; isFocusable = true
            setOnClickListener { dlg.dismiss() }
        }
        root.addView(close, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(40) })
        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_Dialog)
            // 15-12 (el usuario con foto: «sigue viéndose mal arriba»): la ventana no cubría la franja de la hora y ahí se
            // veía la ficha sin oscurecer. Ahora va de borde a borde (detrás de la hora y de la barra de abajo, las dos
            // transparentes) y la lista y la X se corren lo que ocupan esas barras
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 28) attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val bars = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(0, bars.top, 0, bars.bottom); ins
        }
        dlg.show()
        dev.tvchile.app.trackDialog(a, dlg)
        // La elegida a la vista (al centro si la lista es larga)
        chosen?.let { c -> scroll.post { scroll.scrollTo(0, (c.top + c.height / 2 - scroll.height / 2).coerceAtLeast(0)) } }
    }
}
