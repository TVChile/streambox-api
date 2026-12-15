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
        val dlg = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = FrameLayout(a).apply { setBackgroundColor(0xEB000000.toInt()) }
        val list = LinearLayout(a).apply {
            // 15-12 (el usuario: «debería estar centrado»): las temporadas al medio de la pantalla (arriba y abajo el mismo
            // espacio, que deja libre la X); si son muchas, se deslizan
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(0, dp(120), 0, dp(120))
        }
        var chosen: View? = null
        names.forEachIndexed { i, n ->
            val sel = i == selected
            val t = TextView(a).apply {
                text = n; gravity = Gravity.CENTER
                setTextColor(if (sel) Color.WHITE else 0xFFA8A8AE.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (sel) 22f else 19f)
                typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(dp(24), dp(16), dp(24), dp(16))
                isClickable = true; isFocusable = true
                setOnClickListener { dlg.dismiss(); if (i != selected) onPick(i) }
            }
            list.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (sel) chosen = t
        }
        val scroll = ScrollView(a).apply {
            isVerticalScrollBarEnabled = false; isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER
            addView(list, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        // Tocar fuera de una temporada (el espacio vacío) también cierra
        list.setOnClickListener { dlg.dismiss() }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        // Sombra abajo para que la lista se apague antes de la X
        root.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xFF000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(-1, dp(150), Gravity.BOTTOM))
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
            statusBarColor = Color.TRANSPARENT
        }
        dlg.show()
        // La elegida a la vista (al centro si la lista es larga)
        chosen?.let { c -> scroll.post { scroll.scrollTo(0, (c.top + c.height / 2 - scroll.height / 2).coerceAtLeast(0)) } }
    }
}
